/* SPDX-License-Identifier: AGPL-3.0-or-later */
package app.infinity.mpvz.ui.library

import android.app.Application
import android.net.Uri
import android.widget.Toast
import androidx.compose.runtime.*
import androidx.compose.ui.platform.LocalContext
import androidx.lifecycle.viewmodel.compose.viewModel
import app.infinity.mpvz.domain.media.model.Video
import app.infinity.mpvz.ui.images.PrivateImageViewModel
import app.infinity.mpvz.ui.images.PrivateImageViewer
import app.infinity.mpvz.ui.securefolder.SecureFolderViewModel
import app.infinity.mpvz.ui.securefolder.SecureFolderProgressDialog
import app.infinity.mpvz.ui.utils.LocalBackStack
import app.infinity.mpvz.utils.media.MediaUtils
import java.io.File

@Composable fun AlbumBrowser(onImport: () -> Unit) {
  val context = LocalContext.current; val stack = LocalBackStack.current
  val video: SecureFolderViewModel = viewModel(factory = SecureFolderViewModel.factory(context.applicationContext as Application))
  val image: PrivateImageViewModel = viewModel()
  val catalog: AlbumCatalogViewModel = viewModel()
  val videos by video.secureMedia.collectAsState(); val images by image.images.collectAsState()
  val categories by catalog.categories.collectAsState(); val metadata by video.metadata.collectAsState()
  val videoBusy by video.isBusy.collectAsState(); val imageBusy by image.busy.collectAsState(); val categoryBusy by catalog.busy.collectAsState()
  val videoProgress by video.operationProgress.collectAsState(); val imageProgress by image.progress.collectAsState()
  val videoImporting by video.isImporting.collectAsState()
  val videoMessage by video.operationResult.collectAsState(); val imageMessage by image.message.collectAsState(); val categoryMessage by catalog.message.collectAsState()
  val store = remember { LibraryMetadata.get(context) }; val revision by store.revision.collectAsState()
  var currentFolder by remember { mutableStateOf<String?>(null) }
  var viewing by remember { mutableStateOf<Long?>(null) }; var viewingIds by remember { mutableStateOf(emptyList<Long>()) }
  val exporter = rememberLibraryExporter()
  LaunchedEffect(videos) { video.loadMetadata(videos) }
  LaunchedEffect(videoMessage, imageMessage, categoryMessage) {
    listOfNotNull(videoMessage, imageMessage, categoryMessage).forEach { Toast.makeText(context, it, Toast.LENGTH_LONG).show() }
    video.clearOperationResult(); image.message.value = null; catalog.message.value = null
  }
  // File timestamps are read once per data-list update on IO, never during a sort click.
  val mediaDates by produceState<Map<String, Long>>(emptyMap(), videos, images) {
    value = kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.IO) {
      fun modified(path: String, fallback: Long) = runCatching { File(path).lastModified() }.getOrDefault(0).takeIf { it > 0 } ?: fallback
      buildMap {
        videos.forEach { put("v:${it.id}", modified(it.secureFilePath, it.dateHidden)) }
        images.forEach { put("i:${it.id}", modified(it.path, it.importedAt)) }
      }
    }
  }
  val dateFormat = remember { java.text.DateFormat.getDateInstance(java.text.DateFormat.MEDIUM) }
  fun dateLabel(date: Long) = if (date > 0) dateFormat.format(java.util.Date(date)) else ""
  val files = remember(videos, images, categories, metadata, revision, mediaDates) {
    val videoFiles = videos.map { entity ->
      val info = metadata[entity.secureFilePath]
      val duration = info?.durationMs ?: 0
      val model = Video(entity.id, entity.fileName, entity.fileName, entity.secureFilePath, Uri.fromFile(File(entity.secureFilePath)),
        duration, if (duration > 0) "%d:%02d".format(duration / 60000, duration / 1000 % 60) else "", entity.fileSize,
        MediaUtils.formatFileSize(entity.fileSize), entity.dateHidden / 1000, entity.dateHidden / 1000, entity.mimeType,
        "secure_folder", "Secure Folder", info?.width ?: 0, info?.height ?: 0, info?.fps ?: 0f, "")
      LibraryFile("v:${entity.id}", entity.fileName, listOf(dateLabel(mediaDates["v:${entity.id}"] ?: entity.dateHidden), model.sizeFormatted, model.durationFormatted).filter { it.isNotBlank() }.joinToString(" · "),
        categories.firstOrNull { it.videoId == entity.folderId && entity.folderId != null }?.key, model, "video",
        sourceModule = "video", sourceId = entity.id.toString(), timestamp = mediaDates["v:${entity.id}"] ?: entity.dateHidden, duration = model.durationFormatted, sizeBytes = entity.fileSize, addedAt = entity.dateHidden)
    }
    val imageFiles = images.map { entity -> LibraryFile("i:${entity.id}", entity.name, listOf(dateLabel(mediaDates["i:${entity.id}"] ?: entity.importedAt), MediaUtils.formatFileSize(entity.size)).filter { it.isNotBlank() }.joinToString(" · "),
      categories.firstOrNull { it.imageId == entity.folderId && entity.folderId != null }?.key, File(entity.path), "image",
      sourceModule = "image", sourceId = entity.id.toString(), timestamp = mediaDates["i:${entity.id}"] ?: entity.importedAt, sizeBytes = entity.size, addedAt = entity.importedAt) }
    // Existing module-specific manual orders remain the fallback until this album scope is reordered.
    val oldOrder = (videoFiles.groupBy { it.folder }.flatMap { (folder, items) ->
      val oldScope = categories.firstOrNull { it.key == folder }?.videoId?.toString() ?: ":unclassified"
      store.sorted("video", oldScope, items) { it.sourceId!! }
    } + imageFiles.groupBy { it.folder }.flatMap { (folder, items) ->
      val oldScope = categories.firstOrNull { it.key == folder }?.imageId?.toString() ?: ":unclassified"
      store.sorted("image", oldScope, items) { it.sourceId!! }
    })
    oldOrder
  }
  val byId = remember(videos) { videos.associateBy { "v:${it.id}" } }
  val imagesById = remember(images) { images.associateBy { "i:${it.id}" } }
  LibraryBrowser(module = "album", title = "相册", addLabel = "添加视频或图片", presentation = "album",
    busy = videoBusy || imageBusy || categoryBusy, progress = if (videoBusy) videoProgress.overallProgress else imageProgress,
    onCancel = { video.cancelCurrentOperation(); image.cancel() },
    folders = listOf(LibraryFolder(":all", "全部媒体", fixed = true, reorderable = false)) + categories.map { LibraryFolder(it.key, it.name, kind = "album") },
    filesForFolder = { folder -> if (folder == ":all") files else files.filter { it.folder == folder } }, allFilesForSearch = files,
    onFolderChange = { currentFolder = it },
    onOpen = { id, ids ->
      byId[id]?.let { MediaUtils.playFile(it.secureFilePath, context, launchSource = "secure_folder", title = store.name("video", it.id.toString(), it.fileName)) }
      imagesById[id]?.let { viewingIds = ids.mapNotNull { key -> imagesById[key]?.id }; viewing = it.id }
    },
    onImport = { catalog.prepareImport(currentFolder); onImport() },
    onSettings = { stack.add(app.infinity.mpvz.ui.preferences.PreferencesScreen) },
    onSaveFolder = catalog::saveCategory, onDeleteFolder = catalog::deleteCategory, onMove = catalog::move,
    onExport = { ids -> exporter(ids.mapNotNull { id ->
      byId[id]?.let { LibraryExport(Uri.fromFile(File(it.secureFilePath)), it.fileName, it.mimeType) }
        ?: imagesById[id]?.let { LibraryExport(Uri.fromFile(File(it.path)), it.name, it.mime) }
    }) },
    onDelete = { ids, _ ->
      video.clearSelection(); ids.mapNotNull(byId::get).forEach { video.toggleSelection(it.id) }
      if (ids.any(byId::containsKey)) video.deleteSelectedForever()
      val selectedImages = ids.mapNotNull(imagesById::get); if (selectedImages.isNotEmpty()) image.delete(selectedImages)
    })
  SecureFolderProgressDialog(
    isOpen = videoImporting,
    progress = videoProgress,
    label = "正在导入视频",
    onCancel = video::cancelCurrentOperation,
  )
  viewing?.let { id ->
    val list = viewingIds.mapNotNull { item -> images.firstOrNull { it.id == item } }
    if (list.isNotEmpty()) PrivateImageViewer(list, id, { viewing = null }) { selected ->
      exporter(selected.map { LibraryExport(Uri.fromFile(File(it.path)), it.name, it.mime) })
    }
  }
}
