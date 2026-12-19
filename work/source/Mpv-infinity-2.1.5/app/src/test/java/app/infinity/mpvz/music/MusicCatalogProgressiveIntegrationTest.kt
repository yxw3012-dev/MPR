/* SPDX-License-Identifier: AGPL-3.0-or-later */
package app.infinity.mpvz.music

import kotlinx.coroutines.*
import org.junit.Assert.*
import org.junit.Test

/** Exercises the P163 diagnostics/cache and the P164 fan-in through the same catalog. */
class MusicCatalogProgressiveIntegrationTest {
  @Test fun songFirstPageStreamsInArrivalOrderWithoutReenablingLegacySearchPlatforms() = runBlocking<Unit> {
    val slow = CompletableDeferred<Unit>()
    val first = CompletableDeferred<List<String>>()
    val calls = mutableListOf<String>()
    val catalog = MusicCatalogSearch({ 42L }, MusicResolutionHealth()) { platform, _, _, _, _ ->
      calls += platform
      if (platform != "tx") slow.await()
      MusicPage(listOf(OnlineSong(platform, "fixture-id", "合成曲", "歌手")), platform == "wy")
    }
    val search = async {
      catalog.search("合成曲", "all", 1, false, null, forResolution = false,
        onPartial = { rows -> first.complete(rows.map { it.platform }) })
    }
    try {
      assertEquals(listOf("tx"), withTimeout(3000L) { first.await() })
      assertFalse(search.isCompleted)
      slow.complete(Unit)
      val page = search.await()
      assertEquals("tx", page.songs.first().platform)
      assertEquals(setOf("tx", "wy", "kg", "bili"), calls.toSet())
      assertEquals(calls.toSet(), page.songs.map { it.platform }.toSet())
      assertTrue(page.hasMore)
      assertNull(page.searchWarning)
    } finally { slow.complete(Unit) }
  }

  @Test fun partialFailedProviderIsRetryableAndNeverChangesPlaybackSearchVisibility() = runBlocking<Unit> {
    val calls = mutableMapOf<String, Int>()
    val catalog = MusicCatalogSearch({ 1L }, MusicResolutionHealth()) { platform, _, _, _, _ ->
      calls[platform] = (calls[platform] ?: 0) + 1
      if (platform == "kg" && calls.getValue("kg") == 1) error("provider unavailable")
      MusicPage(listOf(OnlineSong(platform, "fixture-id", "合成曲", "歌手")), false)
    }
    val first = catalog.search("合成曲", "all", 1, false, null, forResolution = false, onPartial = {})
    assertEquals(3, first.songs.size)
    assertNotNull(first.searchWarning)
    val second = catalog.search("合成曲", "all", 1, false, null, forResolution = false, onPartial = {})
    assertNull(second.searchWarning)
    assertEquals(2, calls["kg"])
    assertEquals(1, calls["tx"])
    var partialCount = 0
    assertEquals("kw", catalog.search("合成曲", "kw", 1, true, null, forResolution = true,
      onPartial = { partialCount++ }).songs.single().platform)
    assertEquals(0, partialCount)
  }

  @Test fun accountChangeDropsLateBatchesAndRefetchesTheSameNativeId() = runBlocking<Unit> {
    var owner = 1L
    val secondStarted = CompletableDeferred<Unit>()
    val finish = CompletableDeferred<Unit>()
    val partial = CompletableDeferred<List<OnlineSong>>()
    val catalog = MusicCatalogSearch({ owner }, MusicResolutionHealth()) { platform, _, _, _, _ ->
      val account = owner
      if (account == 1L && platform != "tx") { secondStarted.complete(Unit); finish.await() }
      MusicPage(listOf(OnlineSong(platform, "same-provider-id", "合成曲", "账号 $account")), false)
    }
    val snapshots = mutableListOf<List<OnlineSong>>()
    val old = async {
      catalog.search("合成曲", "all", 1, false, null, forResolution = false, onPartial = {
        snapshots += it
        partial.complete(it)
      })
    }
    try {
      withTimeout(3000L) { secondStarted.await(); partial.await() }
      owner++
      finish.complete(Unit)
      val result = runCatching { old.await() }
      assertTrue(result.exceptionOrNull() is CancellationException)
      assertEquals(1, snapshots.size)
      val fresh = catalog.search("合成曲", "all", 1, false, null, forResolution = false)
      assertEquals(4, fresh.songs.size)
      assertTrue(fresh.songs.all { it.artist == "账号 2" })
    } finally { finish.complete(Unit) }
  }
}
