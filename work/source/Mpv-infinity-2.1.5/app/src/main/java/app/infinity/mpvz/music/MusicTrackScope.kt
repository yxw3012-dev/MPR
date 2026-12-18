package app.infinity.mpvz.music

import java.security.MessageDigest

/** Keep online track ownership identical in the player and the MediaSpace library. */
internal object MusicTrackScope {
  fun owner(uid: String?): String = MessageDigest.getInstance("SHA-256")
    .digest((uid?.takeIf { it.isNotBlank() }?.let { "uid:$it" } ?: "public").toByteArray(Charsets.UTF_8))
    .joinToString("") { "%02x".format(it) }

  fun prefix(platform: String, uid: String?): String = "online:$platform:${owner(uid)}:"
  fun trackId(platform: String, uid: String?, kind: String, id: String): String =
    prefix(platform, uid) + "$kind:$id"
}
