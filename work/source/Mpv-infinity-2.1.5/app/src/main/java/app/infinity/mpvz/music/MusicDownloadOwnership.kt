/* SPDX-License-Identifier: AGPL-3.0-or-later */
package app.infinity.mpvz.music

import android.content.Context
import android.net.Uri
import app.infinity.mpvz.BuildConfig
import app.infinity.mpvz.domain.download.DownloadSources
import org.json.JSONObject
import java.security.MessageDigest

/** Persist the owner and track with the physical transfer, rather than in a separate UI store. */
internal object MusicDownloadOwnership {
  private const val SOURCE_PREFIX = "online_music:"
  private val scopedSong = Regex("online:[a-z0-9_-]+:[0-9a-f]{64}:song:.+")

  fun source(trackId: String): String {
    require(scopedSong.matches(trackId)) { "歌曲标识无效，请重新打开列表" }
    return SOURCE_PREFIX + trackId
  }

  fun isScoped(source: String): Boolean = source.startsWith(SOURCE_PREFIX)

  fun trackId(source: String, legacyTrackId: String? = null): String? =
    (when {
      isScoped(source) -> source.removePrefix(SOURCE_PREFIX)
      source == DownloadSources.LINK -> legacyTrackId
      else -> null
    })?.takeIf(scopedSong::matches)

  // The same song in two accounts must not share its final file or .part file.
  fun fileKey(trackId: String): String = MessageDigest.getInstance("SHA-256")
    .digest(trackId.toByteArray(Charsets.UTF_8)).take(10).joinToString("") { "%02x".format(it) }

  fun legacyTrackId(context: Context, identity: String): String? {
    if (!BuildConfig.MEDIA_SPACE_INTEGRATION) return null
    return runCatching {
      val json = JSONObject(context.getSharedPreferences("mediaspace_online_v1", Context.MODE_PRIVATE)
        .getString("state", "{}").orEmpty())
      json.optJSONObject("downloadOwners")?.optString(identity)?.takeIf(scopedSong::matches)
    }.getOrNull()
  }

  fun matchesCurrentAccount(repo: OnlineMusicRepository, source: String, identity: String): Boolean {
    val stored = trackId(source) ?: return false
    val uri = Uri.parse(identity)
    val platform = uri.host ?: return false
    val songId = uri.pathSegments.singleOrNull()?.takeIf { it.isNotBlank() } ?: return false
    if (uri.scheme != "lxmusic") return false
    val account = repo.accounts.value[platform]
    return stored == MusicTrackScope.trackId(platform, account?.uid, "song", songId)
  }
}
