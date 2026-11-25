/* SPDX-License-Identifier: AGPL-3.0-or-later */
package app.infinity.mpvz.ui.reader

import org.junit.Assert.*
import org.junit.Test
import java.nio.file.Files
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream

class BookAuthorIndexTest {
  @Test fun readsActualAuthorMetadataWithoutRequiringAnyCoverOrChapter() {
    val file = Files.createTempFile("author-index", ".epub").toFile()
    try {
      ZipOutputStream(file.outputStream()).use { zip ->
        fun entry(path: String, text: String) { zip.putNextEntry(ZipEntry(path)); zip.write(text.toByteArray()); zip.closeEntry() }
        entry("META-INF/container.xml", "<container><rootfiles><rootfile full-path='OPS/book.opf'/></rootfiles></container>")
        entry("OPS/book.opf", "<package xmlns:dc='http://purl.org/dc/elements/1.1/'><metadata><dc:creator>真实作者</dc:creator><dc:creator>Second Author</dc:creator></metadata></package>")
      }
      assertEquals("真实作者 / Second Author", readEpubAuthor(file))
    } finally { file.delete() }
  }
  @Test fun missingAuthorRemainsUnknown() {
    val file = Files.createTempFile("no-author", ".epub").toFile()
    try {
      ZipOutputStream(file.outputStream()).use { zip ->
        zip.putNextEntry(ZipEntry("META-INF/container.xml")); zip.write("<container><rootfile full-path='book.opf'/></container>".toByteArray()); zip.closeEntry()
        zip.putNextEntry(ZipEntry("book.opf")); zip.write("<package><metadata><title>Book</title></metadata></package>".toByteArray()); zip.closeEntry()
      }
      assertEquals("", readEpubAuthor(file))
    } finally { file.delete() }
  }
}
