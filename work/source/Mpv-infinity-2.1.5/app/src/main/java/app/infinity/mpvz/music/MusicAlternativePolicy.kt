/* SPDX-License-Identifier: AGPL-3.0-or-later */
package app.infinity.mpvz.music

internal object MusicAlternativeMatch {
  fun matches(song: OnlineSong, title: String, context: String, seconds: Double): Boolean =
    MusicRecordingMatch.video(song, title, context, seconds).accepted

  fun descriptionSegments(description:String,duration:Double):List<Triple<String,Double,Double>> {
    val pattern=Regex("^\\s*(?:[-*•]\\s*)?(\\d{1,2}:\\d{2}(?::\\d{2})?)\\s+(.+)$")
    if (!duration.isFinite() || description.length > 32768) return emptyList()
    val rows = mutableListOf<Pair<String, Double>>()
    for (line in description.lineSequence()) {
      val match = pattern.find(line) ?: continue
      val time = match.groupValues[1].split(':').map(String::toInt)
      if (time.drop(1).any { it >= 60 } || rows.size >= 500) return emptyList()
      val seconds = time.fold(0.0) { total, part -> total * 60 + part }
      if (seconds >= duration || seconds <= (rows.lastOrNull()?.second ?: -1.0)) return emptyList()
      rows += match.groupValues[2] to seconds
    }
    return rows.zipWithNext { row, next -> Triple(row.first, row.second, next.second) }
  }
  fun edl(url:String,start:Double,end:Double):String {
    require(start.isFinite()&&end.isFinite()&&start>=0&&end>start)
    require(url.startsWith("http://127.0.0.1:")&&!url.contains('\n')&&!url.contains('\r'))
    return "# mpv EDL v0\n!no_chapters\n%${url.toByteArray(Charsets.UTF_8).size}%$url,$start,${end-start}\n"
  }
}
