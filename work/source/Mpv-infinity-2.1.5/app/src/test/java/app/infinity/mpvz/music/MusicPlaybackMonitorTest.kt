/* SPDX-License-Identifier: AGPL-3.0-or-later */
package app.infinity.mpvz.music

import kotlinx.coroutines.*
import org.junit.Assert.*
import org.junit.Test

class MusicPlaybackMonitorTest {
  private var now = 1_000L
  private val trace = MusicPlaybackTrace(clock = { now * 1_000_000 })
  private val monitor = MusicPlaybackMonitor({ trace }) { now }
  private fun sample(pos: Double, delta: Long = 200, paused: Boolean = false, cache: Boolean = false,
    seeking: Boolean = false, codec: String? = "mp3", output: String? = "audiotrack"): MusicPlaybackDecision {
    now += delta
    return monitor.sample(MusicPlayerSample(pos, paused, cache, seeking, codec, output, 44100, 192000))
  }

  @Test fun queueConstructionAndFailedLoadShareOneDeadline() {
    val requests = MusicPlaybackRequests { now }
    val run = MusicPlaybackRun(trace)
    now += 3_000
    val ticket = requests.select("lxmusic://wy/1", run = run)
    assertEquals(MUSIC_STARTUP_MS - 3_000, requests.startupRemaining(ticket))
    now += 4_000
    val retry = requests.select(ticket.identity, run = run)
    assertEquals(MUSIC_STARTUP_MS - 7_000, requests.startupRemaining(retry))
    now += MUSIC_STARTUP_MS
    assertThrows(MusicResolutionException::class.java) { requests.startupRemaining(retry) }
  }

  @Test fun staleOutputCannotStartOrProveContinuousPlayback() {
    monitor.loaded(180.0)
    sample(0.0)
    assertEquals(MusicPlaybackDecision.Wait, sample(.2, 3000, codec = null, output = null))
    assertEquals(MusicPlaybackDecision.Started, sample(.4))
    repeat(6) { sample(1.4 + it, 1000) }
    sample(6.4, paused = true)
    repeat(6) { sample(7.4 + it, 1000) }
    assertFalse(monitor.stable)
    assertFalse(trace.report(MusicResult.PLAYING).stable)
    repeat(6) { sample(13.4 + it, 1000) }
    assertTrue(monitor.stable)
    assertTrue(trace.report(MusicResult.PLAYING).stable)
  }

  @Test fun anEarlyTransportBreakSurvivesBufferedProgressButNotALoadReplacement() {
    val requests = MusicPlaybackRequests { now }
    val ticket = requests.select("lxmusic://tx/test", run = MusicPlaybackRun(trace))
    ticket.source = MusicPlayingSource(trace)
    ticket.failed(MusicFailureKind.STREAM_INTERRUPTED, MusicLayer.UPSTREAM)
    MusicPlaybackEvidence(requests, MusicResolutionHealth(), ticket) { -1 }.started(325)
    assertEquals(MusicFailureKind.STREAM_INTERRUPTED, ticket.failure)
    assertEquals(MusicLayer.UPSTREAM, ticket.failureLayer(MusicFailureKind.STREAM_INTERRUPTED))
    assertEquals(MusicLayer.PLAYER, ticket.failureLayer(MusicFailureKind.AUDIO_OUTPUT))
    assertTrue(MusicRecoveryPolicy.beginRetry(ticket, requireNotNull(ticket.failure), now))
    val next = requests.select(ticket.identity, run = ticket.run)
    requests.cancel(ticket)
    assertSame(next, requests.current(ticket.run))
    assertNull(next.failure)
  }

