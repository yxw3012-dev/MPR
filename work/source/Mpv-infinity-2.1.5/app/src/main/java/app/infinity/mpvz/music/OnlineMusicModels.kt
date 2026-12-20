/* SPDX-License-Identifier: AGPL-3.0-or-later */
package app.infinity.mpvz.music

import kotlinx.serialization.Serializable
import kotlinx.serialization.json.JsonObject

val musicPlatforms = linkedMapOf("all" to "全部平台", "wy" to "网易云", "tx" to "QQ 音乐", "kg" to "酷狗", "kw" to "酷我", "mg" to "咪咕", "bili" to "哔哩哔哩")
// Search visibility is separate from provider identity and playback compatibility.
internal val musicSearchPlatforms = musicPlatforms.filterKeys { it !in setOf("kw", "mg") }
internal fun visibleMusicSearchPlatform(platform: String): String =
  platform.takeIf { it in musicSearchPlatforms } ?: "all"
internal fun musicSearchTargets(platform: String, forResolution: Boolean = false): List<String> {
  val available = if (forResolution) musicPlatforms else musicSearchPlatforms
  val selected = if (forResolution) platform else visibleMusicSearchPlatform(platform)
  return if (selected == "all") available.keys.filter { it != "all" }
    else listOf(selected).filter { it in available }
}
@Serializable data class OnlineSong(
  val platform: String, val id: String, val title: String, val artist: String = "", val album: String = "",
  val cover: String = "", val duration: Int = 0, val raw: JsonObject = JsonObject(emptyMap()), val kind:String="song",
) { val key get() = "$platform:${if(kind=="song")"" else "$kind:"}$id"; val identity get() = "lxmusic://$platform/${android.net.Uri.encode(if(kind=="song")id else "$kind:$id")}" }
@Serializable data class MusicSource(
  val id: String, val name: String, val version: String, val enabled: Boolean = true,
  val origin: String = "", val updateUrl: String = "", val platforms: Map<String, List<String>> = emptyMap(),
  val status: String = "待检测", val digest: String = "", val authorization: MusicSourceAuthorization? = null,
  val versionedFile: Boolean = false, val versionRevision: Long = 0,
  val confirmedUpdateUrl: String = "", val lastFetchedUrl: String = "",
  val previousVersion: MusicSource? = null,
  val musicFree: Boolean = false,
)
/** Online playback preferences, independent of the availability/authorization of each backend. */
@Serializable data class MusicPlaybackFamilies(
  val official: Boolean = true, val scripts: Boolean = true, val bili: Boolean = false,
)
@Serializable data class MusicOptions(
  val quality: String = "320k", val autoSwitch: Boolean = true, val downgrade: Boolean = true,
  val crossPlatform: Boolean = true, val attempts: Int = 3, val timeoutSeconds: Int = 15, val lockedSource: String = "", val audioCacheMb: Int = 256,
  val playbackFamilies: MusicPlaybackFamilies = MusicPlaybackFamilies(),
)
@Serializable data class OnlineCollection(val song: OnlineSong, val favorite: Boolean = false, val lastPlayed: Long = 0)
data class ResolvedMusic(val song: OnlineSong, val url: String, val source: String, val quality: String, val headers: Map<String,String> = emptyMap(),
  val contextRevision: Long = -1, val sourceDigest: String = "", val expiresAtMillis: Long? = null,
  val clipStartSeconds:Double?=null,val clipEndSeconds:Double?=null, val noStore:Boolean=false)
data class MusicPage(val songs: List<OnlineSong>, val hasMore: Boolean, val warnings: List<String> = emptyList()) {
  val incompleteWithoutResults: Boolean get() = songs.isEmpty() && warnings.isNotEmpty()
  val searchWarning: String? get() = warnings.takeIf { it.isNotEmpty() }?.joinToString("；", prefix="部分平台暂不可用：")
}

/** Catalog adapters normalize to seconds or an M:SS / H:MM:SS interval. Treat invalid data as
 * unknown instead of silently reinterpreting a malformed timestamp as a short recording. */
internal fun musicDurationSeconds(value: String): Int {
  val raw = value.trim()
  if (':' !in raw) return raw.toDoubleOrNull()?.takeIf { it.isFinite() && it in 0.0..604800.0 }?.toInt() ?: 0
  val parts = raw.split(':')
  if (parts.size !in 2..3) return 0
  var result = 0L
  for ((index, field) in parts.withIndex()) {
    val n = field.toIntOrNull()?.takeIf { it >= 0 } ?: return 0
    if (index > 0 && n >= 60) return 0
    result = result * 60 + n
    if (result > 604800) return 0
  }
  return result.toInt()
}
