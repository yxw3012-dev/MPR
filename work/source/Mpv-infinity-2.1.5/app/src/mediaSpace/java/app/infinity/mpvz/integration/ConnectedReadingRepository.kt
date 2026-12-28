package app.infinity.mpvz.integration

import android.content.Intent
import androidx.activity.ComponentActivity
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.lifecycleScope
import app.infinity.mpvz.ui.reader.*
import com.mediaspace.prototype.*
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.*
import org.json.JSONArray
import java.io.File

class ConnectedReadingRepository(private val activity:ComponentActivity):ReadingBackend {
  private val vm=ViewModelProvider(activity)[BookLibraryViewModel::class.java]
  private val prefs=activity.getSharedPreferences("mediaspace_reading_v1",0)
  private val keys=runCatching{val a=JSONArray(prefs.getString("keys","[]"));MutableList(a.length()){a.getString(it)}}.getOrDefault(mutableListOf())
  private val mutable=MutableStateFlow(ReadingSnapshot())
  override val state=mutable.asStateFlow()

  // All shelf projections are owned by lifecycleScope (Main); artwork work is IO
  // and only returns author/cover fields, never stale progress or import status.
  private var catalog = emptyMap<String, TextBook>()
  private var rowIndices = emptyMap<String, Int>()
  private var artwork = emptyMap<String, Pair<TextBook, BookCoverInfo>>()

  private fun progress(row: ReadingItem, book: TextBook) = try {
    row.copy(
      progress = vm.readingProgress(book)?.takeIf { it.isFinite() } ?: 0f,
      location = vm.progressLabel(book),
      lastReadAt = vm.lastReadAt(book),
    )
  } catch (_: ClassCastException) {
    // Ignore incompatible progress preferences without overwriting the reader's data.
    row
  }

  init {
    // Book metadata changes (not progress, theme or import status) drive cover work.
    activity.lifecycleScope.launch {
      vm.awaitFirstScan()
      vm.books.collectLatest { books ->
        catalog = books.associateBy { it.id }
        if (appendReadingShelfKeys(keys, books.map { it.id })) {
          prefs.edit().putString("keys", JSONArray(keys).toString()).apply()
        }
        rowIndices = keys.withIndex().associate { (index, key) -> key to index }
        // Books are immutable imports. Re-use artwork only for the same metadata.
        artwork = artwork.filter { (id, entry) -> catalog[id] == entry.first }
        val rows = keys.mapIndexed { index, key ->
          val book = catalog[key]
          val art = artwork[key]?.second
          val row = ReadingItem(
            index, key, book?.title.orEmpty(),
            author = art?.author?.ifBlank { "未知作者" }.orEmpty(),
            cover = art?.cover?.absolutePath,
            present = book != null,
          )
          if (book == null) row.copy(location = "") else progress(row, book)
        }
        mutable.update { it.copy(books = rows, initialized = true) }

        val additions = mutableMapOf<String, Pair<TextBook, BookCoverInfo>>()
        for (book in books) {
          if (book.id in artwork) continue
          val art = optionalBookArtwork {
            val model = BookCoverModel(book.id, book.format, File(requireNotNull(vm.originalUri(book).path)))
            BookArtworkRepository.get(activity).load(model)
          } ?: continue
          additions[book.id] = book to art
        }
        currentCoroutineContext().ensureActive()
        artwork = artwork + additions
        if (additions.isNotEmpty()) {
          mutable.update { snapshot ->
            snapshot.copy(books = snapshot.books.map { row ->
              val entry = additions[row.key]?.takeIf { catalog[row.key] == it.first } ?: return@map row
              row.copy(author = entry.second.author.ifBlank { "未知作者" }, cover = entry.second.cover?.absolutePath)
            })
          }
        }
      }
    }
    activity.lifecycleScope.launch {
      var seen = emptyMap<String, Long>()
      vm.shelfProgressRevisions.debounce(150).collect { current ->
        val changed = changedReadingShelfIds(seen, current)
        seen = current
        if (changed.isEmpty()) return@collect
        mutable.update { snapshot ->
          val replacements = changed.mapNotNull { key ->
            val idx = rowIndices[key] ?: return@mapNotNull null
            val book = catalog[key] ?: return@mapNotNull null
            val row = snapshot.books.getOrNull(idx)?.takeIf { it.key == key } ?: return@mapNotNull null
            idx to progress(row, book)
          }.toMap()
          if (replacements.isEmpty()) snapshot
          else snapshot.copy(books = replaceReadingShelfRows(snapshot.books, replacements))
        }
      }
    }
    activity.lifecycleScope.launch {
      combine(vm.importBusy, vm.message, vm.importProgress) { busy, message, importProgress ->
        Triple(busy, message, importProgress)
      }.collect { (busy, message, importProgress) ->
        mutable.update { it.copy(busy = busy, error = message, progress = importProgress) }
      }
    }
  }
  override fun importBooks(uris:List<String>){vm.importBooks(uris.distinct().map(android.net.Uri::parse),epubImporter={inspectEpub(activity.applicationContext,it)})}
  override fun cancelImport(){vm.cancelImport()}
  override fun open(id:Int){state.value.books.getOrNull(id)?.takeIf{it.present}?.let{activity.startActivity(Intent(activity,ReadingActivity::class.java).putExtra("book",it.key))}}
  override fun refresh(){vm.refreshBooks()}
  override fun settings(){activity.startActivity(Intent(activity,app.infinity.mpvz.MainActivity::class.java).putExtra("mediaspace_settings",true).putExtra(com.mediaspace.prototype.MPR_SETTINGS_ORIGIN_EXTRA,com.mediaspace.prototype.MprModule.READING.name))}
  override fun clearError(){vm.message.value=null;mutable.update{it.copy(error=null)}}
}






/** A broken cache entry must not cancel the whole shelf or be cached as a success. */
internal suspend fun <T> optionalBookArtwork(load: suspend () -> T): T? =
    try { load() }
    catch (cancelled: CancellationException) { throw cancelled }
    catch (_: Exception) { currentCoroutineContext().ensureActive(); null }
