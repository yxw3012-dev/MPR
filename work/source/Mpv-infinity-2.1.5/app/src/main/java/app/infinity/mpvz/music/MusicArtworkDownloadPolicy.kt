/* SPDX-License-Identifier: AGPL-3.0-or-later */
package app.infinity.mpvz.music

import java.io.InputStream
import java.io.OutputStream

/** Preserve full cover files while bounding disk use without buffering the image in memory. */
object MusicArtworkDownloadPolicy {
  const val MAX_IMAGE_BYTES = 20L * 1024 * 1024

  fun copy(input: InputStream, output: OutputStream, declaredLength: Long, checkActive: () -> Unit = {}): Long {
    require(declaredLength <= MAX_IMAGE_BYTES) { "Artwork exceeds download limit" }
    val buffer = ByteArray(8192)
    var total = 0L
    while (true) {
      checkActive()
      val count = input.read(buffer)
      if (count < 0) break
      require(total + count <= MAX_IMAGE_BYTES) { "Artwork exceeds download limit" }
      output.write(buffer, 0, count)
      total += count
    }
    require(total > 0) { "Empty artwork response" }
    return total
  }
}
