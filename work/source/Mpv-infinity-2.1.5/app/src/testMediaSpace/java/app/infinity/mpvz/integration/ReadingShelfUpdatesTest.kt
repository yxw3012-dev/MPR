/* SPDX-License-Identifier: AGPL-3.0-or-later */
package app.infinity.mpvz.integration

import app.infinity.mpvz.ui.reader.shelfProgressBookId
import org.junit.Assert.*
import org.junit.Test

class ReadingShelfUpdatesTest {
  @Test fun keepsStableIndicesAndOnlyWritesIndexForNewBooks() {
    val keys = mutableListOf("missing", "existing")
    assertFalse(appendReadingShelfKeys(keys, listOf("existing")))
    assertTrue(appendReadingShelfKeys(keys, listOf("existing", "new", "new")))
    assertEquals(listOf("missing", "existing", "new"), keys)
    assertFalse(appendReadingShelfKeys(keys, emptyList()))
  }
  @Test fun thousandsOfRowsOnlyReplaceChangedItems() {
    val rows = List(1000) { Any() }
    val now = mapOf("book-12" to 3L, "book-120" to 1L, "book-900" to 4L)
    val changed = changedReadingShelfIds(mapOf("book-12" to 2L, "book-900" to 4L), now)
    assertEquals(setOf("book-12", "book-120"), changed)
    val replacements = changed.associate { it.substringAfter('-').toInt() to Any() }
    val updated = replaceReadingShelfRows(rows, replacements)
    assertEquals(1000, updated.size)
    for (i in rows.indices) {
      if (i in replacements) assertSame(replacements[i], updated[i])
      else assertSame(rows[i], updated[i])
    }
    assertSame(rows, replaceReadingShelfRows(rows, emptyMap()))
  }
  @Test fun onlyShelfProgressFieldsInvalidateBookRows() {
    val id = "01234567-89ab-cdef-0123-456789abcdef"
    for (key in listOf("chapter", "chapterTitle", "locator", "fraction", "epubFraction", "pdfPage", "readAt")) {
      assertEquals(id, shelfProgressBookId("$id.$key"))
    }
    for (key in listOf("fontSize", "dark", "readingMode", "$id.sourceHash", "$id.offset", "not-a-book.chapter")) {
      assertNull(shelfProgressBookId(key))
    }
  }
}
