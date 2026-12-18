/* SPDX-License-Identifier: AGPL-3.0-or-later */
package app.infinity.mpvz.ui.player

import android.content.Context
import android.net.Uri
import androidx.annotation.OptIn
import androidx.core.net.toUri
import androidx.media3.common.PlaybackException
import androidx.media3.common.Timeline
import androidx.media3.common.util.UnstableApi
import androidx.media3.exoplayer.analytics.AnalyticsListener
import app.infinity.mpvz.music.*

/** Only explicit online videos can enter Media3. The renderer supplies observations, while the
 * proxy, scheduling, progress test and bounded MPV recovery remain shared with music playback. */
internal class NativeMusicBridge(
  context: Context,
  identity: String,
  startPositionMs: Long,
  private val failed: (NativeMusicBridge, MusicFailureKind) -> Unit,
) {
  private val repo = OnlineMusic.get(context)
  private val run = MusicPlaybackRun(MusicPlaybackTrace(repo.diagnostics))
  val uri: Uri
  val ticket: MusicPlaybackRequests.Ticket
  private val trace get() = ticket.source?.trace ?: ticket.trace
  private val monitor = MusicPlaybackMonitor({ trace })
  private var audioAdvancing = false
  private var pending = false

  init {
    run.lastPosition = startPositionMs.coerceAtLeast(0L) / 1000.0
    try {
      uri = MusicGateway.get(context).startPlayback(identity, run).toUri()
      ticket = requireNotNull(repo.playbackRequests.current(run))
      val queue = PlaybackSession.queue.value
      trace.bind(ticket.id, queue.currentIndex, queue.items.size,
        "engine=media3 repeat=${queue.repeatMode} shuffle=${queue.shuffleEnabled}")
      trace.record(MusicPlaybackStage.MEDIA3_START, MusicPlaybackOutcome.START)
    } catch (e: Exception) {
      run.trace.error(MusicPlaybackStage.PROXY, e, MusicLayer.PROXY, MusicFailureKind.PROXY)
      run.trace.publish(MusicResult.FAILED)
      repo.playbackRequests.current(run)?.let(repo.playbackRequests::cancel)
      throw e
    }
  }

  private val evidence = MusicPlaybackEvidence(repo.playbackRequests, repo.resolutionHealth, ticket) {
    repo.resolutionSnapshot().revision
  }

  fun current() = repo.playbackRequests.current(run) === ticket

  @OptIn(UnstableApi::class)
  fun audioStarted(event: AnalyticsListener.EventTime) {
    val timeline = event.timeline
    if (current() && event.windowIndex in 0 until timeline.windowCount &&
      timeline.getWindow(event.windowIndex, Timeline.Window()).mediaItem.localConfiguration?.uri == uri) {
      audioAdvancing = true
    }
  }

  fun sample(state: NativePlaybackSnapshot, paused: Boolean, seeking: Boolean) {
    if (pending || !current() || state.isEnded) return
    val seconds = state.durationMs / 1_000.0
    if (state.isReady && !monitor.loaded) monitor.loaded(seconds, MusicPlaybackStage.MEDIA3_LOADED)
    val sample = MusicPlayerSample(
      state.positionMs / 1_000.0, paused, state.isBuffering, seeking,
      codec = state.audioCodec ?: state.audioDecoder, output = if (audioAdvancing) "Media3 AudioSink" else null,
      sampleRate = state.audioSampleRate, bitrate = state.audioBitrate, duration = seconds, format = state.videoMimeType,
    )
    when (val decision = monitor.sample(sample)) {
      MusicPlaybackDecision.Started -> evidence.started(monitor.startupMs)
      is MusicPlaybackDecision.Failed -> fail(ticket.failure ?: decision.kind)
      MusicPlaybackDecision.Wait -> Unit
    }
    if (monitor.confirmed) run.lastPosition = monitor.position
  }

  fun ended(positionMs: Long): Boolean {
    if (pending || !current()) return false
    val kind = monitor.end(true, null, ticket.failure, positionMs / 1_000.0)
    if (kind != null) {
      fail(kind)
      return false
    }
    trace.record(MusicPlaybackStage.END, MusicPlaybackOutcome.OK, detail = "media3")
    trace.publish(MusicResult.ENDED, keepOpen = true)
    return true
  }

  fun error(error: PlaybackException) = fail(ticket.failure ?: nativeMusicFailure(error.errorCode), error)

  fun prepareFailed(error: Exception) =
    fail(ticket.failure ?: (error as? PlaybackException)?.let { nativeMusicFailure(it.errorCode) } ?: MusicFailureKind.PLAYER, error)

  private fun fail(kind: MusicFailureKind, error: Exception? = null) {
    if (pending || !current()) return
    pending = true
    val stage = when (kind) {
      MusicFailureKind.AUDIO_OUTPUT -> MusicPlaybackStage.AUDIO_OUTPUT
      MusicFailureKind.DECODE -> MusicPlaybackStage.DECODE
      MusicFailureKind.BUFFER_TIMEOUT -> MusicPlaybackStage.BUFFER
      else -> MusicPlaybackStage.INTERRUPT
    }
    val native = error as? PlaybackException
    trace.error(stage, MusicResolutionException(kind, native?.errorCodeName ?: "Media3 playback interrupted",
      cause = error, businessCode = native?.errorCode?.toString()), ticket.failureLayer(kind), detail = "observer=media3")
    evidence.failed(kind)
    // An issue with this renderer's codec need not rule out the same grant on MPV.
    if (kind != MusicFailureKind.DECODE && MusicRecoveryPolicy.avoidLink(ticket, kind)) {
      ticket.source?.resolved?.let { run.rejected.failed(it.url) }
    }
    failed(this, kind)
  }

  fun handoffFailed(message: String, terminal: Boolean) {
    if (!current()) return
    trace.error(MusicPlaybackStage.HANDOFF, MusicResolutionException(MusicFailureKind.PLAYER, message), MusicLayer.PLAYER)
    if (terminal) trace.publish(MusicResult.FAILED)
    else if (run.played) trace.publish(MusicResult.PLAYING)
  }

  fun close() = repo.playbackRequests.cancel(ticket)
}

