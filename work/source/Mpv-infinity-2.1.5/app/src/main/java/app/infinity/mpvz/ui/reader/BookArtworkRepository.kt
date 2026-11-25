/* SPDX-License-Identifier: AGPL-3.0-or-later */
package app.infinity.mpvz.ui.reader

import android.content.Context
import android.graphics.Bitmap
import kotlinx.coroutines.*
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import org.jsoup.Jsoup
import org.jsoup.parser.Parser
import java.io.File
import java.util.zip.ZipFile

data class BookCoverModel(val id: String, val format: String, val source: File)
data class BookCoverInfo(val cover: File?, val author: String = "")

/** Small, lazy local previews. Never fetches network images or changes source documents. */
class BookArtworkRepository private constructor(context: Context) {
  private val directory = File(context.cacheDir, "book_previews_v9")
  private val mutex = Mutex()
  private val memory = android.util.LruCache<String, BookCoverInfo>(128)
  suspend fun load(model: BookCoverModel): BookCoverInfo = withContext(Dispatchers.IO) { mutex.withLock {
    val key = "${model.id}-${model.source.length()}-${model.source.lastModified()}"
    memory.get(key)?.let { return@withLock it }
    directory.mkdirs()
    val cover = File(directory, "$key.cover")
    val authorFile = File(directory, "$key.author")
    val done = File(directory, "$key.done")
    if (done.exists()) return@withLock BookCoverInfo(cover.takeIf { it.isFile }, authorFile.takeIf { it.isFile }?.readText().orEmpty()).also { memory.put(key, it) }
    var author = ""
    try {
      when (model.format) {
        "EPUB" -> ZipFile(model.source).use { zip ->
          fun read(path: String, max: Int): ByteArray {
            val entry = requireNotNull(zip.getEntry(path)); require(entry.size in 0..max.toLong())
            return zip.getInputStream(entry).use { it.readBytesLimited(max) }
          }
          val container = Jsoup.parse(String(read("META-INF/container.xml", 1024 * 1024), Charsets.UTF_8), "", Parser.xmlParser())
          val path = EbookParser.resolvePath("", container.getElementsByTag("rootfile").first()!!.attr("full-path"))
          val opf = Jsoup.parse(String(read(path, 2 * 1024 * 1024), Charsets.UTF_8), "", Parser.xmlParser())
          author = opf.allElements.firstOrNull { it.tagName().substringAfter(':') == "creator" }?.text().orEmpty().take(160)
          val items = opf.allElements.filter { it.tagName().substringAfter(':') == "item" }
          val coverId = opf.getElementsByTag("meta").firstOrNull { it.attr("name") == "cover" }?.attr("content")
          val item = items.firstOrNull { "cover-image" in it.attr("properties").split(' ') }
            ?: items.firstOrNull { coverId != null && it.attr("id") == coverId }
            ?: items.firstOrNull { it.attr("id").contains("cover", true) && it.attr("media-type").startsWith("image/") }
          if (item != null) {
            val bytes = read(EbookParser.resolvePath(path, item.attr("href")), 12 * 1024 * 1024)
            val bounds = android.graphics.BitmapFactory.Options().apply { inJustDecodeBounds = true }
            android.graphics.BitmapFactory.decodeByteArray(bytes, 0, bytes.size, bounds)
            if (bounds.outWidth > 0 && bounds.outHeight > 0) cover.writeBytes(bytes)
          }
        }
        "PDF" -> PdfHandle(model.source).use { pdf ->
          val bitmap = pdf.render(0, 240)
          try { cover.outputStream().use { bitmap.compress(Bitmap.CompressFormat.JPEG, 85, it) } } finally { bitmap.recycle() }
        }
      }
      authorFile.writeText(author); done.writeText("1")
    } catch (e: CancellationException) { cover.delete(); throw e }
    catch (_: Exception) { cover.delete(); authorFile.writeText(author); done.writeText("1") }
    BookCoverInfo(cover.takeIf { it.isFile }, author).also { memory.put(key, it) }
  } }
  private fun java.io.InputStream.readBytesLimited(limit: Int): ByteArray {
    val output = java.io.ByteArrayOutputStream(); val buffer = ByteArray(16384)
    while (true) { val read = read(buffer); if (read < 0) break; require(output.size() + read <= limit); output.write(buffer, 0, read) }
    return output.toByteArray()
  }
  companion object {
    @Volatile private var instance: BookArtworkRepository? = null
    fun get(context: Context) = instance ?: synchronized(this) { instance ?: BookArtworkRepository(context.applicationContext).also { instance = it } }
  }
}
