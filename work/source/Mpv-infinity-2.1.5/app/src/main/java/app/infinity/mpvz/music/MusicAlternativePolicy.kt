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

internal enum class MusicCandidateRoute { PRIMARY, BILIBILI, MV }
internal enum class MusicCandidateOutcome { START, MISS, TIMEOUT, ERROR, CANCELLED, SKIPPED, HIT, SELECTED, USED, REJECTED }
internal fun musicCandidateRoute(source:String)=when {
  source=="bilibili"->MusicCandidateRoute.BILIBILI
  source.startsWith("mv.")->MusicCandidateRoute.MV
  else->MusicCandidateRoute.PRIMARY
}
internal fun interface MusicCandidateObserver {
  fun record(route:MusicCandidateRoute,outcome:MusicCandidateOutcome,kind:MusicFailureKind?)
}
private fun MusicCandidateObserver?.event(route:MusicCandidateRoute,outcome:MusicCandidateOutcome,kind:MusicFailureKind?=null) =
  this?.record(route,outcome,kind)

internal data class MusicCandidateTimeouts(val primary:Long=8_000,val alternative:Long=10_000)
private data class CandidateResult(val value:ResolvedMusic?,val kind:MusicFailureKind=MusicFailureKind.UNAVAILABLE)

/** A null result is evidence of a miss, not a timeout. External cancellation must escape. */
private suspend fun attemptMusicCandidate(
  route:MusicCandidateRoute, timeout:Long, observer:MusicCandidateObserver?, block:suspend()->ResolvedMusic?
):CandidateResult {
  observer.event(route,MusicCandidateOutcome.START)
  return try {
    val result=withTimeoutOrNull(timeout){ CandidateResult(block()) }
    currentCoroutineContext().ensureActive()
    when {
      result==null -> CandidateResult(null,MusicFailureKind.TIMEOUT).also{observer.event(route,MusicCandidateOutcome.TIMEOUT,it.kind)}
      result.value==null -> result.also{observer.event(route,MusicCandidateOutcome.MISS,it.kind)}
      else -> result.also{observer.event(route,MusicCandidateOutcome.HIT)}
    }
  }catch(e:TimeoutCancellationException){
    if(!currentCoroutineContext().isActive){observer.event(route,MusicCandidateOutcome.CANCELLED);throw e}
    CandidateResult(null,MusicFailureKind.TIMEOUT).also{observer.event(route,MusicCandidateOutcome.TIMEOUT,it.kind)}
  }catch(e:CancellationException){
    observer.event(route,MusicCandidateOutcome.CANCELLED);throw e
  }catch(e:Exception){
    if(!currentCoroutineContext().isActive){observer.event(route,MusicCandidateOutcome.CANCELLED);currentCoroutineContext().ensureActive()}
    val kind=musicFailure(e)
    observer.event(route,if(kind==MusicFailureKind.TIMEOUT)MusicCandidateOutcome.TIMEOUT else MusicCandidateOutcome.ERROR,kind)
    CandidateResult(null,kind)
  }
}

private class MusicAlternativePreparation(
  val bili:Deferred<CandidateResult>, val mv:Deferred<CandidateResult>, val observer:MusicCandidateObserver?,
):AbstractCoroutineContextElement(Key){
  companion object Key:CoroutineContext.Key<MusicAlternativePreparation>
  private val connectionFailures=java.util.concurrent.ConcurrentHashMap<MusicCandidateRoute,MusicFailureKind>()
  private val resolutionFailures=java.util.concurrent.ConcurrentHashMap<MusicCandidateRoute,MusicFailureKind>()
  fun rejected(route:MusicCandidateRoute,kind:MusicFailureKind){connectionFailures[route]=kind}
  fun failedResolution(route:MusicCandidateRoute,kind:MusicFailureKind) {
    if(kind!=MusicFailureKind.UNAVAILABLE)resolutionFailures[route]=kind
  }
  fun previousFailure(route:MusicCandidateRoute)=connectionFailures[route]?.takeUnless{it==MusicFailureKind.UNAVAILABLE}?:resolutionFailures[route]?:connectionFailures[route]
}

/** Keep prepared alternatives alive until the gateway confirms a working media connection. */
internal suspend fun <T> withMusicAlternativePreparation(
  bili:suspend()->ResolvedMusic?,mv:suspend()->ResolvedMusic?,observer:MusicCandidateObserver?=null,
  timeouts:MusicCandidateTimeouts=MusicCandidateTimeouts(),block:suspend()->T
):T=supervisorScope {
  val warm=MusicAlternativePreparation(
    async(start=CoroutineStart.UNDISPATCHED){attemptMusicCandidate(MusicCandidateRoute.BILIBILI,timeouts.alternative,observer,bili)},
    async(start=CoroutineStart.UNDISPATCHED){attemptMusicCandidate(MusicCandidateRoute.MV,timeouts.alternative,observer,mv)},observer)
  try{withContext(warm){block()}}finally{warm.bili.cancel();warm.mv.cancel()}
}

internal suspend fun recordMusicCandidateConnectionFailure(resolved:ResolvedMusic,kind:MusicFailureKind) {
  currentCoroutineContext()[MusicAlternativePreparation]?.rejected(musicCandidateRoute(resolved.source),kind)
}

