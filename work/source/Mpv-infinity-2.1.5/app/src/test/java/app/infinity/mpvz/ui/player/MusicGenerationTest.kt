/* SPDX-License-Identifier: AGPL-3.0-or-later */
package app.infinity.mpvz.ui.player

import app.infinity.mpvz.music.*
import org.junit.Assert.*
import org.junit.Test

class MusicGenerationTest {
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

  @Test fun replayPreservesPositionAndRejectsOldTicket() {
    val requests = MusicPlaybackRequests()
    val prior = requests.select("lxmusic://wy/1")
    prior.run.lastPosition = 59.125
    val next = requests.select(prior.identity, run = prior.run)
    requests.cancel(prior)
    assertFalse(requests.ifCurrent(prior) { prior.run.lastPosition = 0.0 })
    assertEquals(59.125, next.run.lastPosition, 0.001)
    assertEquals(prior.trace.id, next.trace.id)
    assertEquals(0, next.run.retry)
  }

  @Test fun togglingRendererBeforeAudioOutputDoesNotRenewStartupBudgetOrStealANewSelection() {
    var now = 0L
    val requests = MusicPlaybackRequests { now }
    val prior = requests.select("lxmusic://wy/1")
    requests.remaining(prior, 12_000L)
    now = 10_000L
    val mpv = requests.select(prior.identity, run = prior.run)
    assertEquals(2_000L, requests.remaining(mpv, 12_000L))
    assertEquals(0.0, mpv.run.lastPosition, 0.0)
    val repeated = requests.select(prior.identity)
    assertFalse(requests.ifCurrent(mpv) { mpv.run.lastPosition = 5.0 })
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

  @Test fun playerAndTransportFailuresStayDistinct() {
    val monitor = MusicPlaybackMonitor({ MusicPlaybackTrace() })
    assertEquals(MusicFailureKind.AUDIO_OUTPUT, monitor.end(false, "audio output", null))
    assertEquals(MusicFailureKind.DECODE, monitor.end(false, "codec", null))
    for (kind in listOf(MusicFailureKind.PROXY, MusicFailureKind.INVALID_MEDIA, MusicFailureKind.TIMEOUT))
      assertEquals(kind, monitor.end(false, "codec", kind))
  }

  @Test fun nativeOutputMustAdvanceAndAnOldRendererCannotCloseANewerTicket() {
    var now = 0L
    val requests = MusicPlaybackRequests { now }
    val previous = requests.select("lxmusic://wy/1")
    val trace = previous.trace.operation("wy", "320k", "account.wy")
    val monitor = MusicPlaybackMonitor({ trace }) { now }
    monitor.loaded(200.0, MusicPlaybackStage.MPV_LOADED)
    val sample = MusicPlayerSample(0.0, codec = "mp4a", sampleRate = 44100)
    assertEquals(MusicPlaybackDecision.Wait, monitor.sample(sample))
    now = 250
    assertEquals(MusicPlaybackDecision.Wait, monitor.sample(sample.copy(seconds = 0.25)))
    now = 500
    assertEquals(MusicPlaybackDecision.Started, monitor.sample(sample.copy(seconds = 0.5, output = "Media3 AudioSink")))
    val events = trace.report(MusicResult.READY).events
    assertTrue(events.any { it.stage == MusicPlaybackStage.MPV_LOADED })
    assertFalse(events.any { it.stage == MusicPlaybackStage.MEDIA3_LOADED })
    val next = requests.select(previous.identity, run = previous.run)
    requests.cancel(previous)
    assertSame(next, requests.current(previous.run))
    requests.cancel(next)
    assertNull(requests.current(previous.run))
  }
}
