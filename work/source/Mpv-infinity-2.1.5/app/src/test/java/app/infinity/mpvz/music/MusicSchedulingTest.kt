/* SPDX-License-Identifier: AGPL-3.0-or-later */
package app.infinity.mpvz.music

import java.util.concurrent.atomic.AtomicInteger
import kotlinx.coroutines.*
import org.junit.Assert.*
import org.junit.Test

class MusicSchedulingTest {
  private val song = OnlineSong("wy", "test", "海边灯塔", "原唱", "专辑", duration = 185)
  private val scripts = listOf("one", "two", "three").map {
    MusicSource(it, it, "1", platforms = mapOf("wy" to listOf("320k", "128k")), digest = it)
  }
  private fun plan(upstreams: MusicUpstreams, options: MusicOptions = MusicOptions(playbackFamilies = MusicPlaybackFamilies(bili = true))): List<MusicRoute> {
    return MusicSourcePlan(MusicResolutionHealth(), upstreams, allowBili = true)
      .routes(song, MusicResolutionSnapshot(1, options, scripts, 1), emptySet(), true, null)
  }

  // The production run uses ConcurrentHashMap.newKeySet(), unlike select's nullable-friendly default.
  private fun sessionMisses(trace: MusicPlaybackTrace, options: MusicOptions) =
    MusicPlaybackRun(trace).catalogMisses(song, MusicResolutionSnapshot(1, options, scripts, 1))

  @Test fun realSessionStartsAnAccountWithoutACatalog() = runBlocking {
    val health = MusicResolutionHealth()
    val upstreams = MusicUpstreams()
    val trace = MusicPlaybackTrace()
    val options = MusicOptions()
    val account = MusicSourcePlan(health, upstreams)
      .routes(song, MusicResolutionSnapshot(1, options, emptyList(), 1), setOf(song.platform), true, trace).single()
    val selected = MusicSourceScheduler(health, MusicRouteBackoff(), upstreams).select(
      listOf(account), options, trace, true, rejectedCatalogs = sessionMisses(trace, options),
      resolve = { route, _, offer -> offer.offer(ResolvedMusic(song, "fixture", route.source, route.quality)) },
      open = { _, _ -> "opened" })
    assertEquals(MusicProvider.ACCOUNT, selected.route.provider)
    assertEquals("opened", selected.media)
  }

  @Test fun realSessionReservesAnIndependentDirectScript() = runBlocking {
    val upstreams = MusicUpstreams()
    val direct = plan(upstreams).filter { it.provider == MusicProvider.SCRIPT }
    val first = direct.first()
    val cross = first.copy(needsCatalog = true, key = first.key.copy(platform = "tx"))
    val other = direct.first { it.group != first.group }
    val trace = MusicPlaybackTrace()
    val options = MusicOptions(attempts = 2)
    val opened = mutableListOf<String>()
    // Isolate the reservation scan from the pending-route diagnostics in finally.
    val selected = MusicSourceScheduler(MusicResolutionHealth(), MusicRouteBackoff(), upstreams).select(
      listOf(cross, other), options, null, true, rejectedCatalogs = sessionMisses(trace, options),
      resolve = { route, _, offer ->
        repeat(if (route == cross) 6 else 1) { index ->
          offer.offer(ResolvedMusic(song, "fixture-${route.source}-$index", route.source, route.quality))
        }
      }, open = { value, _ ->
        opened += value.source
        if (value.source == cross.source) throw musicHttpError(502)
        "opened"
      })
    assertEquals(other, selected.route)
    assertEquals(List(5) { cross.source } + other.source, opened)
  }

  @Test fun realSessionPreservesTheOriginalFailureWithDirectRoutesPending() = runBlocking {
    val upstreams = MusicUpstreams()
    val direct = plan(upstreams).first { it.provider == MusicProvider.SCRIPT }
    val cross = direct.copy(needsCatalog = true, key = direct.key.copy(platform = "tx"))
    val trace = MusicPlaybackTrace()
    val options = MusicOptions(attempts = 1)
    val failure = MusicResolutionException(MusicFailureKind.NOT_FOUND, "fixture")
    // With one attempt there is no reservation scan. Only cleanup inspects the pending direct route.
    val error = runCatching {
      MusicSourceScheduler(MusicResolutionHealth(), MusicRouteBackoff(), upstreams).select<Unit>(
        listOf(cross, direct), options, trace, true, rejectedCatalogs = sessionMisses(trace, options),
        resolve = { _, _, _ -> throw failure }, open = { _, _ -> error("unexpected media") })
    }.exceptionOrNull()
    if (error !is MusicResolutionException) throw error ?: AssertionError("expected resolution failure")
    assertSame(failure, error)
    assertEquals(listOf(MusicRouteDecisionCount(MusicProvider.SCRIPT, MusicRouteDecision.ROUTE_LIMIT, 1)),
      trace.report(MusicResult.FAILED).routesNotStarted)
  }

