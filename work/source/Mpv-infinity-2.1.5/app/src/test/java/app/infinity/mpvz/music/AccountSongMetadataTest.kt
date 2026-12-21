/* SPDX-License-Identifier: AGPL-3.0-or-later */
package app.infinity.mpvz.music

import kotlinx.serialization.json.*
import org.junit.Assert.*
import org.junit.Test

class AccountSongMetadataTest {
  private fun parse(raw: String, native: Boolean = false, platform: String = "tx") =
    requireNotNull(AccountSongMetadata.normalize(platform,Json.parseToJsonElement(raw).jsonObject,native))

  private val account = parse("""{"mid":"abc","id":42,"file":{"media_mid":"def"},"type":3,"title":"歌曲","singer":[{"name":"歌手"}],"token":"private"}""",true)
  private val search = parse("""{"songmid":"abc","songId":42,"name":"歌曲","singer":"歌手","strMediaMid":"def","type":3}""")
  private fun request(song: OnlineSong) = QqAccountPlaybackCodec.requestQualities(song,listOf("128k"),"1","fixture","2")

  @Test fun identicalRequestsFromBothCatalogs() {
    assertEquals(request(account),request(search))
    assertEquals(account.artist,search.artist)
    assertTrue(request(search).toString().contains("M500def.mp3"))
  }

  @Test fun partialRowsKeepOnlyPublicFields() {
    val partial = parse("""{"songmid":"abc"}""")
    val merged = AccountSongMetadata.merge(account,partial)
    assertEquals(request(account),request(merged))
    assertFalse("token" in merged.raw)
    assertEquals("歌手",merged.artist)
  }

  @Test fun incompatibleVersionsRemainSeparate() {
    for (raw in listOf("""{"songmid":"abc","songId":99}""","""{"songmid":"abc","type":2}""",
      """{"songmid":"xyz"}""","""{"songmid":"abc","media_mid":"other"}""")) {
      val row = parse(raw)
      assertSame(row, AccountSongMetadata.merge(account,row))
    }
  }

  @Test fun catalogLookupRequiresUniqueExactIdBeforeDeduplication() {
    val row = parse("""{"songmid":"abc","name":"歌曲"}""")
    val other = parse("""{"songmid":"xxx","name":"歌曲","strMediaMid":"def"}""")
    assertSame(row,AccountSongMetadata.completeFromBatch(row,listOf(other)))
    assertSame(row,AccountSongMetadata.completeFromBatch(row,listOf(account,search)))
    assertEquals(request(account),request(AccountSongMetadata.completeFromBatch(row,listOf(other,account))))
  }

  @Test fun conflictingMediaNeverMakesARequest() {
    val row = parse("""{"songmid":"abc","file":{"media_mid":"x"},"strMediaMid":"y"}""")
    assertThrows(MusicResolutionException::class.java) { request(row) }
  }

  @Test fun wyCatalogFormatsAgree() {
    val a = parse("""{"id":42,"ar":[{"name":"歌手"}],"dt":123000}""",true,"wy")
    val b = parse("""{"songmid":"42","interval":"02:03","singer":"歌手"}""",false,"wy")
    assertEquals(a.id,b.id)
    assertEquals(a.artist,b.artist)
    assertEquals(a.duration,b.duration)
  }

  @Test fun webSessionRejectsConflictsAndPreservesPadding() {
    assertEquals("a=x==; b=y",webLoginSession("wy","a=x==; b=y; a=x=="))
    assertThrows(WebLoginFailure::class.java) { webLoginSession("wy","MUSIC_U=b; MUSIC_U=c") }
    assertThrows(WebLoginFailure::class.java) { webLoginSession("wy","") }
  }

  @Test fun unrelatedDuplicatesNeverBlockPlatformVerification() {
    val wy=webLoginSession("wy","lang=a; MUSIC_U=fixture==; lang=b; lang=a; uin=1; uin=2")
    assertEquals("MUSIC_U=fixture==",wy)
    val tx=webLoginSession("tx","uin=o001; uin=1; qqmusic_key=; qqmusic_key=fixture==; theme=a; theme=b")
    assertEquals("1",QqPlaybackLogin.parse(tx).uid)
    assertEquals("fixture==",QqPlaybackLogin.parse(tx).key)
  }

  @Test fun differentCredentialsCannotBeCombined() {
    for ((platform,header) in listOf("tx" to "uin=1; uin=2", "tx" to "qqmusic_key=a; qqmusic_key=b",
        "wy" to "__csrf=a; __csrf=b", "kg" to "userid=1; KUGOU_API_USERID=2",
        "kg" to "KUGOU_API_TOKEN=a; token=b")) {
      assertThrows(WebLoginFailure::class.java) { webLoginSession(platform,header) }
    }
    assertThrows(WebLoginFailure::class.java) { webLoginSession("wy","MUSIC_U=foo\r\nbar") }
  }

  @Test fun resetScopesIncludeMatchingPathsAndExcludeUnrelatedCookies() {
    val url=webLoginEndpoint("wy")
    val commands=loginExpirations("wy",url,"MUSIC_U=fixture; theme=dark; uin=42")
    assertTrue(commands.any { "Path=/weapi/; Domain=music.163.com;" in it })
    assertTrue(commands.any { "Path=/; Domain=163.com;" in it })
    assertTrue(commands.any { "Path=/weapi/nuser/account/get; Secure" in it })
    assertTrue(commands.all { it.startsWith("MUSIC_U=; Max-Age=0;") && "fixture" !in it && "Domain=com;" !in it })
    assertTrue(loginExpirations("tx",webLoginEndpoint("tx"),"MUSIC_U=a; lang=zh").isEmpty())
    assertThrows(IllegalArgumentException::class.java) { loginExpirations("tx",url,"uin=1") }
  }

  @Test fun verifyWyIdentityAcrossMethods() {
    assertEquals("42",verifiedWyProfile(Json.parseToJsonElement("""{"account":{"id":42}}""").jsonObject).uid)
    assertThrows(WyPhoneFailure::class.java) {
      verifiedWyProfile(Json.parseToJsonElement("""{"account":{"id":42},"profile":{"userId":43}}""").jsonObject)
    }
  }

  @Test fun diagnosticDistinguishesProfileFromPlayback() {
    val trace = MusicPlaybackTrace()
    trace.entry("ACCOUNT_PAGE")
    trace.identify(account)
    trace.profile(true)
    val report = trace.report(MusicResult.FAILED).safeForDiagnosticExport()
    assertEquals("ACCOUNT_PAGE", report.entry)
    assertEquals("abc", report.catalogId)
    assertEquals("def", report.mediaMid)
    assertEquals("歌曲", report.title)
    assertEquals(true, report.profileVerified)
    assertFalse(report.played)
    assertFalse("private" in report.toString())
  }

  @Test fun loginFailureCarriesOnlyStageAndCode() {
    val reports = mutableListOf<MusicDiagnosticReport>()
    val login = LoginProgress("wy","SMS_LOGIN") { reports.add(it) }
    login.mark("SUBMIT")
    login.finish(WyPhoneFailure("private", platformCode = "8821"))
    val report = reports.single().safeForDiagnosticExport()
    assertEquals("SUBMIT",report.loginStage)
    assertEquals("8821",report.events.last().code)
    assertFalse("private" in report.toString())
  }
}
