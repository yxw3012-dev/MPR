/* SPDX-License-Identifier: AGPL-3.0-or-later */
package app.infinity.mpvz.music

import java.util.concurrent.ConcurrentLinkedQueue
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import okhttp3.OkHttpClient
import okhttp3.Protocol
import okhttp3.Request
import okhttp3.Response
import okhttp3.ResponseBody.Companion.toResponseBody
import org.junit.Assert.*
import org.junit.Test

class MusicBiliRedirectDiagnosticsTest {
  private val song = OnlineSong("tx", "origin", "海边灯塔", "样本歌手", duration = 185)
  private val privatePath = "fixture-private-redirect-path"
  private val privateValue = "fixture-private-redirect-value"
  private val privateHost = "fixture-private-redirect.invalid"

  @Test fun visitor302IsDistinguishedAndSameOriginIsNotFollowed() = runBlocking {
    assertSearchFailure(
      visitorStatus = 302, searchStatus = 200, locations = listOf("/$privatePath?token=$privateValue"),
      calls = listOf("visitor"), phase = "B站访客初始化", target = "同一 HTTPS 源，用途未知",
    )
  }

  @Test fun search302OnlyRecordsClosedTargetCategoriesAndNeverMakesAnotherRequest() = runBlocking {
    val cases = listOf(
      listOf("https://$privateHost/$privatePath?token=$privateValue") to "不同 HTTPS 源，用途未知",
      listOf("//api.bilibili.com:444/$privatePath") to "不同 HTTPS 源，用途未知",
      listOf("https://api.bilibili.com/$privatePath") to "同一 HTTPS 源，用途未知",
      emptyList<String>() to "未提供跳转目标",
      listOf("http://api.bilibili.com/$privatePath") to "目标无法归类",
      listOf("https://$privateValue@api.bilibili.com/$privatePath") to "目标无法归类",
      listOf("/$privatePath", "https://$privateHost") to "目标无法归类",
    )
    for ((locations, target) in cases) {
      assertSearchFailure(200, 302, locations, listOf("visitor", "search"), "B站搜索接口", target)
    }
  }

  @Test fun unsatisfiedCdn302StillReportsMediaConnectNotSearch() = runBlocking {
    val fixture = MusicSourceReplayTest.ApiFixture("ok")
    try {
      val trace = MusicPlaybackTrace()
      val health = MusicResolutionHealth()
      val scheduler = MusicSourceScheduler(health, MusicRouteBackoff(), MusicUpstreams())
      val route = MusicRoute(MusicProvider.BILIBILI, MusicResolutionRoute("bili", "bilibili", "", "dash"), 75, "video")
      val transport = MusicMediaTransport { _, base ->
        // Keep the real media transport and its redirect gate, but intercept all actual I/O.
        base.builtinMediaClient("bilibili").newBuilder().addInterceptor { chain ->
          assertEquals("sample.bilivideo.com", chain.request().url.host)
          response(chain.request(), 302)
        }.build()
      }
      val failure = runCatching {
        scheduler.select(listOf(route), MusicOptions(), trace, true, resolve = { _, child, offer ->
          fixture.api.fallbackCandidates(song, child, health, offer)
        }, open = { item, child ->
          transport.open(MusicProxyRequest(song, null, requireNotNull(child), false, null, false), item, child, 3_000)
        })
      }.exceptionOrNull() as MusicResolutionException
      assertEquals(MusicFailureKind.HTTP, failure.kind)
      assertEquals(302, failure.httpStatus)
      val report = trace.report(MusicResult.FAILED).indexed()
      assertEquals(MusicPlaybackStage.CONNECT, report.attempts.single().stage)
      assertEquals(302, report.attempts.single().httpStatus)
      assertTrue(report.events.any { it.stage == MusicPlaybackStage.HTTP_HEADERS && "type=media" in it.detail })
      assertTrue(report.events.any { it.stage == MusicPlaybackStage.CONNECT && it.status == 302 })
      assertTrue(report.events.none { it.stage == MusicPlaybackStage.SEARCH && it.status == 302 })
      assertFalse(Json.encodeToString(report).contains("未跟随跳转"))
    } finally {
      fixture.close()
    }
  }

  private suspend fun assertSearchFailure(
    visitorStatus: Int, searchStatus: Int, locations: List<String>, calls: List<String>, phase: String, target: String,
  ) {
    val seen = ConcurrentLinkedQueue<String>()
    val client = OkHttpClient.Builder().followRedirects(false).followSslRedirects(false).retryOnConnectionFailure(false)
      .addInterceptor { chain ->
        val request = chain.request()
        val (stage, status) = when {
          request.url.host == "www.bilibili.com" && request.url.encodedPath == "/" -> "visitor" to visitorStatus
          request.url.host == "api.bilibili.com" && request.url.encodedPath == "/x/web-interface/search/type" ->
            "search" to searchStatus
          else -> throw AssertionError("Unexpected extra request")
        }
        seen.add(stage)
        response(request, status, if (status == 302) locations else emptyList())
      }.build()
    try {
      val trace = MusicPlaybackTrace().operation("bili", source = "bilibili")
      val failure = runCatching {
        BilibiliMusicApi(client).fallbackCandidates(song, trace, null) { throw AssertionError("Unexpected media attempt") }
      }.exceptionOrNull() as MusicResolutionException
      assertEquals(MusicFailureKind.HTTP, failure.kind)
      assertEquals(302, failure.httpStatus)
      assertEquals(calls, seen.toList())
      val report = trace.report(MusicResult.FAILED)
      assertEquals(calls.size, report.httpRequests)
      val problem = report.events.single { it.stage == MusicPlaybackStage.SEARCH && it.status == 302 }.error
      assertEquals("$phase：HTTP 302，未跟随跳转（$target）", problem?.message)
      assertTrue(report.events.none { it.stage in setOf(MusicPlaybackStage.DETAIL, MusicPlaybackStage.AUDIO, MusicPlaybackStage.CONNECT) })
      val exported = Json.encodeToString(report) + failure.message
      listOf(privatePath, privateValue, privateHost, MusicRedaction.id(privateHost)).forEach {
        assertFalse("Redirect material in diagnostics", it in exported)
      }
    } finally {
      client.dispatcher.executorService.shutdown()
      client.connectionPool.evictAll()
    }
  }

  private fun response(request: Request, status: Int, locations: List<String> = emptyList()): Response =
    Response.Builder().request(request).protocol(Protocol.HTTP_1_1).code(status).message("fixture")
      .apply { locations.forEach { addHeader("Location", it) } }.body("".toResponseBody()).build()
}
