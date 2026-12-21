/* SPDX-License-Identifier: AGPL-3.0-or-later */
package app.infinity.mpvz.music

import java.util.concurrent.TimeUnit
import kotlinx.coroutines.*
import org.junit.Assert.*
import org.junit.Test

class MusicBiliDiagnosticsTest {
  private val original = OnlineSong("tx", "origin", "海边灯塔", "样本歌手", duration = 185)
  private fun trace() = MusicPlaybackTrace().operation("bili", "dash", "bilibili")

  @Test fun searchEmptyRejectionTransportBusinessMalformedTimeoutAndAbsentAudioAreDistinct() = runBlocking {
    for ((condition, stage, kind) in listOf(
      Triple("search502", MusicPlaybackStage.SEARCH, MusicFailureKind.SERVER),
      Triple("business", MusicPlaybackStage.SEARCH, MusicFailureKind.SEARCH_FAILED),
      Triple("empty", MusicPlaybackStage.SEARCH, MusicFailureKind.SEARCH_EMPTY),
      Triple("malformed", MusicPlaybackStage.SEARCH, MusicFailureKind.PARSE),
      Triple("timeout", MusicPlaybackStage.SEARCH, MusicFailureKind.TIMEOUT),
      Triple("wrong", MusicPlaybackStage.MATCH, MusicFailureKind.MATCH_REJECTED),
      Triple("allNoAudio", MusicPlaybackStage.AUDIO, MusicFailureKind.NOT_FOUND),
    )) {
      val fixture = MusicSourceReplayTest.ApiFixture(condition)
      val trace = trace()
      val failure = runCatching {
        fixture.api.fallbackCandidates(original, trace, MusicResolutionHealth()) { error("unexpected grant") }
      }.exceptionOrNull()
      assertNotNull(condition, failure)
      assertEquals(condition, kind, musicFailure(failure!!))
      val report = trace.report(MusicResult.FAILED)
      assertTrue(condition, report.events.any { it.stage == stage && it.error?.kind == kind })
      if (condition == "business") assertTrue(report.events.any { it.code == "-1" })
      if (condition == "search502") assertTrue(report.events.any { it.status == 502 })
      if (condition == "empty") assertTrue(report.events.any { it.count == 0 })
      if (condition == "wrong") assertTrue(report.events.any { it.score != null && "version" in it.detail })
    }
  }

  @Test fun mediaRejectionAdvancesToNextCandidateAndOnlyValidatedMatchGetsReused() = runBlocking {
    val fixture = MusicSourceReplayTest.ApiFixture("ok")
    val trace = trace()
    val attempts = mutableListOf<String>()
    val health = MusicResolutionHealth()
    repeat(2) {
      fixture.api.fallbackCandidates(original, trace, health) { value ->
        attempts += value.song.id.substringBefore(':')
        !value.song.id.startsWith("BVone:")
      }
    }
    assertEquals(listOf("BVone", "BVtwo", "BVtwo"), attempts)
    assertEquals(1, fixture.search.get())
    assertEquals(3, fixture.play.get())
    val events = trace.report(MusicResult.READY).events
    assertTrue(events.any { it.stage == MusicPlaybackStage.CONNECT && it.outcome == MusicPlaybackOutcome.REJECTED })
    assertTrue(events.any { it.outcome == MusicPlaybackOutcome.CACHE_HIT && it.detail == "video-match" })
    assertEquals(MusicRate(1, 1), health.snapshot("bili", "bilibili").match)
  }

