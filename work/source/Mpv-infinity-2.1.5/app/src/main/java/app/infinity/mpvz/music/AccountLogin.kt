/* SPDX-License-Identifier: AGPL-3.0-or-later */
package app.infinity.mpvz.music

internal class WebLoginFailure(message: String) : IllegalStateException(message)

internal fun webLoginEndpoint(platform: String) = when (platform) {
  "tx" -> "https://u.y.qq.com/cgi-bin/musicu.fcg"
  "wy" -> "https://music.163.com/weapi/nuser/account/get"
  "kg" -> "https://www.kugou.com/"
  else -> throw WebLoginFailure("不支持该平台")
}

internal fun webLoginSession(candidate: String): String {
  if (candidate.isBlank()) throw WebLoginFailure("未读到登录信息，请先完成平台网页登录")
  if (candidate.length > 65536 || candidate.any { it == '\r' || it == '\n' })
    throw WebLoginFailure("登录信息格式异常，请重新登录")
  val fields = linkedMapOf<String, String>()
  for (field in candidate.split(';').map(String::trim).filter(String::isNotEmpty)) {
    val name = field.substringBefore('=').trim()
    if (name.isBlank() || '=' !in field) throw WebLoginFailure("登录信息不完整，请重新登录")
    val value = field.substringAfter('=')
    if (name in fields && fields[name] != value) throw WebLoginFailure("存在冲突的登录信息，请退出平台后重新登录")
    fields[name] = value
  }
  if (fields.isEmpty()) throw WebLoginFailure("未读到登录信息，请先完成平台网页登录")
  return fields.entries.joinToString("; ") { it.key + "=" + it.value }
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
      ?: error?.message?.let { Regex("平台代码 (-?[0-9]+)|（(8821)）").find(it)?.groupValues?.drop(1)?.firstOrNull(String::isNotEmpty) }
    trace.record(MusicPlaybackStage.ACCOUNT, if (error == null) MusicPlaybackOutcome.OK else MusicPlaybackOutcome.ERROR,
      code = code?.takeIf { it.matches(Regex("-?[0-9]{1,12}")) })
    trace.publish(if (error == null) MusicResult.READY else MusicResult.FAILED)
  }
}
