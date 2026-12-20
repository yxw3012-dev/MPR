/* SPDX-License-Identifier: AGPL-3.0-or-later */
package app.infinity.mpvz.music

import kotlinx.coroutines.*
import org.junit.Assert.*
import org.junit.Test

class MusicCandidateDiagnosticsTest {
  private val song=OnlineSong("tx","fixture","Example Song","Example Artist",duration=180)
  private fun media(source:String)=ResolvedMusic(song,"https://example.invalid/fixture",source,"test")
  private data class Event(val route:MusicCandidateRoute,val outcome:MusicCandidateOutcome,val kind:MusicFailureKind?)
  private class Recorder {
    private val entries=java.util.concurrent.CopyOnWriteArrayList<Event>()
    val observer=MusicCandidateObserver{route,outcome,kind->entries.add(Event(route,outcome,kind))}
    fun seen(route:MusicCandidateRoute,outcome:MusicCandidateOutcome,kind:MusicFailureKind?=null)=entries.contains(Event(route,outcome,kind))
    fun count(route:MusicCandidateRoute,outcome:MusicCandidateOutcome)=entries.count{it.route==route&&it.outcome==outcome}
  }
  @Test fun primaryWinsAndBackupCancellationIsRecorded()=runBlocking {
    val r=Recorder()
    val ready=List(2){CompletableDeferred<Unit>()}
    val result=orderedMusicFallback(
      primary={ready.forEach{it.await()};media("account.tx")},
      bili={ready[0].complete(Unit);awaitCancellation()},
      script={ready[1].complete(Unit);awaitCancellation()},observer=r.observer)
    assertEquals("account.tx",result.source)
    assertTrue(r.seen(MusicCandidateRoute.PRIMARY,MusicCandidateOutcome.HIT))
    assertTrue(r.seen(MusicCandidateRoute.PRIMARY,MusicCandidateOutcome.SELECTED))
    for(route in listOf(MusicCandidateRoute.BILIBILI,MusicCandidateRoute.SCRIPT)){
      assertTrue(r.seen(route,MusicCandidateOutcome.START))
      assertTrue(r.seen(route,MusicCandidateOutcome.CANCELLED))
    }
  }
  @Test fun candidateOrderAndConnectionRejectionConsumeOtherPreparedRouteExactlyOnce()=runBlocking {
    val r=Recorder();var biliCalls=0;var scriptCalls=0
    withMusicAlternativePreparation(
      bili={biliCalls++;media("bilibili")},script={scriptCalls++;media("fixture-script.wy")},observer=r.observer){
      val original=orderedMusicFallback(primary={media("account.tx")},
        bili={preparedBilibiliAlternative{error("duplicate")}},script={preparedScriptAlternative{error("duplicate")}})
      assertEquals("account.tx",original.source)
      recordMusicCandidateConnectionFailure(original,MusicFailureKind.NETWORK)
      val bili=orderedMusicFallback(primary={error("must skip")},
        bili={preparedBilibiliAlternative{error("duplicate")}},script={preparedScriptAlternative{error("duplicate")}},skipPrimary=true)
      assertEquals("bilibili",bili.source)
      recordMusicCandidateConnectionFailure(bili,MusicFailureKind.UNAVAILABLE)
      val script=orderedMusicFallback(primary={error("must skip")},bili={error("must skip")},
        script={preparedScriptAlternative{error("duplicate")}},skipPrimary=true,skipBili=true)
      assertEquals("fixture-script.wy",script.source)
      recordMusicCandidateConnectionFailure(script,MusicFailureKind.AUTH)
      try {
        orderedMusicFallback(primary={error("must skip")},bili={error("must skip")},script={null},skipPrimary=true,skipBili=true)
        fail("No more candidates")
      }catch(e:MusicResolutionException){assertEquals(MusicFailureKind.NETWORK,e.kind);assertTrue(e.message!!.contains("SCRIPT=AUTH"))}
    }
    assertEquals(1,biliCalls);assertEquals(1,scriptCalls)
    assertEquals(1,r.count(MusicCandidateRoute.BILIBILI,MusicCandidateOutcome.START))
    assertEquals(1,r.count(MusicCandidateRoute.SCRIPT,MusicCandidateOutcome.START))
    assertTrue(r.seen(MusicCandidateRoute.PRIMARY,MusicCandidateOutcome.SKIPPED))
  }
  @Test fun earlierPrimaryResolutionFailureSurvivesLaterConnectionRejection()=runBlocking {
    val r=Recorder()
    withMusicAlternativePreparation(bili={media("bilibili")},script={null},observer=r.observer){
      val initial=orderedMusicFallback(primary={throw MusicResolutionException(MusicFailureKind.TIMEOUT,"fixture timeout")},
        bili={preparedBilibiliAlternative{error("duplicate")}},script={preparedScriptAlternative{error("duplicate")}})
      assertEquals("bilibili",initial.source)
      recordMusicCandidateConnectionFailure(initial,MusicFailureKind.NETWORK)
      try{
        orderedMusicFallback(primary={error("must skip")},bili={error("must skip")},
          script={preparedScriptAlternative{error("duplicate")}},skipPrimary=true,skipBili=true)
        fail("All failed")
      }catch(e:MusicResolutionException){
        assertEquals(MusicFailureKind.TIMEOUT,e.kind)
        assertTrue(e.message!!.contains("BILIBILI=NETWORK"))
      }
    }
  }
  @Test fun nullTimeoutAndTypedErrorStayDistinctWithoutRawExceptionMessages()=runBlocking {
    val r=Recorder()
    try {
      orderedMusicFallback(primary={awaitCancellation()},bili={null},
        script={throw MusicResolutionException(MusicFailureKind.RATE_LIMIT,"private fixture detail")},
        observer=r.observer,timeouts=MusicCandidateTimeouts(30,500))
      fail("All unavailable")
    }catch(e:MusicResolutionException){
      assertEquals(MusicFailureKind.TIMEOUT,e.kind)
      assertTrue(e.message!!.contains("BILIBILI=NO_ROUTE"))
      assertTrue(e.message!!.contains("SCRIPT=RATE_LIMIT"))
      assertFalse(e.message!!.contains("private fixture detail"))
    }
    assertTrue(r.seen(MusicCandidateRoute.PRIMARY,MusicCandidateOutcome.TIMEOUT,MusicFailureKind.TIMEOUT))
    assertTrue(r.seen(MusicCandidateRoute.BILIBILI,MusicCandidateOutcome.MISS,MusicFailureKind.UNAVAILABLE))
    assertTrue(r.seen(MusicCandidateRoute.SCRIPT,MusicCandidateOutcome.ERROR,MusicFailureKind.RATE_LIMIT))
  }
  @Test fun externalCancellationIsNotAnUnavailableCandidateOrAggregateFailure()=runBlocking {
    val r=Recorder();val started=List(3){CompletableDeferred<Unit>()}
    val task=launch {
      orderedMusicFallback(primary={started[0].complete(Unit);awaitCancellation()},
        bili={started[1].complete(Unit);awaitCancellation()},script={started[2].complete(Unit);awaitCancellation()},observer=r.observer)
    }
    started.forEach{it.await()};task.cancelAndJoin()
    for(route in MusicCandidateRoute.entries){
      assertTrue(r.seen(route,MusicCandidateOutcome.CANCELLED))
      assertFalse(r.seen(route,MusicCandidateOutcome.MISS,MusicFailureKind.UNAVAILABLE))
      assertFalse(r.seen(route,MusicCandidateOutcome.SELECTED))
    }
  }
  @Test fun nestedRouteTimeoutFallsThroughButDoesNotCancelSiblingCandidates()=runBlocking {
    val r=Recorder()
    val result=orderedMusicFallback(primary={withTimeout(20){awaitCancellation()}},
      bili={media("bilibili")},script={null},observer=r.observer)
    assertEquals("bilibili",result.source)
    assertTrue(r.seen(MusicCandidateRoute.PRIMARY,MusicCandidateOutcome.TIMEOUT,MusicFailureKind.TIMEOUT))
  }
  @Test fun fixedSourceAndExplicitMediaBypassSpeculativeAlternatives() {
    assertTrue(musicAlternativesAllowed(song,true,""))
    assertFalse(musicAlternativesAllowed(song,true,"fixture-source"))
    assertFalse(musicAlternativesAllowed(song,false,""))
    assertFalse(musicAlternativesAllowed(song.copy(platform="bili"),true,""))
    assertFalse(musicAlternativesAllowed(song.copy(kind="mv"),true,""))
  }
  @Test fun strictCandidateRetryDoesNotRepeatOrRelaxMatching()=runBlocking {
    val attempts=MusicStrictCandidateAttempts<String>()
    assertNull(attempts.resolve("first"){throw MusicResolutionException(MusicFailureKind.UNAVAILABLE,"not playable")})
    assertNull(attempts.resolve("first"){error("duplicate")})
    assertEquals("bilibili",attempts.resolve("second"){media("bilibili")}?.source)
    try {
      attempts.resolve("rate-limited"){throw MusicResolutionException(MusicFailureKind.RATE_LIMIT,"rate limited")}
      fail("Rate limits must stop candidate retry")
    }catch(e:MusicResolutionException){assertEquals(MusicFailureKind.RATE_LIMIT,e.kind)}
    try {
      attempts.resolve("opaque"){error("unknown platform error")}
      fail("Opaque service failures must not trigger more requests")
    }catch(e:IllegalStateException){assertEquals(MusicFailureKind.SCRIPT,musicFailure(e))}
  }
}
