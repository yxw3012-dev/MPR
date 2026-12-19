/* SPDX-License-Identifier: AGPL-3.0-or-later */
package app.infinity.mpvz.music

import app.infinity.mpvz.data.network.proxy.HttpByteRange
import java.io.ByteArrayInputStream
import java.io.FilterInputStream
import java.io.InputStream

/**
 * FFmpeg may probe an Ogg/MP4 index with multiple overlapping requests at the end of a file.
 * Keep one immutable, fully received suffix for this ticket only. No extra fetch, no disk writes.
 * MP3 often probes the last ID3 tag, then reopens almost the whole file twice. While starting
 * playback with no disk staging, a small representation can fit in a temporary bounded window.
 */
internal class MusicRangeWindow(
  private val capacity: Int = 512 * 1024,
  private val clock: () -> Long = System::currentTimeMillis,
  private val startupBudget: () -> Long = {
    val heap = Runtime.getRuntime()
    val headroom = (heap.maxMemory() - heap.totalMemory() + heap.freeMemory()).coerceAtLeast(0)
    minOf(4L * 1024 * 1024, heap.maxMemory() / 64, headroom / 16)
  },
) {
  internal data class Slice(val range: HttpByteRange, val total: Long, val mime: String, val input: InputStream)
  private data class Suffix(
    val bytes: ByteArray, val total: Long, val mime: String, val lifetime: MusicMediaLifetime,
  )
  private var suffix: Suffix? = null
  private var disabled = false
  @Volatile private var loading = true
  private var writer: Any? = null
  private var size = -1L
  private var version: String? = null

  @Synchronized fun started() {
    loading = false
    if ((suffix?.bytes?.size ?: 0) > capacity) suffix = null
  }

  @Synchronized fun close() {
    loading = false
    disabled = true
    suffix = null
    writer = null
  }

  @Synchronized fun slice(header: String): Slice? {
    val saved = suffix ?: return null
    if (!saved.lifetime.valid(clock())) {
      suffix = null
      return null
    }
    val range = HttpByteRange.parse(header, saved.total) ?: return null
    val offset = range.start - (saved.total - saved.bytes.size)
    if (offset < 0) return null
    return Slice(range, saved.total, saved.mime,
      ByteArrayInputStream(saved.bytes, offset.toInt(), range.length.toInt()))
  }

  fun capture(
    media: MusicMedia, input: InputStream, allowFull: Boolean = false,
    lifetime: MusicMediaLifetime = media.lifetime,
  ): InputStream {
    val response = media.response
    val length = media.length
    val range = response.header("Content-Range")?.trim()
    val total = if (media.whole) length else range?.substringAfterLast('/')?.toLongOrNull() ?: -1
    val end = if (media.whole) total - 1 else range?.substringBefore('/')?.substringAfterLast('-')?.toLongOrNull()
    val validator = response.header("ETag") ?: response.header("Last-Modified")
    val token = Any()
    val extended = allowFull && loading && media.whole && length > capacity &&
      media.mime.lowercase(java.util.Locale.ROOT) in PROBE_TYPES && length <= startupBudget()
    val keep = if (extended) length.toInt() else minOf(length.coerceAtLeast(0), capacity.toLong()).toInt()
    synchronized(this) {
      // A signed URL may be rebound by the server. Never splice index bytes from a different file.
      if ((size >= 0 && total >= 0 && size != total) ||
          (version != null && validator != null && version != validator)) {
        close()
        throw MusicResolutionException(MusicFailureKind.EXPIRED, "同一播放地址的资源版本或长度已变化",
          httpStatus = response.code)
      }
      if (total >= 0) size = total
      if (validator != null) version = validator
      if (!lifetime.valid(clock())) close()
      if (disabled || keep <= 0 || total <= 0) return input
      if (end != total - 1 || writer != null || (suffix?.bytes?.size ?: 0) >= keep) return input
      writer = token
    }
    return object : FilterInputStream(input) {
      private var read = 0L
      private var buffer: ByteArray? = null

      override fun read(): Int {
        val one = ByteArray(1)
        return if (read(one, 0, 1) < 0) -1 else one[0].toInt() and 255
      }
      override fun read(b: ByteArray, off: Int, len: Int): Int {
        val n = `in`.read(b, off, len)
        if (n <= 0) return n
        if (extended && !loading) {
          buffer = null
          return n
        }
        read += n
        val covered = read - (length - keep)
        if (covered in 1..keep.toLong()) {
          val count = minOf(n, covered.toInt())
          val bytes = buffer ?: ByteArray(keep).also { buffer = it }
          b.copyInto(bytes, covered.toInt() - count, off + n - count, off + n)
          if (read == length) synchronized(this@MusicRangeWindow) {
            if (writer === token) {
              if ((!extended || loading) && lifetime.valid(clock())) {
                suffix = Suffix(bytes, total, media.mime, lifetime)
              }
              writer = null
            }
          }
        }
        return n
      }
      override fun close() {
        synchronized(this@MusicRangeWindow) { if (writer === token) writer = null }
        buffer = null
        super.close()
      }
    }
  }

  private companion object {
    val PROBE_TYPES = setOf("audio/mpeg", "audio/mp3", "audio/ogg", "application/ogg", "audio/mp4", "video/mp4")
  }
}
