/* SPDX-License-Identifier: AGPL-3.0-or-later */
package app.infinity.mpvz.music

import java.text.Normalizer
import kotlinx.coroutines.*
import kotlin.coroutines.AbstractCoroutineContextElement
import kotlin.coroutines.CoroutineContext

internal object MusicAlternativeMatch {
  private fun norm(s:String)=Normalizer.normalize(s,Normalizer.Form.NFKC).lowercase(java.util.Locale.ROOT).replace(Regex("[\\s\\p{P}\\p{S}]"),"")
  fun matches(song:OnlineSong,title:String,context:String,seconds:Double):Boolean {
    val name=norm(song.title);val text=norm(title);val all=norm(context)
    if(name.isBlank()||!text.contains(name))return false
    val artists=song.artist.split(Regex("[、,&/＆]+|\\s+feat\\.?\\s+",RegexOption.IGNORE_CASE)).map(::norm).filter{it.isNotBlank()}
    if(artists.isEmpty()||artists.any{artist->val aliases=when(artist){norm("鸣潮先约电台")->listOf(artist,norm("鸣潮"));else->listOf(artist)};aliases.none{all.contains(it)}})return false
    for(marker in listOf("翻唱","cover","伴奏","纯音乐","remix","live","现场","串烧","解说","教学","鼓谱","乐谱","吉他谱","钢琴谱","简谱","扒谱","演奏","弹奏","人声分离","大声听","豪装录音棚","音响实录","音响试听","音箱试听","填词","改编","电贝斯","demo","reaction","ktv"))if(norm(marker) in all&&norm(marker) !in norm(song.title+song.artist))return false
    return seconds>10&&seconds<900&&(song.duration<=0||kotlin.math.abs(song.duration-seconds)<=maxOf(15.0,song.duration*0.08))
  }
  fun descriptionSegments(description:String,duration:Double):List<Triple<String,Double,Double>> {
    val pattern=Regex("^\\s*(?:[-*•]\\s*)?(\\d{1,2}:\\d{2}(?::\\d{2})?)\\s+(.+)$")
    val rows=description.lineSequence().mapNotNull{line->pattern.find(line)?.let{m->m.groupValues[2] to m.groupValues[1].split(':').fold(0.0){a,v->a*60+v.toDouble()}}}.toList()
    if(rows.size<2||rows.zipWithNext().any{it.first.second>=it.second.second}||rows.any{it.second<0||it.second>=duration})return emptyList()
    return rows.mapIndexedNotNull{i,row->val end=rows.getOrNull(i+1)?.second ?: duration;if(end>row.second)Triple(row.first,row.second,end)else null}
  }
  fun edl(url:String,start:Double,end:Double):String {
    require(start.isFinite()&&end.isFinite()&&start>=0&&end>start)
    require(url.startsWith("http://127.0.0.1:")&&!url.contains('\n')&&!url.contains('\r'))
    return "# mpv EDL v0\n!no_chapters\n%${url.toByteArray(Charsets.UTF_8).size}%$url,$start,${end-start}\n"
  }
}

private suspend fun prepareMusicAlternative(label:String,errors:MutableMap<String,String>,block:suspend()->ResolvedMusic?):ResolvedMusic?=try{
  withTimeoutOrNull(10_000){block()}.also{if(it==null)errors.putIfAbsent(label,"未找到可靠匹配或等待超时")}
}catch(e:CancellationException){throw e}catch(e:Exception){errors[label]=OnlineMusicRepository.safeMessage(e);null}

private class MusicAlternativePreparation(val bili:Deferred<ResolvedMusic?>,val mv:Deferred<ResolvedMusic?>,val errors:MutableMap<String,String>):AbstractCoroutineContextElement(Key){
  companion object Key:CoroutineContext.Key<MusicAlternativePreparation>
}

/** Keep prepared alternatives alive until the gateway confirms a working media connection. */
internal suspend fun <T> withMusicAlternativePreparation(bili:suspend()->ResolvedMusic?,mv:suspend()->ResolvedMusic?,block:suspend()->T):T=supervisorScope {
  val errors=java.util.concurrent.ConcurrentHashMap<String,String>()
  val warm=MusicAlternativePreparation(async{prepareMusicAlternative("B站",errors,bili)},async{prepareMusicAlternative("MV",errors,mv)},errors)
  try{withContext(warm){block()}}finally{warm.bili.cancel();warm.mv.cancel()}
}

/** Exactly one primary chain, with independent bounded preparation and ordered consumption. */
internal suspend fun orderedMusicFallback(
  primary:suspend()->ResolvedMusic,
  bili:suspend()->ResolvedMusic?,
  mv:suspend()->ResolvedMusic?,
):ResolvedMusic=supervisorScope {
  val warm=currentCoroutineContext()[MusicAlternativePreparation]
  val errors=warm?.errors?:java.util.concurrent.ConcurrentHashMap<String,String>()
  val b=async{if(warm!=null)bili() else prepareMusicAlternative("B站",errors,bili)}
  val m=async{if(warm!=null)mv() else prepareMusicAlternative("MV",errors,mv)}
  try {
    val first=try{withTimeoutOrNull(8_000){primary()}.also{if(it==null)errors["原曲"]="取流超时"}}catch(e:CancellationException){throw e}catch(e:Exception){errors["原曲"]=OnlineMusicRepository.safeMessage(e);null}
    first ?: b.await() ?: m.await() ?: throw java.io.IOException("未取得可播放内容。"+listOf("原曲","B站","MV").joinToString("；"){it+"："+(errors[it]?:"未找到可用内容")})
  }finally{b.cancel();m.cancel()}
}

internal suspend fun preparedBilibiliAlternative(fallback:suspend()->ResolvedMusic?):ResolvedMusic?=
  currentCoroutineContext()[MusicAlternativePreparation]?.bili?.await() ?: if(currentCoroutineContext()[MusicAlternativePreparation]==null)fallback() else null
internal suspend fun preparedMvAlternative(fallback:suspend()->ResolvedMusic?):ResolvedMusic?=
  currentCoroutineContext()[MusicAlternativePreparation]?.mv?.await() ?: if(currentCoroutineContext()[MusicAlternativePreparation]==null)fallback() else null
