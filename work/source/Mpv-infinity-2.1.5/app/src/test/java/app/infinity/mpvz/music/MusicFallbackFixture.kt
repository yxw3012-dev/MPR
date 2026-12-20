/* SPDX-License-Identifier: AGPL-3.0-or-later */
package app.infinity.mpvz.music

import kotlinx.coroutines.*
import kotlin.coroutines.AbstractCoroutineContextElement
import kotlin.coroutines.CoroutineContext

internal enum class MusicCandidateRoute { PRIMARY, BILIBILI, SCRIPT }
internal enum class MusicCandidateOutcome { START, MISS, TIMEOUT, ERROR, CANCELLED, SKIPPED, HIT, SELECTED, USED, REJECTED }
internal fun musicCandidateRoute(source:String)=when {
  source=="bilibili"->MusicCandidateRoute.BILIBILI
  source.startsWith("fixture-script.")->MusicCandidateRoute.SCRIPT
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
  val bili:Deferred<CandidateResult>, val script:Deferred<CandidateResult>, val observer:MusicCandidateObserver?,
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
  bili:suspend()->ResolvedMusic?,script:suspend()->ResolvedMusic?,observer:MusicCandidateObserver?=null,
  timeouts:MusicCandidateTimeouts=MusicCandidateTimeouts(),block:suspend()->T
):T=supervisorScope {
  val warm=MusicAlternativePreparation(
    async(start=CoroutineStart.UNDISPATCHED){attemptMusicCandidate(MusicCandidateRoute.BILIBILI,timeouts.alternative,observer,bili)},
    async(start=CoroutineStart.UNDISPATCHED){attemptMusicCandidate(MusicCandidateRoute.SCRIPT,timeouts.alternative,observer,script)},observer)
  try{withContext(warm){block()}}finally{warm.bili.cancel();warm.script.cancel()}
}

internal suspend fun recordMusicCandidateConnectionFailure(resolved:ResolvedMusic,kind:MusicFailureKind) {
  currentCoroutineContext()[MusicAlternativePreparation]?.rejected(musicCandidateRoute(resolved.source),kind)
}

/** One primary chain, bounded preparation, ordered consumption. A prepared but rejected
 * link is never treated as a new match; a transport failure survives later exclusion. */
internal suspend fun orderedMusicFallback(
  primary:suspend()->ResolvedMusic,
  bili:suspend()->ResolvedMusic?,
  script:suspend()->ResolvedMusic?,
  observer:MusicCandidateObserver?=null,
  skipPrimary:Boolean=false,skipBili:Boolean=false,skipScript:Boolean=false,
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
  val m=async(start=CoroutineStart.UNDISPATCHED){candidate(MusicCandidateRoute.SCRIPT,warm?.script,skipScript,script)}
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
    select(third,MusicCandidateRoute.SCRIPT)?.let{return@supervisorScope it}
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
internal suspend fun preparedScriptAlternative(fallback:suspend()->ResolvedMusic?):ResolvedMusic? {
  val warm=currentCoroutineContext()[MusicAlternativePreparation] ?: return fallback()
  return warm.script.await().value
}

internal fun musicAlternativesAllowed(song:OnlineSong,playback:Boolean,lockedSource:String):Boolean =
  playback&&song.kind=="song"&&song.platform!="bili"&&lockedSource.isBlank()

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