internal fun nativeMusicFailure(code: Int) = when (code) {
  PlaybackException.ERROR_CODE_AUDIO_TRACK_INIT_FAILED, PlaybackException.ERROR_CODE_AUDIO_TRACK_WRITE_FAILED,
  PlaybackException.ERROR_CODE_AUDIO_TRACK_OFFLOAD_INIT_FAILED, PlaybackException.ERROR_CODE_AUDIO_TRACK_OFFLOAD_WRITE_FAILED ->
    MusicFailureKind.AUDIO_OUTPUT
  PlaybackException.ERROR_CODE_DECODER_INIT_FAILED, PlaybackException.ERROR_CODE_DECODER_QUERY_FAILED,
  PlaybackException.ERROR_CODE_DECODING_FAILED, PlaybackException.ERROR_CODE_DECODING_FORMAT_EXCEEDS_CAPABILITIES,
  PlaybackException.ERROR_CODE_DECODING_FORMAT_UNSUPPORTED, PlaybackException.ERROR_CODE_DECODING_RESOURCES_RECLAIMED ->
    MusicFailureKind.DECODE
  PlaybackException.ERROR_CODE_PARSING_CONTAINER_MALFORMED, PlaybackException.ERROR_CODE_IO_INVALID_HTTP_CONTENT_TYPE,
  PlaybackException.ERROR_CODE_PARSING_CONTAINER_UNSUPPORTED -> MusicFailureKind.INVALID_MEDIA
  PlaybackException.ERROR_CODE_TIMEOUT, PlaybackException.ERROR_CODE_IO_NETWORK_CONNECTION_TIMEOUT -> MusicFailureKind.TIMEOUT
  PlaybackException.ERROR_CODE_IO_READ_POSITION_OUT_OF_RANGE -> MusicFailureKind.RANGE
  PlaybackException.ERROR_CODE_IO_NETWORK_CONNECTION_FAILED, PlaybackException.ERROR_CODE_IO_BAD_HTTP_STATUS ->
    MusicFailureKind.PROXY
  else -> MusicFailureKind.PLAYER
}
