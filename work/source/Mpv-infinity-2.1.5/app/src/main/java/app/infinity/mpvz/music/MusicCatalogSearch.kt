/* SPDX-License-Identifier: AGPL-3.0-or-later */
package app.infinity.mpvz.music

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock

/** Cache one platform at a time. A partial "all" response never hides a recovering platform. */
internal class MusicCatalogSearch(
  private val accountRevision: () -> Long,
  private val health: MusicResolutionHealth,
  private val fetch: suspend (String, String, Int, Boolean, MusicPlaybackTrace?) -> MusicPage,
) {
  private data class Owner(val account: Long, val epoch: Long)
  private data class Key(val owner: Owner, val platform: String, val q: String, val page: Int, val playback: Boolean)
  @Volatile private var epoch = 0L
  private fun owner() = Owner(accountRevision(), epoch)
  private fun ensureCurrent(revision: Owner) {
    if (revision != owner()) throw CancellationException("catalog-changed")
  }
  private val pages = MusicTimedCache<Key, MusicPage>(32, 3 * 60_000L)
  private val locks = Array(32) { Mutex() }
  private val matches = MusicTimedCache<String, OnlineSong>(64, 10 * 60_000L)
  private val searches = MusicTimedCache<String, String>(512, 15 * 60_000L)

  private suspend fun one(
    platform: String, query: String, page: Int, playback: Boolean, revision: Owner, trace: MusicPlaybackTrace?,
  ): MusicPage {
    val key = Key(revision, platform, query, page, playback)
    val provider = trace?.source?.takeIf { it.isNotBlank() } ?: if (platform == "bili") "bilibili" else "catalog"
    val child = if (trace?.platform == platform && trace.source == provider) trace else trace?.operation(platform, source = provider)
    return locks[(key.hashCode() and Int.MAX_VALUE) % locks.size].withLock {
      currentCoroutineContext().ensureActive()
      ensureCurrent(revision)
      pages.get(key) { child?.record(MusicPlaybackStage.CACHE, MusicPlaybackOutcome.EXPIRED, detail = "search") }?.let {
        child?.record(MusicPlaybackStage.SEARCH, MusicPlaybackOutcome.CACHE_HIT, count = it.songs.size, detail = query)
        return@withLock it
      }
      val result = try {
        child.measure(MusicPlaybackStage.SEARCH, kind = MusicFailureKind.SEARCH_FAILED, detail = "$query page=$page") {
          fetch(platform, query, page, playback, child)
        }
      } catch (e: CancellationException) {
        throw e
      } catch (e: Exception) {
        currentCoroutineContext().ensureActive()
        ensureCurrent(revision)
        health.record(platform, provider, MusicMetric.SEARCH, false,
          if (playback) null else musicFailure(e, MusicFailureKind.SEARCH_FAILED))
        throw e
      }
      currentCoroutineContext().ensureActive()
      ensureCurrent(revision)
      health.record(platform, provider, MusicMetric.SEARCH, result.songs.isNotEmpty(),
        if (!playback && result.songs.isEmpty()) MusicFailureKind.SEARCH_EMPTY else null)
      if (result.songs.isNotEmpty()) {
        if (result.warnings.isEmpty()) synchronized(this) { ensureCurrent(revision); pages.put(key, result) }
        child?.record(MusicPlaybackStage.SEARCH, MusicPlaybackOutcome.OK, count = result.songs.size, detail = query)
      } else {
        child?.error(MusicPlaybackStage.SEARCH, MusicResolutionException(MusicFailureKind.SEARCH_EMPTY, "平台无搜索结果"))
      }
      result
    }
  }

  // Examine the original batch before normal search collapses duplicate IDs for display.
  suspend fun completeQqMedia(song: OnlineSong, playback: Boolean, trace: MusicPlaybackTrace?): OnlineSong {
    if (song.platform != "tx" || song.title.isBlank() || AccountSongMetadata.mediaIds(song.raw).isNotEmpty()) return song
    val revision = owner()
    val query = (song.title + " " + song.artist).trim().take(200)
    val rows = one("tx", query, 1, playback, revision, trace).songs
    ensureCurrent(revision)
    return AccountSongMetadata.completeFromBatch(song, rows)
  }

  suspend fun search(
    query: String, platform: String, page: Int, playback: Boolean, trace: MusicPlaybackTrace?,
    forResolution: Boolean = true, onPartial: ((List<OnlineSong>) -> Unit)? = null,
  ): MusicPage {
    val q = query.trim().take(200)
    require(q.isNotBlank() && page > 0 && platform in musicPlatforms)
    val revision = owner()
    val targets = musicSearchTargets(platform, forResolution)
    require(targets.isNotEmpty())
    val preview = if (page == 1 && !playback && !forResolution) onPartial?.let { publish ->
      { rows: List<OnlineSong> -> ensureCurrent(revision); publish(rows) }
    } else null
    val results = collectCatalogBatches(targets, preview, MusicPage::songs) { p ->
      try {
        one(p, q, page, playback, revision, trace)
      } catch (e: CancellationException) {
        // An expired/cancelled platform request does not erase another platform's rows.
        // Explicit caller/owner cancellation exits immediately instead of becoming a warning.
        currentCoroutineContext().ensureActive()
        ensureCurrent(revision)
        if (targets.size == 1) throw e
        MusicPage(emptyList(), false, listOf("${musicPlatforms[p]} · 请求中止"))
      } catch (e: Exception) {
        if (targets.size == 1) throw e
        MusicPage(emptyList(), false, listOf("${musicPlatforms[p]} · ${MusicRedaction.clean(e.message, 80)}"))
      }
    }
    val warnings = results.flatMap { it.warnings }
    if (results.all { it.songs.isEmpty() && it.warnings.isNotEmpty() }) throw MusicResolutionException(MusicFailureKind.SEARCH_FAILED, warnings.joinToString("；"))
    ensureCurrent(revision)
    val songs = results.flatMap { it.songs }.distinctBy { it.key }
    if (!playback && trace != null) synchronized(this@MusicCatalogSearch) {
      ensureCurrent(revision)
      songs.forEach { searches.put(it.key, trace.id) }
    }
    return MusicPage(songs, results.any { it.hasMore }, warnings)
  }

  suspend fun match(song: OnlineSong, platform: String, playback: Boolean, trace: MusicPlaybackTrace?): OnlineSong {
    val revision = owner()
    val key = listOf(revision, platform, song.key, song.title, song.artist, song.album, song.duration).joinToString("\u0000")
    matches.get(key) { trace?.record(MusicPlaybackStage.CACHE, MusicPlaybackOutcome.EXPIRED, detail = "recording") }?.let {
      trace?.record(MusicPlaybackStage.MATCH, MusicPlaybackOutcome.CACHE_HIT, detail = MusicRedaction.id(it.key))
      return it
    }
    val page = search("${song.title} ${song.artist}", platform, 1, playback, trace)
    val rows = page.songs
    val complete = page.warnings.isEmpty() && !page.hasMore && rows.size <= 30
    if (rows.isEmpty()) throw MusicResolutionException(MusicFailureKind.SEARCH_EMPTY, "未找到跨平台候选", completeCatalogMiss = complete)
    val result = trace.measure(MusicPlaybackStage.MATCH, kind = MusicFailureKind.MATCH_REJECTED) {
      val recording = MusicRecordingMatch.best(song, rows, trace)
      if (recording == null) {
        throw MusicResolutionException(MusicFailureKind.MATCH_REJECTED, "没有通过同曲核验的候选", completeCatalogMiss = complete)
      }
      recording
    }
    currentCoroutineContext().ensureActive()
    ensureCurrent(revision)
    health.record(platform, trace?.source ?: "catalog", MusicMetric.MATCH, true)
    synchronized(this) { ensureCurrent(revision); matches.put(key, result) }
    return result
  }

  fun searchTrace(song: OnlineSong): String? = searches.get(song.key)
  @Synchronized fun clear() { epoch++; pages.clear(); matches.clear(); searches.clear() }
}
