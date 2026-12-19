/* SPDX-License-Identifier: AGPL-3.0-or-later */
package app.infinity.mpvz.music

/** Some resolvers return an HTTP 200 error document at the advertised audio URL. */
internal fun musicAudioResponseIsError(contentType:String?):Boolean {
  val mime=contentType.orEmpty().substringBefore(';').trim().lowercase(java.util.Locale.ROOT)
  return mime in setOf("application/json","text/json","text/html","application/xhtml+xml","application/xml","text/xml") || mime.endsWith("+json")
}

/** Route settings and a separate hard limit for multiple media offers from one provider. */
internal class MusicConnectionPolicy(options: MusicOptions) {
  val maxAttempts = if (options.autoSwitch) options.attempts.coerceIn(1, 5) else 1
  private val attempted = hashSetOf<String>()
  @Volatile var exhausted = false
    private set

  /** Called with the media mutex held. Duplicated URLs do not consume a connection. */
  fun admit(url: String, reserved: Int = 0): Boolean {
    if (url in attempted) return false
    if (attempted.size >= MAX_MEDIA - reserved.coerceIn(0, MAX_MEDIA - 1)) {
      throw MusicResolutionException(MusicFailureKind.BUDGET,
        if (exhausted) "已达到媒体连接上限" else "为其他音源保留媒体连接名额")
    }
    attempted += url
    exhausted = attempted.size == MAX_MEDIA
    return true
  }

  private companion object { const val MAX_MEDIA = 6 }
}

/** Short memory-only quarantine. Keep a fingerprint, never a second copy of a signed URL. */
internal class MusicFailedLinks(now: () -> Long = { System.nanoTime() / 1_000_000 }) {
  private val cooldown = MusicResolutionCooldown<String>(30_000, 64, now)
  fun failed(url: String) = cooldown.failed(MusicRedaction.id(url))
  fun clear() = cooldown.clear()
  fun blocked(url: String) = cooldown.blocked(MusicRedaction.id(url))
}
