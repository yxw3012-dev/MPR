/* SPDX-License-Identifier: AGPL-3.0-or-later */
package app.infinity.mpvz.music

import app.infinity.mpvz.ui.browser.MusicSwipeTarget
import app.infinity.mpvz.ui.browser.musicSwipeTarget
import app.infinity.mpvz.ui.player.audioContainerFromPath
import app.infinity.mpvz.ui.player.audioLocationLabel
import org.junit.Assert.*
import org.junit.Test

class MusicV15BehaviorTest {
  @Test fun transportAddressNeverBecomesAudioFormat() {
    assertEquals("",audioContainerFromPath("http://127.0.0.1:40159/session/song-token"))
    assertEquals("在线音乐（本地转发）",audioLocationLabel("http://127.0.0.1:40159/session/song-token"))
    assertEquals("",audioContainerFromPath("https://host.example/music?id=track.flac"))
    assertEquals("FLAC",audioContainerFromPath("https://host.example/album/song.flac?token=temporary"))
    assertEquals("MP3",audioContainerFromPath("/storage/music/song.mp3"))
  }
  @Test fun musicRoutesByGestureStartAndKeepsBoundaryDeterministic() {
    assertEquals(MusicSwipeTarget.MUSIC_TABS,musicSwipeTarget(200f,1000f))
    assertEquals(MusicSwipeTarget.MAIN_MODULES,musicSwipeTarget(520f,1000f))
    assertEquals(MusicSwipeTarget.MAIN_MODULES,musicSwipeTarget(850f,1000f))
  }
  @Test fun failingSourceDoesNotKeepBlockingAHealthySource() {
    var time=100_000L;val health=MusicResolutionHealth { time }
    health.failed("wy:slow")
    assertEquals(listOf("healthy","slow"),health.ordered("wy",listOf("slow","healthy")))
    assertEquals(listOf("slow","healthy"),health.ordered("tx",listOf("slow","healthy")))
    time+=60_001
    assertEquals(listOf("slow","healthy"),health.ordered("wy",listOf("slow","healthy")))
  }
  @Test fun recentSuccessIsPreferredWithoutDroppingOtherSources() {
    val health=MusicResolutionHealth { 100_000L }
    health.succeeded("wy","second")
    assertEquals(listOf("second","first"),health.ordered("wy",listOf("first","second")))
    health.failed("wy:second")
    assertEquals(listOf("first","second"),health.ordered("wy",listOf("first","second")))
    health.failed("account.wy:1")
    assertFalse(health.available("account.wy:1"))
    assertTrue(health.available("account.wy:2"))
  }
}
