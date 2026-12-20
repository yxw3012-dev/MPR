/* SPDX-License-Identifier: AGPL-3.0-or-later */
package app.infinity.mpvz.music

import java.security.MessageDigest

/** A persistent opaque epoch, committed before account mutations, and the persisted configuration
 * revision separate disk entries across restarts. No credentials or signed links are part of a key. */
internal data class MusicAudioCacheScope(
  val accountEpoch:String, val configurationRevision:Long, val quality:String, val locked:Boolean,
) {
  fun fileKey(identity:String):String? {
    if(locked||accountEpoch.isBlank())return null
    val parts=listOf("mpr-audio-v2",accountEpoch,configurationRevision.toString(),quality,identity)
    return MessageDigest.getInstance("SHA-256").digest(parts.joinToString(""){"${it.length}:$it"}.toByteArray(Charsets.UTF_8))
      .joinToString(""){"%02x".format(it)}
  }
  // A downgraded result or a cross-platform match must not masquerade as the requested recording/quality.
  fun allowsCapture(song:OnlineSong,resolved:ResolvedMusic):Boolean =
    !locked && accountEpoch.isNotBlank() && !resolved.noStore &&
      resolved.headers.keys.all { it.equals("Referer", ignoreCase = true) } &&
      resolved.quality == quality && resolved.song.key == song.key &&
      resolved.source!="bilibili"&&!resolved.source.startsWith("mv.")&&resolved.clipStartSeconds==null&&resolved.clipEndSeconds==null
}

internal fun musicLocalAudio(download:()->java.io.File?,automatic:()->java.io.File?):java.io.File? =
  download() ?: automatic()
