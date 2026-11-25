/* SPDX-License-Identifier: AGPL-3.0-or-later */
package app.infinity.mpvz.ui.reader

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.viewmodel.compose.viewModel
import app.infinity.mpvz.presentation.Screen
import app.infinity.mpvz.ui.icons.Icon
import app.infinity.mpvz.ui.icons.Icons
import app.infinity.mpvz.ui.utils.LocalBackStack
import app.infinity.mpvz.ui.utils.popSafely
import kotlinx.coroutines.FlowPreview
import kotlinx.coroutines.flow.debounce
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.serialization.Serializable

@Serializable object BookLibraryScreen : Screen {
  @Composable override fun Content() { BookLibraryBrowser() }
}

@Serializable data class TextReaderScreen(val bookId: String) : Screen {
  @OptIn(ExperimentalMaterial3Api::class)
  @Composable override fun Content() {
    val vm: BookLibraryViewModel = viewModel(key = "text-books")
    val document by vm.document.collectAsState()
    val loading by vm.readingBusy.collectAsState()
    val dark by vm.dark.collectAsState()
    val size by vm.fontSize.collectAsState()
    val message by vm.message.collectAsState()
    val snackbar = remember { SnackbarHostState() }
    val stack = LocalBackStack.current
    var contents by remember { mutableStateOf(false) }
    val background = if (dark) Color(0xff171717) else Color(0xfffffbf2)
    val foreground = if (dark) Color(0xffdfdfd8) else Color(0xff28241e)
    LaunchedEffect(bookId) { vm.openBook(bookId) }
    LaunchedEffect(message) { message?.let { vm.message.value = null; snackbar.showSnackbar(it) } }
    val doc = document?.takeIf { it.book.id == bookId }
    Scaffold(containerColor = background,
      topBar = { TopAppBar(title = { Text(doc?.book?.let { app.infinity.mpvz.ui.library.LibraryMetadata.get(androidx.compose.ui.platform.LocalContext.current).name("book", it.id, it.title) } ?: "阅读", maxLines = 1, overflow = TextOverflow.Ellipsis, color = foreground) },
        colors = TopAppBarDefaults.topAppBarColors(containerColor = background),
        navigationIcon = { IconButton(onClick = { stack.popSafely() }) {
          Icon(Icons.RoundedFilled.ArrowBack, contentDescription = "返回书架", tint = foreground)
        } }, actions = { TextButton(enabled = doc != null, onClick = { contents = true }) { Text("目录", color = foreground) } }) },
      bottomBar = { Surface(color = background) {
        Column(Modifier.navigationBarsPadding()) {
          Row(Modifier.fillMaxWidth().padding(horizontal = 8.dp), horizontalArrangement = Arrangement.SpaceBetween, verticalAlignment = Alignment.CenterVertically) {
            TextButton(enabled = !loading && doc != null && doc.chapter > 0, onClick = { doc?.let { vm.changeChapter(it.chapter - 1) } }) { Text("上一章", color = foreground) }
            TextButton(onClick = { vm.setFont(size - 2) }, enabled = size > 14) { Text("A−", color = foreground) }
            Text("$size", color = foreground, style = MaterialTheme.typography.labelSmall)
            TextButton(onClick = { vm.setFont(size + 2) }, enabled = size < 34) { Text("A+", color = foreground) }
            TextButton(onClick = vm::toggleDark) { Text(if (dark) "日间" else "夜间", color = foreground) }
            TextButton(enabled = !loading && doc != null && doc.chapter < doc.book.chapters.lastIndex, onClick = { doc?.let { vm.changeChapter(it.chapter + 1) } }) { Text("下一章", color = foreground) }
          }
        }
      } }, snackbarHost = { SnackbarHost(snackbar) },
    ) { padding ->
      Box(Modifier.fillMaxSize().padding(padding)) {
        if (doc != null) key(doc.book.id, doc.chapter) {
          ChapterText(doc, size, foreground, vm::saveProgress)
        }
        if (loading) Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) { CircularProgressIndicator() }
        else if (doc == null) Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) { Text("这本书暂时无法打开，请返回书架重新导入", Modifier.padding(24.dp), color = foreground) }
      }
    }
    if (contents && doc != null) ModalBottomSheet(onDismissRequest = { contents = false }) {
      Text("目录 · ${doc.book.chapters.size} 章", Modifier.padding(16.dp), style = MaterialTheme.typography.titleMedium)
      LazyColumn(Modifier.fillMaxWidth().weight(1f, false), contentPadding = PaddingValues(bottom = 24.dp),
        state = rememberLazyListState(initialFirstVisibleItemIndex = doc.chapter)) {
        itemsIndexed(doc.book.chapters) { index, chapter ->
          ListItem(headlineContent = { Text(chapter.title, color = if (index == doc.chapter) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurface) },
            modifier = Modifier.clickable { contents = false; vm.changeChapter(index) })
        }
      }
    }
  }
}

@OptIn(FlowPreview::class)
@Composable private fun ChapterText(doc: ReadingDocument, fontSize: Int, color: Color,
  onSave: (ReadingDocument, Int, Int) -> Unit) {
  val list = rememberLazyListState(initialFirstVisibleItemIndex = doc.restoreIndex, initialFirstVisibleItemScrollOffset = doc.restoreOffset)
  LaunchedEffect(list, doc.book.id, doc.chapter) {
    snapshotFlow { list.firstVisibleItemIndex to list.firstVisibleItemScrollOffset }
      .distinctUntilChanged().debounce(400).collect { (index, offset) -> onSave(doc, index, offset) }
  }
  DisposableEffect(list, doc) { onDispose { onSave(doc, list.firstVisibleItemIndex, list.firstVisibleItemScrollOffset) } }
  SelectionContainer {
    LazyColumn(state = list, contentPadding = PaddingValues(horizontal = 22.dp, vertical = 16.dp), modifier = Modifier.fillMaxSize()) {
      itemsIndexed(doc.paragraphs, key = { index, _ -> index }) { _, paragraph ->
        Text(paragraph, color = color, fontSize = fontSize.sp, lineHeight = (fontSize * 1.75).sp, modifier = Modifier.fillMaxWidth().padding(bottom = 12.dp))
      }
    }
  }
}
