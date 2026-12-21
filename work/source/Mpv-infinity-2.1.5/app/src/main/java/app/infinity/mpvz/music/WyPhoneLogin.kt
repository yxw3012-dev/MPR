/* SPDX-License-Identifier: AGPL-3.0-or-later */
package app.infinity.mpvz.music

import kotlinx.coroutines.CancellationException
import kotlinx.serialization.json.*
import okhttp3.Cookie
import okhttp3.Headers
import okhttp3.HttpUrl

internal const val WY_PHONE_URL = "https://music.163.com/weapi/login/cellphone"

// Parse individual Set-Cookie fields before the generic JS transport joins repeated headers.
// Never retain attributes, deleted cookies or cookies outside the account API path.
internal fun wyPhoneCookies(url: HttpUrl, headers: Headers, now: Long = System.currentTimeMillis()): String {
  if (url.toString() != WY_PHONE_URL) return ""
  val account = url.resolve("/weapi/nuser/account/get") ?: return ""
  val cookies = linkedMapOf<String, String>()
  for (cookie in Cookie.parseAll(url, headers)) {
    if (!cookie.matches(account)) continue
    if (cookie.expiresAt <= now || cookie.value.isBlank()) cookies.remove(cookie.name)
    else cookies[cookie.name] = cookie.value
  }
  if (cookies["MUSIC_U"].isNullOrBlank()) return ""
  return cookies.entries.joinToString("; ") { (name,value) -> "$name=$value" }
}

internal class WyPhoneFailure(val hint: String, val offerWebLogin: Boolean = false, val platformCode: String? = null) : IllegalStateException(hint)

internal suspend fun <T> wyLoginStep(stage: String, block: suspend () -> T): T {
  try {
    return block()
  } catch (e: CancellationException) {
    throw e
  } catch (e: WyPhoneFailure) {
    throw e
  } catch (e: Exception) {
    val problem = e as? MusicResolutionException
    val code = problem?.businessCode?.takeIf { it.matches(Regex("-?[0-9]{1,12}")) && it != "200" }
      ?: problem?.httpStatus?.takeIf { it in 400..599 }?.toString()
    if (code == "8821") {
      throw WyPhoneFailure(
        "网易云可能需要额外安全验证（8821）。请在网易云官网完成登录，再点「完成登录」。",
        offerWebLogin = true, platformCode = code,
      )
    }
    val suffix = code?.let { "（平台代码 $it）" }.orEmpty()
    val action = when (problem?.kind) {
      MusicFailureKind.RATE_LIMIT -> "请求过于频繁，请稍后重试"
      MusicFailureKind.NETWORK, MusicFailureKind.DNS, MusicFailureKind.TLS, MusicFailureKind.TCP,
      MusicFailureKind.TIMEOUT -> "网络连接异常，请稍后重试"
      else -> if (stage == "保存登录状态") "请检查设备存储空间" else "请稍后重试或使用网页登录"
    }
    throw WyPhoneFailure("$stage 失败$suffix，$action", platformCode = code)
  }
}

internal fun verifiedWyProfile(response: JsonObject, expected: String? = null): MusicAccount {
    val profile = response["profile"] as? JsonObject
    fun id(obj: JsonObject?, name: String) = (obj?.get(name) as? JsonPrimitive)?.contentOrNull
    val actual = listOfNotNull(id(response["account"] as? JsonObject, "id"), id(profile, "userId")).distinct().singleOrNull()
    if (actual == null || !actual.matches(Regex("[1-9][0-9]*")) || expected != null && expected != actual)
      throw WyPhoneFailure("网易云登录会话未通过账号核验，请使用网页登录")
    return MusicAccount(actual, id(profile,"nickname").orEmpty().take(128), id(profile,"avatarUrl").orEmpty().take(2048), true)
}

internal suspend fun completeWyLogin(
  submit: suspend () -> JsonObject,
  verify: suspend (String) -> JsonObject,
  save: suspend (String, MusicAccount) -> Unit,
) {
  val result = wyLoginStep("提交短信验证码", submit)
  val session = (result["cookie"] as? JsonPrimitive)?.contentOrNull.orEmpty()
  if (session.length !in 1..65536 || !Regex("""(?:^|;\s*)MUSIC_U=[^;\s]+""").containsMatchIn(session))
    throw WyPhoneFailure("网易云未返回有效登录凭据，请使用网页登录完成验证")
  val account = wyLoginStep("核验网易云账号") {
    val response = verify(session)
    verifiedWyProfile(response, (result["uid"] as? JsonPrimitive)?.contentOrNull)
  }
  wyLoginStep("保存登录状态") { save(session,account) }
}