  @Test fun headersLoadAndSeekAreNotPlayback() {
    assertEquals(MusicPlaybackDecision.Wait, sample(1.0))
    monitor.loaded(180.0)
    assertEquals(MusicPlaybackDecision.Wait, sample(15.0, paused = true))
    assertEquals(MusicPlaybackDecision.Wait, sample(100.0, 60_000, paused = true))
    assertFalse(monitor.confirmed)
    assertEquals(MusicPlaybackDecision.Wait, sample(100.0))
    assertEquals(MusicPlaybackDecision.Wait, sample(160.0))
    assertEquals(MusicPlaybackDecision.Wait, sample(171.0, seeking = true))
    assertEquals(MusicPlaybackDecision.Wait, sample(171.0))
    assertEquals(MusicPlaybackDecision.Started, sample(171.2))
    assertEquals(MusicPlaybackDecision.Wait, sample(171.4))
    assertTrue(monitor.confirmed)
    assertTrue(monitor.startupMs < 3_000)
    val log = trace.report(MusicResult.READY).events
    assertTrue(log.any { it.stage == MusicPlaybackStage.DECODE && "mp3" in it.detail })
    assertTrue(log.any { it.stage == MusicPlaybackStage.AUDIO_OUTPUT && "44100" in it.detail })
    assertEquals(1, log.count { it.stage == MusicPlaybackStage.PLAYBACK && it.outcome == MusicPlaybackOutcome.OK })
  }

  @Test fun progressWithoutDecoderOrAudioOutputCannotSucceed() {
    for ((decoder, ao, failure) in listOf(
      Triple(null, null, MusicFailureKind.DECODE), Triple("aac", null, MusicFailureKind.AUDIO_OUTPUT),
      Triple("aac", "null", MusicFailureKind.AUDIO_OUTPUT),
    )) {
      val instance = MusicPlaybackMonitor({ trace }) { now }
      instance.loaded(100.0)
      val input = MusicPlayerSample(0.0, codec = decoder, output = ao, sampleRate = 44100)
      instance.sample(input)
      now += 8_001
      assertEquals(MusicPlaybackDecision.Failed(failure), instance.sample(input.copy(seconds = 6.0)))
      assertFalse(instance.confirmed)
    }
    assertEquals(MusicFailureKind.AUDIO_OUTPUT, monitor.end(false, "-14", null))
    assertEquals(MusicFailureKind.DECODE, monitor.end(false, "-17", null))
    assertEquals(MusicFailureKind.SERVER, monitor.end(false, "loading failed", MusicFailureKind.SERVER))
    assertEquals(MusicPlaybackDecision.Failed(MusicFailureKind.TIMEOUT), sample(0.0, 18_000))
  }

  @Test fun shortRebufferRecoversButEarlyEofAndLongStallsAreFailures() {
    monitor.loaded(180.0)
    sample(0.0)
    sample(.2)
    assertEquals(MusicPlaybackDecision.Wait, sample(.2, 2000, cache = true))
    assertEquals(MusicPlaybackDecision.Wait, sample(.4))
    assertEquals(MusicFailureKind.STREAM_INTERRUPTED, monitor.end(true, null, null))
    assertEquals(MusicPlaybackDecision.Wait, sample(.4, 7000, cache = true))
    assertEquals(MusicPlaybackDecision.Failed(MusicFailureKind.BUFFER_TIMEOUT), sample(.4, 1000, cache = true))
    assertEquals(listOf(MusicPlaybackOutcome.START, MusicPlaybackOutcome.OK, MusicPlaybackOutcome.START),
      trace.report(MusicResult.PLAYING).events.filter { it.stage == MusicPlaybackStage.BUFFER }.map { it.outcome })
    sample(179.0, seeking = true)
    sample(179.0)
    sample(179.2)
    assertNull(monitor.end(true, null, MusicFailureKind.STREAM_INTERRUPTED))
  }

