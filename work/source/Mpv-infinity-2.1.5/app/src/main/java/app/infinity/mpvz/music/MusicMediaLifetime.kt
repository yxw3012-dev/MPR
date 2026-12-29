/* SPDX-License-Identifier: AGPL-3.0-or-later */
package app.infinity.mpvz.music

import java.io.File
import okhttp3.Response

/** A playback cache is private to one configuration. Never persist a URL or extend an HTTP grant. */
internal data class MusicMediaLifetime(val received: Long, val expires: Long) {
  fun valid(now: Long) = received >= 0 && now in received until expires && expires - received <= LIMIT_MS

  fun limitedBy(grant: Long?) = if (grant == null) this else copy(expires = minOf(expires, grant))

  // Encode the absolute bounds in the name, keeping lastModified available for LRU. Renaming a
  // complete transfer publishes bytes and lifetime together without an orphanable metadata file.
  fun file(directory: File, key: String) = File(directory, "$key.$received.$expires.audio")

  // 自动缓存随同长度一次性发布。旧文件缺少长度证据，不再用于自动播放。
  fun file(directory: File, key: String, length: Long) =
    File(directory, "$key.$received.$expires.$length.audio")

  companion object {
    private const val LIMIT_MS = 24 * 60 * 60_000L
    fun local(now: Long) = MusicMediaLifetime(now, now + LIMIT_MS)

    fun read(file: File): MusicMediaLifetime? {
      val parts = file.name.split('.')
      if (parts.size !in 4..5 || parts.last() != "audio") return null
      if (parts.size == 5) {
        val expected = parts[3].toLongOrNull() ?: return null
        if (expected <= 0 || file.length() != expected) return null
      }
      return MusicMediaLifetime(parts[1].toLongOrNull() ?: return null, parts[2].toLongOrNull() ?: return null)
    }

    fun from(response: Response, now: Long = System.currentTimeMillis()): MusicMediaLifetime {
      val received = response.receivedResponseAtMillis.takeIf { it > 0 } ?: now
      val blocked = MusicMediaLifetime(received, received)
      val control = response.cacheControl
      if (control.noStore || control.noCache || control.maxAgeSeconds == 0) return blocked
      val date = response.headers.getDate("Date")?.time ?: received
      val lifetime = when {
        control.maxAgeSeconds > 0 -> control.maxAgeSeconds * 1_000L
        response.header("Expires") != null -> (response.headers.getDate("Expires")?.time ?: return blocked) - date
        control.mustRevalidate -> return blocked
        else -> LIMIT_MS
      }
      val age = response.header("Age")?.trim()?.let {
        val seconds = it.toLongOrNull()?.takeIf { n -> n in 0..Int.MAX_VALUE.toLong() } ?: return blocked
        seconds * 1_000L
      } ?: 0L
      val transit = response.sentRequestAtMillis.takeIf { it in 1..received }?.let { received - it } ?: 0L
      val remaining = lifetime - maxOf(0L, received - date, age + transit)
      if (remaining <= 0) return blocked
      return MusicMediaLifetime(received, received + remaining.coerceAtMost(LIMIT_MS))
    }
  }
}
