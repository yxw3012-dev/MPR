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

private data class ReadingRefresh(val books:List<TextBook>,val busy:Boolean,val message:String?,val progress:Float)
class ConnectedReadingRepository(private val activity:ComponentActivity):ReadingBackend {
  private val vm=ViewModelProvider(activity)[BookLibraryViewModel::class.java]
  private val prefs=activity.getSharedPreferences("mediaspace_reading_v1",0)
  private val keys=runCatching{val a=JSONArray(prefs.getString("keys","[]"));MutableList(a.length()){a.getString(it)}}.getOrDefault(mutableListOf())
  private val mutable=MutableStateFlow(ReadingSnapshot())
  override val state=mutable.asStateFlow()
  init {activity.lifecycleScope.launch{
    combine(vm.books,vm.presentationRevision,vm.importBusy,vm.message,vm.importProgress){books,_,busy,message,progress->ReadingRefresh(books,busy,message,progress)}.debounce(250).collectLatest{(books,busy,message,importProgress)->
      books.forEach{if(it.id !in keys)keys.add(it.id)}
      prefs.edit().putString("keys",JSONArray(keys).toString()).apply()
      val byId=books.associateBy{it.id}
      val previous=mutable.value.books.associateBy{it.key}
      val rows = keys.mapIndexed { index, key ->
        val book = byId[key]
        ReadingItem(
          index, key, book?.title.orEmpty(),
          author = previous[key]?.author.orEmpty(),
          cover = previous[key]?.cover,
          progress = book?.let(vm::readingProgress) ?: 0f,
          location = book?.let(vm::progressLabel).orEmpty(),
          present = book != null,
          format = book?.format.orEmpty(),
          lastReadAt = book?.let(vm::lastReadAt) ?: 0L,
        )
      }
      val summary = vm.importSummary.value?.takeIf { message != null && !busy }?.let {
        ReadingImportResult(it.added,it.existing,it.failures,it.available,it.category,it.cancelled)
      }
      mutable.value=ReadingSnapshot(rows,busy,message,true,importProgress, pendingCategoryImports(),summary)
      val decorated=rows.map{row->val book=byId[row.key]?:return@map row
        val art=BookArtworkRepository.get(activity).load(BookCoverModel(book.id,book.format,File(vm.originalUri(book).path!!)))
        row.copy(author=art.author.ifBlank{"未知作者"},cover=art.cover?.absolutePath)
      }
      mutable.update{it.copy(books=decorated)}
    }
  }}
  private fun pendingCategoryImports() = prefs.getStringSet("pendingCategoryImports", emptySet()).orEmpty().toSet()
  private fun updatePending(transform: (Set<String>) -> Set<String>) {
    synchronized(prefs) {
      prefs.edit().putStringSet("pendingCategoryImports", transform(pendingCategoryImports())).apply()
    }
  }
  override fun acknowledgeCategoryImports(applied: Set<String>) {
    updatePending { it - applied }
    mutable.update { it.copy(categoryImports = it.categoryImports - applied) }
  }
  override fun importBooks(uris: List<String>, categoryId: Int?) {
    vm.importBooks(uris.distinct().map(android.net.Uri::parse),
      category = categoryId, onBookAvailable = categoryId?.let { target -> { key -> updatePending { it + "$target:$key" } } },
      epubImporter = { inspectEpub(activity.applicationContext,it) })
  }
  override fun cancelImport(){vm.cancelImport()}
  override fun open(id:Int){state.value.books.getOrNull(id)?.takeIf{it.present}?.let{activity.startActivity(Intent(activity,ReadingActivity::class.java).putExtra("book",it.key))}}
  override fun refresh(){vm.refreshBooks()}
  override fun settings(){activity.startActivity(Intent(activity,app.infinity.mpvz.MainActivity::class.java).putExtra("mediaspace_settings",true))}
  override fun clearError(){vm.importSummary.value=null;vm.message.value=null;mutable.update{it.copy(error=null,importResult=null)}}
}