  @Test fun retryOnlyWhileThereIsBudgetAndSkipNeverCycles() {
    val requests = MusicPlaybackRequests { now }
    val run = MusicPlaybackRun(trace)
    val ticket = requests.select("lxmusic://tx/1", run = run)
    requests.remaining(ticket, MUSIC_STARTUP_MS)
    ticket.source = MusicPlayingSource(trace)
    assertTrue(MusicRecoveryPolicy.retry(ticket, MusicFailureKind.DECODE, now))
    assertFalse(MusicRecoveryPolicy.retry(ticket, MusicFailureKind.AUDIO_OUTPUT, now))
    now += 14_500
    assertFalse(MusicRecoveryPolicy.retry(ticket, MusicFailureKind.PLAYER, now))
    requests.connected(ticket)
    assertTrue(MusicRecoveryPolicy.retry(ticket, MusicFailureKind.STREAM_INTERRUPTED, now))
    run.retry = 2
    assertFalse(MusicRecoveryPolicy.retry(ticket, MusicFailureKind.BUFFER_TIMEOUT, now))
    val next = "lxmusic://wy/2"
    fun skip(failed: Set<String> = emptySet(), paused: Boolean = false, repeat: Boolean = false, target: String? = next) =
      MusicRecoveryPolicy.skip(ticket.identity, target, failed, paused, repeat)
    assertTrue(skip())
    assertFalse(skip(paused = true))
    assertFalse(skip(repeat = true))
    assertFalse(skip(target = null))
    assertFalse(skip(target = "file:///user.flac"))
    assertFalse(skip(target = ticket.identity))
    assertFalse(skip(setOf(next)))
    assertFalse(skip(setOf("1", "2", "3")))
  }

  @Test fun recoveryRetainsTraceAndDeadlineButRevokesPreviousStreams() = runBlocking {
    val reports = mutableListOf<MusicDiagnosticReport>()
    val requests = MusicPlaybackRequests { now }
    val run = MusicPlaybackRun(MusicPlaybackTrace({ reports += it }))
    val previous = requests.select("lxmusic://tx/1", run = run)
    requests.remaining(previous, MUSIC_STARTUP_MS)
    var stopped = 0
    requests.stream(previous) { stopped++ }
    val started = CompletableDeferred<Unit>()
    val work = launch { requests.using(previous) { started.complete(Unit); awaitCancellation() } }
    started.await()
    now += 3_000
    val replacement = requests.select(previous.identity, run = run)
    work.join()
    assertEquals(1, stopped)
    assertTrue(work.isCancelled)
    assertNull(requests.ticket(previous.id, previous.identity))
    assertTrue(reports.isEmpty())
    assertEquals(12_000L, requests.remaining(replacement, MUSIC_STARTUP_MS))
    requests.select(previous.identity)
    assertEquals(MusicResult.CANCELLED, reports.single().result)
    assertNull(requests.current(run))
  }

  @Test fun rollingStatisticsUseActualPlaybackAndForgetOutliers() {
    val health = MusicResolutionHealth { now }
    repeat(20) { index -> health.record("tx", "account.tx", MusicMetric.PLAY, true, startupMs = 10L * (index + 1)) }
    health.record("tx", "account.tx", MusicMetric.PLAY, false, MusicFailureKind.DECODE)
    health.record("tx", "account.tx", MusicMetric.MEDIA, false, MusicFailureKind.SERVER)
    repeat(10) { health.record("tx", "account.tx", MusicMetric.PLAY, false, MusicFailureKind.CANCELLED) }
    val snapshot = health.snapshot("tx", "account.tx")
    assertEquals(MusicRate(20, 21), snapshot.play)
    assertEquals(105L, snapshot.averageStartupMs)
    assertEquals(190L, snapshot.p95StartupMs)
    assertEquals(2, snapshot.consecutiveFailures)
    assertEquals(mapOf(MusicFailureKind.DECODE to 1, MusicFailureKind.SERVER to 1), snapshot.errors)
    assertEquals(0, health.snapshot("wy", "account.tx").adjustment())
    now += 901_000
    assertTrue(health.snapshots().isEmpty())
    repeat(500) { health.record("bili", "bilibili", MusicMetric.SEARCH, false, MusicFailureKind.SEARCH_EMPTY) }
    assertEquals(192, health.snapshot("bili", "bilibili").search.attempts)
  }