  @Test fun noRouteReportsTheActualPlannerGatesWithoutTryingAnything() = runBlocking {
    val settings = MusicOptions(quality = "320k", downgrade = false, autoSwitch = true, crossPlatform = true, playbackFamilies = MusicPlaybackFamilies(bili = true))
    val disabled = scripts.first().copy(enabled = false, platforms = mapOf("tx" to listOf("320k")))
    val unsupported = scripts.first().copy(enabled = true, platforms = mapOf("tx" to listOf("128k")))
    val track = song.copy(platform = "tx")
    for ((configured, expected) in listOf(
      emptyList<MusicSource>() to MusicRouteDecision.NO_SCRIPTS_CONFIGURED,
      listOf(disabled) to MusicRouteDecision.SCRIPT_DISABLED,
      listOf(unsupported) to MusicRouteDecision.QUALITY_UNSUPPORTED,
    )) {
      val health = MusicResolutionHealth()
      val upstreams = MusicUpstreams()
      val trace = MusicPlaybackTrace()
      val planner = MusicSourcePlan(health, upstreams)
      val snapshot = MusicResolutionSnapshot(1, settings, configured, 1)
      // An isolated planner without a video adapter must report the missing provider.
      val planned = planner.routes(track, snapshot, emptySet(), true, trace)
      assertTrue(planned.isEmpty())
      var calls = 0
      val error = runCatching {
        MusicSourceScheduler(health, MusicRouteBackoff(), upstreams).select(
          planned, settings, trace, true,
          resolve = { _, _, _ -> calls++ }, open = { _, _ -> calls++; "not reached" })
      }.exceptionOrNull() as MusicResolutionException
      assertEquals(MusicFailureKind.NO_ROUTE, error.kind)
      assertEquals(0, calls)
      val report = trace.report(MusicResult.FAILED).indexed()
      val plan = report.routePlans.single()
      assertEquals(configured.size, plan.configuredScripts)
      assertTrue(plan.candidates.isEmpty())
      assertTrue(plan.excluded.any {
        it.provider == MusicProvider.ACCOUNT && it.reason == MusicRouteDecision.ACCOUNT_NOT_CONFIGURED
      })
      assertTrue(plan.excluded.any {
        it.provider == MusicProvider.BILIBILI && it.reason == MusicRouteDecision.BILIBILI_PATH_DISABLED
      })
      assertTrue(plan.excluded.any { it.provider == MusicProvider.SCRIPT && it.reason == expected })
      assertFalse(report.attempts.any { it.routeStarted == true })
      assertTrue(report.routesNotStarted.isEmpty()) // There were no candidates to leave pending.
      assertEquals(0, report.httpRequests)
    }
  }

  @Test fun configuredAccountExcludedFromThisRequestIsNotReportedAsLoggedOut() {
    val snapshot = MusicResolutionSnapshot(1, MusicOptions(), emptyList(), 1)
    val tracker = MusicSourcePlan(MusicResolutionHealth(), MusicUpstreams())
    val available = tracker.routes(song, snapshot, setOf("wy"), true, null).single()
    val trace = MusicPlaybackTrace()
    assertTrue(tracker.routes(song, snapshot, setOf("wy"), true, trace, setOf(available.source)).isEmpty())
    val plan = trace.report(MusicResult.FAILED).routePlans.single()
    assertTrue(plan.excluded.any { it.provider == MusicProvider.ACCOUNT && it.reason == MusicRouteDecision.ROUTE_EXCLUDED })
    assertFalse(plan.excluded.any { it.reason == MusicRouteDecision.ACCOUNT_NOT_CONFIGURED })
    assertTrue(plan.candidates.isEmpty())
  }

