/* SPDX-License-Identifier: AGPL-3.0-or-later */
package app.infinity.mpvz.music

import java.security.SecureRandom
import kotlinx.serialization.json.*

internal data class MusicPlatformRequest(
  val platform: String, val url: String, val trace: MusicPlaybackTrace?,
  val query: Map<String, String> = emptyMap(), val body: JsonObject? = null,
)

/** First-party account and video playback. Never pass cookies to the JS extension runtime or a CDN. */
internal class MusicPlatformPlayback(
  private val request: suspend (MusicPlatformRequest) -> JsonObject,
  private val cookie: (String) -> String,
) {
  private val random = SecureRandom()
  private fun JsonObject.text(vararg keys: String) = PlatformContentCodec.text(this, *keys)
  private fun credentials() = cookie("tx").split(';').mapNotNull {
    val pair = it.trim().split('=', limit = 2)
    if (pair.size == 2) pair[0] to pair[1] else null
  }.toMap()
  private fun uid(c: Map<String, String>) = (c["uin"] ?: c["web_uin"] ?: c["wxuin"]).orEmpty().removePrefix("o")
    .takeIf { it.matches(Regex("[0-9]+")) }

  private suspend fun wy(path: String, query: Map<String, String>, trace: MusicPlaybackTrace?): JsonObject {
    val result = request(MusicPlatformRequest("wy", "https://music.163.com/api/$path", trace, query))
    val code = result.text("code")
    if (code != "200") throw musicBusinessError(code, "网易云 MV 请求未成功", MusicFailureKind.PARSE)
    return result
  }

  private suspend fun qq(
    module: String, method: String, param: JsonObject, trace: MusicPlaybackTrace?,
  ): JsonObject {
    val body = buildJsonObject {
      putJsonObject("comm") {
        put("ct", 24); put("cv", 0); put("format", "json")
        uid(credentials())?.let { put("uin", it) }
      }
      putJsonObject("req_0") { put("module", module); put("method", method); put("param", param) }
    }
    val result = request(MusicPlatformRequest("tx", QQ_ENDPOINT, trace, body = body))
    val code = (result["req_0"] as? JsonObject)?.text("code")
    trace?.record(MusicPlaybackStage.HTTP_BODY, MusicPlaybackOutcome.OK, code = code, detail = method)
    val failed = listOf(result.text("code"), code.orEmpty()).firstOrNull { it.isNotBlank() && it != "0" }
    if (failed != null) throw musicBusinessError(failed, "QQ MV 请求未成功", MusicFailureKind.PARSE)
    return result
  }

  suspend fun account(song: OnlineSong, options: MusicOptions, trace: MusicPlaybackTrace?, offer: MusicOffer) {
    val qualities = musicResolutionQualities(options, listOf("flac", "320k", "128k"))
    val candidates = trace.measure(MusicPlaybackStage.ACCOUNT, detail = "requested=${qualities.joinToString()}") {
      val c = credentials()
      val uid = uid(c)
      val key = c["qqmusic_key"]?.takeIf { it.isNotBlank() } ?: c["qm_keyst"].orEmpty()
      if (uid == null || key.isBlank()) throw MusicResolutionException(MusicFailureKind.AUTH, "QQ 登录凭据不完整")
      if (qualities.isEmpty()) throw MusicResolutionException(MusicFailureKind.NOT_FOUND, "账号不支持请求音质")
      trace?.record(MusicPlaybackStage.ACCOUNT, MusicPlaybackOutcome.OK, detail = "credentials-present")
      val body = QqAccountPlaybackCodec.requestQualities(song, qualities, uid, key, random.nextLong().ushr(1).toString())
      val root = request(MusicPlatformRequest("tx", QQ_ENDPOINT, trace, body = body))
      QqAccountPlaybackCodec.candidates(song, qualities, root, trace)
    }
    for (candidate in candidates) if (offer.offer(candidate)) return
  }

  suspend fun mvDetail(song: OnlineSong, trace: MusicPlaybackTrace? = null): OnlineSong =
    trace.measure(MusicPlaybackStage.DETAIL, detail = "MV ${MusicRedaction.id(song.key)}") {
      require(song.kind == "mv" && song.platform in setOf("wy", "tx"))
      val row = if (song.platform == "wy") {
        require(song.id.matches(Regex("[0-9]+")))
        wy("mv/detail", mapOf("id" to song.id, "type" to "mp4"), trace)["data"] as? JsonObject
      } else {
        require(song.id.matches(Regex("[A-Za-z0-9]+")))
        val result = qq("video.VideoDataServer", "get_video_info_batch", buildJsonObject {
          putJsonArray("vidlist") { add(song.id) }
          putJsonArray("required") { listOf("vid", "name", "duration", "singers", "cover_pic", "related_songs").forEach { add(it) } }
        }, trace)
        ((result["req_0"] as? JsonObject)?.get("data") as? JsonObject)?.get(song.id) as? JsonObject
      }
      val detail = row?.let { MusicMvCodec.item(song.platform, it) }
        ?: throw MusicResolutionException(MusicFailureKind.PARSE, "MV 详情缺失")
      if (detail.id != song.id) throw MusicResolutionException(MusicFailureKind.MATCH_REJECTED, "平台返回了其他 MV")
      detail
    }

  /** Validate the actual MV metadata before requesting a signed URL, including linked IDs. */
  suspend fun video(original: OnlineSong, associated: OnlineSong, trace: MusicPlaybackTrace?): List<ResolvedMusic> {
    val video = when {
      original.kind == "mv" -> original
      associated.platform == "tx" -> associated.copy(id = associated.raw.text("vid"), kind = "mv")
      else -> {
        require(associated.platform == "wy" && associated.id.matches(Regex("[0-9]+")))
        val existing = associated.raw.text("mv", "mvid").toLongOrNull()?.takeIf { it > 0 }
        val id = existing ?: trace.measure(MusicPlaybackStage.DETAIL, detail = "song-mv-association") {
          val result = wy("song/detail/", mapOf("ids" to "[${associated.id}]"), trace)
          val row = (result["songs"] as? JsonArray)?.singleOrNull() as? JsonObject
          if (row == null || row.text("id") != associated.id) throw MusicResolutionException(
            MusicFailureKind.MATCH_REJECTED, "平台未返回对应歌曲",
          )
          row.text("mv", "mvid").toLongOrNull()?.takeIf { it > 0 }
            ?: throw MusicResolutionException(MusicFailureKind.NOT_FOUND, "未关联 MV")
        }
        associated.copy(id = id.toString(), kind = "mv")
      }
    }
    val detail = mvDetail(video, trace)
    if (original.kind != "mv") {
      trace.measure(MusicPlaybackStage.MATCH, kind = MusicFailureKind.MATCH_REJECTED, detail = "mv") {
        val match = MusicRecordingMatch.video(original, detail.title, detail.title + " " + detail.artist, detail.duration.toDouble())
        trace?.match(detail, match)
        if (!match.accepted) throw MusicResolutionException(MusicFailureKind.MATCH_REJECTED, "MV 匹配未通过 ${match.reason}")
      }
    }
    val urls = trace.measure(MusicPlaybackStage.AUDIO, detail = "mv.${video.platform}") {
      if (video.platform == "wy") {
        val data = wy("song/enhance/play/mv/url", mapOf("id" to video.id, "r" to "480"), trace)["data"] as? JsonObject
          ?: throw MusicResolutionException(MusicFailureKind.NOT_FOUND, "未提供 MV 播放地址")
        val code = data.text("code")
        if (data.text("id").let { it.isNotBlank() && it != video.id }) {
          throw MusicResolutionException(MusicFailureKind.MATCH_REJECTED, "网易云返回了其他 MV")
        }
        MusicGrantPolicy.check(data, code)
        if (code.isNotBlank() && code != "200" && code != "0") {
          throw musicBusinessError(code, "MV 未获得播放权限", MusicFailureKind.PERMISSION)
        }
        listOf(MusicMvCodec.secureUrl(data.text("url"), "wy")
          ?: throw MusicResolutionException(MusicFailureKind.PARSE, "网易云未提供可信的 MV 地址"))
      } else {
        val root = qq("music.stream.MvUrlProxy", "GetMvUrls", buildJsonObject {
          putJsonArray("vids") { add(video.id) }; put("request_type", 10003)
          put("guid", random.nextLong().ushr(1).toString()); put("videoformat", 1)
          put("format", 264); put("dolby", 0); put("use_new_domain", 1); put("use_ipv6", 0)
        }, trace)
        MusicMvCodec.qqUrls(root, video.id, trace)
      }
    }
    return urls.map { url ->
      ResolvedMusic(detail, url, "mv.${detail.platform}", "mv",
        headers = mapOf("Referer" to if (detail.platform == "tx") "https://y.qq.com/" else "https://music.163.com/"))
    }
  }

  private companion object { const val QQ_ENDPOINT = "https://u.y.qq.com/cgi-bin/musicu.fcg" }
}
