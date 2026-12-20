package app.infinity.mpvz.music

import java.security.MessageDigest

/** Keep online track ownership identical in the player and the MediaSpace library. */
internal object MusicTrackScope {
  fun songId(id: String): Boolean {
    val fields = id.split(':', limit = 5)
    return fields.size == 5 && fields[0] == "online" && fields[1] in musicPlatforms && fields[1] != "all" &&
      fields[2].matches(Regex("[0-9a-f]{64}")) && fields[3] == "song" && validId(fields[1], fields[4])
  }

  private fun validId(platform: String, value: String): Boolean =
    value.length in 1..1024 && value.none { it.isISOControl() || it in "%/?#" } &&
      (':' !in value || platform == "bili" && value.matches(Regex("BV[a-zA-Z0-9]+:[0-9]+")))

  fun playable(song: OnlineSong) = song.kind == "song" && song.platform in musicPlatforms &&
    song.platform != "all" && validId(song.platform, song.id)

  fun validTrack(id: String, uri: String): Boolean {
    val stable = MusicIdentity.stable(uri)
    if (!id.startsWith("online:")) return stable == null
    if (!songId(id) || stable == null || stable.length > 4096) return false
    val fields = id.split(':', limit = 5)
    val parsed = runCatching { java.net.URI(stable) }.getOrNull() ?: return false
    return parsed.rawAuthority == fields[1] && parsed.rawQuery == null && parsed.rawFragment == null &&
      parsed.path == "/" + fields[4]
  }

  fun owner(uid: String?): String = MessageDigest.getInstance("SHA-256")
    .digest((uid?.takeIf { it.isNotBlank() }?.let { "uid:$it" } ?: "public").toByteArray(Charsets.UTF_8))
    .joinToString("") { "%02x".format(it) }

  fun prefix(platform: String, uid: String?): String = "online:$platform:${owner(uid)}:"
  fun trackId(platform: String, uid: String?, kind: String, id: String): String =
    prefix(platform, uid) + "$kind:$id"
}
