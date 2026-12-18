/* SPDX-License-Identifier: AGPL-3.0-or-later */
package app.infinity.mpvz.music

import kotlinx.serialization.json.*
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull

/** One first-party VKey operation, in preference order. Only links granted for this song are offered. */
internal object QqAccountPlaybackCodec {
  private fun JsonObject.text(key: String) = (get(key) as? JsonPrimitive)?.contentOrNull.orEmpty()
  private val formats = mapOf("128k" to ("M500" to ".mp3"), "320k" to ("M800" to ".mp3"), "flac" to ("F000" to ".flac"))
  private val validId = Regex("[A-Za-z0-9]+")

  private fun filename(song: OnlineSong, quality: String): String {
    val (prefix, extension) = requireNotNull(formats[quality]) { "QQ 账号暂不支持请求的音质" }
    val media = (song.raw["file"] as? JsonObject)?.text("media_mid").orEmpty()
      .ifBlank { song.raw.text("strMediaMid") }.ifBlank { song.raw.text("media_mid") }
    require(media.isBlank() || media.matches(validId)) { "QQ 媒体标识无效" }
    return prefix + media.ifBlank { song.id + song.id } + extension
  }

  fun requestQualities(song: OnlineSong, qualities: List<String>, uid: String, key: String, guid: String): JsonObject {
    require(qualities.size in 1..3 && qualities.distinct().size == qualities.size)
    require(song.platform == "tx" && song.id.matches(validId)) { "QQ 歌曲标识无效" }
    require(uid.matches(Regex("[0-9]+")) && key.isNotBlank()) { "QQ 登录信息不完整，请重新登录" }
    return buildJsonObject {
      putJsonObject("comm") {
        put("ct", 24)
        put("cv", 0)
        put("format", "json")
        put("uin", uid)
        put("authst", key)
        put("tmeLoginType", if (key.startsWith("W_X")) 1 else 2)
      }
      putJsonObject("req_0") {
        put("module", "music.vkey.GetVkey")
        put("method", "UrlGetVkey")
        putJsonObject("param") {
          put("uin", uid)
          put("guid", guid)
          put("ctx", 0)
          putJsonArray("songmid") { qualities.forEach { add(song.id) } }
          putJsonArray("songtype") { qualities.forEach { add((song.raw["type"] as? JsonPrimitive)?.intOrNull ?: 0) } }
          putJsonArray("filename") { qualities.forEach { add(filename(song, it)) } }
        }
      }
      putJsonObject("cdn") {
        put("module", "music.audioCdnDispatch.cdnDispatch")
        put("method", "GetCdnDispatch")
        putJsonObject("param") {
          put("guid", guid)
          put("uid", "0")
          put("use_new_domain", 1)
          put("use_ipv6", 1)
        }
      }
    }
  }

  fun candidates(
    song: OnlineSong, qualities: List<String>, root: JsonObject, trace: MusicPlaybackTrace? = null,
    now: Long = System.currentTimeMillis(),
  ): List<ResolvedMusic> {
    val operation = root["req_0"] as? JsonObject
    val code = listOf(root.text("code"), operation?.text("code").orEmpty()).firstOrNull { it.isNotBlank() && it != "0" }
    if (code != null) throw musicBusinessError(code, "QQ 播放授权失败", MusicFailureKind.PERMISSION)
    if (operation?.text("code") != "0") throw MusicResolutionException(MusicFailureKind.PARSE, "QQ 缺少播放授权结果")
    val data = operation["data"] as? JsonObject ?: throw MusicResolutionException(MusicFailureKind.PARSE, "QQ 缺少播放授权内容")
    MusicGrantPolicy.check(data)
    val rows = data["midurlinfo"] as? JsonArray ?: throw MusicResolutionException(MusicFailureKind.PARSE, "QQ 播放授权列表格式不正确")
    val cdn = (root["cdn"] as? JsonObject)?.get("data") as? JsonObject
    val nodes = ((data["sip"] as? JsonArray).orEmpty() + (cdn?.get("sip") as? JsonArray).orEmpty())
      .take(16).mapNotNull { (it as? JsonPrimitive)?.contentOrNull?.toHttpUrlOrNull() }
    val expiry = (data["expiration"] as? JsonPrimitive)?.longOrNull?.takeIf { it > 0 }?.coerceAtMost(7200)?.let { now + it * 1000 }
    val granted = mutableListOf<ResolvedMusic>()
    var failure: MusicResolutionException? = null
    for ((index, quality) in qualities.withIndex()) {
      val expected = filename(song, quality)
      val prefix = formats.getValue(quality).first
      val row = rows.asSequence().filterIsInstance<JsonObject>().firstOrNull { it.text("filename") == expected }
        ?: rows.asSequence().filterIsInstance<JsonObject>().firstOrNull { it.text("filename").startsWith(prefix) }
        ?: (rows.getOrNull(index) as? JsonObject)?.takeIf { it.text("filename").isBlank() }
        ?: continue
      val result = row.text("result")
      try {
        if ((row.text("songmid").isNotBlank() && row.text("songmid") != song.id) ||
          (row.text("songmid").isBlank() && row.text("filename") != expected)) {
          throw MusicResolutionException(MusicFailureKind.MATCH_REJECTED, "QQ 返回的歌曲标识不符", businessCode = result)
        }
        MusicGrantPolicy.check(row, result)
        if (result != "0") throw musicBusinessError(result, "QQ 账号未获得该音质播放授权", MusicFailureKind.PERMISSION)
        val path = row.text("purl")
        if (path.isBlank()) throw MusicResolutionException(MusicFailureKind.NOT_FOUND, "QQ 未授予完整音频链接", businessCode = result)
        val absolute = path.toHttpUrlOrNull()
        val targets = if (absolute != null) listOf(absolute) else nodes.mapNotNull { it.resolve(path) }
        val urls = targets.filter { it.host.endsWith(".qq.com") }
          .mapNotNull { MusicMvCodec.secureUrl(it.toString(), "tx") }.distinct().take(2)
        if (urls.isEmpty()) throw MusicResolutionException(MusicFailureKind.PARSE, "QQ 未提供可用的安全音频服务器")
        for (url in urls) {
          granted += ResolvedMusic(song, url, "account.tx", quality,
            headers = mapOf("Referer" to "https://y.qq.com/"), expiresAtMillis = expiry)
        }
        trace?.record(MusicPlaybackStage.ACCOUNT, MusicPlaybackOutcome.OK, detail = "granted=$quality",
          code = result, count = urls.size)
      } catch (error: MusicResolutionException) {
        failure = error
        trace?.error(MusicPlaybackStage.ACCOUNT, error, detail = "quality=$quality")
      }
    }
    if (granted.isEmpty()) throw failure ?: MusicResolutionException(MusicFailureKind.NOT_FOUND, "QQ 未返回对应音质的播放链接")
    return granted.distinctBy { it.url }
  }
}