/** One primary chain, bounded preparation, ordered consumption. A prepared but rejected
 * link is never treated as a new match; a transport failure survives later exclusion. */
internal suspend fun orderedMusicFallback(
  primary:suspend()->ResolvedMusic,
  bili:suspend()->ResolvedMusic?,
  mv:suspend()->ResolvedMusic?,
  observer:MusicCandidateObserver?=null,
  skipPrimary:Boolean=false,skipBili:Boolean=false,skipMv:Boolean=false,
  timeouts:MusicCandidateTimeouts=MusicCandidateTimeouts(),
):ResolvedMusic=supervisorScope {
  val warm=currentCoroutineContext()[MusicAlternativePreparation]
  val events=observer?:warm?.observer
  fun skipped(route:MusicCandidateRoute):CandidateResult {
    events.event(route,MusicCandidateOutcome.SKIPPED)
    return CandidateResult(null,warm?.previousFailure(route)?:MusicFailureKind.UNAVAILABLE)
  }
  suspend fun candidate(route:MusicCandidateRoute,preparation:Deferred<CandidateResult>?,skip:Boolean,block:suspend()->ResolvedMusic?):CandidateResult {
    if(skip)return skipped(route)
    if(preparation==null)return attemptMusicCandidate(route,timeouts.alternative,events,block)
    val prepared=preparation.await()
    if(prepared.value==null)return prepared
    // The repository applies exclusions and failed-link quarantine after preparation.
    val selected=block()
    currentCoroutineContext().ensureActive()
    return if(selected!=null)CandidateResult(selected) else skipped(route)
  }
  val b=async(start=CoroutineStart.UNDISPATCHED){candidate(MusicCandidateRoute.BILIBILI,warm?.bili,skipBili,bili)}
  val m=async(start=CoroutineStart.UNDISPATCHED){candidate(MusicCandidateRoute.MV,warm?.mv,skipMv,mv)}
  fun select(result:CandidateResult,route:MusicCandidateRoute):ResolvedMusic? =
    result.value?.also{events.event(route,MusicCandidateOutcome.SELECTED)}
  try {
    val first=if(skipPrimary)skipped(MusicCandidateRoute.PRIMARY) else attemptMusicCandidate(MusicCandidateRoute.PRIMARY,timeouts.primary,events,primary)
    currentCoroutineContext().ensureActive()
    if(!skipPrimary&&first.value==null)warm?.failedResolution(MusicCandidateRoute.PRIMARY,first.kind)
    select(first,MusicCandidateRoute.PRIMARY)?.let{return@supervisorScope it}
    val second=b.await()
    currentCoroutineContext().ensureActive()
    select(second,MusicCandidateRoute.BILIBILI)?.let{return@supervisorScope it}
    val third=m.await()
    currentCoroutineContext().ensureActive()
    select(third,MusicCandidateRoute.MV)?.let{return@supervisorScope it}
    val kinds=MusicCandidateRoute.entries.zip(listOf(first,second,third)).map{(route,result)->
      if(result.kind==MusicFailureKind.UNAVAILABLE)warm?.previousFailure(route)?:result.kind else result.kind
    }
    // Keep actual route outcomes separate. Prefer the earliest meaningful failure over misses.
    val kind=kinds.firstOrNull{it!=MusicFailureKind.UNAVAILABLE}?:MusicFailureKind.UNAVAILABLE
    throw MusicResolutionException(kind,"未取得可播放内容："+MusicCandidateRoute.entries.zip(kinds).joinToString("；"){(route,failure)->"${route.name}=${failure.name}"})
  }finally{b.cancel();m.cancel()}
}

internal suspend fun preparedBilibiliAlternative(fallback:suspend()->ResolvedMusic?):ResolvedMusic? {
  val warm=currentCoroutineContext()[MusicAlternativePreparation] ?: return fallback()
  return warm.bili.await().value
}
internal suspend fun preparedMvAlternative(fallback:suspend()->ResolvedMusic?):ResolvedMusic? {
  val warm=currentCoroutineContext()[MusicAlternativePreparation] ?: return fallback()
  return warm.mv.await().value
}

internal fun musicAlternativesAllowed(song:OnlineSong,playback:Boolean,lockedSource:String):Boolean =
  playback&&song.kind!="mv"&&song.platform!="bili"&&lockedSource.isBlank()

/** Retry only other already-strict matches; never retry rate limits, auth or transport failures. */
internal class MusicStrictCandidateAttempts<K> {
  private val tried=mutableSetOf<K>()
  private var failure:Exception?=null
  suspend fun resolve(key:K,block:suspend()->ResolvedMusic):ResolvedMusic? {
    if(!tried.add(key))return null
    return try {
      block().also{currentCoroutineContext().ensureActive()}
    }catch(e:CancellationException){throw e}
    catch(e:Exception){
      currentCoroutineContext().ensureActive()
      if(musicFailure(e)!=MusicFailureKind.UNAVAILABLE)throw e
      if(failure==null)failure=e
      null
    }
  }
  fun requireNoFailure(){failure?.let{throw it}}
}

internal fun musicLinkedMvMatches(song:OnlineSong,expectedId:String,candidate:OnlineSong):Boolean =
  candidate.kind=="mv"&&candidate.id==expectedId&&
    MusicAlternativeMatch.matches(song,candidate.title,candidate.title+" "+candidate.artist,candidate.duration.toDouble())
