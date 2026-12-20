/* SPDX-License-Identifier: AGPL-3.0-or-later */
package app.infinity.mpvz.music

import java.security.SecureRandom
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
  private fun JsonObject.text(vararg keys: String) = PlatformContentCodec.text(this, *keys)
  private fun credentials(session: String = cookie("tx")) = session.split(';').mapNotNull {
    val pair = it.trim().split('=', limit = 2)
    if (pair.size == 2) pair[0] to pair[1] else null
  }.also { pairs ->
    if (pairs.distinctBy { it.first }.size != pairs.size)
      throw MusicResolutionException(MusicFailureKind.AUTH, "重复的登录字段")
  }.toMap()
  private fun uid(c: Map<String, String>) = (c["uin"] ?: c["web_uin"] ?: c["wxuin"]).orEmpty().removePrefix("o")
    .takeIf { it.matches(Regex("[0-9]+")) }

  suspend fun account(song: OnlineSong, options: MusicOptions, trace: MusicPlaybackTrace?, offer: MusicOffer) {
    val qualities = musicResolutionQualities(options, listOf("flac", "320k", "128k"))
    val candidates = trace.measure(MusicPlaybackStage.ACCOUNT, detail = "requested=${qualities.joinToString()}") {
      val session = cookie("tx")
      val c = credentials(session)
      val uid = uid(c)
      val key = c["qqmusic_key"]?.takeIf { it.isNotBlank() } ?: c["qm_keyst"].orEmpty()
      val regular = listOfNotNull(c["uin"], c["web_uin"]).map { it.removePrefix("o") }.distinct()
      val wechat = !c["wxuin"].isNullOrBlank()
      if (regular.size > 1 || (wechat && regular.isNotEmpty()) || wechat != key.startsWith("W_X") ||
        uid == null || key.isBlank()) throw MusicResolutionException(MusicFailureKind.AUTH, "QQ 登录凭据不完整")
      if (qualities.isEmpty()) throw MusicResolutionException(MusicFailureKind.NOT_FOUND, "账号不支持请求音质")
      trace?.record(MusicPlaybackStage.ACCOUNT, MusicPlaybackOutcome.OK, detail = "credentials-present")
      val body = QqAccountPlaybackCodec.requestQualities(song, qualities, uid, key, random.nextLong().ushr(1).toString())
      val root = request(MusicPlatformRequest("tx", QQ_ENDPOINT, trace, body = body, session = session))
      QqAccountPlaybackCodec.candidates(song, qualities, root, trace)
    }
    for (candidate in candidates) if (offer.offer(candidate)) return
  }

  private companion object { const val QQ_ENDPOINT = "https://u.y.qq.com/cgi-bin/musicu.fcg" }
}
