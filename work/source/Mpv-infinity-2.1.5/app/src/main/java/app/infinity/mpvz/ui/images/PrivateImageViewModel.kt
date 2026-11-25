/* SPDX-License-Identifier: AGPL-3.0-or-later */
package app.infinity.mpvz.ui.images

import android.app.Application
import android.graphics.BitmapFactory
import android.net.Uri
import android.provider.OpenableColumns
import androidx.documentfile.provider.DocumentFile
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import app.infinity.mpvz.R
import app.infinity.mpvz.database.MpvInfinityDatabase
import app.infinity.mpvz.database.entities.ImageFolderEntity
import app.infinity.mpvz.database.entities.PrivateImageEntity
import app.infinity.mpvz.utils.storage.PrivateDocumentCopy
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.*
import org.koin.java.KoinJavaComponent.inject
import java.io.File
import java.io.IOException
import java.util.UUID

class PrivateImageViewModel @JvmOverloads constructor(application: Application,
  private val imageDao: app.infinity.mpvz.database.dao.PrivateImageDao? = null) : AndroidViewModel(application) {
  private val database by inject<MpvInfinityDatabase>(MpvInfinityDatabase::class.java)
  private val dao get() = imageDao ?: database.privateImageDao()
  val images = dao.observeImages().stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), emptyList())
  val folders = dao.observeFolders().stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), emptyList())
  val folderId = MutableStateFlow<Long?>(null)
  val selected = MutableStateFlow<Set<Long>>(emptySet())
  val busy = MutableStateFlow(false)
  val progress = MutableStateFlow(0f)
  val message = MutableStateFlow<String?>(null)
  private var operation: Job? = null
  private var importFolder: Long? = null
  private var exportItems: List<PrivateImageEntity> = emptyList()
  private val context get() = getApplication<Application>()

  fun openFolder(id: Long?) { folderId.value = id; selected.value = emptySet() }
  fun toggle(id: Long) { selected.value = selected.value.let { if (id in it) it - id else it + id } }
  fun prepareImport() { importFolder = folderId.value?.takeIf { it > 0 } }
  fun prepareExport(items: List<PrivateImageEntity>) { exportItems = items.toList() }
  fun cancel() { operation?.cancel() }
  private fun runOperation(block: suspend () -> Unit) {
    if (busy.value) return
    busy.value = true
    progress.value = 0f
    operation = viewModelScope.launch(Dispatchers.IO) {
      try { block() }
      catch (e: CancellationException) { message.value = context.getString(R.string.image_cancelled); throw e }
      catch (e: Exception) { message.value = context.getString(R.string.image_operation_failed) }
      finally { busy.value = false }
    }
  }

  fun importDocuments(uris: List<Uri>) {
    if (uris.isEmpty()) return
    val destinationFolder = importFolder
    runOperation {
      val directory = File(context.filesDir, "private_images").apply { mkdirs() }
      check(directory.isDirectory)
      var imported = 0
      var failed = 0
      for ((index, uri) in uris.withIndex()) {
        currentCoroutineContext().ensureActive()
        var pending: File? = null
        var committed = false
        try {
          require(uri.scheme == "content")
          var name = "image"
          var size: Long? = null
          context.contentResolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME, OpenableColumns.SIZE), null, null, null)?.use { cursor ->
            if (cursor.moveToFirst()) {
              val n = cursor.getColumnIndex(OpenableColumns.DISPLAY_NAME)
              val s = cursor.getColumnIndex(OpenableColumns.SIZE)
              if (n >= 0) name = cursor.getString(n) ?: name
              if (s >= 0 && !cursor.isNull(s)) size = cursor.getLong(s).takeIf { it >= 0 }
            }
          }
          name = PrivateDocumentCopy.safeName(name)
          size?.let { if (it > directory.usableSpace) throw IOException("Insufficient storage") }
          val staged = File.createTempFile("import_", ".part", directory)
          pending = staged
          val jobContext = currentCoroutineContext()
          val copied = context.contentResolver.openInputStream(uri)?.use { input ->
            PrivateDocumentCopy.copy(input, staged, size,
              checkCancellation = { jobContext.ensureActive() },
              onProgress = { progress.value = (index + it) / uris.size })
          } ?: throw IOException("Unreadable document")
          // Inspect the file header with bounds-only decoding; never allocate a full bitmap here.
          val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
          BitmapFactory.decodeFile(staged.path, bounds)
          val mime = bounds.outMimeType
          require(bounds.outWidth > 0 && bounds.outHeight > 0 && mime in setOf("image/jpeg", "image/png", "image/webp"))
          val ext = when (mime) { "image/jpeg" -> "jpg"; "image/png" -> "png"; else -> "webp" }
          currentCoroutineContext().ensureActive()
          withContext(NonCancellable) {
            val target = File(directory, "${UUID.randomUUID()}.$ext")
            check(staged.renameTo(target))
            pending = target
            dao.insertInFolder(PrivateImageEntity(path = target.path, name = name, mime = mime,
              size = copied, importedAt = System.currentTimeMillis()), destinationFolder)
            committed = true
            imported++
          }
        } catch (e: CancellationException) { throw e }
        catch (e: Exception) {
          failed++
          // Log code locations, never document URIs, names or exception messages.
          android.util.Log.w("PrivateImageImport", e.javaClass.simpleName + "\n" + e.stackTrace.take(6).joinToString("\n"))
        }
        finally { if (!committed) pending?.delete() }
        progress.value = (index + 1f) / uris.size
      }
      message.value = context.getString(R.string.image_import_result, imported, failed)
    }
  }

  fun createFolder(name: String) = runOperation { dao.createFolder(ImageFolderEntity(name = name.trim())) }
  fun renameFolder(id: Long, name: String) = runOperation { dao.renameFolder(id, name.trim()) }
  fun deleteFolder(id: Long) = runOperation {
    dao.deleteFolder(id)
    if (folderId.value == id) folderId.value = null
  }
  fun move(ids: Set<Long>, folder: Long?) = runOperation { dao.move(ids.toList(), folder); selected.value = emptySet() }
  fun delete(items: List<PrivateImageEntity>) = runOperation {
    var failed = 0
    for (item in items) {
      currentCoroutineContext().ensureActive()
      val file = File(item.path)
      if (!file.exists() || file.delete()) dao.delete(item.id) else failed++
    }
    selected.value = emptySet()
    message.value = context.getString(R.string.image_delete_result, failed)
  }

  fun exportDocument(uri: Uri?) {
    val items = exportItems.also { exportItems = emptyList() }
    if (uri == null || items.size != 1) return
    runOperation { copyExport(items.single(), uri); message.value = context.getString(R.string.image_export_result, 1, 0) }
  }
  fun exportTree(uri: Uri?) {
    val items = exportItems.also { exportItems = emptyList() }
    if (uri == null || items.isEmpty()) return
    runOperation {
      val tree = DocumentFile.fromTreeUri(context, uri) ?: throw IOException("Invalid destination")
      var done = 0
      var failed = 0
      for ((index, item) in items.withIndex()) {
        currentCoroutineContext().ensureActive()
        var destination: DocumentFile? = null
        try {
          // SAF providers create a distinct document on a filename collision.
          destination = tree.createFile(item.mime, PrivateDocumentCopy.safeName(item.name)) ?: throw IOException("Cannot create document")
          copyExport(item, destination.uri)
          done++
        } catch (e: CancellationException) { destination?.delete(); throw e }
        catch (e: Exception) { destination?.delete(); failed++ }
        progress.value = (index + 1f) / items.size
      }
      message.value = context.getString(R.string.image_export_result, done, failed)
    }
  }
  private suspend fun copyExport(item: PrivateImageEntity, uri: Uri) {
    try {
      val source = File(item.path)
      require(source.length() == item.size && source.isFile)
      context.contentResolver.openOutputStream(uri, "w")?.use { output ->
        source.inputStream().use { input ->
          val buffer = ByteArray(256 * 1024)
          var copied = 0L
          while (true) {
            currentCoroutineContext().ensureActive()
            val read = input.read(buffer)
            if (read < 0) break
            output.write(buffer, 0, read)
            copied += read
          }
          check(copied == item.size)
          output.flush()
        }
      } ?: throw IOException("Destination unavailable")
    } catch (e: Exception) {
      runCatching { android.provider.DocumentsContract.deleteDocument(context.contentResolver, uri) }
      throw e
    }
  }
}
