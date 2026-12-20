/* SPDX-License-Identifier: AGPL-3.0-or-later */
package app.infinity.mpvz.music

/** A snapshot of native player state for the current file. Time alone cannot prove audio is playing. */
internal data class MusicPlayerSample(
  val seconds: Double?,
  val paused: Boolean = false,
  val buffering: Boolean = false,
  val seeking: Boolean = false,
  val codec: String? = null,
  val output: String? = null,
  val sampleRate: Int? = null,
  val bitrate: Int? = null,
  val duration: Double? = null,
  val format: String? = null,
)

internal sealed interface MusicPlaybackDecision {
  data object Wait : MusicPlaybackDecision
  data object Started : MusicPlaybackDecision
  data class Failed(val kind: MusicFailureKind) : MusicPlaybackDecision
}

/** One monotonic watchdog per native load. Intentional pause and seek jumps never count as playback. */
internal class MusicPlaybackMonitor(
  private val trace: () -> MusicPlaybackTrace,
  private val clock: () -> Long = { System.nanoTime() / 1_000_000 },
) {
  private val started = clock()
  private var progressAt = started
  private var lastSampleAt = started
  private var loadedAt: Long? = null
  private var pausedAt: Long? = null
  private var pausedFor = 0L
  private var bufferedAt: Long? = null
  private var seekingAt: Long? = null
  private var previous: Double? = null
  private var decoded = false
  private var observedBitrate = false
  val needsBitrate get() = !observedBitrate && startupMs < MUSIC_STARTUP_MS + 10_000
  private var output = false
  private var continuousSince: Long? = null
  var stable = false
    private set
  private var evidenceAt: Long? = null
  private var duration = 0.0
  var confirmed = false
    private set
  var position = 0.0
    private set
  val startupMs get() = (clock() - started - pausedFor).coerceAtLeast(0)
  val loaded get() = loadedAt != null

  fun loaded(durationSeconds: Double?, stage: MusicPlaybackStage = MusicPlaybackStage.MPV_LOADED) {
    if (loaded) return
    val now = clock()
    loadedAt = now
    progressAt = now
    duration = durationSeconds?.takeIf { it.isFinite() && it > 0 } ?: 0.0
    trace().record(stage, MusicPlaybackOutcome.OK, (now - started) * 1_000_000,
      detail = "durationMs=${(duration * 1_000).toLong()}")
  }

  fun sample(sample: MusicPlayerSample): MusicPlaybackDecision {
    val now = clock()
    if (!loaded) {
      return if (now - started >= MUSIC_STARTUP_MS + 2_500L) MusicPlaybackDecision.Failed(MusicFailureKind.TIMEOUT)
        else MusicPlaybackDecision.Wait
    }
    val delta = now - lastSampleAt
    lastSampleAt = now
    val pos = sample.seconds?.takeIf { it.isFinite() && it >= 0 }
    sample.duration?.takeIf { it.isFinite() && it > 0 }?.let { duration = it }
    if (!confirmed && trace().expectedSeconds >= 90 && duration in 1.0..30.5) {
      return MusicPlaybackDecision.Failed(MusicFailureKind.PREVIEW)
    }
    val newBitrate = !observedBitrate && (sample.bitrate ?: 0) > 0
    if (newBitrate) {
      observedBitrate = true
      trace().record(MusicPlaybackStage.AUDIO, MusicPlaybackOutcome.OK, (now - started) * 1_000_000,
        detail = "bitrateBps=${sample.bitrate}")
    }
    if (newBitrate || !decoded || !output) trace().media(sample.copy(duration = duration))
    if (!decoded && !sample.codec.isNullOrBlank() && sample.codec !in setOf("unknown", "no", "null")) {
      decoded = true
      trace().record(MusicPlaybackStage.DECODE, MusicPlaybackOutcome.OK, (now - started) * 1_000_000,
        detail = "format=${sample.format ?: "?"} codec=${sample.codec} bitrateBps=${sample.bitrate?.takeIf { it > 0 } ?: "?"}")
    }
    if (!output && !sample.output.isNullOrBlank() && sample.output !in setOf("null", "no") && (sample.sampleRate ?: 0) > 0) {
      output = true
      trace().record(MusicPlaybackStage.AUDIO_OUTPUT, MusicPlaybackOutcome.OK, (now - started) * 1_000_000,
        detail = "ao=${sample.output} hz=${sample.sampleRate}")
    }
    if (!sample.codec.isNullOrBlank() && sample.codec !in setOf("unknown", "no", "null") &&
        !sample.output.isNullOrBlank() && sample.output !in setOf("unknown", "no", "null") &&
        (sample.sampleRate ?: 0) > 0) evidenceAt = now
    if (sample.paused || sample.buffering || sample.seeking || delta > 2000) continuousSince = null
    if (sample.paused) {
      if (pausedAt == null) {
        pausedAt = now
        trace().record(MusicPlaybackStage.PLAYBACK, MusicPlaybackOutcome.SKIPPED, detail = "paused")
      }
      progressAt = now
      previous = null
      seekingAt = null
      return MusicPlaybackDecision.Wait
    }
    pausedAt?.let {
      pausedFor += now - it
      progressAt = now
      pausedAt = null
      trace().record(MusicPlaybackStage.PLAYBACK, MusicPlaybackOutcome.START, detail = "resumed")
    }
    if (sample.buffering && bufferedAt == null) {
      bufferedAt = now
      trace().record(MusicPlaybackStage.BUFFER, MusicPlaybackOutcome.START, detail = "positionMs=${(position * 1000).toLong()}")
    } else if (!sample.buffering && bufferedAt != null) {
      trace().record(MusicPlaybackStage.BUFFER, MusicPlaybackOutcome.OK, (now - requireNotNull(bufferedAt)) * 1_000_000)
      bufferedAt = null
    }
    if (sample.seeking) {
      if (seekingAt == null) {
        seekingAt = now
        progressAt = now
      }
      previous = null
    } else {
      seekingAt = null
      val step = if (pos != null && previous != null) pos - requireNotNull(previous) else 0.0
      previous = pos
      if (pos != null && !sample.buffering && step > .015 && step <= delta * .004 + .5) {
        position = pos
        if (decoded && output && evidenceAt?.let { now - it <= 1500 } == true) {
          if (now - progressAt > 2000 || continuousSince == null) continuousSince = now
          if (!stable && now - requireNotNull(continuousSince) >= 10_000) {
            stable = true
            trace().stable()
          }
          progressAt = now
          if (!confirmed) {
            confirmed = true
            trace().record(MusicPlaybackStage.PLAYBACK, MusicPlaybackOutcome.OK, startupMs * 1_000_000,
              detail = "positionMs=${(pos * 1000).toLong()} bitrateBps=${sample.bitrate?.takeIf { it > 0 } ?: "?"}")
            return MusicPlaybackDecision.Started
          }
        }
      }
    }
    if (now - progressAt >= 8_000L) {
      return MusicPlaybackDecision.Failed(when {
        sample.buffering || sample.seeking -> MusicFailureKind.BUFFER_TIMEOUT
        !decoded -> MusicFailureKind.DECODE
        !output -> MusicFailureKind.AUDIO_OUTPUT
        else -> MusicFailureKind.BUFFER_TIMEOUT
      })
    }
    return MusicPlaybackDecision.Wait
  }

  /** EOF is trustworthy only near the end of the loaded representation. Unknown duration needs transport evidence. */
  fun end(
    natural: Boolean, error: String?, transport: MusicFailureKind?, nativePosition: Double? = null,
  ): MusicFailureKind? {
    val endPosition = nativePosition?.takeIf { it.isFinite() && it > 0 } ?: position
    if (natural && confirmed && (duration <= 0 && transport == null || duration > 0 && endPosition >= duration - 3.0)) {
      if (duration > 0 && duration <= 10 && transport == null && endPosition >= duration - .5) trace().stable()
      return null
    }
    if (transport != null) return transport
    val text = error.orEmpty().lowercase()
    return when {
      "audio output" in text || "audio device" in text || "audio init" in text || text == "-14" -> MusicFailureKind.AUDIO_OUTPUT
      "decode" in text || "format" in text || "codec" in text || text in setOf("-16", "-17", "-18") -> MusicFailureKind.DECODE
      natural && confirmed && duration > endPosition + 3 -> MusicFailureKind.STREAM_INTERRUPTED
      !decoded && loaded -> MusicFailureKind.DECODE
      !output && loaded -> MusicFailureKind.AUDIO_OUTPUT
      else -> MusicFailureKind.PLAYER
    }
  }
}

