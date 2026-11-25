/* SPDX-License-Identifier: AGPL-3.0-or-later */
package app.infinity.mpvz.music

internal enum class MusicConnectionRetry { REFRESH, NEXT_SOURCE, STOP }

/** Some resolvers return an HTTP 200 error document at the advertised audio URL. */
internal fun musicAudioResponseIsError(contentType:String?):Boolean {
  val mime=contentType.orEmpty().substringBefore(';').trim().lowercase(java.util.Locale.ROOT)
  return mime in setOf("application/json","text/json","text/html","application/xhtml+xml","application/xml","text/xml") || mime.endsWith("+json")
}

/** Bounds actual connection attempts, not the lifetime of a song's response stream. */
internal class MusicConnectionPolicy(autoSwitch: Boolean, attempts: Int, private val lockedSource: String,private val refreshExpired:Boolean=true) {
  val maxAttempts = if (autoSwitch) attempts.coerceIn(1, 5) else 1
  private val refreshed = mutableSetOf<String>()
  fun afterFailure(source: String, status: Int?, completedAttempts: Int): MusicConnectionRetry {
    if (completedAttempts >= maxAttempts) return MusicConnectionRetry.STOP
    if (status != null && status !in 300..399 && status !in setOf(401,403,404,410,429,500,502,503,504)) return MusicConnectionRetry.STOP
    if (refreshExpired && status in setOf(401,403,410) && refreshed.add(source)) return MusicConnectionRetry.REFRESH
    return if (lockedSource.isBlank()) MusicConnectionRetry.NEXT_SOURCE else MusicConnectionRetry.STOP
  }
}

/** Short memory-only quarantine avoids reconnecting to the same known-bad signed URL. */
internal class MusicFailedLinks(private val now: () -> Long = System::currentTimeMillis) {
  private val failedUntil = linkedMapOf<String, Long>()
  @Synchronized fun failed(url: String) {
    failedUntil.entries.removeAll { it.value <= now() }
    if (failedUntil.size >= 64) failedUntil.remove(failedUntil.keys.first())
    failedUntil[url] = now() + 30_000
  }
  @Synchronized fun clear() { failedUntil.clear() }
  @Synchronized fun blocked(url: String): Boolean = (failedUntil[url] ?: 0) > now()
}
