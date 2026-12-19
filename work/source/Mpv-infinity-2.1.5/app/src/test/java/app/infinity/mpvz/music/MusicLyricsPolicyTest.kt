/* SPDX-License-Identifier: AGPL-3.0-or-later */
package app.infinity.mpvz.music

import app.infinity.mpvz.utils.media.LyricsUtils
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Test

class MusicLyricsPolicyTest {
  private val text = "[00:01.200]合成测试"
  private val wy = OnlineSong("wy", "85571", "我们俩", "郭顶", duration = 180)
  private val qq = wy.copy(platform = "tx", id = "001FixtureQqMid")
  private fun actual(song: OnlineSong, route: String = "test") = ResolvedMusic(song, "", route, "128k")

  @Test fun bothCatalogIdsTakePriorityOverPlaybackSource() = runBlocking<Unit> {
    for (original in listOf(wy, qq)) {
      val seen = mutableListOf<String>()
      val result = loadCatalogLrc(original, { error("must not inspect fallback if original ID worked") }) {
        seen += it.key
        text
      }
      assertEquals(listOf(original.key), seen)
      assertEquals(1200, LyricsUtils.parseLyrics(result).synced!!.single().time)
    }
  }

  @Test fun emptyAndInvalidLrcAreNotTerminalAndAllowNewLookup() = runBlocking<Unit> {
    val seen = mutableListOf<String>()
    assertNull(loadCatalogLrc(wy, { actual(wy) }) { seen += it.key; "[ar:metadata only]" })
    assertNull(loadCatalogLrc(wy, { actual(wy) }) { "[00:01.200]" })
    assertEquals(text, loadCatalogLrc(wy, { null }) { seen += it.key; text })
    assertEquals(listOf(wy.key, wy.key), seen)
    assertFalse(suppressDuplicateLyricsLoad(false, true, false, false))
    assertTrue(suppressDuplicateLyricsLoad(false, true, true, false))
    assertTrue(suppressDuplicateLyricsLoad(false, true, false, true))
    assertFalse(suppressDuplicateLyricsLoad(true, true, false, true))
  }

  @Test fun fallbackRequiresDifferentIdAndSameRecording() = runBlocking<Unit> {
    val seen = mutableListOf<String>()
    assertEquals(text, loadCatalogLrc(wy, { actual(qq) }) {
      seen += it.key
      if (it == wy) null else text
    })
    assertEquals(listOf(wy.key, qq.key), seen)
    for (alternate in listOf(actual(qq.copy(title = qq.title + " (Live)")), actual(qq.copy(artist = "另一位歌手")),
      actual(qq, "mv.tx"), actual(qq.copy(duration = 195))
    )) {
      seen.clear()
      assertNull(loadCatalogLrc(wy, { alternate }) { seen += it.key; null })
      assertEquals(listOf(wy.key), seen)
    }
  }

  @Test fun cancelledLookupDoesNotTryAnotherSource() = runBlocking<Unit> {
    var fallbackInvoked = false
    try {
      loadCatalogLrc(wy, { fallbackInvoked = true; actual(qq) }) { throw CancellationException("cancel") }
      fail("cancellation was swallowed")
    } catch (_: CancellationException) { assertFalse(fallbackInvoked) }
  }
}