/** A bounded reload, never a loop at the same signed URL. A break after playback gets a fresh deadline. */
internal object MusicRecoveryPolicy {
  fun retry(ticket: MusicPlaybackRequests.Ticket, kind: MusicFailureKind, now: Long): Boolean {
    val run = ticket.run
    if (ticket.exhausted || run.retry >= 2 || kind in setOf(MusicFailureKind.CANCELLED,
        MusicFailureKind.NO_ROUTE, MusicFailureKind.AUDIO_OUTPUT, MusicFailureKind.BUDGET)) return false
    if (!ticket.connected && (run.deadline ?: Long.MAX_VALUE) - now < 1_000L) return false
    return ticket.source != null || run.retry == 0
  }

  /** A previously playable stream may recover on a new connection. Rotate away from a broken
   * representation immediately on decoder/preview errors, or after the first transport retry. */
  fun avoidLink(ticket: MusicPlaybackRequests.Ticket, kind: MusicFailureKind): Boolean =
    !ticket.connected || ticket.run.retry > 0 || kind !in setOf(MusicFailureKind.STREAM_INTERRUPTED,
      MusicFailureKind.BUFFER_TIMEOUT, MusicFailureKind.TIMEOUT, MusicFailureKind.NETWORK, MusicFailureKind.TCP)

