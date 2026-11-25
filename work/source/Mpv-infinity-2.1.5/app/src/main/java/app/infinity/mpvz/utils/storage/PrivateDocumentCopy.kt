/* SPDX-License-Identifier: AGPL-3.0-or-later */
package app.infinity.mpvz.utils.storage

import java.io.File
import java.io.FileOutputStream
import java.io.IOException
import java.io.InputStream

/** Copies into an unpublished staging file; callers commit it only after this succeeds. */
object PrivateDocumentCopy {
  fun safeName(providerName: String): String =
    providerName.replace('\\', '/').substringAfterLast('/')
      .filter { it >= ' ' && it != ':' }.take(160)
      .takeUnless { it.isBlank() || it == "." || it == ".." } ?: "video"

  fun copy(
    input: InputStream,
    destination: File,
    expectedSize: Long?,
    checkCancellation: () -> Unit,
    onProgress: (Float) -> Unit,
  ): Long {
    try {
      var copied = 0L
      FileOutputStream(destination).use { output ->
        val buffer = ByteArray(256 * 1024)
        var lastProgressNanos = 0L
        while (true) {
          checkCancellation()
          val count = input.read(buffer)
          if (count < 0) break
          if (count == 0) continue
          output.write(buffer, 0, count)
          copied += count
          val fraction = expectedSize?.takeIf { it > 0 }?.let { copied.toFloat() / it } ?: 0f
          val now = System.nanoTime()
          if (now - lastProgressNanos >= 100_000_000L || copied == expectedSize) {
            onProgress(fraction.coerceIn(0f, 1f))
            lastProgressNanos = now
          }
        }
        output.flush()
        output.fd.sync()
      }
      checkCancellation()
      if (copied == 0L || destination.length() != copied || (expectedSize != null && expectedSize != copied)) {
        throw IOException("Incomplete document copy")
      }
      return copied
    } catch (error: Exception) {
      destination.delete()
      throw error
    }
  }
}
