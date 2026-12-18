/* SPDX-License-Identifier: AGPL-3.0-or-later */
package app.infinity.mpvz.music

internal object MusicAlternativeMatch {
  fun matches(song: OnlineSong, title: String, context: String, seconds: Double): Boolean =
    MusicRecordingMatch.video(song, title, context, seconds).accepted

  fun descriptionSegments(description:String,duration:Double):List<Triple<String,Double,Double>> {
    val pattern=Regex("^\\s*(?:[-*•]\\s*)?(\\d{1,2}:\\d{2}(?::\\d{2})?)\\s+(.+)$")
    val rows=description.take(32768).lineSequence().take(500).mapNotNull{line->pattern.find(line)?.let{m->m.groupValues[2] to m.groupValues[1].split(':').fold(0.0){a,v->a*60+v.toDouble()}}}.toList()
    if(rows.size<2||rows.zipWithNext().any{it.first.second>=it.second.second}||rows.any{it.second<0||it.second>=duration})return emptyList()
    return rows.mapIndexedNotNull{i,row->val end=rows.getOrNull(i+1)?.second ?: duration;if(end>row.second)Triple(row.first,row.second,end)else null}
  }
  fun edl(url:String,start:Double,end:Double):String {
    require(start.isFinite()&&end.isFinite()&&start>=0&&end>start)
    require(url.startsWith("http://127.0.0.1:")&&!url.contains('\n')&&!url.contains('\r'))
    return "# mpv EDL v0\n!no_chapters\n%${url.toByteArray(Charsets.UTF_8).size}%$url,$start,${end-start}\n"
  }
}