  fun beginRetry(ticket: MusicPlaybackRequests.Ticket, kind: MusicFailureKind, now: Long): Boolean {
    if (!retry(ticket, kind, now)) return false
    val run = ticket.run
    run.retry++
    run.skipLocal = true
    if (ticket.connected) run.deadline = null
    run.trace.record(MusicPlaybackStage.RECOVERY, MusicPlaybackOutcome.RETRY,
      detail = "attempt=${run.retry} reason=$kind positionMs=${(run.lastPosition * 1_000).toLong()}")
    return true
  }

  fun skip(current: String, next: String?, failed: Set<String>, paused: Boolean, repeatOne: Boolean): Boolean =
    !paused && !repeatOne && failed.size < 3 && next != null && next.startsWith("lxmusic://") &&
      next != current && next !in failed
}

/** Record a single outcome for the selected representation, even if MPV issues more Range requests. */
internal class MusicPlaybackEvidence(
  private val requests: MusicPlaybackRequests,
  private val health: MusicResolutionHealth,
  private val ticket: MusicPlaybackRequests.Ticket,
  private val currentRevision: () -> Long,
) {
  private var recorded = false
  private var interrupted = false

  fun started(startupMs: Long) = requests.ifCurrent(ticket) {
    if (recorded) return@ifCurrent
    val source = ticket.source ?: return@ifCurrent
    recorded = true
    requests.connected(ticket)
    ticket.run.played = true
    source.admission?.decide(true)
    record(source, true, startupMs = startupMs)
    val recovery = ticket.run.retry > 0
    if (recovery) source.trace.record(MusicPlaybackStage.RECOVERY, MusicPlaybackOutcome.OK,
      startupMs * 1_000_000, detail = "attempt=${ticket.run.retry}")
    source.trace.publish(if (recovery) MusicResult.RECOVERED else MusicResult.PLAYING)
  }

  fun failed(error: MusicFailureKind) = requests.ifCurrent(ticket) {
    if (error == MusicFailureKind.CANCELLED || interrupted) return@ifCurrent
    if (recorded) {
      interrupted = true
      val source = ticket.source ?: return@ifCurrent
      if (ticket.connected && error != MusicFailureKind.AUDIO_OUTPUT && error != MusicFailureKind.PROXY &&
        (source.revision < 0 || source.revision == currentRevision())) {
        health.record(source.trace.platform, source.trace.source, MusicMetric.INTERRUPTION, false, error)
      }
      return@ifCurrent
    }
    recorded = true
    ticket.source?.let { source ->
      source.admission?.decide(false)
      if (error != MusicFailureKind.AUDIO_OUTPUT && error != MusicFailureKind.PROXY) record(source, false, error)
    }
  }

  private fun record(source: MusicPlayingSource, success: Boolean, error: MusicFailureKind? = null, startupMs: Long? = null) {
    if (source.revision >= 0 && source.revision != currentRevision()) return
    val child = source.trace
    health.record(child.platform, child.source, MusicMetric.PLAY, success, error, startupMs)
    if (source.fallback) health.record(child.platform, child.source, MusicMetric.FALLBACK, success)
    if (ticket.run.retry > 0) health.record(child.platform, child.source, MusicMetric.RECOVERY, success)
  }
}
