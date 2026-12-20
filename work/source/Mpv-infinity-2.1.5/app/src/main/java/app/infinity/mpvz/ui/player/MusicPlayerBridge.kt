/* SPDX-License-Identifier: AGPL-3.0-or-later */
package app.infinity.mpvz.ui.player

import android.os.Handler
import android.os.Looper
import app.infinity.mpvz.music.*
import `is`.xyz.mpv.MPVLib
import `is`.xyz.mpv.MPVNode
import java.util.concurrent.locks.ReentrantLock
import kotlin.concurrent.withLock

/** MPV may coalesce loadfile commands. Missing event metadata is not proof that an old
 * END_FILE belongs to this ticket. Require a matching START_FILE or FILE_LOADED first. */
internal class MusicMpvFile(private val url: String) {
  private var entry: Long? = null
  private var activated = false

  fun submitted(path: String?, id: Long?) {
    if (path == url) entry = id
  }

  fun start(id: Long?, path: String?): Boolean {
    if (entry != null && id != null && id != entry) return false
    if (!path.isNullOrBlank() && path != url && path != "$url?segment=1" && path.contains("/play/")) return false
    entry = id ?: entry
    activated = true
    return true
  }

  fun loaded() { activated = true }
  fun acceptsEnd(id: Long?) = activated && (id == null || entry == null || entry == id)
}

