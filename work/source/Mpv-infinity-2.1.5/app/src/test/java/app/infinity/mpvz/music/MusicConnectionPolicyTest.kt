/* SPDX-License-Identifier: AGPL-3.0-or-later */
package app.infinity.mpvz.music

import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.Assert.*
import org.junit.Test

class MusicConnectionPolicyTest {
  @Test fun errorDocumentsAreNotAcceptedAsAudio() {
    for(type in listOf("application/json;charset=UTF-8","TEXT/HTML; charset=utf-8","application/problem+json","text/xml"))assertTrue(musicAudioResponseIsError(type))
    for(type in listOf(null,"audio/mpeg","audio/flac","application/octet-stream","text/plain"))assertFalse(musicAudioResponseIsError(type))
  }

  @Test fun multipleCandidatesShareOneBoundAndDuplicatesNeverConsumeIt() {
    val policy = MusicConnectionPolicy(MusicOptions())
    repeat(6) {
      assertTrue(policy.admit("url-$it"))
      assertFalse(policy.admit("url-$it"))
    }
    assertEquals(MusicFailureKind.BUDGET, assertThrows(MusicResolutionException::class.java) {
      policy.admit("extra")
    }.kind)
  }

  @Test fun disabledSwitchingAndAttemptLimitStopWithoutUnusedResolution() {
    assertEquals(1, MusicConnectionPolicy(MusicOptions(autoSwitch = false)).maxAttempts)
    assertEquals(2, MusicConnectionPolicy(MusicOptions(attempts = 2)).maxAttempts)
    assertEquals(5, MusicConnectionPolicy(MusicOptions(attempts = 99)).maxAttempts)
    assertEquals(1, MusicConnectionPolicy(MusicOptions(attempts = 0)).maxAttempts)
  }

  @Test fun expiredCachedLinkRefreshesOnceEvenWithOneConfiguredRoute() = runBlocking {
    val song = OnlineSong("tx", "one", "One")
    val key = MusicResolutionRoute("tx", "account.tx", "1", "320k")
    val fresh = MusicRoute(MusicProvider.ACCOUNT, key, 100, "authorized")
    val cache = fresh.copy(provider = MusicProvider.CACHE)
    val tried = mutableListOf<String>()
    val health = MusicResolutionHealth()
    val backoff = MusicRouteBackoff()
    val scheduler = MusicSourceScheduler(health, backoff, MusicUpstreams())
    val trace = MusicPlaybackTrace()
    val result = scheduler.select(listOf(cache, fresh), MusicOptions(attempts = 1), trace, true,
      resolve = { route, _, offer ->
        val url = if (route.provider == MusicProvider.CACHE) "old" else "new"
        offer.offer(ResolvedMusic(song, url, route.source, route.quality))
      },
      open = { value, _ ->
        tried += value.url
        if (value.url == "old") throw musicHttpError(403)
        value.url
      })
    assertEquals(listOf("old", "new"), tried)
    assertEquals("new", result.media)
    assertEquals(1, trace.report(MusicResult.READY).indexed().retries)
    assertTrue(backoff.available(key))
    assertEquals(MusicRate(1, 1), health.snapshot("tx", "account.tx").resolve)
    assertEquals(MusicRate(1, 2), health.snapshot("tx", "account.tx").media)
  }

  @Test fun brokenConnectionsContinueWithinTheRouteBudget() = runBlocking {
    val song = OnlineSong("wy", "id", "song")
    val routes = listOf("account.wy", "bilibili", "fixture-script").map {
      MusicRoute(MusicProvider.SCRIPT, MusicResolutionRoute("wy", it, "1", "320k"), 100, "case")
    }
    for (status in listOf(302, 403, 404, 410, 429, 500, 502, 503, 504)) {
      val scheduler = MusicSourceScheduler(MusicResolutionHealth(), MusicRouteBackoff(), MusicUpstreams())
      val trace = MusicPlaybackTrace()
      var opened = 0
      val failure = runCatching {
        scheduler.select(routes, MusicOptions(attempts = 2), trace, true, resolve = { route, _, offer ->
          offer.offer(ResolvedMusic(song, route.source, route.source, route.quality))
        }, open = { _, _ -> opened++; throw musicHttpError(status) })
      }.exceptionOrNull()
      assertEquals(status, (failure as MusicResolutionException).httpStatus)
      assertEquals(2, opened)
      assertEquals(1, trace.report(MusicResult.FAILED).indexed().retries)
    }
  }