  @Test fun routeBudgetSummarizesUnstartedCandidatesWithoutInventingAttempts() = runBlocking {
    val upstreams = MusicUpstreams()
    val first = plan(upstreams).first()
    val routes = List(350) { index -> first.copy(key = first.key.copy(source = "fixture-$index")) }
    val trace = MusicPlaybackTrace()
    val resolved = mutableListOf<MusicRoute>()
    var opened = 0
    val error = runCatching {
      MusicSourceScheduler(MusicResolutionHealth(), MusicRouteBackoff(), upstreams).select(
        routes, MusicOptions(attempts = 1), trace, true,
        resolve = { route, _, _ ->
          resolved += route
          throw MusicResolutionException(MusicFailureKind.NOT_FOUND, "fixture")
        },
        open = { _, _ -> opened++; "not reached" })
    }.exceptionOrNull() as MusicResolutionException
    assertEquals(MusicFailureKind.NOT_FOUND, error.kind)
    assertEquals(listOf(routes.first()), resolved)
    assertEquals(0, opened)
    val report = trace.report(MusicResult.FAILED).safeForDiagnosticExport()
    assertEquals(0, report.httpRequests)
    assertEquals(listOf(MusicRouteDecisionCount(first.provider, MusicRouteDecision.ROUTE_LIMIT, 349)),
      report.routesNotStarted)
    assertTrue(report.attempts.single().routeStarted == true)
    assertTrue(report.events.size < 10)
    assertTrue(report.events.any { it.error?.kind == MusicFailureKind.NOT_FOUND })
  }

  @Test fun catalogRejectionCannotCrossSelectionOrAccountBoundaries() {
    val run = MusicPlaybackRun(MusicPlaybackTrace())
    val snapshot = MusicResolutionSnapshot(2, MusicOptions(), scripts, 3)
    run.catalogMisses(song, snapshot).add("tx")
    assertTrue("tx" in run.catalogMisses(song, snapshot))
    assertTrue(MusicPlaybackRun(MusicPlaybackTrace()).catalogMisses(song, snapshot).isEmpty())
    assertTrue(run.catalogMisses(song, snapshot.copy(accountRevision = 4)).isEmpty())
  }

  @Test fun cooldownCarriesReasonWithoutSpendingTheLastSlot() = runBlocking {
    var now = 0L
    val upstreams = MusicUpstreams()
    val routes = plan(upstreams).take(2)
    val backoff = MusicRouteBackoff { now }
    backoff.failed(routes.first().key, musicHttpError(502))
    now = 1_000L
    val trace = MusicPlaybackTrace()
    val resolved = mutableListOf<MusicRoute>()
    var opens = 0
    val winner = MusicSourceScheduler(MusicResolutionHealth(), backoff, upstreams).select(
      routes, MusicOptions(attempts = 1), trace, true,
      resolve = { route, _, offer ->
        resolved += route
        offer.offer(ResolvedMusic(song, "fixture", route.source, route.quality))
      },
      open = { _, _ -> opens++; "fixture" })
    assertEquals(routes.last(), winner.route)
    assertEquals(listOf(routes.last()), resolved)
    assertEquals(1, opens)
    val report = trace.report(MusicResult.READY).safeForDiagnosticExport()
    val skipped = report.events.single { it.outcome == MusicPlaybackOutcome.COOLDOWN }
    assertEquals(MusicFailureKind.SERVER, skipped.cooldownKind)
    assertEquals(14_000L, skipped.cooldownMs)
    assertEquals(MusicRouteDecision.COOLDOWN, skipped.routeDecision)
    assertEquals(false, report.attempts.single { it.operation == skipped.operation }.routeStarted)
    assertEquals(listOf(MusicRouteDecisionCount(routes.first().provider, MusicRouteDecision.COOLDOWN, 1)),
      report.routesNotStarted)
    assertEquals(1, report.attempts.count { it.routeStarted == true })
  }

