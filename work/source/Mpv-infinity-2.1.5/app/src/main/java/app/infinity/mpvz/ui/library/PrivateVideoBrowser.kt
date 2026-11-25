/* SPDX-License-Identifier: AGPL-3.0-or-later */
package app.infinity.mpvz.ui.library

import android.app.Application
import android.net.Uri
import android.widget.Toast
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.runtime.*
import androidx.compose.ui.platform.LocalContext
import androidx.lifecycle.viewmodel.compose.viewModel
import app.infinity.mpvz.domain.media.model.Video
import app.infinity.mpvz.ui.browser.cards.VideoCard
import app.infinity.mpvz.ui.browser.cards.rememberVideoCardUiConfig
import app.infinity.mpvz.ui.securefolder.SecureFolderViewModel
import app.infinity.mpvz.ui.utils.LocalBackStack
import app.infinity.mpvz.utils.media.MediaUtils
import java.io.File

@Composable fun PrivateVideoBrowser(onAddDocuments: (() -> Unit)? = null) {
  val context = LocalContext.current; val stack = LocalBackStack.current
  val vm: SecureFolderViewModel = viewModel(factory = SecureFolderViewModel.factory(context.applicationContext as Application))
  val media by vm.secureMedia.collectAsState(); val folders by vm.folders.collectAsState()
  val busy by vm.isBusy.collectAsState(); val message by vm.operationResult.collectAsState()
  val progress by vm.operationProgress.collectAsState()
  val metadata by vm.metadata.collectAsState(); val config = rememberVideoCardUiConfig()
  val exporter = rememberLibraryExporter()
  val picker = rememberLauncherForActivityResult(ActivityResultContracts.OpenMultipleDocuments(), vm::importDocuments)
  LaunchedEffect(media) { vm.loadMetadata(media) }
  LaunchedEffect(message) { message?.let { Toast.makeText(context, it, Toast.LENGTH_LONG).show(); vm.clearOperationResult() } }
  val byId = remember(media) { media.associateBy { it.id.toString() } }
  val files = remember(media) { media.map { LibraryFile(it.id.toString(), it.fileName, MediaUtils.formatFileSize(it.fileSize), it.folderId?.toString()) } }
  LibraryBrowser(module = "video", title = "视频", addLabel = "添加视频", busy = busy, progress = progress.overallProgress, onCancel = vm::cancelCurrentOperation,
    folders = listOf(LibraryFolder(":all", "全部视频", fixed = true, reorderable = false)) + folders.map { LibraryFolder(it.id.toString(), it.name) },
    filesForFolder = { folder -> if (folder == ":all") files else files.filter { it.folder == folder } },
    allFilesForSearch = files,
    onFolderChange = { vm.openFolder(if (it == ":all") -1L else it?.toLongOrNull()) },
    onOpen = { id, _ -> byId[id]?.let { MediaUtils.playFile(it.secureFilePath, context, launchSource = "secure_folder", title = LibraryMetadata.get(context).name("video", id, it.fileName)) } },
    onImport = { vm.prepareImport(); if (onAddDocuments != null) onAddDocuments() else picker.launch(arrayOf("video/*")) },
    onSettings = { stack.add(app.infinity.mpvz.ui.preferences.PreferencesScreen) },
    onSaveFolder = { id, name -> vm.saveFolder(id?.toLongOrNull(), name) }, onDeleteFolder = { vm.deleteFolder(it.toLong()) },
    onMove = { ids, folder -> vm.clearSelection(); ids.forEach { vm.toggleSelection(it.toLong()) }; vm.moveSelected(folder?.toLongOrNull()) },
    onExport = { ids -> exporter(ids.mapNotNull(byId::get).map { LibraryExport(Uri.fromFile(File(it.secureFilePath)), it.fileName, it.mimeType) }) },
    onDelete = { ids, _ -> vm.clearSelection(); ids.forEach { vm.toggleSelection(it.toLong()) }; vm.deleteSelectedForever() },
    itemContent = { item, grid, selected, _, click, longClick ->
      byId[item.id]?.let { entity ->
        val info = metadata[entity.secureFilePath]
        val video = Video(id = entity.id, title = item.name, displayName = item.name, path = entity.secureFilePath,
          uri = Uri.fromFile(File(entity.secureFilePath)), duration = info?.durationMs ?: 0,
          durationFormatted = info?.let { "%d:%02d".format(it.durationMs / 60000, it.durationMs / 1000 % 60) }.orEmpty(),
          size = entity.fileSize, sizeFormatted = MediaUtils.formatFileSize(entity.fileSize), dateModified = entity.dateHidden / 1000,
          dateAdded = entity.dateHidden / 1000, mimeType = entity.mimeType, bucketId = "secure_folder", bucketDisplayName = "Secure Folder",
          width = info?.width ?: 0, height = info?.height ?: 0, fps = info?.fps ?: 0f, resolution = info?.let { "${it.width}×${it.height}" } ?: "--", isAudio = false)
        VideoCard(video = video, isSelected = selected, onClick = click, onLongClick = longClick, onThumbClick = click,
          isGridMode = grid, gridColumns = 2, allowThumbnailGeneration = true, uiConfig = config, interactive = false)
      }
    })
}
