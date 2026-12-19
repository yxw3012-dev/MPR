/* SPDX-License-Identifier: AGPL-3.0-or-later */
package app.infinity.mpvz.ui.player

import androidx.media3.common.PlaybackException
import app.infinity.mpvz.music.*
import org.junit.Assert.*
import org.junit.Test

class NativeMusicBridgeTest {
  @Test fun switchingRenderersDoesNotBorrowThePreviousOutputsBitrate() {
    val trace = MusicPlaybackTrace()
    trace.bind(1, 0, 1, "engine=media3")
    trace.media(MusicPlayerSample(12.0, output = "Media3 AudioSink", codec = "aac", bitrate = 192000))
    trace.record(MusicPlaybackStage.AUDIO_OUTPUT, MusicPlaybackOutcome.OK, detail = "Media3 AudioSink")
    trace.bind(2, 0, 1, "engine=mpv")
    assertNull(trace.report(MusicResult.READY).media)
    trace.media(MusicPlayerSample(12.5, output = "audiotrack", codec = "opus"))
    val report = trace.report(MusicResult.PLAYING)
    assertEquals("audiotrack", report.media?.output)
    assertNull(report.media?.bitrateBps)
    assertEquals(0, report.recoveries)
    assertTrue(report.events.any { it.detail == "Media3 AudioSink" })
  }

  @Test fun backgroundHandoffKeepsProgressAndTraceWithoutSpendingARecovery() {
    var now = 0L
    val requests = MusicPlaybackRequests { now }
    val mv = requests.select("lxmusic://wy/mv")
    requests.remaining(mv, 12_000)
    requests.connected(mv)
    now = 60_000
    assertTrue(requests.prepareHandoff(mv, 59_125L, paused = true))
    val mpv = requests.select(mv.identity, run = mv.run)
    requests.cancel(mv)
    assertEquals(12_000L, requests.remaining(mpv, 12_000))
    assertEquals(59.125, mpv.run.lastPosition, 0.001)
    assertEquals(0, mpv.run.retry)
    assertFalse(requests.prepareHandoff(mv, 1L, paused = false))
    assertEquals(59.125, mpv.run.lastPosition, 0.001)
    val report = mpv.trace.report(MusicResult.READY)
    assertEquals(mv.trace.id, report.traceId)
    assertEquals(0, report.recoveries)
    val event = report.events.single { it.stage == MusicPlaybackStage.HANDOFF }
    assertTrue(event.detail.contains("positionMs=59125 paused=true"))
  }

  @Test fun togglingRendererBeforeAudioOutputDoesNotRenewStartupBudgetOrStealANewSelection() {
    var now = 0L
    val requests = MusicPlaybackRequests { now }
    val mv = requests.select("lxmusic://wy/mv")
    requests.remaining(mv, 12_000L)
    now = 10_000L
    assertTrue(requests.prepareHandoff(mv, -1L, paused = false))
    val mpv = requests.select(mv.identity, run = mv.run)
    assertEquals(2_000L, requests.remaining(mpv, 12_000L))
    assertEquals(0.0, mpv.run.lastPosition, 0.0)
    val repeated = requests.select(mv.identity)
    assertFalse(requests.prepareHandoff(mpv, 5_000L, paused = true))
    assertSame(repeated, requests.current(repeated.run))
    assertEquals(0.0, repeated.run.lastPosition, 0.0)
  }

  @Test fun oldOrUnattributedEndCannotTerminateANewSelection() {
    val url = "http://127.0.0.1:54321/fixture/play/2/stub"
    val file = MusicMpvFile(url)
    file.submitted(url, 2L)
    assertFalse(file.acceptsEnd(null))
    assertFalse(file.acceptsEnd(2L))
    assertFalse(file.start(1L, url))
    assertFalse(file.start(null, url.replace("/2/", "/1/")))
    assertTrue(file.start(2L, url))
    assertFalse(file.acceptsEnd(1L))
    assertTrue(file.acceptsEnd(2L))
    val coalesced = MusicMpvFile(url)
    coalesced.submitted(null, null)
    assertFalse(coalesced.acceptsEnd(null))
    coalesced.loaded()
    assertTrue(coalesced.acceptsEnd(null))
  }

  @Test fun nativeErrorsAreSeparatedFromLoopbackAndOutputFailures() {
    assertEquals(MusicFailureKind.AUDIO_OUTPUT, nativeMusicFailure(PlaybackException.ERROR_CODE_AUDIO_TRACK_INIT_FAILED))
    assertEquals(MusicFailureKind.DECODE, nativeMusicFailure(PlaybackException.ERROR_CODE_DECODING_FORMAT_UNSUPPORTED))
    assertEquals(MusicFailureKind.PROXY, nativeMusicFailure(PlaybackException.ERROR_CODE_IO_BAD_HTTP_STATUS))
    assertEquals(MusicFailureKind.INVALID_MEDIA, nativeMusicFailure(PlaybackException.ERROR_CODE_PARSING_CONTAINER_MALFORMED))
    assertEquals(MusicFailureKind.TIMEOUT, nativeMusicFailure(PlaybackException.ERROR_CODE_IO_NETWORK_CONNECTION_TIMEOUT))
  }

  @Test fun nativeOutputMustAdvanceAndAnOldRendererCannotCloseANewerTicket() {
    var now = 0L
    val requests = MusicPlaybackRequests { now }
    val previous = requests.select("lxmusic://wy/mv")
    val trace = previous.trace.operation("wy", "mv", "mv.wy")
    val monitor = MusicPlaybackMonitor({ trace }) { now }
    monitor.loaded(200.0, MusicPlaybackStage.MEDIA3_LOADED)
    val sample = MusicPlayerSample(0.0, codec = "mp4a", sampleRate = 44100)
    assertEquals(MusicPlaybackDecision.Wait, monitor.sample(sample))
    now = 250
    assertEquals(MusicPlaybackDecision.Wait, monitor.sample(sample.copy(seconds = 0.25)))
    now = 500
    assertEquals(MusicPlaybackDecision.Started, monitor.sample(sample.copy(seconds = 0.5, output = "Media3 AudioSink")))
    val events = trace.report(MusicResult.READY).events
    assertTrue(events.any { it.stage == MusicPlaybackStage.MEDIA3_LOADED })
    assertFalse(events.any { it.stage == MusicPlaybackStage.MPV_LOADED })
    val next = requests.select(previous.identity, run = previous.run)
    requests.cancel(previous)
    assertSame(next, requests.current(previous.run))
    requests.cancel(next)
    assertNull(requests.current(previous.run))
  }
}
