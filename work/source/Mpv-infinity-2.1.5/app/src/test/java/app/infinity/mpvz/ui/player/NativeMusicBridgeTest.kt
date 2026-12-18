/* SPDX-License-Identifier: AGPL-3.0-or-later */
package app.infinity.mpvz.ui.player

import androidx.media3.common.PlaybackException
import app.infinity.mpvz.music.*
import org.junit.Assert.*
import org.junit.Test

class NativeMusicBridgeTest {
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
