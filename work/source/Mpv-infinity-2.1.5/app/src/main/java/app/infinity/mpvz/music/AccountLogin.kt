/* SPDX-License-Identifier: AGPL-3.0-or-later */
package app.infinity.mpvz.music

internal class WebLoginFailure(message: String) : IllegalStateException(message)

internal fun webLoginEndpoint(platform: String) = when (platform) {
  "tx" -> "https://u.y.qq.com/cgi-bin/musicu.fcg"
  "wy" -> "https://music.163.com/weapi/nuser/account/get"
  "kg" -> "https://www.kugou.com/"
  else -> throw WebLoginFailure("不支持该平台")
}

private val qqFields = setOf("uin", "web_uin", "wxuin", "qqmusic_key", "qm_keyst")
private val wyFields = setOf("MUSIC_U", "MUSIC_A", "MUSIC_R_T", "MUSIC_SNS", "__csrf")
private val kgFields = setOf("userid", "token", "KUGOU_API_USERID", "kugouid", "user_id", "KUGOU_API_TOKEN", "KuGoo")

internal fun loginCookieName(platform: String, name: String): Boolean = when (platform) {
  "tx" -> name in qqFields
  "wy" -> name in wyFields
  "kg" -> kgFields.any { it.equals(name, true) }
  else -> false
}

internal fun webLoginSession(platform: String, candidate: String): String {
  if (candidate.isBlank()) throw WebLoginFailure("未读到登录信息，请先完成平台网页登录")
  if (candidate.length > 65536 || candidate.any { it == '\r' || it == '\n' })
    throw WebLoginFailure("登录信息格式异常，请重新登录")
  val fields = linkedMapOf<String, MutableSet<String>>()
  for (field in candidate.split(';').map(String::trim).filter(String::isNotEmpty)) {
    val name = field.substringBefore('=').trim()
    if (name.isBlank() || '=' !in field) throw WebLoginFailure("登录信息不完整，请重新登录")
    val value = field.substringAfter('=')
    if (value.isNotBlank()) fields.getOrPut(name) { linkedSetOf() }.add(value)
  }
  // A WebView cookie header has no domain/path metadata. Never guess between
  // different credentials. Omit ambiguous preferences and analytics entirely.
  val session = linkedMapOf<String, String>()
  for ((name, values) in fields) {
    if (values.size == 1) {
      session[name] = values.first()
      continue
    }
    if (!loginCookieName(platform, name)) continue
    if (platform == "tx" && name in setOf("uin","web_uin","wxuin")) {
      val ids = values.map { it.removePrefix("o").trimStart('0') }.distinct()
      if (ids.singleOrNull()?.matches(Regex("[0-9]+")) == true) {
        session[name] = values.first()
        continue
      }
    }
    throw WebLoginFailure("检测到多份账号凭据，请重置网页登录后重新授权")
  }
  if (session.isEmpty()) throw WebLoginFailure("未读到登录信息，请先完成平台网页登录")
  if (platform == "kg") {
    val credentials = session.filterKeys { loginCookieName(platform, it) }
      .map { (key,value) -> KugouAccountApi.parseCredentials("$key=$value") }
    for (key in listOf("userid","token")) {
      if (credentials.mapNotNull { it[key] }.distinct().size > 1)
        throw WebLoginFailure("检测到多份账号凭据，请重置网页登录后重新授权")
    }
  }
  return session.entries.joinToString("; ") { it.key + "=" + it.value }
}

internal class LoginProgress(private val platform: String, origin: String, sink: MusicReportSink) {
  private val trace = MusicPlaybackTrace(sink).apply { entry(origin) }
  var stage = ""
    private set

  fun mark(value: String) {
    stage = value
    trace.login(platform, stage, stage in setOf("PROFILE","SAVE","VERIFIED"), stage == "SAVE" || stage == "VERIFIED")
    trace.record(MusicPlaybackStage.ACCOUNT, MusicPlaybackOutcome.START)
  }

  fun finish(error: Exception? = null) {
    if (error == null) trace.login(platform, "VERIFIED", true, true)
    val code = (error as? MusicResolutionException)?.businessCode
      ?: (error as? WyPhoneFailure)?.platformCode
    trace.record(MusicPlaybackStage.ACCOUNT, if (error == null) MusicPlaybackOutcome.OK else MusicPlaybackOutcome.ERROR,
      code = code?.takeIf { it.matches(Regex("-?[0-9]{1,12}")) })
    trace.publish(if (error == null) MusicResult.READY else MusicResult.FAILED)
  }
}