  @Test fun confirmedPartSkipsSearchAndDeniedPartCannotReturnFromCache() = runBlocking {
    val first = VideoPart("BVone:42")
    val fixture = MusicSourceReplayTest.ApiFixture("ok")
    try {
      val offered = mutableListOf<String>()
      val accept = MusicOffer { offered.add(it.song.id); true }
      val known = SongRoutes().feedback(first, true)
      val provider = NativeVideoPlayback(fixture.api)
      provider.fallbackCandidates(original, trace(), MusicResolutionHealth(), accept, known)
      assertEquals(0, fixture.search.get())
      assertEquals(listOf(first.id), offered)
      provider.fallbackCandidates(original, trace(), MusicResolutionHealth(), accept, known.feedback(first, false))
      assertEquals(listOf(first.id, "BVtwo:42"), offered)
      assertEquals(1, fixture.search.get())
      assertEquals(2, fixture.play.get())
    } finally { fixture.close() }
  }

  @Test fun boundVersionFirstThenRememberedVersionWithoutSearching() = runBlocking {
    val fixture = MusicSourceReplayTest.ApiFixture("ok")
    try {
      val provider = NativeVideoPlayback(fixture.api)
      val parts = fixture.api.selectableParts(OnlineSong("bili","BVtwo","Second",""))
      val bound = VideoPart(parts.first().id)
      val remembered = VideoPart("BVone:42")
      assertEquals("BVtwo:42", bound.id)
      val history = SongRoutes().feedback(remembered,true).bind(bound)
      val offered = mutableListOf<String>()
      provider.fallbackCandidates(original, trace(), MusicResolutionHealth(), MusicOffer {
        offered.add(it.song.id)
        it.song.id == remembered.id
      }, history)
      assertEquals(listOf(bound.id, remembered.id), offered.distinct())
      assertEquals(0, fixture.search.get())
      assertEquals(bound, history.bound)
    } finally { fixture.close() }
  }

  @Test fun nativePlannerAndSchedulerReachBothVideoEntryPoints() = runBlocking {
    val only = MusicOptions(autoSwitch = false, crossPlatform = false,
      playbackFamilies = MusicPlaybackFamilies(false, false, true))
    val direct = OnlineSong("bili", "BVone:42", "视频")
    for (song in listOf(direct, original)) {
      val fixture = MusicSourceReplayTest.ApiFixture("ok")
      try {
        val provider = NativeVideoPlayback(fixture.api)
        val health = MusicResolutionHealth()
        val upstreams = MusicUpstreams()
        val planner = provider.plan(health, upstreams)
        val snapshot = MusicResolutionSnapshot(1, only, emptyList(), 1)
        val off = snapshot.copy(options = only.copy(playbackFamilies = MusicPlaybackFamilies(false,false,false)))
        assertTrue(planner.routes(song, off, emptySet(), true, null).isEmpty())
        assertTrue(planner.routes(song, snapshot, emptySet(), false, null).isEmpty())
        assertEquals(0, fixture.calls.get())
        val routes = planner.routes(song, snapshot, emptySet(), true, null)
        assertEquals(MusicProvider.BILIBILI, routes.single().provider)
        assertFalse(routes.single().fallback)
        val selected = MusicSourceScheduler(health, MusicRouteBackoff(), upstreams).select(
          routes, only, trace(), true,
          resolve = { _, child, offer -> provider.resolve(song, child, health, offer, SongRoutes()) },
          open = { value, _ -> value.song.id })
        assertEquals("BVone:42", selected.media)
        assertEquals(if (song == direct) 0 else 1, fixture.search.get())
        assertEquals(1, fixture.play.get())
      } finally { fixture.close() }
    }
  }

