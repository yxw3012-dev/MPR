/* SPDX-License-Identifier: AGPL-3.0-or-later */
package app.infinity.mpvz.ui.reader

import android.widget.Toast
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.runtime.*
import androidx.compose.ui.platform.LocalContext
import androidx.lifecycle.viewmodel.compose.viewModel
import app.infinity.mpvz.ui.library.*
import app.infinity.mpvz.ui.utils.LocalBackStack

@Composable fun BookLibraryBrowser() {
  val vm: BookLibraryViewModel = viewModel(key = "text-books")
  val books by vm.books.collectAsState(); val busy by vm.importBusy.collectAsState(); val message by vm.message.collectAsState()
  val progress by vm.importProgress.collectAsState()
  val readingRevision by vm.presentationRevision.collectAsState()
  val context = LocalContext.current; val store = remember { LibraryMetadata.get(context) }; val revision by store.revision.collectAsState()
  val stack = LocalBackStack.current; val exporter = rememberLibraryExporter()
  var folder by remember { mutableStateOf<String?>(null) }
  val picker = rememberLauncherForActivityResult(ActivityResultContracts.OpenMultipleDocuments()) { vm.importBooks(it, folder) }
  LaunchedEffect(Unit) { vm.refreshBooks() }
  LaunchedEffect(message) { message?.let { Toast.makeText(context, it, Toast.LENGTH_LONG).show(); vm.message.value = null } }
  val coverModels = remember(books) { books.map { BookCoverModel(it.id, it.format, java.io.File(vm.originalUri(it).path!!)) } }
  val authors by produceState<Map<String, String>>(emptyMap(), coverModels) { value = loadBookAuthors(context, coverModels) }
  val files = remember(books, revision, readingRevision, authors) { books.map { book ->
    val folderId = store.folder("book", book.id)
    LibraryFile(book.id, book.title, store.folders("book").firstOrNull { it.id == folderId }?.name ?: book.format,
      folderId, artwork = BookCoverModel(book.id, book.format, java.io.File(vm.originalUri(book).path!!)), kind = "book",
      timestamp = book.importedAt, progress = vm.readingProgress(book), addedAt = book.importedAt, readAt = vm.lastReadAt(book), author = authors[book.id].orEmpty())
  } }
  val recent = remember(files, books, readingRevision) { files.filter { file -> books.any { it.id == file.id && vm.lastReadAt(it) > 0 } }.sortedByDescending { it.readAt } }
  LibraryBrowser(module = "book", title = "阅读", addLabel = "添加文档", presentation = "reading", recentFiles = recent, busy = busy, progress = progress, onCancel = vm::cancelImport,
    folders = store.folders("book"), filesForFolder = { id -> files.filter { it.folder == id } },
    allFilesForSearch = files,
    onFolderChange = { folder = it }, onOpen = { id, _ -> books.firstOrNull { it.id == id }?.let { stack.add(if (it.format == "PDF") PdfReaderScreen(id) else TextReaderScreen(id)) } },
    onImport = { picker.launch(arrayOf("text/plain", "application/epub+zip", "application/pdf")) },
    onSettings = { stack.add(app.infinity.mpvz.ui.preferences.PreferencesScreen) },
    onSaveFolder = { id, name -> store.saveFolder("book", id, name) }, onDeleteFolder = { store.deleteFolder("book", it) },
    onMove = { ids, folderId -> store.move("book", ids, folderId) },
    onExport = { ids -> exporter(books.filter { it.id in ids }.map { LibraryExport(vm.originalUri(it), it.originalName,
      when(it.format) { "PDF" -> "application/pdf"; "EPUB" -> "application/epub+zip"; else -> "text/plain" }) }) },
    onDelete = { ids, _ -> vm.deleteBooks(books.filter { it.id in ids }) })
}
