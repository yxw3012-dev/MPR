/* SPDX-License-Identifier: AGPL-3.0-or-later */
package app.infinity.mpvz.music

import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.*
import okhttp3.HttpUrl.Companion.toHttpUrl
import org.junit.Assert.*
import org.junit.Test

/** Playback APIs receive only controlled JSON responses. Never use credentials or make network calls. */
class MusicPlatformPlaybackTest {
  private fun json(text: String) = Json.parseToJsonElement(text).jsonObject
  private val song = OnlineSong("tx", "one", "灯塔之光", "甲乐队", duration = 185,
    raw = json("""{"vid":"video1","strMediaMid":"media"}"""))
  private val credentials = "uin=o12345; qqmusic_key=fixtureAuthorization"

  @Test fun qqBatchesTiersTriesGrantedCdnNodesAndNeverSendsAccountDataToMedia() = runBlocking {
    val requests = mutableListOf<MusicPlatformRequest>()
    val api = MusicPlatformPlayback({ request ->
      requests += request
      json("""{"code":0,"req_0":{"code":0,"data":{
        "sip":["https://one.qq.com/","https://two.qq.com/","https://unsafe.example/"],
        "midurlinfo":[
          {"filename":"M500media.mp3","songmid":"one","result":0,"purl":"low.mp3"},
          {"filename":"F000media.flac","songmid":"one","result":0,"isTrial":"1","purl":"preview.flac"},
          {"filename":"M800media.mp3","songmid":"one","result":0,"purl":"high.mp3"}
        ]}}}""")
    }, { credentials })
    val trace = MusicPlaybackTrace().operation("tx", "flac", "account.tx")
    val candidates = mutableListOf<ResolvedMusic>()
    api.account(song, MusicOptions(quality = "flac"), trace) { candidates += it; it.quality == "128k" }
    val body = requests.single().body!!["req_0"]!!.jsonObject["param"]!!.jsonObject
    assertEquals(3, body["filename"]!!.jsonArray.size)
    assertEquals(listOf("https://one.qq.com/high.mp3", "https://two.qq.com/high.mp3", "https://one.qq.com/low.mp3"),
      candidates.map { it.url })
    assertTrue(candidates.all { it.headers.keys == setOf("Referer") })
    val report = trace.report(MusicResult.READY)
    assertTrue(report.events.any { it.error?.kind == MusicFailureKind.PREVIEW })
    assertFalse(MusicDiagnosticStore.export(report).contains("fixtureAuthorization"))
  }

  @Test fun qqRejectsIncompleteCredentialsBeforeAnyCallAndPreservesBusinessCode() = runBlocking {
    val trace = MusicPlaybackTrace().operation("tx", "320k", "account.tx")
    for (cookie in listOf("", "uin=1234", credentials)) {
      var calls = 0
      val api = MusicPlatformPlayback({ calls++; json("""{"code":0,"req_0":{"code":1000}}""") }, { cookie })
      val error = runCatching { api.account(song, MusicOptions(), trace) { error("unexpected media") } }.exceptionOrNull()
      assertEquals(MusicFailureKind.AUTH, (error as MusicResolutionException).kind)
      assertEquals(if (cookie == credentials) 1 else 0, calls)
    }
    assertTrue(trace.report(MusicResult.FAILED).events.any { it.code == "1000" && it.stage == MusicPlaybackStage.ACCOUNT })
  }

  @Test fun neteaseRejectsMismatchedVideoAndNeverRequestsTheAudio() = runBlocking {
    var calls = 0
    val api = MusicPlatformPlayback({ request ->
      calls++
      assertTrue(request.url.endsWith("/mv/detail"))
      json("""{"code":200,"data":{"id":55,"duration":185000,"name":"灯塔之光 翻唱","artistName":"甲乐队"}}""")
    }, { "" })
    val trace = MusicPlaybackTrace().operation("wy", "mv", "mv.wy")
    val error = runCatching {
      api.video(song, song.copy(platform = "wy", id = "7", raw = json("""{"mv":55}""")), trace)
    }.exceptionOrNull()
    assertEquals(1, calls)
    assertEquals(MusicFailureKind.MATCH_REJECTED, (error as MusicResolutionException).kind)
    assertTrue(trace.report(MusicResult.FAILED).events.any {
      it.stage == MusicPlaybackStage.MATCH && it.outcome == MusicPlaybackOutcome.REJECTED && it.score != null
    })
  }

