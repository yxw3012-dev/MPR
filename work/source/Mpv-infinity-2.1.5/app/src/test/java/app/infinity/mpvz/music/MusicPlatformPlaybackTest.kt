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

  @Test fun denialAtEachLevelKeepsItsOwnCodeAndNeverInventsMedia() {
    for (body in listOf(
      """{"code":104003}""",
      """{"code":0,"req_0":{"code":"104003"}}""",
      """{"code":0,"req_0":{"code":0,"data":{"midurlinfo":[{"result":104003}]}}}""",
    )) {
      val failure = assertThrows(MusicResolutionException::class.java) {
        QqAccountPlaybackCodec.candidates(song, listOf("320k"), json(body))
      }
      assertEquals("104003", failure.businessCode)
    }
  }

  @Test fun rejectAmbiguousAndForeignMediaEvenWithMatchingSongId() {
    for (name in listOf("", "M800other.mp3", "M500media.mp3")) {
      val root = json("""{"code":0,"req_0":{"code":0,"data":{"midurlinfo":[
        {"filename":"$name","songmid":"one","result":0,"purl":"https://one.qq.com/file"}
      ]}}}""")
      assertThrows(MusicResolutionException::class.java) { QqAccountPlaybackCodec.candidates(song, listOf("320k"), root) }
    }
  }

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
    for (cookie in listOf("", "uin=1234", "$credentials; wxuin=999", "$credentials; uin=999", credentials)) {
      var calls = 0
      val api = MusicPlatformPlayback({ calls++; json("""{"code":0,"req_0":{"code":1000}}""") }, { cookie })
      val error = runCatching { api.account(song, MusicOptions(), trace) { error("unexpected media") } }.exceptionOrNull()
      assertEquals(MusicFailureKind.AUTH, (error as MusicResolutionException).kind)
      assertEquals(if (cookie == credentials) 1 else 0, calls)
    }
    assertTrue(trace.report(MusicResult.FAILED).events.any { it.code == "1000" && it.stage == MusicPlaybackStage.ACCOUNT })
  }

  @Test fun credentialScopeUsesCanonicalHttpsHostAndStandardPort() {
    for ((platform, domain) in mapOf("wy" to "music.163.com", "tx" to "qq.com", "kg" to "kugou.com")) {
      val host = if (platform == "tx") "u.y.qq.com" else "api.$domain"
      assertTrue(MusicGrantPolicy.accountDestination(platform, "https://$host/".toHttpUrl()))
      assertFalse(MusicGrantPolicy.accountDestination("tx", "https://mail.qq.com/".toHttpUrl()))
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
