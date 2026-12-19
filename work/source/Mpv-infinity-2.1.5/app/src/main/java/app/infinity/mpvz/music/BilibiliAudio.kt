/* SPDX-License-Identifier: AGPL-3.0-or-later */
package app.infinity.mpvz.music

import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.doubleOrNull
import kotlinx.serialization.json.longOrNull
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull

internal fun JsonObject.biliText(key: String) = (this[key] as? JsonPrimitive)?.contentOrNull.orEmpty()

/** Keep only complete, unencrypted DASH audio supplied by the current viewer's play response. */
internal object BilibiliAudio {
  fun secure(raw: String): String? {
    val url = raw.toHttpUrlOrNull() ?: return null
    if (url.username.isNotBlank() || url.password.isNotBlank()) return null
    if (listOf("bilivideo.com", "bilivideo.cn", "bilibili.com").none { url.host == it || url.host.endsWith(".$it") } &&
      url.host != "upos-hz-mirrorakam.akamaized.net") return null
    return when {
      url.isHttps && url.port == 443 -> url.toString()
      !url.isHttps && url.port == 80 -> url.newBuilder().scheme("https").port(443).build().toString()
      else -> null
    }
  }

  fun candidates(part: OnlineSong, data: JsonObject, userAgent: String): List<ResolvedMusic> {
    MusicGrantPolicy.check(data)
    val dash = data["dash"] as? JsonObject
    if (dash != null) MusicGrantPolicy.check(dash)
    val audio = dash?.get("audio")
    if (audio != null && audio !is JsonArray && audio !is kotlinx.serialization.json.JsonNull) {
      throw MusicResolutionException(MusicFailureKind.PARSE, "独立音轨列表格式不正确")
    }
    val tracks = (audio as? JsonArray).orEmpty().filterIsInstance<JsonObject>()
    val rows = tracks.filter { MusicGrantPolicy.restriction(it) == null }
      .sortedByDescending { (it["bandwidth"] as? JsonPrimitive)?.longOrNull ?: 0 }
    if (rows.isEmpty() && tracks.isNotEmpty()) MusicGrantPolicy.check(tracks.first())
    val urls = rows.flatMap { row ->
      val primary = row.biliText("baseUrl").ifBlank { row.biliText("base_url") }
      val backups = (row["backupUrl"] ?: row["backup_url"]) as? JsonArray
      (listOf(primary) + backups.orEmpty().mapNotNull { (it as? JsonPrimitive)?.contentOrNull })
        .mapNotNull(::secure).distinct().take(2)
    }.distinct().take(3)
    if (urls.isEmpty()) throw MusicResolutionException(
      if (rows.isEmpty()) MusicFailureKind.NOT_FOUND else MusicFailureKind.PARSE, "未提供可用的独立 DASH 音轨")
    return urls.map { url ->
      val expiry = url.toHttpUrlOrNull()?.queryParameter("deadline")?.toLongOrNull()
        ?.takeIf { it in 1..Long.MAX_VALUE / 1000 }?.times(1000)
      ResolvedMusic(part, url, "bilibili", "dash",
        headers = mapOf("Referer" to "https://www.bilibili.com/", "User-Agent" to userAgent),
        expiresAtMillis = expiry, clipStartSeconds = (part.raw["clipStart"] as? JsonPrimitive)?.doubleOrNull,
        clipEndSeconds = (part.raw["clipEnd"] as? JsonPrimitive)?.doubleOrNull)
    }
  }
}
