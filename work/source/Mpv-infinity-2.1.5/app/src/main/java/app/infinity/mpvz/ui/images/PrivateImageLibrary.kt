/* SPDX-License-Identifier: AGPL-3.0-or-later */
package app.infinity.mpvz.ui.images

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.grid.*
import androidx.compose.foundation.pager.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import app.infinity.mpvz.R
import app.infinity.mpvz.database.entities.PrivateImageEntity
import app.infinity.mpvz.ui.icons.Icon
import app.infinity.mpvz.ui.icons.Icons
import app.infinity.mpvz.ui.securefolder.*
import app.infinity.mpvz.ui.utils.LocalBackStack
import coil3.request.ImageRequest
import me.saket.telephoto.zoomable.coil3.ZoomableAsyncImage
import java.io.File

@Composable
fun PrivateImageLibrary(vm: PrivateImageViewModel, onImport: () -> Unit, onExport: (List<PrivateImageEntity>) -> Unit) {
  val images by vm.images.collectAsState(); val folders by vm.folders.collectAsState()
  val busy by vm.busy.collectAsState(); val message by vm.message.collectAsState()
  val progress by vm.progress.collectAsState()
  val context = LocalContext.current; val stack = LocalBackStack.current
  var viewing by remember { mutableStateOf<Long?>(null) }
  var viewingIds by remember { mutableStateOf(emptyList<Long>()) }
  LaunchedEffect(message) { message?.let { android.widget.Toast.makeText(context, it, android.widget.Toast.LENGTH_LONG).show(); vm.message.value = null } }
  val files = remember(images) { images.map { app.infinity.mpvz.ui.library.LibraryFile(it.id.toString(), it.name, folder = it.folderId?.toString(), artwork = File(it.path)) } }
  app.infinity.mpvz.ui.library.LibraryBrowser(module = "image", title = "图片", addLabel = "添加图片", busy = busy, progress = progress, onCancel = vm::cancel,
    folders = listOf(app.infinity.mpvz.ui.library.LibraryFolder(":all", "全部图片", fixed = true, reorderable = false)) + folders.map { app.infinity.mpvz.ui.library.LibraryFolder(it.id.toString(), it.name) },
    filesForFolder = { folder -> if (folder == ":all") files else files.filter { it.folder == folder } },
    allFilesForSearch = files,
    onFolderChange = { vm.openFolder(if (it == ":all") -1L else it?.toLongOrNull()) },
    onOpen = { id, ids -> viewingIds = ids.map(String::toLong); viewing = id.toLong() },
    onImport = onImport, onSettings = { stack.add(app.infinity.mpvz.ui.preferences.PreferencesScreen) },
    onSaveFolder = { id, name -> if (id == null) vm.createFolder(name) else vm.renameFolder(id.toLong(), name) },
    onDeleteFolder = { vm.deleteFolder(it.toLong()) }, onMove = { ids, folder -> vm.move(ids.map(String::toLong).toSet(), folder?.toLongOrNull()) },
    onExport = { ids -> onExport(images.filter { it.id.toString() in ids }) },
    onDelete = { ids, _ -> vm.delete(images.filter { it.id.toString() in ids }) })
  viewing?.let { id ->
    val list = viewingIds.mapNotNull { itemId -> images.firstOrNull { it.id == itemId } }
    if (list.isNotEmpty()) PrivateImageViewer(list, id, { viewing = null }, onExport)
  }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun PrivateImageViewer(images: List<PrivateImageEntity>, initialId: Long,
  onDismiss: () -> Unit, onExport: (List<PrivateImageEntity>) -> Unit) {
  // Its own window keeps zoom/paging gestures outside the main tab pager.
  Dialog(onDismissRequest = onDismiss, properties = DialogProperties(usePlatformDefaultWidth = false, decorFitsSystemWindows = false)) {
    val pager = rememberPagerState(initialPage = images.indexOfFirst { it.id == initialId }.coerceAtLeast(0)) { images.size }
    Column(Modifier.fillMaxSize().background(Color.Black).safeDrawingPadding()) {
      TopAppBar(title = { Text("${pager.currentPage + 1} / ${images.size}", color = Color.White) },
        colors = TopAppBarDefaults.topAppBarColors(containerColor = Color.Black),
        navigationIcon = { IconButton(onClick = onDismiss) { Icon(Icons.RoundedFilled.Close, contentDescription = stringResource(R.string.image_back), tint = Color.White) } },
        actions = { TextButton(onClick = { onExport(listOf(images[pager.currentPage])) }) { Text(stringResource(R.string.image_export), color = Color.White) } })
      HorizontalPager(state = pager, key = { images[it].id }, modifier = Modifier.weight(1f), beyondViewportPageCount = 0) { index ->
        val item = images[index]
        val context = LocalContext.current
        var failed by remember(item.id) { mutableStateOf(false) }
        val request = remember(item.path) { ImageRequest.Builder(context).data(File(item.path))
          .listener(onError = { _, _ -> failed = true }).build() }
        Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
          ZoomableAsyncImage(model = request, contentDescription = item.name, modifier = Modifier.fillMaxSize())
          if (failed) Text(stringResource(R.string.image_load_failed), color = Color.White)
        }
      }
      Text(app.infinity.mpvz.ui.library.LibraryMetadata.get(LocalContext.current).name("image", images[pager.currentPage].id.toString(), images[pager.currentPage].name), color = Color.White, maxLines = 2, overflow = TextOverflow.Ellipsis,
        modifier = Modifier.padding(16.dp), style = MaterialTheme.typography.bodyMedium)
    }
  }
}
