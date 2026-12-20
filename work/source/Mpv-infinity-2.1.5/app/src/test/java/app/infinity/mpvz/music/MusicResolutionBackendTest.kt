/* SPDX-License-Identifier: AGPL-3.0-or-later */
package app.infinity.mpvz.music

import kotlinx.coroutines.*
import org.junit.Assert.*
import org.junit.Test

class MusicResolutionBackendTest {
  private val song=OnlineSong("wy","1","song")
  private val source=MusicSource("source","source","1",digest="v1",platforms=mapOf("wy" to listOf("320k")))
  private fun MusicResolutionState.capture(options:MusicOptions=MusicOptions(), account:Long=1) = snapshot({options},{listOf(source)},{account})
  private fun cancelled(block:()->Unit) {
    try { block(); fail("Old context was accepted") } catch(_:CancellationException) { }
  }

  @Test fun sourceAccountAndQualityChangesRejectOldCacheAndLateResults() {
    val state=MusicResolutionState()
    val first=state.capture()
    val value=state.remember(song,first,ResolvedMusic(song,"https://example.invalid/one","source","320k",expiresAtMillis=Long.MAX_VALUE))
    assertEquals("v1",value.sourceDigest)
    assertEquals(value,state.cached(song,first))
    state.change()
    val second=state.capture(MusicOptions(quality="flac"),2)
    assertNull(state.cached(song,second))
    cancelled { state.remember(song,first,value) }
    cancelled { state.cached(song,first) }
    assertNull(state.cached(song,second))
    val replacement=state.remember(song,second,value.copy(url="https://example.invalid/two"))
    state.invalidate(value)
    assertEquals(replacement,state.cached(song,second))
  }

  @Test fun signedUrlUsesMonotonicTtlAndAnExplicitEarlierExpiry() {
    var clock=0L;var wall=1_000_000L
    val state=MusicResolutionState({clock},{wall});val snapshot=state.capture()
    state.remember(song,snapshot,ResolvedMusic(song,"https://example.invalid/one","source","320k",expiresAtMillis=Long.MAX_VALUE))
    clock=299_999;wall=1 // Clock correction must not extend the monotonic TTL.
    assertNotNull(state.cached(song,snapshot))
    clock=300_000;assertNull(state.cached(song,snapshot))
    state.remember(song,snapshot,ResolvedMusic(song,"https://example.invalid/two","source","320k",expiresAtMillis=wall+20_000))
    wall+=5_001;assertNull(state.cached(song,snapshot))
  }

  @Test fun configurationChangeCancelsActiveWorkAndStillRejectsNonCancellableLateCommit() = runBlocking {
    val state=MusicResolutionState();val snapshot=state.capture()
    val entered=CompletableDeferred<Unit>();var rejected=false
    val worker=launch {
      state.using(snapshot) {
        try { entered.complete(Unit);awaitCancellation() }
        finally {
          withContext(NonCancellable) {
            try { state.remember(song,snapshot,ResolvedMusic(song,"https://example.invalid/one","source","320k",expiresAtMillis=Long.MAX_VALUE)) }
            catch(_:CancellationException){rejected=true}
          }
        }
      }
    }
    entered.await();state.change();worker.join()
    assertTrue(worker.isCancelled);assertTrue(rejected)
  }

  @Test fun failedPublicationAlsoInvalidatesThePreviousContext() {
    val state=MusicResolutionState();val snapshot=state.capture()
    try { state.change { error("storage failure") } }catch(_:IllegalStateException){}
    cancelled { state.ensureCurrent(snapshot) }
  }

  @Test fun selectingANewSongCancelsOnlyPendingStartupAndRejectsLateOldRequests() = runBlocking {
    val requests=MusicPlaybackRequests();val a=requests.select("a")
    val entered=CompletableDeferred<Unit>()
    val worker=launch { requests.using(a) {entered.complete(Unit);awaitCancellation()} }
    entered.await();val b=requests.select("b");worker.join()
    assertTrue(worker.isCancelled);assertNull(requests.ticket(a.id,"a"))
    assertSame(b,requests.ticket(b.id,"b"));assertNull(requests.ticket(b.id,"a"))
    requests.cancelPending();assertNull(requests.ticket(b.id,"b"))
  }

