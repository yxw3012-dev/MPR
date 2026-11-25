/* SPDX-License-Identifier: AGPL-3.0-or-later */
package app.infinity.mpvz.music

import java.io.File
import java.io.IOException
import java.nio.file.Files
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.*
import org.junit.After
import org.junit.Before
import org.junit.Test
import org.junit.Assert.*

class PlatformPlaylistCacheTest {
  private lateinit var directory: File
  private var clock = 1_800_000_000_000L
  @Before fun setup() { directory = Files.createTempDirectory("platform-playlist-v13-").toFile() }
  @After fun cleanup() { directory.deleteRecursively() }
  private fun cache() = PlatformPlaylistCache(directory, now = { clock })
  private fun key(owner: String = "uid:fixture-A", platform: String = "wy", section: String = "liked", id: String = "") = PlatformCacheKey(platform, owner, section, id)
  private fun page(vararg ids: String, more: Boolean = false) = PlatformPage(songs = ids.map { OnlineSong("wy", it, "song-$it", "Artist") }, more = more)
  private fun ids(store: PlatformPageStore) = store.state.value.songs.map { it.id }
  private val errorText: (Throwable) -> String = { it.message.orEmpty() }

  @Test fun completeCacheSurvivesNewCacheInstanceAndDoesNotLoadAgain() = runBlocking {
    var calls = 0
    val memory = cache()
    val first = memory.store(key(), { calls++; page("1", "2") }, errorText)
    first.open(); assertEquals(listOf("1", "2"), ids(first)); assertTrue(first.state.value.complete)
    memory.store(key(), { error("must not load") }, errorText).open()
    val restarted = cache().store(key(), { calls++; error("must not load") }, errorText)
    restarted.open(); assertEquals(1, calls); assertEquals(listOf("1", "2"), ids(restarted)); assertFalse(restarted.state.value.loading)
  }

  @Test fun platformAccountTypeAndPlaylistIdHaveSeparateCaches() = runBlocking {
    val keys = listOf(key(), key(owner = "uid:fixture-B"), key(platform = "tx"), key(section = "playlist", id = "7"), key(section = "playlist", id = "8"))
    val first = cache()
    keys.forEachIndexed { index, key -> first.store(key, { page(index.toString()) }, errorText).open() }
    val restarted = cache()
    keys.forEachIndexed { index, key -> val store = restarted.store(key, { error("identity collision") }, errorText); store.open(); assertEquals(listOf(index.toString()), ids(store)) }
    assertFalse(directory.walkTopDown().any { it.name.contains("fixture-A") })
  }

  @Test fun emptyCompleteCacheIsARealHit() = runBlocking {
    cache().store(key(), { page() }, errorText).open()
    var calls = 0; val next = cache().store(key(), { calls++; page("unexpected") }, errorText)
    next.open(); assertEquals(0, calls); assertTrue(next.state.value.complete); assertTrue(ids(next).isEmpty())
  }

  @Test fun partialCacheShowsOldDataButSafelyRestartsAtPageOne() = runBlocking {
    val partial = cache().store(key(), { page("1", "2", more = true) }, errorText)
    partial.open(); assertFalse(partial.state.value.complete)
    val requests = mutableListOf<Int>()
    val restarted = cache().store(key(), { number -> requests += number; if (number == 1) page("2", "3", more = true) else page("3", "4") }, errorText)
    restarted.open(); assertEquals(listOf(1), requests); assertEquals(listOf("1", "2"), ids(restarted))
    restarted.next(); assertEquals(listOf(1, 2), requests); assertEquals(listOf("2", "3", "4"), ids(restarted)); assertTrue(restarted.state.value.complete)
  }

  @Test fun manualRefreshKeepsPreviousCompleteSnapshotUntilReplacementFinishes() = runBlocking {
    var phase = 0
    val live = cache().store(key(), { number -> if (phase == 0) page("1", "2", "3") else if (number == 1) page("4", more = true) else page("5") }, errorText)
    live.open(); phase = 1; live.refresh()
    assertEquals(listOf("1", "2", "3"), ids(live)); assertEquals(1, live.state.value.loadedSongs)
    val during = cache().store(key(), { error("old complete cache should remain valid") }, errorText)
    during.open(); assertEquals(listOf("1", "2", "3"), ids(during))
    live.next(); assertEquals(listOf("4", "5"), ids(live))
    val after = cache().store(key(), { error("replacement should be persisted") }, errorText); after.open(); assertEquals(listOf("4", "5"), ids(after))
  }

