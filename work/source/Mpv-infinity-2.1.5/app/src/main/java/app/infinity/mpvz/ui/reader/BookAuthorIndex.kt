/* SPDX-License-Identifier: AGPL-3.0-or-later */
package app.infinity.mpvz.ui.reader

import android.content.Context
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext
import org.jsoup.Jsoup
import org.jsoup.parser.Parser
import java.io.File
import java.util.zip.ZipFile

/** Author metadata only: sorting never requests a cover or renders a PDF page. */
internal suspend fun loadBookAuthors(context: Context, books: List<BookCoverModel>): Map<String, String> = withContext(Dispatchers.IO) {
  val prefs = context.getSharedPreferences("book_author_index_v10", 0)
  buildMap {
    for (book in books) {
      ensureActive()
      val key = "${book.id}-${book.source.length()}-${book.source.lastModified()}"
      val author = if (prefs.contains(key)) prefs.getString(key, "").orEmpty() else {
        val cached = File(context.cacheDir, "book_previews_v9/$key.author")
        val value = runCatching {
          if (cached.isFile) cached.readText().take(160) else if (book.format == "EPUB") readEpubAuthor(book.source) else ""
        }.getOrDefault("")
        prefs.edit().putString(key, value).apply(); value
      }
      put(book.id, author)
    }
  }
}

internal fun readEpubAuthor(file: File): String = ZipFile(file).use { zip ->
  fun xml(path: String): org.jsoup.nodes.Document {
    val entry = requireNotNull(zip.getEntry(path)); require(entry.size in 0..2L * 1024 * 1024)
    val bytes = zip.getInputStream(entry).use { input ->
      val output = java.io.ByteArrayOutputStream(); val buffer = ByteArray(16384)
      while (true) { val n = input.read(buffer); if (n < 0) break; require(output.size() + n <= 2 * 1024 * 1024); output.write(buffer, 0, n) }
      output.toByteArray()
    }
    return Jsoup.parse(String(bytes, Charsets.UTF_8), "", Parser.xmlParser())
  }
  val container = xml("META-INF/container.xml")
  val path = container.allElements.firstOrNull { it.tagName().substringAfter(':') == "rootfile" }?.attr("full-path") ?: return@use ""
  xml(EbookParser.resolvePath("", path)).allElements.filter { it.tagName().substringAfter(':') == "creator" }
    .map { it.text().trim() }.filter { it.isNotBlank() }.joinToString(" / ").take(160)
}
