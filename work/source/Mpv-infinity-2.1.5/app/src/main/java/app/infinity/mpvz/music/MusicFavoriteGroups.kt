/* SPDX-License-Identifier: AGPL-3.0-or-later */
package app.infinity.mpvz.music

import java.text.Normalizer
import java.util.Locale

/** A projection of current-account favorites. The database and provider IDs remain authoritative. */
internal class MusicFavoriteGroups private constructor(
  private val revision: Long,
  val rows: Map<String, List<String>>,
  private val members: Map<String, List<OnlineSong>>,
) {
  fun linked(song: OnlineSong, accountRevision: Long): Map<String, OnlineSong> {
    if (revision != accountRevision) return emptyMap()
    val group = members[song.key] ?: return emptyMap()
    if (group.none { it == song }) return emptyMap()
    return group.filter { it.platform != song.platform }.associateBy { it.platform }
  }

  companion object {
    val EMPTY = MusicFavoriteGroups(-1, emptyMap(), emptyMap())
    private val platforms = setOf("tx", "wy", "kg")
    private val spaces = Regex("""[\s\p{Z}]+""")
    private val invisible = Regex("""[\u200B\u200E\u200F\u2060\uFEFF]""")
    private val parenthesis = Regex("""\s*([()])\s*""")
    private val separator = Regex("""\s*[,、/;&]\s*""")
    private val editions = Regex("""\b(live|remix|demo|instrumental|acoustic|cover|karaoke|remaster(?:ed)?|dj|radio edit)\b|现场|演唱会|伴奏|翻唱|纯音乐|重制|混音|不插电|钢琴版|加速|降速|粤语|国语""")
    private fun clean(value: String) = Normalizer.normalize(value, Normalizer.Form.NFKC)
      .lowercase(Locale.ROOT).replace(invisible, "").replace(spaces, " ").trim()
      .replace(parenthesis, "$1")
    private data class Recording(val title: String, val artist: String, val editions: Set<String>)
    private fun recording(song: OnlineSong): Recording? {
      if (song.platform !in platforms || !MusicTrackScope.playable(song)) return null
      val title = clean(song.title)
      val artist = clean(song.artist).replace(separator, "、")
      if (title.isEmpty() || artist in setOf("", "未知", "未知歌手", "未知艺术家", "unknown", "unknown artist", "null")) return null
      // Keep all qualifiers in titles. Album names may differ on compilations.
      return Recording(title, artist, editions.findAll(clean(song.album)).map { it.value }.toSet())
    }

    // Group the rows a user can actually see, including restored favorites whose
    // full provider metadata has not been loaded. Never synthesize a playable ID.
    fun displayRows(favorites: List<Pair<String, OnlineSong>>): Map<String,List<String>> {
      val buckets = linkedMapOf<Recording, MutableList<String>>()
      for ((id,song) in favorites.distinctBy { it.first }) {
        val key = recording(song) ?: continue
        buckets.getOrPut(key) { mutableListOf() }.add(id)
      }
      return buildMap {
        for (ids in buckets.values) if (ids.size > 1) for (id in ids) put(id, ids)
      }
    }

    /** Inputs are newest first, already filtered to the active ownership scopes. */
    fun build(revision: Long, favorites: List<Pair<String, OnlineSong>>): MusicFavoriteGroups {
      val buckets = linkedMapOf<Recording, MutableList<Pair<String, OnlineSong>>>()
      for (entry in favorites.distinctBy { it.first }) {
        if (entry.second.duration <= 0) continue
        val key = recording(entry.second) ?: continue
        buckets.getOrPut(key) { mutableListOf() }.add(entry)
      }
      val rows = mutableMapOf<String, List<String>>()
      val members = mutableMapOf<String, List<OnlineSong>>()
      for (bucket in buckets.values) {
        // Reject ambiguous same-platform editions and transitive duration chains.
        if (bucket.size !in 2..3 || bucket.distinctBy { it.second.platform }.size != bucket.size) continue
        if (bucket.maxOf { it.second.duration } - bucket.minOf { it.second.duration } > 3) continue
        val ids = bucket.map { it.first }
        val songs = bucket.map { it.second }
        for ((id,song) in bucket) {
          rows[id] = ids
          members[song.key] = songs
        }
      }
      return MusicFavoriteGroups(revision, rows, members)
    }
  }
}
