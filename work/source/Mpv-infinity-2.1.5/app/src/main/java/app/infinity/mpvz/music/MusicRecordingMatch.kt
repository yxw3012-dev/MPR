/* SPDX-License-Identifier: AGPL-3.0-or-later */
package app.infinity.mpvz.music

import java.text.Normalizer
import java.util.Locale
import kotlin.math.abs

internal data class MusicMatch(val score: Int, val reason: String, val accepted: Boolean = false)

object MusicRecordingMatch {
  private val punctuation = Regex("""[\s\p{P}\p{S}]+""")
  private val separators = Regex("""[、,&/＆;；]+|\s+(?:feat\.?|ft\.?|with|x)\s+""", RegexOption.IGNORE_CASE)
  private val annotation = Regex(
    """(?i)[(（【\[]\s*(?:(?:official\s*)?(?:music\s*video|mv|audio|lyrics?)|官方(?:版|MV)|歌词版|高清|hi-res|无损)\s*[)）】\]]""",
  )
  private val quotedTitle = Regex("""《([^《》]{1,180})》""")
  private val titleSuffix = Regex("""^\s+([a-z0-9]+)""")
  private val decorations = setOf("official", "lyrics", "lyric", "audio", "music", "mv", "hd", "hq", "flac", "ep")
  private val versions = listOf(
    """加速|sped\s*up|nightcore""", """降速|减速|慢速|慢放|slowed""",
    """(?<![a-z])dj(?![a-z])""", """混音|remix""", """串烧|mashup""",
    """伴奏|karaoke""", """纯音乐|instrumental""", """清唱|a cappella""",
    """重录|重製|重制|remaster""", """粤语版|廣東話版""", """国语版|普通话版""",
    """日语版|日文版|日本語版""", """韩语版|韩文版""", """英语版|英文版""",
    """翻唱|翻弹|(?<![a-z])cover(?:ed)?(?![a-z])""",
    """现场|演唱会|音乐节|(?<![a-z])live(?![a-z])""",
    """纯音乐|伴奏|无人声|人声分离|(?<![a-z])(?:instrumental|karaoke|ktv)(?![a-z])""",
    """串烧|混剪|混音|电音|(?<![a-z])(?:dj|remix|mashup)(?![a-z])""",
    """改编|填词|变调|降调|升调|变速|加速|慢速|慢放|(?<![a-z])(?:slowed|sped\s*up|nightcore)(?![a-z])""",
    """不插电|(?<![a-z])acoustic(?![a-z])""",
    """试听|片段|预告|(?<![a-z])(?:demo|trailer|teaser)(?![a-z])""",
    """解说|教学|鼓谱|乐谱|吉他谱|钢琴谱|简谱|扒谱|演奏|弹奏|大声听|豪装录音棚|音响实录|音箱试听|音响试听|电贝斯|(?<![a-z])reaction(?![a-z])""",
    """钢琴版|piano\s*(?:version|ver\.?)""",
  ).map { Regex(it, RegexOption.IGNORE_CASE) }

  private fun canonical(value: String) = Normalizer.normalize(value.take(512), Normalizer.Form.NFKC).lowercase(Locale.ROOT)
  internal fun norm(value: String) = punctuation.replace(canonical(value), "")
  private fun title(value: String) = norm(annotation.replace(value, ""))
  private fun artists(value: String) = canonical(value).split(separators).map(::norm).filter { it.isNotBlank() }.toSet()

  /** Explicit version and identity gates precede scoring. Album or popularity cannot rescue a mismatch. */
  fun matches(
    title: String, artist: String, duration: Double,
    otherTitle: String, otherArtist: String, otherDuration: Double, tolerance: Double,
  ): Boolean = rejection(title, artist, duration, otherTitle, otherArtist, otherDuration, tolerance) == null

  private fun rejection(
    original: String, artist: String, duration: Double,
    candidate: String, credited: String, seconds: Double, tolerance: Double,
  ): MusicMatch? {
    if (maxOf(original.length, candidate.length, artist.length, credited.length) > 512) return MusicMatch(0, "too-long")
    val name = title(original)
    if (name.isBlank() || name != title(candidate)) return MusicMatch(0, "title")
    val wanted = artists(artist)
    if (wanted.isEmpty() || wanted != artists(credited)) return MusicMatch(40, "artist")
    if (!duration.isFinite() || duration > 0 && (!seconds.isFinite() || seconds <= 0 || abs(duration - seconds) > tolerance))
      return MusicMatch(65, "duration")
    return null
  }

  internal fun recording(song: OnlineSong, candidate: OnlineSong): MusicMatch {
    if (song.duration <= 0) return MusicMatch(0, "duration-missing")
    if (song.kind != candidate.kind) return MusicMatch(0, "kind")
    rejection(song.title, song.artist, song.duration.toDouble(), candidate.title, candidate.artist,
      candidate.duration.toDouble(), 8.0)?.let { return it }
    val gap = abs(song.duration.toLong() - candidate.duration)
    val album = norm(song.album)
    val bonus = if (album.isNotEmpty() && album == norm(candidate.album)) 8 else 0
    val time = if (song.duration > 0) 12 - gap.toInt() else 0
    return MusicMatch(80 + time + bonus, "title+artists+time album=$bonus", true)
  }

  /** A plugin identifier is scoped to its own catalogue and cannot override conflicting credits. */
  internal fun plugin(song: OnlineSong, row: OnlineSong, exactId: Boolean): MusicMatch {
    val match = recording(song, row)
    return if (exactId && match.accepted) match.copy(score = 100, reason = "native-id") else match
  }