  @Test fun lateBitrateAndNativeSeekToEndAreObservedWithoutExtraPlaybackCredit() {
    monitor.loaded(61.458866666)
    val sample = MusicPlayerSample(.0, codec = "vorbis", output = "sdl", sampleRate = 22050, bitrate = 0, format = "ogg")
    monitor.sample(sample)
    now += 180
    assertEquals(MusicPlaybackDecision.Started, monitor.sample(sample.copy(seconds = .18)))
    trace.publish(MusicResult.PLAYING)
    assertTrue(monitor.needsBitrate)
    assertNull(trace.report(MusicResult.READY).media?.bitrateBps)
    now += 800
    monitor.sample(sample.copy(seconds = .89, bitrate = 32283))
    assertFalse(monitor.needsBitrate)
    val report = trace.report(MusicResult.READY)
    assertEquals(32283, report.media!!.bitrateBps)
    assertEquals(61458L, report.media.durationMs)
    assertEquals("ogg", report.media.container)
    assertEquals("vorbis", report.media.codec)
    assertEquals("sdl", report.media.output)
    assertEquals(22050, report.media.sampleRateHz)
    assertEquals(MusicFailureKind.STREAM_INTERRUPTED, monitor.end(true, null, null))
    assertNull(monitor.end(true, null, null, 61.4))
    assertTrue(report.events.none { "隐藏" in it.detail })
  }

  @Test fun declaredShortPreviewDoesNotGenerateSuccess() {
    trace.identify(OnlineSong("wy", "long", "Sample", duration = 180))
    monitor.loaded(30.0)
    assertEquals(MusicPlaybackDecision.Failed(MusicFailureKind.PREVIEW), sample(0.0))
    assertFalse(monitor.confirmed)
  }

  @Test fun transportRetryKeepsProgressAndCountsInterruptionSeparatelyFromStartup() {
    val requests = MusicPlaybackRequests { now }
    val health = MusicResolutionHealth { now }
    val ticket = requests.select("lxmusic://wy/1", run = MusicPlaybackRun(trace))
    val source = trace.operation("wy", "320k", "account.wy")
    ticket.source = MusicPlayingSource(source, fallback = true)
    val evidence = MusicPlaybackEvidence(requests, health, ticket) { 1 }
    val run = ticket.run
    requests.remaining(ticket, MUSIC_STARTUP_MS)
    evidence.started(300)
    evidence.started(301)
    run.lastPosition = 72.1
    val reason = MusicFailureKind.STREAM_INTERRUPTED
    assertFalse(MusicRecoveryPolicy.avoidLink(ticket, reason))
    assertTrue(MusicRecoveryPolicy.avoidLink(ticket, MusicFailureKind.DECODE))
    evidence.failed(reason)
    evidence.failed(reason)
    assertTrue(MusicRecoveryPolicy.beginRetry(ticket, reason, now))
    assertEquals(72.1, run.lastPosition, 0.0)
    assertNull(run.deadline)
    val backup = requests.select(ticket.identity, run = run)
    backup.source = MusicPlayingSource(trace.operation("bili", "dash", "bilibili"), fallback = true)
    MusicPlaybackEvidence(requests, health, backup) { 1 }.started(700)
    assertTrue(MusicRecoveryPolicy.avoidLink(backup, reason))
    val previous = health.snapshot("wy", "account.wy")
    assertEquals(MusicRate(1, 1), previous.play)
    assertEquals(1, previous.interruptions)
    assertEquals(1, previous.errors[reason])
    val recovered = health.snapshot("bili", "bilibili")
    assertEquals(MusicRate(1, 1), recovered.recovery)
    assertEquals(MusicRate(1, 1), recovered.fallback)
  }
}
