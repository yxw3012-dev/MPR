/* SPDX-License-Identifier: AGPL-3.0-or-later */
package app.infinity.mpvz.music

import java.security.SecureRandom
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.serialization.json.*

internal data class MusicPlatformRequest(
  val platform: String, val url: String, val trace: MusicPlaybackTrace?,
  val query: Map<String, String> = emptyMap(), val body: JsonObject? = null,
  val session: String? = null,
)

/** First-party account playback. Never pass cookies to the JS extension runtime or a CDN. */
internal class MusicPlatformPlayback(
  private val request: suspend (MusicPlatformRequest) -> JsonObject,
  private val cookie: (String) -> String,
) {
  private val random = SecureRandom()
  suspend fun account(song: OnlineSong, options: MusicOptions, trace: MusicPlaybackTrace?, offer: MusicOffer) =
    accountWithSession(song, options, trace, cookie("tx"), offer)

  suspend fun accountWithSession(song: OnlineSong, options: MusicOptions, trace: MusicPlaybackTrace?,
    session: String, offer: MusicOffer) {
    val qualities = accountQualities("tx", options)
    val candidates = trace.measure(MusicPlaybackStage.ACCOUNT, detail = "requested=${qualities.joinToString()}") {
      val login = QqPlaybackLogin.parse(session)
      if (qualities.isEmpty()) throw MusicResolutionException(MusicFailureKind.NOT_FOUND, "账号不支持请求音质")
      trace?.record(MusicPlaybackStage.ACCOUNT, MusicPlaybackOutcome.OK, detail = "credentials-present")
      val body = QqAccountPlaybackCodec.requestQualities(song, qualities, login.uid, login.key, random.nextLong().ushr(1).toString())
      val root = request(MusicPlatformRequest("tx", QQ_ENDPOINT, trace, body = body, session = session))
      QqAccountPlaybackCodec.candidates(song, qualities, root, trace)
    }
    for (candidate in candidates) if (offer.offer(candidate)) return
  }

  private companion object { const val QQ_ENDPOINT = "https://u.y.qq.com/cgi-bin/musicu.fcg" }
}

/** Login validation and playback must agree. Do not generate a toString containing credentials. */
internal class QqPlaybackLogin private constructor(val uid: String, val key: String) {
  companion object {
    fun parse(session: String): QqPlaybackLogin {
      fun invalid(): Nothing = throw MusicResolutionException(MusicFailureKind.AUTH, "QQ 登录信息不完整或冲突，请重新登录")
      if (session.any { it == '\r' || it == '\n' }) invalid()
      val fields = mutableMapOf<String,String>()
      for (field in session.split(';')) {
        val pair = field.trim().split('=', limit = 2)
        if (pair.size == 2 && fields.put(pair[0], pair[1]) != null) invalid()
      }
      val key = fields["qqmusic_key"]?.takeIf { it.isNotBlank() }
        ?: fields["qm_keyst"]?.takeIf { it.isNotBlank() } ?: invalid()
      fun number(name: String): String? {
        val raw = fields[name]?.takeIf { it.isNotBlank() } ?: return null
        val digits = raw.removePrefix("o")
        if (!digits.matches(Regex("[0-9]+")) || digits.all { it == '0' }) invalid()
        return digits.trimStart('0')
      }
      val regular = listOfNotNull(number("uin"), number("web_uin")).distinct()
      val wechat = number("wxuin")
      if (regular.size > 1 || (wechat != null && regular.isNotEmpty()) ||
        (wechat != null) != key.startsWith("W_X")) invalid()
      return QqPlaybackLogin(wechat ?: regular.singleOrNull() ?: invalid(), key)
    }
  }
}

internal fun accountQualities(platform: String, options: MusicOptions) = musicResolutionQualities(options,
  when (platform) {
    "wy" -> listOf("hires", "flac", "320k", "128k")
    "tx" -> listOf("flac", "320k", "128k")
    else -> emptyList()
  })

/** All tiers use one session and the scheduler's original route deadline. */
internal suspend fun wyAccountPlayback(
  song: OnlineSong, options: MusicOptions, trace: MusicPlaybackTrace?,
  request: suspend (String) -> JsonObject,
): ResolvedMusic {
  require(song.platform == "wy")
  val tiers = accountQualities("wy", options)
  for ((index, quality) in tiers.withIndex()) {
    currentCoroutineContext().ensureActive()
    try {
      return trace.measure(MusicPlaybackStage.ACCOUNT, detail = "requested=$quality") {
        val response = request(quality)
        MusicGrantPolicy.check(response)
        val url = MusicMediaUrl.secureUrl(PlatformContentCodec.text(response, "url"), "wy")
          ?: throw MusicResolutionException(MusicFailureKind.PARSE, "网易云账号未返回安全播放地址")
        val granted = when (PlatformContentCodec.text(response, "level")) {
          "hires" -> "hires"
          "lossless" -> "flac"
          "exhigh" -> "320k"
          "standard" -> "128k"
          else -> "platform"
        }
        if (!options.downgrade && granted != quality)
          throw MusicResolutionException(MusicFailureKind.PERMISSION, "账号未获得所选音质")
        val ttl = (response["expi"] as? JsonPrimitive)?.longOrNull
        if ("expi" in response && (ttl == null || ttl <= 0))
          throw MusicResolutionException(MusicFailureKind.EXPIRED, "授权有效期无效")
        trace?.record(MusicPlaybackStage.ACCOUNT, MusicPlaybackOutcome.OK, detail = "granted=$granted")
        ResolvedMusic(song, url, "account.wy", granted,
          expiresAtMillis = ttl?.let { System.currentTimeMillis() + it.coerceAtMost(3600) * 1000 })
      }
    } catch (e: MusicResolutionException) {
      // Do not retry service denials, missing identity, preview, networking or unknown codes.
      if (index == tiers.lastIndex || e.kind != MusicFailureKind.NOT_FOUND ||
        e.businessCode != "200" || e.httpStatus?.let { it != 200 } == true) throw e
      trace?.record(MusicPlaybackStage.RETRY, MusicPlaybackOutcome.START, detail = "quality=${tiers[index + 1]}")
    }
  }
  throw MusicResolutionException(MusicFailureKind.NOT_FOUND, "账号不支持请求音质")
}
