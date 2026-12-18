/* SPDX-License-Identifier: AGPL-3.0-or-later */
package app.infinity.mpvz.music

import java.util.concurrent.atomic.AtomicInteger
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.runBlocking
import okhttp3.OkHttpClient
import okhttp3.Protocol
import okhttp3.Response
import okhttp3.ResponseBody.Companion.toResponseBody
import org.junit.Assert.assertEquals
import org.junit.Test

/** Intercept the same HTTP responses on both revisions, without external access. */
class MusicSourceReplayTest {
  private val original = OnlineSong("tx", "origin", "海边灯塔", "样本歌手", duration = 185)

  internal class ApiFixture(val condition: String) {
    val calls = AtomicInteger()
    val search = AtomicInteger()
    val play = AtomicInteger()
    val entered = java.util.concurrent.CountDownLatch(1)
    val unblock = java.util.concurrent.CountDownLatch(1)
    private val client = OkHttpClient.Builder().addInterceptor { chain ->
      val request = chain.request()
      calls.incrementAndGet()
      val first = request.url.queryParameter("bvid") == "BVone"
      var code = 200
      val sample = condition == "licensed-sample"
      val duration = if (sample) "01:01" else "03:05"
      val seconds = if (sample) 61 else 185
      val artist = if (sample) "Kevin MacLeod" else "样本歌手"
      val name = when (condition) {
        "licensed-sample" -> "Vibe Ace"
        "wrong" -> "海边灯塔 翻唱"
        else -> "海边灯塔"
      }
      val body = when (request.url.encodedPath) {
        "/" -> ""
        "/x/web-interface/search/type" -> {
          search.incrementAndGet()
          if (condition == "search502") code = 502
          if (condition == "timeout") throw java.net.SocketTimeoutException("search fixture")
          if (condition == "cancel") {
            entered.countDown()
            unblock.await(4, java.util.concurrent.TimeUnit.SECONDS)
            if (chain.call().isCanceled()) throw java.io.IOException("cancelled")
          }
          val rows = if (condition == "empty") "" else listOf("BVone", "BVtwo").joinToString(",") {
            """{"bvid":"$it","title":"$artist《$name》","duration":"$duration","author":"上传者"}"""
          }
          when (condition) {
            "business" -> """{"code":-1,"message":"search error","data":null}"""
            "malformed" -> """{"code":0,"data":{"result":{"invalid":1}}}"""
            else -> """{"code":0,"data":{"result":[$rows]}}"""
          }
        }
        "/x/web-interface/view" -> {
          if (condition == "detail502" && first) code = 502
          """{"code":0,"data":{"title":"$artist《$name》","pages":[{"cid":42,"duration":$seconds,"part":"$name"}]}}"""
        }
        "/x/web-interface/nav" ->
          """{"code":0,"data":{"wbi_img":{"img_url":"https://test.invalid/${"a".repeat(32)}.png","sub_url":"https://test.invalid/${"b".repeat(32)}.png"}}}"""
        "/x/player/wbi/playurl" -> {
          play.incrementAndGet()
          if (condition == "play502" && first) code = 502
          val row = if (first && condition == "noAudio" || condition == "allNoAudio") "" else
            """{"baseUrl":"https://sample.bilivideo.com/${if (first) "one" else "two"}.m4s","bandwidth":128000}"""
          """{"code":0,"data":{"is_preview":${first && condition == "preview"},"dash":{"audio":[$row]}}}"""
        }
        else -> throw AssertionError("Unexpected endpoint " + request.url.encodedPath)
      }
      Response.Builder().request(request).protocol(Protocol.HTTP_1_1).code(code).message("fixture")
        .body(body.toResponseBody()).build()
    }.build()
    val api = BilibiliMusicApi(client)
    fun close() {
      client.dispatcher.executorService.shutdown()
      client.connectionPool.evictAll()
    }
  }

  internal suspend fun observations(record: (String, List<String>, Int, Int, Int) -> Unit): Map<String, List<String>> {
    val results = mutableMapOf<String, List<String>>()
    for (condition in listOf("ok", "detail502", "noAudio", "play502", "preview", "wrong", "empty", "search502")) {
      val fixture = ApiFixture(condition)
      val result = List(2) {
        try {
          fixture.api.fallback(original)?.song?.id?.substringBefore(':') ?: "none"
        } catch (e: CancellationException) {
          throw e
        } catch (_: Exception) {
          "none"
        }
      }
      fixture.close()
      record(condition, result, fixture.calls.get(), fixture.search.get(), fixture.play.get())
      results[condition] = result
    }
    return results
  }

  @Test fun replay() = runBlocking {
    val results = observations { _, _, _, _, _ -> }
    assertEquals(listOf("BVone", "BVone"), results["ok"])
    for (condition in listOf("wrong", "empty", "search502")) assertEquals(listOf("none", "none"), results[condition])
    for (condition in listOf("detail502", "noAudio", "play502", "preview")) {
      assertEquals(condition, listOf("BVtwo", "BVtwo"), results[condition])
    }
  }
}