  @Test fun slowAccountAndTwoRejectedQualitiesLeaveRoomForIndependentSource() = runBlocking {
    val upstreams = MusicUpstreams()
    val routes = plan(upstreams)
    val account = routes.first { it.provider == MusicProvider.SCRIPT }.copy(provider = MusicProvider.ACCOUNT, script = null)
    val fork = routes.first { it.provider == MusicProvider.SCRIPT }
    val cross = fork.copy(needsCatalog = true, reason = "cross-platform", key = fork.key.copy(platform = "tx"))
    val other = routes.first { it.provider == MusicProvider.SCRIPT && it.group != fork.group }
    var fetches = 0
    val health = MusicResolutionHealth()
    val catalog = MusicCatalogSearch({ 1L }, health) { _, _, _, _, _ ->
      fetches++
      MusicPage(listOf(song.copy(platform = "tx", title = "另一首")), false)
    }
    val trace = MusicPlaybackTrace()
    val winner = MusicSourceScheduler(health, MusicRouteBackoff(), upstreams, 1).select(
      listOf(account, cross, cross.copy(key = cross.key.copy(quality = "128k")), other),
      MusicOptions(), trace, true, resolve = { route, child, offer ->
        when {
          route === account -> { delay(80); throw musicHttpError(403) }
          route.platform == "tx" -> catalog.match(song, "tx", true, child)
          else -> offer.offer(ResolvedMusic(song, "https://fixture.invalid/song", route.source, "320k"))
        }
      }, open = { _, _ -> "ok" })
    assertEquals(other, winner.route)
    assertEquals(1, fetches)
    assertEquals(1, trace.report(MusicResult.READY).events.count {
      it.stage == MusicPlaybackStage.ROUTE && it.platform == "tx" && it.outcome == MusicPlaybackOutcome.START })
  }

  // Model an already-degraded three-slot plan and the ordering of its cold route failures.
  // The finish gate keeps native permission pending while the same-script transport error arrives.
  private suspend fun replayScriptAliasAfterError(
    independent: Boolean, scriptError: MusicResolutionException, aliasUsable: Boolean,
  ): Pair<List<Pair<MusicProvider, String>>, MusicSelection<String>> {
    val health = MusicResolutionHealth()
    val upstreams = MusicUpstreams()
    val settings = MusicOptions(playbackFamilies = MusicPlaybackFamilies(bili = true))
    val track = OnlineSong("tx", "fixture-mid", "Fixture", "Band")
    val shared = MusicSource("fixture-script", "Offline fixture", "1",
      platforms = mapOf("tx" to listOf("320k"), "mg" to listOf("320k")), digest = "fixture-digest")
    repeat(4) { health.record("tx", "account.tx", MusicMetric.RESOLVE, false, MusicFailureKind.PERMISSION) }
    repeat(3) { health.record("tx", MusicRedaction.source(shared.id, shared.digest), MusicMetric.RESOLVE,
      false, MusicFailureKind.SERVER) }
    repeat(2) { health.record("bili", "bilibili", MusicMetric.RESOLVE, false, MusicFailureKind.SERVER) }
    val plan = MusicSourcePlan(health, upstreams, allowBili = true).routes(
      track, MusicResolutionSnapshot(1, settings, listOf(shared), 1), setOf("tx"), true, null,
      excluded = if (independent) emptySet() else setOf("bilibili"),
    )
    val originalRoutes = listOf(MusicProvider.ACCOUNT to "tx", MusicProvider.SCRIPT to "tx", MusicProvider.SCRIPT to "mg")
    assertEquals(originalRoutes, plan.take(3).map { it.provider to it.platform })
    val releaseAccount = CompletableDeferred<Unit>()
    val accountFinished = CompletableDeferred<Unit>()
    val attempted = mutableListOf<Pair<MusicProvider, String>>()
    val scheduler = MusicSourceScheduler(health, MusicRouteBackoff(), upstreams, hedgeMillis = 1)
    val selected = scheduler.select(
      plan, settings, null, true,
      resolve = { route, _, offer ->
        attempted += route.provider to route.platform
        when {
          route.provider == MusicProvider.ACCOUNT -> try {
            releaseAccount.await()
            throw MusicResolutionException(MusicFailureKind.PERMISSION, "Fixture grant denied",
              httpStatus = 200, businessCode = "104003")
          } finally {
            accountFinished.complete(Unit)
          }
          route.provider == MusicProvider.SCRIPT && route.platform == "tx" -> throw scriptError
          else -> {
            releaseAccount.complete(Unit)
            accountFinished.await()
            if (route.provider == MusicProvider.SCRIPT && !aliasUsable) {
              throw MusicResolutionException(MusicFailureKind.TLS, "Fixture alias transport failed")
            }
            offer.offer(ResolvedMusic(track.copy(platform = route.platform), "https://fixture.invalid/${route.platform}",
              route.source, route.quality))
          }
        }
      },
      open = { item, _ -> item.song.platform },
    )
    assertEquals(settings.attempts, attempted.size)
    return attempted to selected
  }