  @Test fun automaticHttpReopenUsesRemainingBudgetButConnectedSeekGetsItsOwnConnectionBudget() {
    var clock=0L;val requests=MusicPlaybackRequests{clock};val ticket=requests.select("a")
    assertEquals(40_000L,requests.remaining(ticket,40_000))
    clock=15_000;assertEquals(25_000L,requests.remaining(ticket,40_000))
    clock=39_000;assertEquals(1_000L,requests.remaining(ticket,40_000))
    requests.connected(ticket);clock=80_000
    assertEquals(40_000L,requests.remaining(ticket,40_000))
    val next=requests.select("b");requests.remaining(next,40_000);clock+=40_001
    try { requests.remaining(next,40_000);fail("Expired startup restarted") }catch(_:java.io.IOException){}
  }

  @Test fun finishingStartupDoesNotRetainAJobThatWouldInterruptAnEstablishedStream() = runBlocking {
    val requests=MusicPlaybackRequests();val ticket=requests.select("a")
    requests.using(ticket) { requests.connected(ticket) }
    requests.select("b")
    currentCoroutineContext().ensureActive()
    assertTrue(currentCoroutineContext().job.isActive)
  }

  @Test fun opaqueScriptAndSongErrorsNeverBlockTheWholeRoute() {
    val backoff=MusicRouteBackoff{0};val route=MusicResolutionRoute("wy","source","v1","320k")
    backoff.failed(route,IllegalStateException("song unavailable"));assertTrue(backoff.available(route))
    backoff.failed(route,MusicResolutionException(MusicFailureKind.AUTH,"source auth failed"));assertTrue(backoff.available(route))
    assertNull(musicHttpFailure(404,null))
  }

  @Test fun networkBackoffGrowsAndOnlyOneRecoveryProbeCanRun() {
    var clock=0L;val backoff=MusicRouteBackoff{clock};val route=MusicResolutionRoute("wy","source","v1","320k")
    val failure=MusicResolutionException(MusicFailureKind.NETWORK,"network failed")
    backoff.failed(route,failure);assertFalse(backoff.available(route))
    clock=10_000;val first=backoff.acquire(route)!!
    assertNull(backoff.acquire(route))
    backoff.failed(route,failure);backoff.released(first)
    clock=29_999;assertFalse(backoff.available(route));clock=30_000
    val second=backoff.acquire(route)!!
    backoff.released(first);assertNull(backoff.acquire(route)) // An older finally cannot release this probe.
    backoff.released(second);assertNotNull(backoff.acquire(route))
    backoff.succeeded(route);assertTrue(backoff.available(route))
    assertTrue(backoff.available(route.copy(digest="v2")))
  }

  @Test fun manualRetryIsRateLimitedAndCannotBypassServerRateLimit() {
    var clock=0L;val backoff=MusicRouteBackoff{clock};val route=MusicResolutionRoute("wy","source","v1","320k")
    backoff.failed(route,MusicResolutionException(MusicFailureKind.TIMEOUT,"timeout"))
    assertNull(backoff.acquire(route,true));clock=10_000
    val permit=backoff.acquire(route,true)!!;backoff.released(permit)
    assertNull(backoff.acquire(route,true))
    backoff.failed(route,musicHttpFailure(429,"120")!!)
    clock=129_999;assertNull(backoff.acquire(route,true));clock=130_000
    assertNotNull(backoff.acquire(route,true))
    val serverRoute=route.copy(platform="tx")
    backoff.failed(serverRoute,musicHttpFailure(503,"120")!!)
    clock+=10_000;assertNull(backoff.acquire(serverRoute,true))
    assertEquals(600_000L,musicHttpFailure(429,"999999999")!!.retryAfterMillis)
    assertEquals(60_000L,musicHttpFailure(503,"Thu, 01 Jan 1970 00:01:00 GMT",0)!!.retryAfterMillis)
  }

  @Test fun nativeHttpEvidenceSurvivesJsWrappingButSuccessClearsIt() {
    val evidence=MusicHttpFailureEvidence()
    evidence.completed(musicHttpFailure(429,"60"))
    val wrapped=evidence.failure(IllegalStateException("opaque JS rejection"))
    assertEquals(MusicFailureKind.RATE_LIMIT,musicFailure(wrapped));assertEquals(60_000L,wrapped.retryAfterMillis)
    evidence.completed(null)
    assertEquals(MusicFailureKind.SCRIPT,musicFailure(evidence.failure(IllegalStateException("not found"))))
  }
}