  @Test fun fixedScriptCannotFallThroughToAnotherScriptOrSuppressAccount() {
    val sources = listOf("a", "b").map {
      MusicSource(it, it, "1", platforms = mapOf("wy" to listOf("320k", "128k"), "tx" to listOf("320k")))
    }
    val options = MusicOptions(lockedSource = "a")
    val snapshot = MusicResolutionSnapshot(1, options, sources, 1)
    val plan = MusicSourcePlan(MusicResolutionHealth(), MusicUpstreams(), allowBili = true)
    val song = OnlineSong("wy", "1", "song")
    val routes = plan.routes(song, snapshot, setOf("wy"), true, null)
    assertEquals(listOf("account.wy", "a", "a"), routes.map { it.source })
    assertEquals(listOf("320k", "128k"), routes.filter { it.provider == MusicProvider.SCRIPT }.map { it.quality })
    val missing = snapshot.copy(sources = sources.drop(1))
    assertEquals(listOf("account.wy"), plan.routes(song, missing, setOf("wy"), true, null).map { it.source })
    val scriptsOnly = options.copy(playbackFamilies = MusicPlaybackFamilies(official = false))
    assertTrue(plan.routes(song, missing.copy(options = scriptsOnly), setOf("wy"), true, null).isEmpty())
    val pinned = plan.routes(song, snapshot.copy(options = scriptsOnly), setOf("wy"), true, null)
    assertEquals(listOf("a", "a"), pinned.map { it.source })
    assertEquals(listOf("320k", "128k"), pinned.map { it.quality })
  }

  @Test fun failedLinkQuarantineExpiresAndHasBoundedStorage() {
    var clock = 10L
    val links = MusicFailedLinks { clock }
    links.failed("old")
    assertTrue(links.blocked("old"))
    assertFalse(links.blocked("other"))
    clock += 30_000
    assertFalse(links.blocked("old"))
    repeat(65) { links.failed("link-$it") }
    assertFalse(links.blocked("link-0"))
    assertTrue(links.blocked("link-64"))
  }

  @Test fun backgroundWorkLeavesAPlaybackSlotAndCancellationReleasesIt() = runBlocking {
    withTimeout(3_000) {
      val gate = MusicRuntimeGate()
      val release = CompletableDeferred<Unit>()
      val started = List(2) { CompletableDeferred<Unit>() }
      val workers = started.map { ready -> launch(start = CoroutineStart.UNDISPATCHED) {
        gate.withSlot(false) { ready.complete(Unit); release.await() }
      } }
      started.forEach { it.await() }
      val waiting = CompletableDeferred<Unit>()
      val third = launch(start = CoroutineStart.UNDISPATCHED) {
        gate.withSlot(false) { waiting.complete(Unit) }
      }
      assertFalse(waiting.isCompleted)
      val playbackReady = CompletableDeferred<Unit>()
      val playback = launch(start = CoroutineStart.UNDISPATCHED) {
        gate.withSlot(true) { playbackReady.complete(Unit); release.await() }
      }
      playbackReady.await()
      assertFalse(waiting.isCompleted)
      third.cancelAndJoin()
      playback.cancelAndJoin()
      release.complete(Unit)
      workers.forEach { it.join() }
      // A cancelled waiter must not consume background or total permits.
      gate.withSlot(false) { gate.withSlot(false) { gate.withSlot(true) { } } }
    }
  }
}
