/* SPDX-License-Identifier: AGPL-3.0-or-later */
package app.infinity.mpvz.music

import app.infinity.mpvz.domain.lyrics.Lyrics
import app.infinity.mpvz.utils.media.LyricsUtils
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive

internal fun Lyrics.hasDisplayableLyricText(): Boolean =
  plain.orEmpty().any { it.isNotBlank() } ||
    synced.orEmpty().any { it.line.isNotBlank() || !it.translation.isNullOrBlank() }

/** The queue's catalog ID owns the lyrics, even when playback uses a fallback source. */
internal suspend fun loadCatalogLrc(
  original: OnlineSong, resolved: () -> ResolvedMusic?, fetch: suspend (OnlineSong) -> String?,
): String? {
  if (original.kind != "song" || original.platform == "bili") return null
  suspend fun read(song: OnlineSong): String? {
    if (song.kind != "song" || song.platform !in setOf("wy", "tx") || song.id.isBlank()) return null
    return try {
      val result = fetch(song)?.trim()?.takeIf { it.isNotEmpty() && LyricsUtils.parseLyrics(it).hasDisplayableLyricText() }
      currentCoroutineContext().ensureActive()
      result
    } catch (e: CancellationException) { throw e }
      catch (_: Exception) { null }
  }
  read(original)?.let { return it }
  currentCoroutineContext().ensureActive()
  val alternate = resolved() ?: return null
  val song = alternate.song
  if (alternate.source == "bilibili" || alternate.source.startsWith("mv.") || song.key == original.key ||
      original.duration <= 0 || song.duration <= 0 || !MusicRecordingMatch.matches(
        original.title, original.artist, original.duration.toDouble(), song.title, song.artist,
        song.duration.toDouble(), 5.0,
      )) return null
  return read(song)
}

internal fun suppressDuplicateLyricsLoad(forceRefresh: Boolean, sameRequest: Boolean, running: Boolean,
  hasUsableLyrics: Boolean,
): Boolean = !forceRefresh && sameRequest && (running || hasUsableLyrics)
