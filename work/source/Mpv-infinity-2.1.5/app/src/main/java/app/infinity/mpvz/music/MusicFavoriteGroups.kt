/* SPDX-License-Identifier: AGPL-3.0-or-later */
package app.infinity.mpvz.music

import java.text.Normalizer
import java.util.Locale

internal data class RecordingEvidence(
  val key: String, val title: String, val artist: String, val album: String, val duration: Int,
)

internal class MusicRecordingContext(
  val metadata: OnlineSong, val family: List<OnlineSong>, val linked: Map<String, OnlineSong>,
  val peers: List<OnlineSong>,
) {
  // 只保留匹配字段，禁止把原始响应或播放凭据放进缓存键。
  private fun evidence(song: OnlineSong) =
    RecordingEvidence(song.key, song.title, song.artist, song.album, song.duration)
  val evidence = if (family.isEmpty() && linked.isEmpty()) emptyList()
    else (listOf(metadata) + family + linked.values).map(::evidence)
}

/** A projection of current-account favorites. The database and provider IDs remain authoritative. */
internal class MusicFavoriteGroups private constructor(
  private val revision: Long,
  val rows: Map<String, List<String>>,
  private val metadata: Map<String,List<OnlineSong>>,
  private val members: Map<String, List<OnlineSong>>,
) {
  // Additional metadata never grants access to a platform account.
  fun family(song: OnlineSong, accountRevision: Long): List<OnlineSong> {
    if (revision != accountRevision) return emptyList()
    return metadata[song.key]?.takeIf { song in it }.orEmpty()
  }

  // 元数据可用于补全时长，但来源反馈只能在双方已有时长证据的组内共享。
  fun routePeers(song: OnlineSong, accountRevision: Long): List<OnlineSong> {
    if (song.duration <= 0) return emptyList()
    return family(song, accountRevision).filter { it.key != song.key && it.duration > 0 }
  }

  // 一次解析冻结同一份收藏投影。时长提示不授予跨平台身份或来源使用权。
  fun context(song: OnlineSong, account: Long): MusicRecordingContext {
    val family = family(song, account)
    val linked = linked(song, account)
    val metadata = song.copy(
      duration = song.duration.takeIf { it > 0 } ?: family.firstOrNull { it.duration > 0 }?.duration ?: 0,
      album = song.album.ifBlank { family.firstOrNull { it.album.isNotBlank() }?.album.orEmpty() })
    return MusicRecordingContext(metadata, family, linked, routePeers(song, account))
  }

  fun linked(song: OnlineSong, accountRevision: Long): Map<String, OnlineSong> {
    if (revision != accountRevision) return emptyMap()
    val group = members[song.key] ?: return emptyMap()
    if (group.none { it == song }) return emptyMap()
    return group.filter { it.platform != song.platform }.associateBy { it.platform }
  }

  companion object {
    val EMPTY = MusicFavoriteGroups(-1, emptyMap(), emptyMap(), emptyMap())
    private val platforms = setOf("tx", "wy", "kg")
    private val spaces = Regex("""[\s\p{Z}]+""")
    private val invisible = Regex("""[\u200B\u200E\u200F\u2060\uFEFF]""")
    private val parenthesis = Regex("""\s*([()])\s*""")
    private val separator = Regex("""\s*[,、/;&]\s*""")
    private val editions = Regex("""\b(live|remix|demo|instrumental|acoustic|cover|karaoke|remaster(?:ed)?|dj|radio edit|slowed|sped up|nightcore|a cappella|mashup)\b|现场|演唱会|伴奏|翻唱|纯音乐|重制|混音|不插电|钢琴版|重录|重錄|重製|清唱|慢放|减速|慢速|变速|变调|翻弹|串烧|无人声|加速|降速|粤语|国语""")
    private val bilingual = Regex("""([^()]+)\(([^()]+)\)""")
    private val version = Regex("""中文版|韩文版|日文版|英文版|汉语版|中文|韩语|日语|英语|韩文|日文|英文|普通话|韩国语|国语|主题曲|插曲|片尾曲|片头曲|原声带|翻唱|版\)|\b(english|chinese|japanese|korean|eng|chn|jpn|kor|ver|version|feat|ft|ost|explicit|edit|mix|sped up|slowed)\b""")
    private val languageEdition = Regex("""(?:中文|韩文|日文|英文|汉语|韩语|日语|英语|普通话)版|\b(?:english|chinese|japanese|korean|eng|chn|jpn|kor)\s*ver(?:sion)?\b""")
    private fun script(text: String) = when {
      text.any { it in '가'..'힣' } -> "ko"
      text.any { it in 'ぁ'..'ヿ' } -> "ja"
      text.any { it in '一'..'鿿' } -> "han"
      text.any { it in 'a'..'z' } -> "latin"
      else -> null
    }
    private fun clean(value: String) = Normalizer.normalize(value, Normalizer.Form.NFKC)
      .lowercase(Locale.ROOT).replace(invisible, "").replace(spaces, " ").trim()
      .replace(parenthesis, "$1")
    private data class Recording(val title: String, val artist: String, val editions: Set<String>)
    fun titles(title: String): List<String> {
      val name = clean(title)
      val (a,b) = bilingual.matchEntire(name)?.destructured ?: return listOf(title.trim())
      if (editions.containsMatchIn(name) || version.containsMatchIn(name) ||
          script(a) == null || script(b) == null || script(a) == script(b)) return listOf(title.trim())
      return listOf(a,b)
    }

    private fun recording(song: OnlineSong): Recording? {
      if (song.platform !in platforms || !MusicTrackScope.playable(song)) return null
      val title = clean(song.title)
      val artist = clean(song.artist).split(separator).filter(String::isNotBlank).sorted().joinToString("、")
      if (title.isEmpty() || artist in setOf("", "未知", "未知歌手", "未知艺术家", "unknown", "unknown artist", "null")) return null
      // Keep all qualifiers in titles. Album names may differ on compilations.
      val album = clean(song.album)
      val labels = (editions.findAll(album) + languageEdition.findAll(album)).map { it.value }.toSet()
      return Recording(title, artist, labels)
    }

    // Only a dual title in this collection can establish a translation.
    // Keep exact-title groups intact if a name is ambiguous or timing is incomplete.
    private fun groups(favorites: List<Pair<String, OnlineSong>>): Collection<List<Pair<String, OnlineSong>>> {
      val entries = favorites.distinctBy { it.first }.mapNotNull { item ->
        recording(item.second)?.let { it to item }
      }
      val exact = entries.groupBy({ it.first }, { it.second })
      val aliases = mutableMapOf<Recording, MutableSet<Recording>>()
      for (key in exact.keys) {
        val (first,second) = bilingual.matchEntire(key.title)?.destructured ?: continue
        if (editions.containsMatchIn(key.title) || version.containsMatchIn(key.title)) continue
        val left = script(first) ?: continue
        val right = script(second) ?: continue
        if (left == right) continue
        val pair = listOf(first,second).sorted()
        val group = key.copy(title = pair[0] + "(" + pair[1] + ")")
        for (name in listOf(key.title,first,second)) {
          aliases.getOrPut(key.copy(title=name)) { mutableSetOf() }.add(group)
        }
      }
      val candidates = aliases.mapNotNull { (name,targets) ->
        targets.singleOrNull()?.let { it to name }
      }.groupBy({ it.first }, { it.second })
      val merged = mutableMapOf<Recording, Recording>()
      for ((target,names) in candidates) {
        val present = names.filter { it in exact }
        if (present.size < 2 || present.none { bilingual.matches(it.title) }) continue
        val timed = present.map { key -> exact.getValue(key).map { it.second.duration }.filter { it > 0 } }
        if (timed.any { it.isEmpty() }) continue
        val times = timed.flatten()
        if (times.max() - times.min() > 3) continue
        for (key in present) merged[key] = target
      }
      return entries.groupBy({ merged[it.first] ?: it.first }, { it.second }).values
    }

    // Group the rows a user can actually see, including restored favorites whose
    // full provider metadata has not been loaded. Never synthesize a playable ID.
    fun displayRows(favorites: List<Pair<String, OnlineSong>>): Map<String,List<String>> {
      return buildMap {
        for (bucket in groups(favorites)) if (bucket.size > 1) {
          val times = bucket.map { it.second.duration }.filter { it > 0 }
          if (times.isNotEmpty() && times.max() - times.min() > 8) continue
          val ids = bucket.map { it.first }
          for (id in ids) put(id, ids)
        }
      }
    }

    /** Inputs are newest first, already filtered to the active ownership scopes. */
    fun build(revision: Long, favorites: List<Pair<String, OnlineSong>>): MusicFavoriteGroups {
      val metadata = mutableMapOf<String,List<OnlineSong>>()
      val buckets = groups(favorites).map { group ->
        val timed = group.filter { it.second.duration > 0 }
        if (group.size in 2..3 && group.distinctBy { it.second.platform }.size == group.size &&
            timed.isNotEmpty() && timed.maxOf { it.second.duration } - timed.minOf { it.second.duration } <= 3) {
          val songs = group.map { it.second }
          for (song in songs) metadata[song.key] = songs
        }
        timed
      }
      val rows = mutableMapOf<String, List<String>>()
      val members = mutableMapOf<String, List<OnlineSong>>()
      for (bucket in buckets) {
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
      return MusicFavoriteGroups(revision, rows, metadata, members)
    }
  }
}