  @Test fun failedRefreshRetainsOldDataOnScreenAndOnDisk() = runBlocking {
    var fail = false; var calls = 0
    val store = cache().store(key(), { calls++; if (fail) throw IOException("offline") else page("1", "2") }, errorText)
    store.open(); fail = true; store.refresh()
    assertEquals(2, calls); assertEquals(listOf("1", "2"), ids(store)); assertEquals("offline", store.state.value.error)
    val after = cache().store(key(), { error("must reuse last complete snapshot") }, errorText); after.open(); assertEquals(listOf("1", "2"), ids(after))
  }

  @Test fun staleCacheIsVisibleWhenNetworkFailsAndAutomaticRetryIsBounded() = runBlocking {
    cache().store(key(), { page("old") }, errorText).open()
    clock += PlatformPlaylistCachePolicy.VALID_FOR_MS + 1
    var calls = 0; var fail = true
    val stale = cache().store(key(), { calls++; if (fail) throw IOException("offline") else page("new") }, errorText)
    stale.open(); assertEquals(listOf("old"), ids(stale)); assertEquals(1, calls)
    stale.open(); assertEquals(1, calls)
    clock += PlatformPlaylistCachePolicy.FAILURE_BACKOFF_MS + 1; fail = false
    stale.open(); assertEquals(2, calls); assertEquals(listOf("new"), ids(stale))
  }

  @Test fun failedLaterPageRetainsProgressAndRetriesTheFailedPage() = runBlocking {
    var fail = true; val requests = mutableListOf<Int>()
    val store = cache().store(key(), { number -> requests += number; if (number == 1) page("1", more = true) else if (fail) throw IOException("page two") else page("2") }, errorText)
    store.open(); store.next(); assertEquals(listOf("1"), ids(store)); assertEquals(2, store.state.value.retryPage)
    fail = false; store.retry(); assertEquals(listOf(1, 2, 2), requests); assertEquals(listOf("1", "2"), ids(store))
  }

  @Test fun logoutInvalidatesInFlightWorkAndPrivateDiskData() = runBlocking {
    val cache = cache(); val started = CompletableDeferred<Unit>(); val release = CompletableDeferred<Unit>()
    val store = cache.store(key(), { started.complete(Unit); release.await(); page("private") }, errorText)
    val job = launch { store.open() }; started.await(); cache.invalidatePlatform("wy"); release.complete(Unit); job.join()
    assertTrue(ids(store).isEmpty()); assertFalse(directory.walkTopDown().any { it.isFile })
    val another = cache.store(key(owner = "uid:fixture-B"), { page("B") }, errorText); another.open(); assertEquals(listOf("B"), ids(another))
  }

  @Test fun duplicateTerminalPageIsNotFalselyMarkedComplete() = runBlocking {
    val cache = cache(); val store = cache.store(key(), { page("1", more = true) }, errorText)
    store.open(); store.next(); assertFalse(store.state.value.complete); assertFalse(store.state.value.more)
    var calls = 0; val restart = cache().store(key(), { calls++; page("2") }, errorText)
    restart.open(); assertEquals(1, calls); assertEquals(listOf("2"), ids(restart))
  }

  @Test fun cacheRetainsMediaIdsButDoesNotPersistAuthOrResolvedAudioUrls() = runBlocking {
    val raw = buildJsonObject {
      put("songmid", "123"); put("hash", "media-hash"); put("strMediaMid", "media-mid"); put("album_audio_id", 987); put("HQFileHash", "quality-hash")
      put("cookie", "private-cookie"); put("token", "private-token"); put("url", "https://audio.invalid/temporary")
      putJsonObject("file") { put("media_mid", "nested-mid"); put("playurl", "https://audio.invalid/expired"); put("access_token", "private-token") }
    }
    val song = OnlineSong("wy", "123", "Title", "Artist", cover = "https://images.invalid/cover.jpg", raw = raw)
    val store = cache().store(key(), { PlatformPage(songs = listOf(song)) }, errorText); store.open()
    val encoded = directory.walkTopDown().filter { it.isFile }.joinToString { it.readText() }
    assertFalse(encoded.contains("private-cookie")); assertFalse(encoded.contains("private-token")); assertFalse(encoded.contains("audio.invalid"))
    assertTrue(encoded.contains("album_audio_id")); assertTrue(encoded.contains("quality-hash")); assertTrue(encoded.contains("media-mid")); assertTrue(encoded.contains("nested-mid")); assertTrue(encoded.contains("images.invalid"))
    val restart = cache().store(key(), { error("should hit cache") }, errorText); restart.open()
    assertEquals("media-hash", restart.state.value.songs.single().raw["hash"]?.jsonPrimitive?.content)
  }
}
