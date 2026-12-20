/* SPDX-License-Identifier: AGPL-3.0-or-later */
package app.infinity.mpvz.music

import java.util.concurrent.atomic.AtomicInteger
import kotlinx.coroutines.*
import org.junit.Assert.*
import org.junit.Test

class MusicCatalogSearchTest {
  private val original = OnlineSong("tx", "song", "海边灯塔", "原唱、歌手", "原版", duration = 185)
  private val valid = original.copy(id = "1", artist = "歌手 / 原唱", platform = "wy")
  private val health = MusicResolutionHealth()

  @Test fun concurrentLookupsShareTheFetchAndAChangeOfOwnerInvalidatesBothCaches() = runBlocking {
    var account = 1L
    val count = AtomicInteger()
    val catalog = MusicCatalogSearch({ account }, health) { _, q, _, _, _ ->
      assertEquals("海边灯塔 原唱、歌手", q)
      count.incrementAndGet()
      delay(20)
      MusicPage(listOf(valid.copy(id = "different", album = "合集"), valid), false)
    }
    val child = MusicPlaybackTrace().operation("wy", source = "fixture-script")
    val rows = List(16) { async(Dispatchers.Default) { catalog.match(original, "wy", true, child) } }.awaitAll()
    assertTrue(rows.all { it.id == "1" })
    assertEquals(1, count.get())
    assertEquals(valid, catalog.match(original, "wy", true, child))
    assertTrue(child.report(MusicResult.READY).events.any { it.stage == MusicPlaybackStage.MATCH &&
      it.outcome == MusicPlaybackOutcome.CACHE_HIT })
    account++
    catalog.match(original, "wy", true, child)
    assertEquals(2, count.get())
    catalog.clear()
    catalog.match(original, "wy", true, child)
    assertEquals(3, count.get())
  }

  @Test fun aPartialMultiPlatformResponseDoesNotHideRecovery() = runBlocking {
    val calls = mutableMapOf<String, Int>()
    val catalog = MusicCatalogSearch({ 1 }, health) { platform, _, _, _, _ ->
      calls[platform] = (calls[platform] ?: 0) + 1
      if (platform == "mg" && calls[platform] == 1) throw musicHttpError(502)
      MusicPage(listOf(valid.copy(platform = platform)), false)
    }
    val first = MusicPlaybackTrace()
    val page = catalog.search("海边灯塔", "all", 1, false, first)
    assertEquals(1, page.warnings.size)
    assertEquals(musicPlatforms.size - 2, page.songs.size)
    assertEquals(first.id, catalog.searchTrace(valid))
    assertTrue(first.report(MusicResult.SEARCHED).events.any { it.platform == "mg" && it.status == 502 })
    val next = MusicPlaybackTrace()
    val recovered = catalog.search("海边灯塔", "all", 1, false, next)
    assertTrue(recovered.warnings.isEmpty())
    assertEquals(musicPlatforms.size - 1, recovered.songs.size)
    assertEquals(2, calls["mg"])
    assertEquals(1, calls["wy"])
    assertEquals(MusicRate(1, 2), health.snapshot("mg", "catalog").search)
    assertEquals(next.id, catalog.searchTrace(valid))
  }

  @Test fun clearingDuringARequestCannotPublishTheOldResult() = runBlocking {
    val entered = CompletableDeferred<Unit>()
    val resume = CompletableDeferred<Unit>()
    var calls = 0
    val catalog = MusicCatalogSearch({ 1 }, health) { _, _, _, _, _ ->
      calls++
      entered.complete(Unit)
      resume.await()
      MusicPage(listOf(valid), false)
    }
    val load = async { catalog.search("sample", "wy", 1, false, MusicPlaybackTrace()) }
    entered.await()
    catalog.clear()
    resume.complete(Unit)
    assertTrue(runCatching { load.await() }.exceptionOrNull() is CancellationException)
    assertNull(catalog.searchTrace(valid))
    catalog.search("sample", "wy", 1, false, null)
    assertEquals(2, calls)
  }

  @Test fun emptyResultsAreRetriedAndRejectedCandidatesRemainInTheTrace() = runBlocking {
    var calls = 0
    val catalog = MusicCatalogSearch({ 1 }, health) { _, _, _, _, _ ->
      calls++
      MusicPage(if (calls == 1) emptyList() else listOf(valid.copy(artist = "其他歌手")), false)
    }
    val trace = MusicPlaybackTrace().operation("wy", source = "catalog")
    for ((stage, kind) in listOf(MusicPlaybackStage.SEARCH to MusicFailureKind.SEARCH_EMPTY,
        MusicPlaybackStage.MATCH to MusicFailureKind.MATCH_REJECTED)) {
      val failure = runCatching { catalog.match(original, "wy", true, trace) }.exceptionOrNull()
      assertEquals(kind, (failure as MusicResolutionException).kind)
      assertTrue(trace.report(MusicResult.FAILED).events.any { it.stage == stage && it.error?.kind == kind })
    }
    assertEquals(2, calls)
    assertTrue(trace.report(MusicResult.FAILED).events.any { it.score != null && "artist" in it.detail })
  }

  @Test fun durationsRejectMalformedOrOverflowingIntervals() {
    assertEquals(185, musicDurationSeconds("03:05"))
    assertEquals(3785, musicDurationSeconds("1:03:05"))
    assertEquals(185, musicDurationSeconds("185.7"))
    for (invalid in listOf("-3", "1:61", "00:XX", "Infinity", "NaN", "2147483647:55:44")) {
      assertEquals(0, musicDurationSeconds(invalid))
    }
  }
}