  // Match complete words, while allowing spacing, apostrophes and punctuation to vary.
  // For instance "Sea Bird" and "Sea-Bird" agree but "Ann" and "Hannah" don't.
  private fun spans(raw: String, phrase: String): Sequence<IntRange> = sequence {
    val words = punctuation.splitToSequence(raw).filter { it.isNotEmpty() }
    var cursor = 0
    val starts = ArrayDeque<Pair<Int, Int>>()
    val compact = StringBuilder()
    for (word in words) {
      val offset = raw.indexOf(word, cursor)
      cursor = offset + word.length
      starts.addLast(compact.length to offset)
      compact.append(word)
      val start = compact.length - phrase.length
      while (starts.isNotEmpty() && starts.first().first < start) starts.removeFirst()
      if (starts.firstOrNull()?.first == start && compact.endsWith(phrase)) {
        yield(starts.first().second until cursor)
      }
    }
  }

  private fun isLatin(text: String) = text.all { it in 'a'..'z' || it in '0'..'9' }

  // Only interactive fallback may audition incomplete evidence. Strict matching stays unchanged.
  internal fun candidate(song: OnlineSong, label: String, context: String, seconds: Double): MusicMatch {
    val names = (listOf(song.title) + MusicFavoriteGroups.titles(song.title)).distinct()
    return names.map { name ->
      val target = song.copy(title = name)
      val strict = video(target, label, context, seconds)
      when {
        strict.accepted -> strict
        song.duration <= 0 && seconds in 45.0..540.0 &&
          video(target.copy(duration = seconds.toInt()), label, context, seconds).accepted ->
          MusicMatch(68, "preview-duration", true)
        strict.reason == "artist" && song.duration > 0 && seconds in 30.0..899.0 &&
          abs(song.duration - seconds) <= 4 && title(label) == title(name) &&
          title(context) == title(label).repeat(3) ->
          MusicMatch(64, "preview-artist", true)
        else -> strict
      }
    }.maxBy { it.score }
  }

  internal fun video(song: OnlineSong, label: String, context: String, seconds: Double): MusicMatch {
    if (song.duration <= 0 || context.length + label.length >= 512) return MusicMatch(0, "insufficient-evidence")
    val name = title(song.title)
    val text = norm(label)
    if (name.isBlank() || name !in text) return MusicMatch(0, "title")
    val original = canonical(song.title + " " + song.artist)
    val actual = canonical("$context $label")
    if (versions.any { it.containsMatchIn(actual) != it.containsMatchIn(original) }) return MusicMatch(55, "version")
    val raw = canonical(label)
    val wanted = artists(song.artist)
    val quoted = quotedTitle.findAll(raw).map { title(it.groupValues[1]) }.filter { name in it }.toList()
    if (quoted.isNotEmpty() && name !in quoted) return MusicMatch(15, "title-boundary")
    if (text != name && (name.length <= 3 || isLatin(name)) && spans(raw, name).none { span ->
        val suffix = titleSuffix.find(raw.substring(span.last + 1))?.groupValues?.get(1)
        suffix == null || suffix in decorations || wanted.any { it.startsWith(suffix) }
      }) return MusicMatch(15, "title-boundary")
    // A singer's name inside the song title isn't independent evidence of a performance.
    val metadata = canonical(context)
    val credits = if (wanted.none { it in name }) metadata else {
      val masked = StringBuilder(metadata)
      for (span in spans(metadata, name)) for (i in span) masked[i] = ' '
      masked.toString()
    }
    val all = norm(credits)
    if (wanted.isEmpty() || wanted.any { artist ->
        when {
          isLatin(artist) -> spans(credits, artist).none()
          artist == "鸣潮先约电台" -> "鸣潮" !in all
          else -> artist !in all
        }
      }) return MusicMatch(35, "artist")
    if (!seconds.isFinite() || seconds <= 10 || seconds >= 900) return MusicMatch(50, "duration-missing")
    val gap = if (song.duration > 0) abs(song.duration - seconds) else 0.0
    if (gap > maxOf(15.0, song.duration * .08).coerceAtMost(25.0)) return MusicMatch(60, "duration")
    val album = norm(song.album)
    val bonus = if (album.length > 1 && album in all) 4 else 0
    return MusicMatch(78 + (if (text == name) 6 else 0) + (if (song.duration > 0) (12 - gap.toInt()).coerceAtLeast(0) else 0) + bonus,
      "title+artists+version gap=${gap.toInt()}", true)
  }

  internal fun best(song: OnlineSong, candidates: List<OnlineSong>, trace: MusicPlaybackTrace?): OnlineSong? {
    val ranked = candidates.take(30).map { candidate ->
      val match = recording(song, candidate)
      trace?.match(candidate, match)
      candidate to match
    }.filter { it.second.accepted }.sortedByDescending { it.second.score }
    val winner = ranked.firstOrNull()?.first
    if (winner != null && ranked.drop(1).any { it.second.score == ranked.first().second.score && it.first.key != winner.key }) {
      trace?.record(MusicPlaybackStage.MATCH, MusicPlaybackOutcome.REJECTED, detail = "ambiguous")
      return null
    }
    if (winner != null) trace?.record(MusicPlaybackStage.MATCH, MusicPlaybackOutcome.OK, count = ranked.size,
      detail = "chosen=${MusicRedaction.id(winner.key)}", score = ranked.first().second.score)
    return winner
  }
}

internal fun MusicPlaybackTrace.match(song: OnlineSong, match: MusicMatch) {
  record(MusicPlaybackStage.MATCH, if (match.accepted) MusicPlaybackOutcome.OK else MusicPlaybackOutcome.REJECTED,
    detail = "${match.reason} id=${MusicRedaction.id(song.key)} ${song.duration}s ${song.title} · ${song.artist}", score = match.score)
}