  @Test fun preGrantScriptTransportFailurePrefersAnIndependentThirdRoute() = runBlocking {
    val carried = MusicHttpFailureEvidence().apply { completed(musicHttpError(502)) }
      .scriptFailure(MusicResolutionException(MusicFailureKind.PARSE, "Fixture non-JSON body"))
    assertEquals(MusicFailureKind.SERVER, carried.kind)
    val (attempts, selected) = replayScriptAliasAfterError(independent = true, scriptError = carried, aliasUsable = false)
    assertEquals(listOf(MusicProvider.ACCOUNT to "tx", MusicProvider.SCRIPT to "tx",
      MusicProvider.BILIBILI to "bili"), attempts)
    assertEquals(MusicProvider.BILIBILI, selected.route.provider)
  }

  @Test fun transportFailureKeepsTheSameScriptAliasWhenNoIndependentRouteIsEligible() = runBlocking {
    val (attempts, selected) = replayScriptAliasAfterError(independent = false, scriptError = musicHttpError(502),
      aliasUsable = true)
    assertEquals(MusicProvider.SCRIPT to "mg", attempts.last())
    assertEquals("mg", selected.media)
  }

  @Test fun permissionErrorIsNotTreatedAsSharedScriptTransportFailure() = runBlocking {
    val (attempts, selected) = replayScriptAliasAfterError(independent = true,
      scriptError = MusicResolutionException(MusicFailureKind.PERMISSION, "Fixture authorization denied"), aliasUsable = true)
    assertEquals(MusicProvider.SCRIPT to "mg", attempts.last())
    assertEquals("mg", selected.media)
  }

  @Test fun multipleApiOriginsAreRememberedButCdnOverlapDoesNotProveCorrelation() {
    var time = 0L
    val origins = MusicUpstreams { time }
    val routes = plan(origins)
    val first = routes[0]
    val second = routes[1]
    assertEquals("one", first.source)
    assertEquals("two", second.source)
    assertEquals("bilibili", routes[2].source)
    assertTrue(origins.related(first, routes.first { it.source == "one" && it.quality == "128k" }))
    fun trace(route: MusicRoute) = MusicPlaybackTrace().operation(route.platform, route.quality, route.label) {
      origins.observed(route, it)
    }
    val a = trace(first)
    val b = trace(second)
    a.httpRequest("media.example", media = true)
    b.httpRequest("media.example", media = true)
    assertFalse(origins.related(first, second))
    a.httpRequest("shared.example")
    a.httpRequest("other.example")
    b.httpRequest("shared.example")
    b.httpRequest("third.example")
    assertTrue(origins.related(first, second))
    assertEquals("three", plan(origins)[1].source)
    time += 600_001
    assertFalse(origins.related(first, second))
    assertEquals("two", plan(origins)[1].source)
    assertTrue(plan(origins, MusicOptions(crossPlatform = false, playbackFamilies = MusicPlaybackFamilies(bili = true))).any { it.source == "bilibili" })
  }

  @Test fun retryAfterIsRespectedAcrossQualitiesButOnlyForTheAffectedRevision() {
    var time = 0L
    val backoff = MusicRouteBackoff { time }
    val key = plan(MusicUpstreams()).first().key
    backoff.failed(key, musicHttpError(429, "100"))
    val lower = key.copy(quality = "128k")
    assertNull(backoff.acquire(lower, true))
    assertTrue(backoff.available(lower.copy(digest = "new")))
    time += 100_000
    val probe = backoff.acquire(lower)
    assertNotNull(probe)
    assertNull(backoff.acquire(key))
    backoff.released(probe)
    assertNotNull(backoff.acquire(key))
  }

  @Test fun cachedAndAlternateCandidatesShareTheSameSixConnectionCeiling() = runBlocking {
    val routes = plan(MusicUpstreams())
    val trace = MusicPlaybackTrace()
    val attempts = AtomicInteger()
    val scheduler = MusicSourceScheduler(MusicResolutionHealth(), MusicRouteBackoff(), MusicUpstreams())
    val error = runCatching {
      scheduler.select(routes, MusicOptions(), trace, true, resolve = { route, _, offer ->
        repeat(10) { index -> offer.offer(ResolvedMusic(song, "link-$index", route.source, route.quality)) }
      }, open = { _, _ -> attempts.incrementAndGet(); throw musicHttpError(502) })
    }.exceptionOrNull()
    assertEquals(6, attempts.get())
    assertEquals(MusicFailureKind.SERVER, (error as MusicResolutionException).kind)
    assertTrue(trace.report(MusicResult.FAILED).events.any { it.error?.kind == MusicFailureKind.BUDGET })
  }

