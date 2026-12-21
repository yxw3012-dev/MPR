/* SPDX-License-Identifier: AGPL-3.0-or-later */
package app.infinity.mpvz.music

import kotlinx.coroutines.*
import kotlinx.serialization.json.*
import okhttp3.Headers
import okhttp3.HttpUrl.Companion.toHttpUrl
import org.junit.Assert.*
import org.junit.Test

class WyPhoneLoginTest {
  private val url = WY_PHONE_URL.toHttpUrl()
  private fun headers(vararg values:String) = Headers.Builder().apply {
    values.forEach { add("Set-Cookie",it) }
  }.build()
  private fun json(text:String) = Json.parseToJsonElement(text).jsonObject
  private val session = json("""{"cookie":"MUSIC_U=fixture","uid":42}""")

  @Test fun repeatedHeadersKeepOnlyLiveMatchingCookies() {
    val fields = headers("MUSIC_U=; Max-Age=0; Path=/", "MUSIC_U=fixture==; Path=/; HttpOnly; Secure",
      "__csrf=test; Path=/; Expires=Wed, 09 Jun 2038 10:18:14 GMT", "other=test; Path=/private")
    assertEquals("MUSIC_U=fixture==; __csrf=test",wyPhoneCookies(url,fields,0))
    assertEquals("",wyPhoneCookies("https://example.org/".toHttpUrl(),fields))
    assertEquals("",wyPhoneCookies(url,headers("MUSIC_U=fixture; Path=/","MUSIC_U=; Max-Age=0; Path=/")))
    assertEquals("",wyPhoneCookies(url,headers("MUSIC_U=test; Path=/; Domain=example.org")))
  }

  @Test fun successfulLoginVerifiesOnceAndSavesOnceEvenWithoutProfile() = runBlocking {
    var submits=0
    var checks=0
    var saves=0
    completeWyLogin({submits++;session},{ checks++;assertEquals("MUSIC_U=fixture",it)
      json("""{"account":{"id":"42"}}""") }) { _,account ->
      saves++
      assertTrue(account.verified)
      assertEquals("42",account.uid)
    }
    assertEquals(listOf(1,1,1),listOf(submits,checks,saves))
  }

  @Test fun missingSessionOrWrongIdentityNeverReplacesAnAccount() = runBlocking {
    for(result in listOf(session,json("""{"cookie":"OTHER_MUSIC_U=test"}"""))) {
      val failure=runCatching {
        completeWyLogin({result},{ if(result!==session) fail("unexpected verification")
          json("""{"profile":{"userId":99}}""") }) { _,_-> fail("unexpected save") }
      }.exceptionOrNull()
      assertTrue(failure is WyPhoneFailure)
    }
  }

  @Test fun challengeOffersOfficialWebLoginWithoutRetryOrAccountChange() = runBlocking {
    var submissions = 0
    val failure = runCatching {
      completeWyLogin({
        submissions++
        throw MusicScriptDiagnostics.error("private fixture", "PARSE", "8821", true)
      }, { error("unexpected verification") }, { _,_ -> error("unexpected save") })
    }.exceptionOrNull() as WyPhoneFailure
    assertEquals(1,submissions)
    assertTrue(failure.offerWebLogin)
    assertTrue(failure.hint.contains("8821"))
    assertFalse(failure.hint.contains("private fixture"))
  }

  @Test fun errorsAreStageSpecificAndNeverEchoServiceText() = runBlocking {
    for(stage in listOf("提交短信验证码","核验网易云账号","保存登录状态")) {
      val failure=runCatching { wyLoginStep(stage) {
        throw MusicResolutionException(MusicFailureKind.PARSE,"fixture-secret",businessCode="123")
      } }.exceptionOrNull() as WyPhoneFailure
      assertFalse(failure.offerWebLogin)
      assertTrue(failure.hint.contains(stage))
      assertTrue(failure.hint.contains("123"))
      assertFalse(failure.hint.contains("fixture-secret"))
    }
    val cancelled=CancellationException("cancelled")
    assertSame(cancelled,runCatching { wyLoginStep("test"){throw cancelled} }.exceptionOrNull())
  }
}
