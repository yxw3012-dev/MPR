/* SPDX-License-Identifier: AGPL-3.0-or-later */
package app.infinity.mpvz.utils.storage

import java.io.ByteArrayInputStream
import java.io.File
import java.io.IOException
import java.io.InputStream
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.fail
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class PrivateDocumentCopyTest {
  @get:Rule val temp = TemporaryFolder()

  private fun copy(input: InputStream, expected: Long?, cancellation: () -> Unit = {}): File {
    val output = File(temp.root, "pending.part")
    PrivateDocumentCopy.copy(input, output, expected, cancellation) {}
    return output
  }

  @Test fun copiesBinaryExactlyAndKeepsSource() {
    val bytes = ByteArray(20001) { (it % 251).toByte() }
    val source = temp.newFile("original.mkv").apply { writeBytes(bytes) }
    val output = source.inputStream().use { copy(it, bytes.size.toLong()) }
    assertArrayEquals(bytes, output.readBytes())
    assertArrayEquals(bytes, source.readBytes())
  }

  @Test fun supportsUnknownProviderSize() {
    val bytes = byteArrayOf(1, 0, -1, 127)
    assertArrayEquals(bytes, copy(ByteArrayInputStream(bytes), null).readBytes())
  }

  @Test fun rejectsTruncatedOrOversizedCopiesAndCleansStagingFile() {
    for (expected in listOf(2L, 4L)) {
      try {
        copy(ByteArrayInputStream(byteArrayOf(1, 2, 3)), expected)
        fail("Must reject a size mismatch")
      } catch (_: IOException) {
        assertFalse(File(temp.root, "pending.part").exists())
      }
    }
  }

  @Test fun rejectsEmptyDocuments() {
    try {
      copy(ByteArrayInputStream(byteArrayOf()), null)
      fail("Must reject empty video")
    } catch (_: IOException) {
      assertFalse(File(temp.root, "pending.part").exists())
    }
  }

  @Test fun cancellationRemovesOnlyIncompleteCopy() {
    val source = temp.newFile("original.mp4").apply { writeBytes(ByteArray(20000) { 42 }) }
    var checks = 0
    try {
      source.inputStream().use { input ->
        copy(input, source.length()) { if (++checks == 2) throw IOException("Cancelled") }
      }
      fail("Must stop copying")
    } catch (_: IOException) {
      assertFalse(File(temp.root, "pending.part").exists())
      assertEquals(20000L, source.length())
    }
  }

  @Test fun providerReadFailureRemovesPartialFile() {
    val input = object : InputStream() {
      var reads = 0
      override fun read(): Int = throw IOException("Not used")
      override fun read(bytes: ByteArray, offset: Int, length: Int): Int {
        if (reads++ > 0) throw IOException("Provider disconnected")
        bytes[offset] = 1
        return 1
      }
    }
    try {
      copy(input, null)
      fail("Must surface read failure")
    } catch (_: IOException) {
      assertFalse(File(temp.root, "pending.part").exists())
    }
  }

  @Test fun ignoresProviderPathTraversal() {
    assertEquals("movie.mkv", PrivateDocumentCopy.safeName("../../movie.mkv"))
    assertEquals("movie.mp4", PrivateDocumentCopy.safeName("..\\..\\movie.mp4"))
    for (name in listOf("", "..", ".", "/", "\n")) assertEquals("video", PrivateDocumentCopy.safeName(name))
    assertFalse(PrivateDocumentCopy.safeName("a:b\n.mp4").contains(':'))
    assertEquals(160, PrivateDocumentCopy.safeName("a".repeat(300)).length)
  }
}
