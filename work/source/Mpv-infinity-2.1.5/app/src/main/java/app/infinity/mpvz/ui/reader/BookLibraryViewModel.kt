/* SPDX-License-Identifier: AGPL-3.0-or-later */
package app.infinity.mpvz.ui.reader

import android.app.Application
import android.net.Uri
import android.provider.OpenableColumns
import android.util.AtomicFile
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import app.infinity.mpvz.utils.storage.PrivateDocumentCopy
import app.infinity.mpvz.ui.library.LibraryMetadata
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.*
import kotlinx.serialization.Serializable
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import org.json.JSONObject
import java.io.File
import java.io.IOException
import java.util.UUID

@Serializable data class TextChapter(val title: String, val path: String)
@Serializable data class TextBook(
  val id: String, val title: String, val format: String, val originalName: String,
  val chapters: List<TextChapter>, val importedAt: Long,
)
data class ReadingDocument(val book: TextBook, val chapter: Int, val paragraphs: List<String>,
  val restoreIndex: Int = 0, val restoreOffset: Int = 0)

class BookLibraryViewModel(application: Application) : AndroidViewModel(application) {
  private val app = getApplication<Application>()
  private val directory = File(app.filesDir, "text_books").apply { mkdirs() }
  private val prefs = app.getSharedPreferences("text_reader_v1", 0)
  private val json = Json { ignoreUnknownKeys = true }
  private val shelf = ScannedShelf<TextBook>()
  val books = shelf.books
  internal suspend fun awaitFirstScan() = shelf.awaitFirstScan()
  val importBusy = MutableStateFlow(false)
  val importProgress = MutableStateFlow(0f)
  val message = MutableStateFlow<String?>(null)
  val document = MutableStateFlow<ReadingDocument?>(null)
  val readingBusy = MutableStateFlow(false)
  val fontSize = MutableStateFlow(prefs.getInt("fontSize", 20).coerceIn(14, 34))
  val dark = MutableStateFlow(prefs.getBoolean("dark", false))
  val presentationRevision = MutableStateFlow(0)
  // Conflated per-book versions preserve the identities of ALL changed books even if
  // several preference writes arrive before a shelf observer can collect them.
  private val mutableShelfRevisions = MutableStateFlow<Map<String, Long>>(emptyMap())
  internal val shelfProgressRevisions = mutableShelfRevisions.asStateFlow()
  private val progressListener = android.content.SharedPreferences.OnSharedPreferenceChangeListener { _, key ->
    if (key == "fontSize") fontSize.value = prefs.getInt("fontSize", 20).coerceIn(14, 34)
    if (key == "dark") dark.value = prefs.getBoolean("dark", false)
    if (key == null) {
      // SharedPreferences.clear() may notify with a null key on newer Android.
      mutableShelfRevisions.update { old ->
        old + books.value.associate { it.id to ((old[it.id] ?: 0L) + 1L) }
      }
    } else shelfProgressBookId(key)?.let { id ->
      mutableShelfRevisions.update { old -> old + (id to ((old[id] ?: 0L) + 1L)) }
    }
    presentationRevision.value++
  }
  private var operation: Job? = null
  private var chapterJob: Job? = null
  private val refreshes = RefreshRequests(viewModelScope, Dispatchers.IO) { publishBooks() }
  @Synchronized private fun publishBooks() {
    shelf.publish(loadBooks())
  }
  init { prefs.registerOnSharedPreferenceChangeListener(progressListener); refreshBooks() }
  override fun onCleared() { prefs.unregisterOnSharedPreferenceChangeListener(progressListener); super.onCleared() }

  private fun bookDir(id: String): File {
    require(runCatching { UUID.fromString(id).toString() == id }.getOrDefault(false))
    return File(directory, id)
  }
  private fun readBook(id: String): TextBook = json.decodeFromString(AtomicFile(File(bookDir(id), "book.json")).openRead().bufferedReader().use { it.readText() })
  private fun loadBooks() = directory.listFiles().orEmpty().filter { it.isDirectory && !it.name.startsWith(".") }
    .mapNotNull { runCatching { readBook(it.name) }.getOrNull() }
    .sortedByDescending { readTime(it, it.importedAt) }
  fun refreshBooks() = refreshes.request()
  fun cancelImport() { operation?.cancel() }