  @Test fun staleResultsReleaseTheirResourcesWithoutRepopulatingClearedHealth() = runBlocking {
    val routes = plan(MusicUpstreams())
    val health = MusicResolutionHealth()
    val backoff = MusicRouteBackoff()
    val state = MusicResolutionState()
    val snapshot = state.snapshot({ MusicOptions() }, { scripts }, { 1L })
    val scheduler = MusicSourceScheduler(health, backoff, MusicUpstreams())
    val opened = CompletableDeferred<Unit>()
    val released = AtomicInteger()
    val task = launch {
      scheduler.select(routes, MusicOptions(), null, true,
        publish = { action -> state.ifCurrent(snapshot.revision, action) },
        resolve = { route, _, offer -> offer.offer(ResolvedMusic(song, "link", route.source, route.quality)) },
        open = { _, _ ->
          opened.complete(Unit)
          withContext(NonCancellable) { delay(20) }
          Any()
        }, discard = { released.incrementAndGet() })
    }
    opened.await()
    state.change { health.clear() }
    task.cancelAndJoin()
    assertEquals(1, released.get())
    assertTrue(health.snapshots().isEmpty())
    assertTrue(routes.all { backoff.available(it.key) })
  }

  @Test fun completionAndHedgeAtTheSameDeadlineNeverLoseTheNextRoute() = runBlocking {
    val routes = plan(MusicUpstreams())
    withTimeout(10_000) {
      repeat(120) {
        val trace = MusicPlaybackTrace()
        val health = MusicResolutionHealth()
        val scheduler = MusicSourceScheduler(health, MusicRouteBackoff(), MusicUpstreams(), hedgeMillis = 1)
        val chosen = scheduler.select(routes, MusicOptions(), trace, true, resolve = { route, _, offer ->
          when (route) {
            routes[0] -> { delay(1); throw musicHttpError(502) }
            routes[1] -> { delay(1); throw musicHttpError(404) }
            else -> offer.offer(ResolvedMusic(song, route.source, route.source, route.quality))
          }
        }, open = { value, _ -> value.url })
        assertEquals("bilibili", chosen.media)
        assertEquals(0, health.snapshot("bili", "bilibili").play.attempts)
      }
    }
  }

  @Test fun twoQualitiesNeverRunAtTheSameTimeButMayRunSequentially() = runBlocking {
    val options = MusicOptions(lockedSource = "one")
    val origins = MusicUpstreams()
    val routes = plan(origins, options)
    val active = AtomicInteger()
    val seen = mutableListOf<String>()
    val chosen = MusicSourceScheduler(MusicResolutionHealth(), MusicRouteBackoff(), origins, 1)
      .select(routes, options, null, true, resolve = { route, _, offer ->
        assertEquals(1, active.incrementAndGet())
        try {
          seen += route.quality
          delay(10)
          if (route.quality == "320k") throw MusicResolutionException(MusicFailureKind.NOT_FOUND, "tier")
          offer.offer(ResolvedMusic(song, "low", route.source, route.quality))
        } finally { active.decrementAndGet() }
      }, open = { value, _ -> value.url })
    assertEquals("low", chosen.media)
    assertEquals(listOf("320k", "128k"), seen)
    assertEquals(0, active.get())
  }

  @Test fun aRacingLoserCannotCacheAnUnvalidatedGrant() = runBlocking {
    val routes = plan(MusicUpstreams()).take(2)
    val waiting = CompletableDeferred<Unit>()
    val admitted = mutableListOf<String>()
    val trace = MusicPlaybackTrace()
    val scheduler = MusicSourceScheduler(MusicResolutionHealth(), MusicRouteBackoff(), MusicUpstreams(), 1)
    val result = scheduler.select(routes, MusicOptions(), trace, true,
      resolve = { route, _, offer ->
        if (route === routes.last()) waiting.complete(Unit)
        if (offer.offer(ResolvedMusic(song, route.source, route.source, route.quality))) {
          admitted += route.source
          // Allow the producer queued on the released media lock to run before we complete.
          yield()
        }
      }, open = { value, _ -> waiting.await(); value.url })
    assertEquals("one", result.media)
    assertEquals(listOf("one"), admitted)
    val losing = trace.report(MusicResult.READY).indexed().attempts.single { it.source == routes.last().label }
    assertEquals(MusicPlaybackOutcome.CANCELLED, losing.outcome)
  }

