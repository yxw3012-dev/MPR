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
  private fun order(health: MusicResolutionHealth, platform: String): List<String> {
    val sources = listOf("first", "second").map {
      MusicSource(it, it, "1.0", digest = it, platforms = mapOf(platform to listOf("320k")))
    }
    val snapshot = MusicResolutionSnapshot(1, MusicOptions(), sources, 1)
    return MusicSourcePlan(health, MusicUpstreams(), allowBili = true).routes(OnlineSong(platform, "id", "song"),
      snapshot, emptySet(), false, null).map { it.source }
  }

  @Test fun failingSourceDoesNotKeepBlockingAHealthySource() {
    var time = 100_000L
    val health = MusicResolutionHealth { time }
    health.record("wy", MusicRedaction.source("first", "first"), MusicMetric.RESOLVE, false, MusicFailureKind.SCRIPT)
    assertEquals(listOf("second", "first"), order(health, "wy"))
    assertEquals(listOf("first", "second"), order(health, "tx"))
    time += 15 * 60_000L + 1
    assertEquals(listOf("first", "second"), order(health, "wy"))
  }

  @Test fun recentSuccessIsPreferredWithoutDroppingOtherSources() {
    val health = MusicResolutionHealth { 100_000L }
    val label = MusicRedaction.source("second", "second")
    health.record("wy", label, MusicMetric.PLAY, true)
    assertEquals(listOf("second", "first"), order(health, "wy"))
    health.record("wy", label, MusicMetric.PLAY, false, MusicFailureKind.DECODE)
    assertEquals(listOf("first", "second"), order(health, "wy"))
    val backoff = MusicRouteBackoff { 100_000L }
    val route = MusicResolutionRoute("wy", "account.wy", "1", "320k")
    backoff.failed(route, musicHttpError(401))
    assertFalse(backoff.available(route))
    assertTrue(backoff.available(route.copy(digest = "2")))
  }
}