  fun importBooks(uris: List<Uri>, folderId: String? = null, epubImporter: (suspend (File) -> EbookParser.Publication)? = null) {
    if (importBusy.value || uris.isEmpty()) return
    importBusy.value = true
    operation = viewModelScope.launch(Dispatchers.IO) {
      var success = 0; var failures = 0
      var reason = ""
      try {
        val importedHashes=mutableSetOf<String>()
        loadBooks().forEach{existing->val original=File(originalUri(existing).path!!);if(original.isFile){val key="${existing.id}.sourceHash";try{val hash=prefs.getString(key,null)?:BookSourceIdentity.digest(original){ensureActive()}.also{prefs.edit().putString(key,it).apply()};importedHashes.add(hash)}catch(e:CancellationException){throw e}catch(_:Exception){}}}
        for ((index, uri) in uris.withIndex()) {
          ensureActive()
          val id = UUID.randomUUID().toString()
          val stage = File(directory, ".$id").apply { mkdirs() }
          try {
            var name = "book"
            var size: Long? = null
            app.contentResolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME, OpenableColumns.SIZE), null, null, null)?.use { cursor ->
              if (cursor.moveToFirst()) {
                val nameIndex = cursor.getColumnIndex(OpenableColumns.DISPLAY_NAME)
                if (nameIndex >= 0 && !cursor.isNull(nameIndex)) name = PrivateDocumentCopy.safeName(cursor.getString(nameIndex))
                val sizeIndex = cursor.getColumnIndex(OpenableColumns.SIZE)
                if (sizeIndex >= 0 && !cursor.isNull(sizeIndex)) size = cursor.getLong(sizeIndex)
              }
            }
            val format = when (name.substringAfterLast('.', "").lowercase()) {
              "txt" -> "TXT"
              "epub" -> "EPUB"
              "pdf" -> "PDF"
              else -> throw IOException("请选择 TXT、EPUB 或 PDF 文件")
            }
            if ((size ?: 0) > 128L * 1024 * 1024) throw IOException("单本书最大支持 128 MB")
            val source = File(stage, "source.${format.lowercase()}")
            val cancel = { ensureActive(); if (source.length() > 128L * 1024 * 1024) throw IOException("单本书过大") }
            app.contentResolver.openInputStream(uri)?.use { input ->
              PrivateDocumentCopy.copy(input, source, size, cancel) { p -> importProgress.value = (index + p * .8f) / uris.size }
            } ?: throw IOException("无法读取文件")
            val sourceHash=BookSourceIdentity.digest(source){ensureActive()}
            if(sourceHash in importedHashes){success++;importProgress.value=(index+1f)/uris.size;continue}
            val publication = when (format) {
              "TXT" -> EbookParser.importText(source, stage, name) { ensureActive() }
              "PDF" -> PdfHandle(source).use { pdf ->
                require(pdf.count in 1..10000) { "PDF 页数不支持（1–10000 页）" }
                EbookParser.Publication(name.substringBeforeLast('.'), (0 until pdf.count).map { EbookParser.Chapter("第 ${it+1} 页", it.toString()) })
              }
              else -> if(epubImporter!=null)epubImporter(source) else EbookParser.importEpub(source) { ensureActive() }
            }
            val book = TextBook(id, publication.title, format, name,
              publication.chapters.map { TextChapter(it.title, it.path) }, System.currentTimeMillis())
            // Force a first-chapter parse before publishing the imported book.
            if (format != "PDF" && !(format=="EPUB"&&epubImporter!=null)) EbookParser.paragraphs(stage, format, publication.chapters.first())
            val atomic = AtomicFile(File(stage, "book.json"))
            val stream = atomic.startWrite()
            try { stream.write(json.encodeToString(book).toByteArray()); atomic.finishWrite(stream) }
            catch (e: Exception) { atomic.failWrite(stream); throw e }
            ensureActive()
            if (!stage.renameTo(bookDir(id))) throw IOException("无法保存书籍")
            importedHashes.add(sourceHash);prefs.edit().putString("$id.sourceHash",sourceHash).apply()
            LibraryMetadata.get(app).move("book", setOf(id), folderId)
            success++
          } catch (e: CancellationException) { throw e }
          catch (e: Exception) { failures++; reason = e.message.orEmpty().take(120) }
          finally { stage.deleteRecursively() }
          importProgress.value = (index + 1f) / uris.size
        }
        message.value = "已导入 $success 本" + if (failures > 0) "，$failures 本失败：$reason" else "，原文件已保留"
      } catch (e: CancellationException) {
        message.value = "导入已取消，已完成的书籍保留"; throw e
      } finally { publishBooks(); importBusy.value = false }
    }
  }

  fun openBook(id: String) {
    chapterJob?.cancel()
    readingBusy.value = true
    document.value = null
    chapterJob = viewModelScope.launch(Dispatchers.IO) {
      try {
        val book = readBook(id)
        loadChapter(book, prefs.getInt("$id.chapter", 0), true)
      } catch (e: CancellationException) { throw e }
      catch (_: Exception) { message.value = "无法打开这本书，请重新导入" }
      finally { readingBusy.value = false }
    }
  }
  private suspend fun loadChapter(book: TextBook, requested: Int, restore: Boolean) {
    val chapter = requested.coerceIn(0, book.chapters.lastIndex)
    val info = book.chapters[chapter]
    val paragraphs = EbookParser.paragraphs(bookDir(book.id), book.format, EbookParser.Chapter(info.title, info.path))
    currentCoroutineContext().ensureActive()
    val index = if (restore) prefs.getInt("${book.id}.index", 0).coerceIn(0, paragraphs.lastIndex) else 0
    val offset = if (restore) prefs.getInt("${book.id}.offset", 0).coerceAtLeast(0) else 0
    document.value = ReadingDocument(book, chapter, paragraphs, index, offset)
  }
  fun changeChapter(index: Int) {
    val current = document.value ?: return
    if (index !in current.book.chapters.indices || readingBusy.value) return
    readingBusy.value = true
    chapterJob = viewModelScope.launch(Dispatchers.IO) {
      try { loadChapter(current.book, index, false) }
      catch (e: CancellationException) { throw e }
      catch (_: Exception) { message.value = "无法读取这一章" }
      finally { readingBusy.value = false }
    }
  }
  fun saveProgress(doc: ReadingDocument, index: Int, offset: Int, chapterProgress: Float? = null) {
    prefs.edit().putInt("${doc.book.id}.chapter", doc.chapter).putInt("${doc.book.id}.index", index)
      .putInt("${doc.book.id}.offset", offset)
      .putFloat("${doc.book.id}.fraction", ((doc.chapter + (chapterProgress ?: ((index + 1f).coerceAtMost(doc.paragraphs.size.toFloat()) / doc.paragraphs.size.coerceAtLeast(1)))) / doc.book.chapters.size.coerceAtLeast(1)).coerceIn(0f, 1f)).putLong("${doc.book.id}.readAt", System.currentTimeMillis()).apply()
  }
  fun progressLabel(book: TextBook): String {
    val id = book.id
    if (book.format == "PDF") {
      if (!prefs.contains("$id.pdfPage")) return "未读"
      val total = book.chapters.size.coerceAtLeast(1)
      val page = prefs.getInt("$id.pdfPage", 0).coerceIn(0, total - 1) + 1
      return "第 $page / $total 页"
    }
    if (book.format == "EPUB") {
      prefs.getString("$id.chapterTitle", null)?.takeIf { it.isNotBlank() }?.let { return it }
      val locator = prefs.getString("$id.locator", null)
      if (locator != null) {
        val location = runCatching { JSONObject(locator) }.getOrNull()
        location?.optString("title")?.takeIf { it.isNotBlank() && it != "null" }?.let { return it }
        val href = location?.optString("href").orEmpty()
        if (href.isNotEmpty()) {
          val path = Uri.decode(href.substringBefore('#')).trimStart('/')
          book.chapters.firstOrNull { Uri.decode(it.path.substringBefore('#')).trimStart('/') == path }
            ?.title?.takeIf { it.isNotBlank() }?.let { return it }
        }
        return "已读 ${(prefs.getFloat("$id.epubFraction", 0f) * 100).toInt()}%"
      }
    }
    if (!prefs.contains("$id.chapter")) return "未读"
    val chapter = prefs.getInt("$id.chapter", 0).coerceIn(0, book.chapters.lastIndex.coerceAtLeast(0))
    return book.chapters.getOrNull(chapter)?.title?.takeIf { it.isNotBlank() } ?: "第 ${chapter + 1} 章"
  }
  private fun readTime(book: TextBook, fallback: Long): Long =
    try { prefs.getLong("${book.id}.readAt", fallback) } catch (_: ClassCastException) { fallback }

  fun lastReadAt(book: TextBook): Long = readTime(book, 0L)
  fun readingProgress(book: TextBook): Float? {
    if (book.format == "PDF") return if (prefs.contains("${book.id}.pdfPage"))
      ((prefs.getInt("${book.id}.pdfPage", 0) + 1f) / book.chapters.size.coerceAtLeast(1)).coerceIn(0f, 1f) else null
    if (!prefs.contains("${book.id}.chapter")) return null
    return prefs.getFloat("${book.id}.fraction", prefs.getInt("${book.id}.chapter", 0).toFloat() / book.chapters.size.coerceAtLeast(1)).coerceIn(0f, 1f)
  }
  fun setFont(value: Int) { fontSize.value = value.coerceIn(14, 34); prefs.edit().putInt("fontSize", fontSize.value).apply() }
  fun toggleDark() { dark.value = !dark.value; prefs.edit().putBoolean("dark", dark.value).apply() }
  fun originalUri(book: TextBook): Uri = Uri.fromFile(File(bookDir(book.id), "source.${book.format.lowercase()}"))
  fun deleteBooks(items: List<TextBook>) {
    viewModelScope.launch(Dispatchers.IO) {
      for (book in items) {
        bookDir(book.id).deleteRecursively()
        val edit = prefs.edit()
        prefs.all.keys.filter { it.startsWith("${book.id}.") }.forEach { edit.remove(it) }
        edit.apply()
      }
      publishBooks()
    }
  }
}