/** Owned by the process playback session. Callbacks run under the same lock as native load/stop. */
internal class MusicPlayerBridge(
  val generation: Long,
  val url: String,
  val ticket: MusicPlaybackRequests.Ticket,
  private val repo: OnlineMusicRepository,
  private val lock: ReentrantLock,
  private val desiredPaused: () -> Boolean,
  private val failed: (MusicPlayerBridge, MusicFailureKind) -> Unit,
) {
  private val handler = Handler(Looper.getMainLooper())
  private val run get() = ticket.run
  private val trace get() = ticket.source?.trace ?: ticket.trace
  private val monitor = MusicPlaybackMonitor({ trace })
  private val evidence = MusicPlaybackEvidence(repo.playbackRequests, repo.resolutionHealth, ticket) {
    repo.resolutionSnapshot().revision
  }
  private val file = MusicMpvFile(url)
  private var memorySubmitted = false
  private var disposed = false
  private var pending = false
  private var ended = false
  private val poll = Runnable { lock.withLock { if (current() && !pending) tick() } }

  private fun current(): Boolean {
    val state = PlaybackSession.state.value
    return !disposed && state.generation == generation && state.currentItem?.originalUri == ticket.identity &&
      state.phase != PlaybackPhase.STOPPING && repo.playbackRequests.current(run) === ticket
  }

  fun submitted() {
    file.submitted(MPVLib.getPropertyString("playlist/0/filename"), MPVLib.getPropertyLong("playlist/0/id"))
    handler.postDelayed(poll, 200L)
  }

  private fun entryId(data: MPVNode) = data["playlist_entry_id"]?.asInt() ?: data["playlist-entry-id"]?.asInt()

  fun started(data: MPVNode): Boolean {
    if (!current() || pending || !file.start(entryId(data), MPVLib.getPropertyString("path"))) return false
    trace.record(MusicPlaybackStage.MPV_START, MusicPlaybackOutcome.START, detail = "generation=$generation")
    return true
  }

  fun loaded(): Boolean {
    if (!current() || pending || !matchesPath()) return false
    file.loaded()
    monitor.loaded(MPVLib.getPropertyDouble("duration"))
    return true
  }

  private fun matchesPath(): Boolean {
    val path = MPVLib.getPropertyString("path")
    return path == url || path == "$url?segment=1" ||
      (path.isNullOrBlank() && ticket.source != null)
  }

  fun restart() {
    if (current() && !pending && !monitor.confirmed)
      trace.record(MusicPlaybackStage.PLAYBACK, MusicPlaybackOutcome.START, detail = "mpv-restart")
  }

  /** keep-open=yes can signal EOF without END_FILE. Suppress only premature or stale completions. */
  fun eof(value: Boolean): Boolean {
    if (!current() || pending) return false
    if (!value) {
      ended = false
      return true
    }
    if (!monitor.loaded || !matchesPath()) return false
    val failure = monitor.end(true, null, ticket.failure, MPVLib.getPropertyDouble("time-pos"))
    if (failure != null) {
      interrupt(failure, "eof-reached")
      return false
    }
    if (!ended) {
      ended = true
      trace.record(MusicPlaybackStage.END, MusicPlaybackOutcome.OK, detail = "keep-open")
      trace.publish(MusicResult.ENDED, keepOpen = true)
    }
    return true
  }

  /** A true return consumes the callback so neither Activity nor Service can advance a broken file. */
  fun consumeEnd(data: MPVNode, natural: Boolean, stopped: Boolean, error: String?): Boolean {
    if (!current() || pending || !file.acceptsEnd(entryId(data))) return true
    if (stopped) {
      dispose()
      repo.playbackRequests.cancel(ticket)
      return false
    }
    val problem = monitor.end(natural, error, ticket.failure)
    if (problem == null) {
      trace.record(MusicPlaybackStage.END, MusicPlaybackOutcome.OK, detail = "eof")
      trace.publish(MusicResult.ENDED)
      dispose()
      repo.playbackRequests.cancel(ticket)
      return false
    }
    interrupt(problem, error ?: "end-file")
    return true
  }

  private fun tick() {
    if (!monitor.confirmed && !desiredPaused() &&
        System.nanoTime() / 1_000_000 >= (run.deadline ?: Long.MAX_VALUE)) {
      interrupt(ticket.failure ?: MusicFailureKind.TIMEOUT, "startup-deadline")
      return
    }
    val loaded = monitor.loaded
    if (ended) {
      // A repeat or user seek can resume the same MPV file.
      if (MPVLib.getPropertyBoolean("eof-reached") == true) {
        handler.postDelayed(poll, 1500L)
        return
      }
      ended = false
    }
    val pendingBitrate = monitor.confirmed && monitor.needsBitrate
    val sample = if (!loaded) MusicPlayerSample(null) else {
      val inspect = !monitor.confirmed
      MusicPlayerSample(
        seconds = MPVLib.getPropertyDouble("time-pos"),
        // An application pause (including audio focus loss) is deliberate. The loadfile
        // pause forced by MPV must not disable the startup watchdog indefinitely.
        paused = desiredPaused() || (monitor.confirmed && MPVLib.getPropertyBoolean("pause") == true),
        buffering = MPVLib.getPropertyBoolean("paused-for-cache") == true,
        seeking = MPVLib.getPropertyBoolean("seeking") == true,
        codec = MPVLib.getPropertyString("audio-codec-name"),
        output = MPVLib.getPropertyString("current-ao"),
        sampleRate = MPVLib.getPropertyInt("audio-out-params/samplerate"),
        bitrate = if (inspect || pendingBitrate) MPVLib.getPropertyInt("audio-bitrate") else null,
        duration = if (inspect) MPVLib.getPropertyDouble("duration") else null,
        format = if (inspect) MPVLib.getPropertyString("file-format") else null,
      )
    }
    when (val decision = monitor.sample(sample)) {
      MusicPlaybackDecision.Started -> if (current()) evidence.started(monitor.startupMs)
      is MusicPlaybackDecision.Failed -> {
        interrupt(ticket.failure ?: decision.kind, "watchdog")
        return
      }
      MusicPlaybackDecision.Wait -> Unit
    }
    if (monitor.stable && !memorySubmitted && current()) {
      memorySubmitted = true
      repo.onStableMusic(ticket)
    }
    if (monitor.confirmed) run.lastPosition = monitor.position
    if (pendingBitrate && (sample.bitrate ?: 0) > 0) {
      trace.publish(if (run.retry > 0) MusicResult.RECOVERED else MusicResult.PLAYING)
    }
    handler.postDelayed(poll, when {
      sample.paused -> 1_200L
      monitor.confirmed -> 750L
      else -> 180L
    })
  }

  private fun interrupt(kind: MusicFailureKind, message: String) {
    if (pending || disposed) return
    pending = true
    handler.removeCallbacks(poll)
    // Never replace a file synchronously from libmpv's own event dispatch.
    handler.post {
      lock.withLock {
        if (!current()) return@withLock
        val stage = when (kind) {
          MusicFailureKind.DECODE -> MusicPlaybackStage.DECODE
          MusicFailureKind.AUDIO_OUTPUT -> MusicPlaybackStage.AUDIO_OUTPUT
          MusicFailureKind.BUFFER_TIMEOUT -> MusicPlaybackStage.BUFFER
          else -> MusicPlaybackStage.INTERRUPT
        }
        trace.error(stage, MusicResolutionException(kind, message), ticket.failureLayer(kind),
          detail = "observer=mpv generation=$generation positionMs=${(run.lastPosition * 1_000).toLong()}")
        evidence.failed(kind)
        if (kind !in setOf(MusicFailureKind.AUDIO_OUTPUT, MusicFailureKind.CANCELLED)) {
          ticket.source?.resolved?.let { value ->
            if (MusicRecoveryPolicy.avoidLink(ticket, kind)) run.rejected.failed(value.url)
            repo.resolver.reject(value, quarantine = kind in setOf(MusicFailureKind.DECODE,
              MusicFailureKind.INVALID_MEDIA, MusicFailureKind.PREVIEW, MusicFailureKind.EXPIRED))
          }
          if (kind in setOf(MusicFailureKind.DECODE, MusicFailureKind.INVALID_MEDIA, MusicFailureKind.PREVIEW, MusicFailureKind.STREAM_INTERRUPTED))
            ticket.source?.cacheKey?.let(repo::evictAudio)
        }
        failed(this, kind)
      }
    }
  }

  fun dispose() {
    disposed = true
    handler.removeCallbacksAndMessages(null)
  }
}