  @Test fun reserveMediaSlotsForIndependentUpstreamsAndChargeOnlyRealFailures() = runBlocking {
    val routes = plan(MusicUpstreams()).take(3)
    val trace = MusicPlaybackTrace()
    val health = MusicResolutionHealth()
    val seen = mutableListOf<String>()
    val scheduler = MusicSourceScheduler(health, MusicRouteBackoff(), MusicUpstreams())
    val result = scheduler.select(routes, MusicOptions(), trace, true, recovery = true,
      resolve = { route, _, offer ->
        for (i in 1..12) {
          if (offer.offer(ResolvedMusic(song, "${route.source}-$i", route.source, route.quality))) break
        }
      }, open = { value, _ ->
        seen += value.url
        if (value.source == routes.first().source) throw musicHttpError(502)
        value.url
      })
    assertEquals(listOf("one-1", "one-2", "one-3", "one-4", "two-1"), seen)
    assertEquals("two-1", result.media)
    val stats = health.snapshot("wy", routes.first().label)
    assertEquals(MusicRate(0, 1), stats.recovery)
    assertEquals(mapOf(MusicFailureKind.SERVER to 1), stats.errors)
    assertTrue(trace.report(MusicResult.READY).events.any { it.error?.kind == MusicFailureKind.BUDGET })
  }

  @Test fun quarantineSkipsWithoutPenaltyAndStaleGrantsHaveASpecificCause() = runBlocking {
    val route = plan(MusicUpstreams()).first()
    for (blocked in listOf(true, false)) {
      val health = MusicResolutionHealth()
      val trace = MusicPlaybackTrace()
      val error = runCatching {
        MusicSourceScheduler(health, MusicRouteBackoff(), MusicUpstreams()).select(
          listOf(route), MusicOptions(), trace, true, quarantined = { blocked },
          resolve = { _, _, offer ->
            offer.offer(ResolvedMusic(song, "not-opened", route.source, route.quality, expiresAtMillis = 1))
          }, open = { _, _ -> error("Never open an expired or quarantined link") })
      }.exceptionOrNull()
      val summary = trace.report(MusicResult.FAILED).indexed().attempts.single()
      if (blocked) {
        assertEquals(MusicPlaybackOutcome.SKIPPED, summary.outcome)
        assertTrue(health.snapshots().isEmpty())
      } else {
        assertEquals(MusicFailureKind.EXPIRED, (error as MusicResolutionException).kind)
        assertEquals(MusicPlaybackStage.CACHE, summary.stage)
        assertEquals(MusicFailureKind.EXPIRED, summary.failure)
      }
    }
  }

  @Test fun anExpiredFirstLinkInABatchMustNotHideAUsableGrant() = runBlocking {
    val state = MusicResolutionState()
    val revision = state.snapshot({ MusicOptions() }, { scripts }, { 1L })
    val route = plan(MusicUpstreams()).first()
    val trace = MusicPlaybackTrace()
    val scheduler = MusicSourceScheduler(MusicResolutionHealth(), MusicRouteBackoff(), MusicUpstreams())
    val opened = mutableListOf<String>()
    val selection = scheduler.select(listOf(route), MusicOptions(), trace, true, resolve = { _, _, offer ->
      val expired = ResolvedMusic(song, "expired", route.source, route.quality, expiresAtMillis = 1)
      assertFalse(offer.offer(state.stamp(revision, expired)))
      val good = expired.copy(url = "valid", expiresAtMillis = System.currentTimeMillis() + 60_000)
      assertTrue(offer.offer(state.stamp(revision, good)))
    }, open = { value, _ -> opened += value.url; value.url })
    assertEquals("valid", selection.media)
    assertEquals(listOf("valid"), opened)
    assertTrue(trace.report(MusicResult.READY).events.any { it.error?.kind == MusicFailureKind.EXPIRED })
    state.remember(song, revision, selection.resolved.copy(expiresAtMillis = 1))
    assertNull(state.cached(song, revision))
  }
}