  @Test fun failedAccountAdvancesToVideoButNeverOffersAPreview() = runBlocking {
    val fixture = MusicSourceReplayTest.ApiFixture("preview")
    try {
      val provider = NativeVideoPlayback(fixture.api)
      val health = MusicResolutionHealth()
      val upstreams = MusicUpstreams()
      val settings = MusicOptions(crossPlatform = false, attempts = 2,
        playbackFamilies = MusicPlaybackFamilies(true, false, true))
      val routes = provider.plan(health, upstreams).routes(original,
        MusicResolutionSnapshot(1, settings, emptyList(), 1), setOf("tx"), true, null)
      assertEquals(listOf(MusicProvider.ACCOUNT, MusicProvider.BILIBILI), routes.map { it.provider })
      val opened = mutableListOf<String>()
      val selected = MusicSourceScheduler(health, MusicRouteBackoff(), upstreams).select(
        routes, settings, trace(), true,
        resolve = { route, child, offer ->
          if (route.provider == MusicProvider.ACCOUNT)
            throw MusicResolutionException(MusicFailureKind.NOT_FOUND, "fixture")
          provider.resolve(original, child, health, offer, SongRoutes())
        }, open = { value, _ -> opened.add(value.song.id); value.song.id })
      assertTrue(selected.route.fallback)
      assertEquals(listOf("BVtwo:42"), opened)
      assertEquals(2, fixture.play.get())
    } finally { fixture.close() }
  }

  @Test fun cancellingTheActualSearchNeverBecomesANegativeSample() = runBlocking {
    val fixture = MusicSourceReplayTest.ApiFixture("cancel")
    val trace = trace()
    val health = MusicResolutionHealth()
    val task = launch(Dispatchers.Default) {
      fixture.api.fallbackCandidates(original, trace, health) { error("cancelled search issued a stream") }
    }
    try {
      assertTrue(fixture.entered.await(3, TimeUnit.SECONDS))
      withTimeout(1_500) { task.cancelAndJoin() }
    } finally { fixture.unblock.countDown() }
    assertTrue(task.isCancelled)
    assertEquals(0, fixture.play.get())
    assertTrue(health.snapshots().isEmpty())
    val events = trace.report(MusicResult.CANCELLED).events
    assertTrue(events.any { it.stage == MusicPlaybackStage.SEARCH && it.outcome == MusicPlaybackOutcome.CANCELLED })
    assertTrue(events.none { it.error != null })
  }

  @Test fun transportFailureFromDashMediaIsNotAParseMiss() = runBlocking {
    val fixture = MusicSourceReplayTest.ApiFixture("ok")
    val trace = MusicPlaybackTrace()
    val health = MusicResolutionHealth()
    val scheduler = MusicSourceScheduler(health, MusicRouteBackoff(), MusicUpstreams())
    val route = MusicRoute(MusicProvider.BILIBILI, MusicResolutionRoute("bili", "bilibili", "", "dash"), 75, "video")
    val failure = runCatching {
      scheduler.select(listOf(route), MusicOptions(), trace, true, resolve = { _, child, offer ->
        fixture.api.fallbackCandidates(original, child, health, offer)
      }, open = { _, _ -> throw musicHttpError(502) })
    }.exceptionOrNull()
    assertEquals(MusicFailureKind.SERVER, musicFailure(failure!!))
    val summary = trace.report(MusicResult.FAILED).indexed().attempts.single()
    assertEquals(MusicPlaybackStage.CONNECT, summary.stage)
    assertEquals(502, summary.httpStatus)
    assertEquals(2, fixture.play.get())
    val stats = health.snapshot("bili", "bilibili")
    assertEquals(MusicRate(1, 1), stats.resolve)
    assertEquals(MusicRate(0, 1), stats.media)
    assertEquals(MusicRate(0, 0), stats.play)
  }

  @Test fun clearingWhileAnAcceptedLinkIsInFlightPreventsLateCachePopulation() = runBlocking {
    val api = MusicSourceReplayTest.ApiFixture("ok")
    api.api.fallbackCandidates(original, trace(), null) { api.api.clear(); true }
    api.api.fallbackCandidates(original, trace(), null) { true }
    assertEquals(2, api.search.get())
    val cache = MusicTimedCache<String, OnlineSong>(2, 1_000)
    val revision = cache.revision()
    cache.clear()
    cache.put("same", original, revision)
    assertNull(cache.get("same"))
    val replacement = original.copy(title = "later match")
    cache.put("same", replacement)
    cache.remove("same", original)
    assertSame(replacement, cache.get("same"))
  }
}
