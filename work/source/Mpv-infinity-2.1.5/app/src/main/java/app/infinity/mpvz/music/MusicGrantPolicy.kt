/* SPDX-License-Identifier: AGPL-3.0-or-later */
package app.infinity.mpvz.music

import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import okhttp3.HttpUrl

/** Only explicit flags from the grant or stream are considered. A paid catalog item can still be
 * playable by its subscriber, but a trial or protected stream must never be turned into a full URL. */
internal object MusicGrantPolicy {
  private val preview = listOf("freeTrialInfo", "trialInfo", "isTrial", "is_preview", "isPreview", "is_trial")
  private val drm = listOf("drm", "isDrm", "is_drm", "drm_tech_type", "drmType", "need_drm")
  private val absent = setOf("", "0", "false", "none", "null")

  private fun flagged(obj: JsonObject, field: String): Boolean = when (val flag = obj[field]) {
    null, JsonNull -> false
    is JsonPrimitive -> flag.content.trim().lowercase() !in absent
    else -> true
  }

  fun restriction(obj: JsonObject): MusicFailureKind? = when {
    preview.any { flagged(obj, it) } -> MusicFailureKind.PREVIEW
    drm.any { flagged(obj, it) } -> MusicFailureKind.PERMISSION
    else -> null
  }

  fun check(obj: JsonObject, code: String? = null) {
    val kind = restriction(obj) ?: return
    throw MusicResolutionException(kind, if (kind == MusicFailureKind.PREVIEW) "平台只提供试听" else "受保护的媒体",
      businessCode = code)
  }

  /** Independently validate the final parsed destination in native code even if a bundled module
   * provided its own Cookie header. Installed extensions never receive the user's account cookie. */
  fun accountDestination(platform: String, address: HttpUrl): Boolean {
    val suffix = when (platform) {
      "wy" -> "music.163.com"
      "tx" -> "qq.com"
      "kg" -> "kugou.com"
      else -> return false
    }
    if (platform == "tx" && address.host !in setOf("u.y.qq.com", "c.y.qq.com", "y.qq.com")) return false
    return address.isHttps && address.port == 443 && address.username.isEmpty() && address.password.isEmpty() &&
      (address.host == suffix || address.host.endsWith(".$suffix"))
  }
}