  @Test fun neteaseVerifiesAssociationDetailAndTheFinalGrant() = runBlocking {
    val track = song.copy(platform = "wy", id = "7", raw = json("{}"))
    for ((extra, reason) in listOf(
      "" to null, ""","is_preview":1""" to MusicFailureKind.PREVIEW,
      ""","drm":{}""" to MusicFailureKind.PERMISSION, ""","id":56""" to MusicFailureKind.MATCH_REJECTED,
      ""","code":403""" to MusicFailureKind.PERMISSION,
    )) {
      var calls = 0
      val api = MusicPlatformPlayback({ request ->
        calls++
        when {
          request.url.endsWith("/song/detail/") -> json("""{"code":200,"songs":[{"id":7,"mv":55}]}""")
          request.url.endsWith("/mv/detail") -> json("""{"code":200,"data":{"id":55,"name":"灯塔之光","duration":185000,"artistName":"甲乐队"}}""")
          else -> json("""{"code":200,"data":{"url":"https://media.126.net/test.mp4"$extra}}""")
        }
      }, { "" })
      val trace = MusicPlaybackTrace().operation("wy", source = "mv.wy")
      val result = runCatching { api.video(track, track, trace) }
      assertEquals(3, calls)
      if (reason == null) {
        assertEquals("https://media.126.net/test.mp4", result.getOrThrow().single().url)
      } else {
        assertEquals(reason, (result.exceptionOrNull() as MusicResolutionException).kind)
        assertTrue(trace.report(MusicResult.FAILED).events.any { it.stage == MusicPlaybackStage.AUDIO && it.error?.kind == reason })
      }
    }
  }

  @Test fun qqVideoRejectsProtectedTracksAndKeepsTheOtherGrantedNodes() = runBlocking {
    val api = MusicPlatformPlayback({ request ->
      val method = request.body!!["req_0"]!!.jsonObject["method"]!!.jsonPrimitive.content
      val data = if (method == "get_video_info_batch") {
        """{"vid":"video1","name":"灯塔之光","duration":185,"singers":[{"name":"甲乐队"}]}"""
      } else {
        """{"mp4":[{"drm":1,"url":["https://a.qq.com/protected.mp4"]},
          {"code":0,"url":["https://a.qq.com/test.mp4","https://b.qq.com/test.mp4","https://x.invalid/wrong"]}]}"""
      }
      json("""{"code":0,"req_0":{"code":0,"data":{"video1":$data}}}""")
    }, { "" })
    val trace = MusicPlaybackTrace().operation("tx", source = "mv.tx")
    val candidates = api.video(song, song, trace)
    assertEquals(listOf("https://a.qq.com/test.mp4", "https://b.qq.com/test.mp4"), candidates.map { it.url })
    assertTrue(trace.report(MusicResult.READY).events.any { it.error?.kind == MusicFailureKind.PERMISSION })
  }

  @Test fun credentialScopeUsesCanonicalHttpsHostAndStandardPort() {
    for ((platform, domain) in mapOf("wy" to "music.163.com", "tx" to "qq.com", "kg" to "kugou.com")) {
      assertTrue(MusicGrantPolicy.accountDestination(platform, "https://api.$domain/".toHttpUrl()))
      for (url in listOf("https://$domain.evil.test", "http://$domain", "https://$domain:8080/",
          "https://example.org@$domain", "https://other$domain", "https://$domain@evil.test")) {
        assertFalse(MusicGrantPolicy.accountDestination(platform, url.toHttpUrl()))
      }
    }
  }

  @Test fun independentBiliTracksAreFilteredByTheirOwnGrantAsWellAsParentGrant() {
    val part = song.copy(platform = "bili")
    val tracks = """{"dash":{"audio":[{"baseUrl":"https://a.bilivideo.com/no","is_preview":1},
      {"baseUrl":"https://a.bilivideo.com/denied","drm":{}},
      {"base_url":"https://a.bilivideo.com/full","is_drm":"0","backup_url":["https://b.bilivideo.com/backup"]}]}}"""
    val result = BilibiliAudio.candidates(part, json(tracks), "test")
    assertEquals(listOf("https://a.bilivideo.com/full", "https://b.bilivideo.com/backup"), result.map { it.url })
    for ((input, reason) in listOf(
      """{"is_preview":1}""" to MusicFailureKind.PREVIEW,
      """{"drm":true}""" to MusicFailureKind.PERMISSION,
      """{"dash":{"audio":[{"drm":1}]}}""" to MusicFailureKind.PERMISSION,
      """{"dash":{"audio":[]}}""" to MusicFailureKind.NOT_FOUND,
      """{"dash":{"audio":{}}}""" to MusicFailureKind.PARSE,
      """{"dash":{"audio":[{"baseUrl":"https://example.org/" }]}}""" to MusicFailureKind.PARSE,
    )) {
      val error = assertThrows(MusicResolutionException::class.java) { BilibiliAudio.candidates(part, json(input), "test") }
      assertEquals(reason, error.kind)
    }
  }
}
