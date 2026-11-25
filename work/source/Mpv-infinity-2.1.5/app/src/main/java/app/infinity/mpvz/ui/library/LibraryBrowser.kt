/* SPDX-License-Identifier: AGPL-3.0-or-later */
package app.infinity.mpvz.ui.library

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.gestures.awaitLongPressOrCancellation
import androidx.compose.foundation.gestures.drag
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.grid.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.input.pointer.changedToUpIgnoreConsumed
import androidx.compose.ui.layout.boundsInRoot
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.*
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import app.infinity.mpvz.ui.browser.LocalNavigationBarHeight
import app.infinity.mpvz.ui.browser.LocalNavigationVisibility
import app.infinity.mpvz.ui.components.SearchHeader
import app.infinity.mpvz.ui.components.SearchEmptyState
import app.infinity.mpvz.ui.icons.AppIcon
import app.infinity.mpvz.ui.icons.Icon
import app.infinity.mpvz.ui.icons.Icons
import coil3.compose.AsyncImage
import androidx.compose.ui.layout.ContentScale
import kotlinx.coroutines.launch

/** Optional home presentation; actions still use this browser's existing folder dialogs. */
data class LibraryHomeActions(
  val openFolder: (String) -> Unit,
  val createFolder: () -> Unit,
  val renameFolder: (String) -> Unit,
  val deleteFolder: (String) -> Unit,
)

@OptIn(ExperimentalMaterial3Api::class, androidx.compose.foundation.ExperimentalFoundationApi::class)
@Composable fun LibraryBrowser(
  module: String, title: String, addLabel: String,
  presentation: String = "", recentFiles: List<LibraryFile> = emptyList(),
  folders: List<LibraryFolder>, filesForFolder: (String?) -> List<LibraryFile>,
  allFilesForSearch: List<LibraryFile>? = null,
  onOpen: (String, List<String>) -> Unit, onImport: () -> Unit, onSettings: () -> Unit,
  onSaveFolder: (String?, String) -> Unit, onDeleteFolder: (String) -> Unit,
  onMove: (Set<String>, String?) -> Unit, onExport: (Set<String>) -> Unit, onDelete: (Set<String>, String?) -> Unit,
  busy: Boolean = false, progress: Float? = null, onCancel: (() -> Unit)? = null, onFolderChange: (String?) -> Unit = {},
  playlist: Boolean = false, canMoveToRoot: Boolean = true,
  searchRequest: Int = 0, externalQuery: String? = null,
  homeRequest: Int = 0, onSearchEnter: () -> Unit = {},
  onRefresh: () -> Unit = {}, onFileInfo: ((LibraryFile) -> Unit)? = null,
  homeContent: (@Composable (LibraryHomeActions) -> Unit)? = null,
  emptyContent: (@Composable (String?) -> Unit)? = null,
  onSearchChange: (String, Boolean) -> Unit = { _, _ -> },
  topContent: @Composable () -> Unit = {}, searchOptions: @Composable () -> Unit = {},
  customContent: (@Composable () -> Unit)? = null,
  onlineResults: (@Composable () -> Unit)? = null,
  searchFileFilter: (LibraryFile) -> Boolean = { true },
  itemContent: (@Composable (LibraryFile, Boolean, Boolean, Boolean, () -> Unit, () -> Unit) -> Unit)? = null,
) {
  val context = LocalContext.current; val store = remember { LibraryMetadata.get(context) }
  val revision by store.revision.collectAsState()
  var folderId by rememberSaveable(module) { mutableStateOf<String?>(null) }
  val musicDetails = module == "music" && folderId != null
  val enhanced = presentation.isNotBlank()
  val grid = remember(revision, module, musicDetails) { if (musicDetails) store.groupGrid(module, "playlist-details", false) else if (enhanced) store.groupGrid(module, "files") else store.grid(module) }
  val folderGrid = remember(revision, module) { store.groupGrid(module, "folders", false) }
  val recentGrid = remember(revision, module) { store.groupGrid(module, "recent") }
  val width = LocalConfiguration.current.screenWidthDp
  val folderSort = remember(revision, module) { store.collectionSort(module, "folders") }
  val fileSort = remember(revision, module) { store.collectionSort(module, "files") }
  val recentSort = remember(revision, module) { store.collectionSort(module, "recent") }
  val categoryContents = remember(allFilesForSearch, folders) { folders.filterNot { it.fixed }.associate { it.id to filesForFolder(it.id) } }
  val categoryFolders = remember(folders, revision, folderSort, categoryContents) {
    val source = folders.filterNot { it.fixed }
    if (presentation != "album" || store.manualOrderActive(module, "folders", ":folders")) store.sorted(module, ":folders", source, LibraryFolder::id)
    else sortCollectionFolders(source, categoryContents, folderSort)
  }
  var sortMenu by rememberSaveable(module) { mutableStateOf<String?>(null) }
  var showBookCategories by rememberSaveable(module) { mutableStateOf(false) }
  var query by rememberSaveable(module) { mutableStateOf("") }
  var searching by rememberSaveable(module) { mutableStateOf(false) }
  LaunchedEffect(searchRequest) { if (searchRequest > 0) { searching = true; query = externalQuery.orEmpty() } }
  var selection by remember { mutableStateOf(emptySet<String>()) }
  LaunchedEffect(homeRequest) { if (homeRequest > 0) { folderId = null; selection = emptySet() } }
  var addMenu by remember { mutableStateOf(false) }
  var newFolder by remember { mutableStateOf(false) }
  var editFolder by remember { mutableStateOf<LibraryFolder?>(null) }
  var deleteFolder by remember { mutableStateOf<LibraryFolder?>(null) }
  var rename by remember { mutableStateOf<LibraryFile?>(null) }
  var moving by remember { mutableStateOf(false) }
  var deleting by remember { mutableStateOf(false) }
  val currentFolder = folders.firstOrNull { it.id == folderId }
  LaunchedEffect(folderId) { onFolderChange(folderId); selection = emptySet() }
  LaunchedEffect(query, searching, customContent != null) { selection = emptySet(); onSearchChange(query, searching) }
  LaunchedEffect(folders) { if (folderId != null && folders.none { it.id == folderId }) folderId = null }
  val sourceFiles = if (folderId == null && query.isNotBlank() && allFilesForSearch != null) allFilesForSearch else if (presentation == "reading" && folderId == null && allFilesForSearch != null) allFilesForSearch else filesForFolder(folderId)
  val scopeKey = folderId ?: ":unclassified"
  val files = remember(sourceFiles, query, revision, module, scopeKey, fileSort, searching, searchFileFilter) {
    val base = sourceFiles.map { it.copy(name = store.name(it.sourceModule ?: module, it.sourceId ?: it.id, it.name)) }
      .filter { !searching || searchFileFilter(it) }
      .filter { query.isBlank() || it.name.contains(query.trim(), true) || it.subtitle.contains(query.trim(), true) || it.author.contains(query.trim(), true) }
    if (!enhanced || store.manualOrderActive(module, "files", scopeKey)) store.sorted(module, scopeKey, base, LibraryFile::id)
    else sortCollectionFiles(base, fileSort)
  }
  val recentForDisplay = remember(recentFiles, files, recentSort) {
    val byId = files.associateBy { it.id }
    sortCollectionFiles(recentFiles.mapNotNull { byId[it.id] }, recentSort)
  }
  LaunchedEffect(sourceFiles) { selection = selection.intersect(sourceFiles.map { it.id }.toSet()) }
  val nav = LocalNavigationVisibility.current
  SideEffect { nav.updateSelectionState(selection.isNotEmpty()) }
  DisposableEffect(nav) { onDispose { nav.updateSelectionState(false) } }
  BackHandler(selection.isNotEmpty() || searching || folderId != null) {
    when { selection.isNotEmpty() -> selection = emptySet(); searching -> { searching = false; query = "" }; else -> folderId = null }
  }
  val allowReorder = !searching && query.isBlank() && currentFolder?.reorderable != false && customContent == null && !(searching && onlineResults != null)
  val browseState = rememberLazyGridState()
  val searchState = rememberLazyGridState()
  val state = if (searching) searchState else browseState
  val displayGrid = grid && !searching
  val scope = rememberCoroutineScope()
  val bounds = remember { mutableMapOf<String, Rect>() }
  var viewport by remember { mutableStateOf(Rect.Zero) }
  var dragging by remember { mutableStateOf<String?>(null) }
  var dragPosition by remember { mutableStateOf(Offset.Zero) }
  val latestFiles by rememberUpdatedState(files)
  val latestAllow by rememberUpdatedState(allowReorder)
  val latestBusy by rememberUpdatedState(busy)
  fun moveBefore(id: String, target: String) {
    val ids = latestFiles.map { it.id }.toMutableList()
    if (id == target || id !in ids || target !in ids) return
    val from = ids.indexOf(id); val to = ids.indexOf(target)
    ids.add(to, ids.removeAt(from)); store.saveOrder(module, scopeKey, ids)
    if (enhanced) store.markManualOrder(module, "files", scopeKey)
  }
  fun toggle(id: String) { selection = if (id in selection) selection - id else selection + id }
  val bottom = LocalNavigationBarHeight.current
  @Composable fun renderFile(file: LibraryFile) {
            val onClick = { if (selection.isNotEmpty()) toggle(file.id) else onOpen(file.id, files.map { it.id }) }
            val onLongClick = { if (file.id !in selection) selection = selection + file.id }
            Box(Modifier.onGloballyPositioned { bounds[file.id] = it.boundsInRoot() }
              .clickable(enabled = !busy, onClick = onClick)
              .pointerInput(file.id, scopeKey) {
                awaitEachGesture {
                  val down = awaitFirstDown(requireUnconsumed = false)
                  val press = awaitLongPressOrCancellation(down.id)
                  if (press != null && !latestBusy) {
                    press.consume(); onLongClick()
                    dragging = file.id; dragPosition = (bounds[file.id]?.topLeft ?: Offset.Zero) + press.position
                    drag(press.id) { change ->
                      dragPosition += change.position - change.previousPosition; change.consume()
                      if (latestAllow) {
                        bounds.entries.firstOrNull { it.key != file.id && it.key in latestFiles.map(LibraryFile::id) && it.value.contains(dragPosition) }?.let { moveBefore(file.id, it.key) }
                        val edge = 56.dp.toPx()
                        val delta = when { dragPosition.y < viewport.top + edge -> -20f; dragPosition.y > viewport.bottom - edge -> 20f; else -> 0f }
                        if (delta != 0f) scope.launch { state.scroll { scrollBy(delta) } }
                      }
                    }
                    currentEvent.changes.forEach { if (it.changedToUpIgnoreConsumed()) it.consume() }
                    dragging = null
                  }
                }
              }.semantics {
                if (enhanced) contentDescription = file.name
                selected = file.id in selection
                customActions = buildList {
                  add(CustomAccessibilityAction("选择") { onLongClick(); true })
                  if (allowReorder) {
                    add(CustomAccessibilityAction("向前移动") { val i = files.indexOfFirst { it.id == file.id }; if (i > 0) moveBefore(file.id, files[i - 1].id); true })
                    add(CustomAccessibilityAction("向后移动") { val i = files.indexOfFirst { it.id == file.id }; if (i < files.lastIndex) moveBefore(file.id, files[i + 1].id); true })
                  }
                }
              }) {
              Column {
                if (itemContent != null) itemContent(file, displayGrid, file.id in selection, selection.isNotEmpty(), onClick, onLongClick)
                else if (enhanced) CollectionFileCard(file, displayGrid, file.id in selection) { onLongClick() }
                else LibraryFileCard(file, displayGrid, file.id in selection, !busy, onClick, interactive = false)
                if (module == "music" && !displayGrid && !musicDetails) app.infinity.mpvz.ui.components.QuietListDivider()
                if (file.id in selection && allowReorder) Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.End) {
                IconButton(enabled = !busy && files.firstOrNull()?.id != file.id, onClick = { val i = files.indexOfFirst { it.id == file.id }; if (i > 0) moveBefore(file.id, files[i - 1].id) }) { Icon(Icons.RoundedFilled.ArrowBack, "向前移动") }
                IconButton(enabled = !busy && files.lastOrNull()?.id != file.id, onClick = { val i = files.indexOfFirst { it.id == file.id }; if (i < files.lastIndex) moveBefore(file.id, files[i + 1].id) }) { Icon(Icons.RoundedFilled.ArrowForward, "向后移动") }
                }
              }
              if (dragging == file.id) Box(Modifier.matchParentSize().background(MaterialTheme.colorScheme.onSurface.copy(alpha = .12f)))
            }
            DisposableEffect(file.id) { onDispose { bounds.remove(file.id) } }
  }
  fun reorderFolder(id: String, delta: Int) {
    val ids = categoryFolders.map { it.id }.toMutableList(); val index = ids.indexOf(id)
    if (index >= 0 && index + delta in ids.indices) { ids.add(index + delta, ids.removeAt(index)); store.saveOrder(module, ":folders", ids); if (enhanced) store.markManualOrder(module, "folders", ":folders") }
  }
  LaunchedEffect(folderId, searching, selection.isNotEmpty()) { sortMenu = null }
  LaunchedEffect(categoryFolders.isEmpty(), files.isEmpty(), recentForDisplay.isEmpty()) {
    if (sortMenu == "folders" && categoryFolders.isEmpty() || sortMenu == "files" && files.isEmpty() || sortMenu == "recent" && recentForDisplay.isEmpty()) sortMenu = null
  }
  @Composable fun sectionHeader(label: String, group: String, mode: Boolean, hasContent: Boolean) {
    val order = when(group) { "folders" -> folderSort; "recent" -> recentSort; else -> fileSort }
    CollectionSectionHeader(label, mode, onGrid = { store.setGroupGrid(module, group, it) }, enabled = hasContent,
      options = collectionSortOptions(module, group), sort = order, expanded = sortMenu == group,
      expandDownwards = presentation == "reading" && group == "files",
      onMenu = { sortMenu = if (sortMenu == group) null else group }, onDismiss = { sortMenu = null },
      onSortSpace = { missingPixels ->
        // Use the popup's actual measured shortage, including all four capsules and
        // the current font scale, rather than reserving one row's worth of space.
        if (presentation == "reading" && group == "files") {
          val layout = state.layoutInfo
          val header = layout.visibleItemsInfo.firstOrNull { it.key == "files-header" || it.key == "folder-files-header" }
          val scrollRoom = header?.let { (it.offset.y - layout.viewportStartOffset).coerceAtLeast(0) } ?: 0
          // Keep the anchor visible even in a landscape window too short for all four rows.
          state.scroll { scrollBy(minOf(missingPixels, scrollRoom).toFloat()) }
        }
      },
      onSort = { store.setCollectionSort(module, group, it) })
  }
  @Composable fun recentItem(file: LibraryFile, modifier: Modifier) {
                  Box(modifier.combinedClickable(enabled = !busy,
                    onClick = { if (selection.isNotEmpty()) toggle(file.id) else onOpen(file.id, files.map { it.id }) },
                    onLongClick = { selection = selection + file.id }).semantics { selected = file.id in selection }) {
                    CollectionFileCard(file, recentGrid, file.id in selection) { selection = selection + file.id }
                  }
                }
  Scaffold(topBar = {
    Column {
      if (selection.isNotEmpty()) {
        TopAppBar(title = { Text("已选 ${selection.size} 项", maxLines = 1, overflow = TextOverflow.Ellipsis) },
          navigationIcon = { IconButton(enabled = !busy, onClick = { selection = emptySet() }) { Icon(Icons.RoundedFilled.ArrowBack, "退出选择") } })
        // A dedicated full-width row keeps five 48 dp touch targets clear of the title on narrow phones.
        Row(Modifier.fillMaxWidth().then(if (musicDetails) Modifier.horizontalScroll(rememberScrollState()) else Modifier), horizontalArrangement = Arrangement.SpaceEvenly) {
          if (musicDetails && selection.size == 1 && onFileInfo != null) ActionIcon("歌曲信息", Icons.RoundedFilled.Info, !busy) { files.firstOrNull { it.id in selection }?.let(onFileInfo) }
          if (selection.size == 1) ActionIcon("重命名", Icons.RoundedFilled.Edit, !busy) { rename = files.firstOrNull { it.id in selection } }
          ActionIcon("全选", Icons.RoundedFilled.SelectAll, !busy) { selection = files.map { it.id }.toSet() }
          ActionIcon(if (playlist) "加入歌单" else "分类", Icons.RoundedFilled.Folder, !busy) { moving = true }
          ActionIcon("导出", Icons.RoundedFilled.FileUpload, !busy && files.filter { it.id in selection }.all { it.exportable }) { onExport(selection.toSet()) }
          ActionIcon("删除", Icons.RoundedFilled.Delete, !busy) { deleting = true }
        }
      } else if (searching) {
        SearchHeader(query, { query = it }, onBack = { searching = false; query = "" },
          placeholder = if (module == "music") "搜索歌曲、歌手或专辑" else if (presentation == "reading") "搜索书名或作者" else "搜索$title")
      } else {
        if (musicDetails) CenterAlignedTopAppBar(title = {
          Text(currentFolder?.name ?: title, maxLines = 1, overflow = TextOverflow.Ellipsis)
        }, navigationIcon = {
          IconButton(onClick = { folderId = null }) { Icon(Icons.RoundedFilled.ArrowBack, "返回", Modifier.size(22.dp)) }
        }, actions = {
          IconButton(onClick = { store.setGroupGrid(module, "playlist-details", !grid) }) { Icon(if (grid) Icons.RoundedFilled.GridView else Icons.RoundedFilled.ViewList, if (grid) "切换列表" else "切换双列网格", Modifier.size(20.dp)) }
          IconButton(onClick = { onSearchEnter(); searching = true }) { Icon(Icons.RoundedFilled.Search, "歌单内搜索", Modifier.size(20.dp)) }
          IconButton(enabled = !busy, onClick = onRefresh) { Icon(Icons.RoundedFilled.Refresh, "刷新", Modifier.size(20.dp)) }
        }) else TopAppBar(title = {
          Text(currentFolder?.name ?: title, maxLines = 1, overflow = TextOverflow.Ellipsis)
        }, navigationIcon = {
          if (folderId != null || searching) IconButton(onClick = { if (searching) { searching = false; query = "" } else folderId = null }) {
            Icon(Icons.RoundedFilled.ArrowBack, "返回")
          }
        }, actions = {
          if (!searching) IconButton(onClick = { onSearchEnter(); searching = true }) { Icon(Icons.RoundedFilled.Search, "搜索", modifier = if (enhanced) Modifier.size(24.dp) else Modifier) }
          Box {
            IconButton(enabled = !busy, onClick = { addMenu = true }) { Icon(Icons.RoundedFilled.Add, "添加", modifier = if (enhanced) Modifier.size(24.dp) else Modifier) }
            DropdownMenu(expanded = addMenu, onDismissRequest = { addMenu = false }) {
              DropdownMenuItem(text = { Text(if (playlist) "新建歌单" else "新建分类") }, leadingIcon = { Icon(Icons.RoundedFilled.Folder, null) }, onClick = {
                addMenu = false
                if (customContent != null || searching && onlineResults != null) onImport() else newFolder = true
              })
              DropdownMenuItem(text = { Text(addLabel) }, leadingIcon = { Icon(Icons.RoundedFilled.Add, null) }, onClick = { addMenu = false; onImport() })
              if (presentation == "reading") DropdownMenuItem(text = { Text("书籍分类 (${categoryFolders.size})") }, onClick = { addMenu = false; showBookCategories = true })
              if (presentation == "album") DropdownMenuItem(text = { Text("全部媒体 (${allFilesForSearch?.size ?: 0})") }, onClick = { addMenu = false; folderId = ":all" })
            }
          }
          IconButton(onClick = onSettings) { Icon(Icons.RoundedFilled.Settings, "设置", modifier = if (enhanced) Modifier.size(24.dp) else Modifier) }
        })
      }
      if (!searching && !musicDetails) topContent()
      if (searching && selection.isEmpty()) searchOptions()
    }
  }) { padding ->
    Column(Modifier.fillMaxSize().padding(padding).then(if (searching) Modifier.imePadding() else Modifier)) {
      if (musicDetails && !searching) Text("共 ${files.size} 首", Modifier.fillMaxWidth().padding(vertical = 8.dp), textAlign = androidx.compose.ui.text.style.TextAlign.Center, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
      if (busy) Row(Modifier.fillMaxWidth().padding(horizontal = 16.dp), verticalAlignment = Alignment.CenterVertically) {
        if (progress != null) LinearProgressIndicator(progress = { progress.coerceIn(0f, 1f) }, modifier = Modifier.weight(1f))
        else LinearProgressIndicator(Modifier.weight(1f))
        if (onCancel != null) TextButton(onClick = onCancel) { Text("取消") }
      }
      if (searching && onlineResults != null) onlineResults()
      else if (customContent != null && !searching) customContent()
      else if (homeContent != null && !searching && folderId == null) homeContent(LibraryHomeActions(
        openFolder = { folderId = it }, createFolder = { newFolder = true },
        renameFolder = { id -> editFolder = folders.firstOrNull { it.id == id && !it.fixed } },
        deleteFolder = { id -> deleteFolder = folders.firstOrNull { it.id == id && !it.fixed } },
      ))
      else {
        if (!searching && !musicDetails && !allowReorder && onlineResults == null) Text(
          if (query.isNotBlank()) "搜索结果暂不支持拖动排序，请清空搜索后整理" else currentFolder?.orderHint?.ifBlank { "聚合内容保留原有顺序，暂不支持拖动排序" } ?: "",
          Modifier.padding(horizontal = 16.dp, vertical = 4.dp), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
        if (selection.isNotEmpty() && !searching) Text(if (enhanced) "拖动后保留手动顺序；点击排序依据可重新排序" else "长按后拖动可调整顺序；也可使用文件的排序操作", Modifier.padding(horizontal = 16.dp, vertical = 4.dp), style = MaterialTheme.typography.bodySmall)
        LazyVerticalGrid(columns = if (searching) GridCells.Fixed(1) else if (musicDetails) GridCells.Fixed(if (grid) 2 else 1) else if (enhanced) GridCells.Fixed(12) else if (grid) GridCells.Adaptive(140.dp) else GridCells.Fixed(1), state = state,
          modifier = Modifier.weight(1f).onGloballyPositioned { viewport = it.boundsInRoot() },
          contentPadding = PaddingValues(start = if (musicDetails) { if (displayGrid) 16.dp else 0.dp } else if (!searching) 12.dp else if (module == "music") 0.dp else 16.dp,
            end = if (musicDetails) { if (displayGrid) 16.dp else 0.dp } else if (!searching) 12.dp else if (module == "music") 0.dp else 16.dp, top = 8.dp, bottom = bottom + 24.dp),
          horizontalArrangement = Arrangement.spacedBy(if (musicDetails) 12.dp else 8.dp), verticalArrangement = Arrangement.spacedBy(if (searching || musicDetails && !grid) 0.dp else if (musicDetails) 14.dp else 8.dp)) {
          if (!searching && folderId == null && !enhanced) {
            items(folders.filter { query.isBlank() || it.name.contains(query.trim(), true) }, key = { "folder:${it.id}" }, span = { GridItemSpan(maxLineSpan) }) { folder ->
              var menu by remember { mutableStateOf(false) }
              ListItem(headlineContent = { Text(folder.name, maxLines = 2, overflow = TextOverflow.Ellipsis) },
                supportingContent = { Text("${filesForFolder(folder.id).size} 项") },
                leadingContent = { Icon(when(folder.kind) { "recent" -> Icons.RoundedFilled.History; "favorite" -> Icons.RoundedFilled.Favorite; "local" -> Icons.RoundedFilled.Audiotrack; else -> Icons.RoundedFilled.Folder }, null,
                  tint = if (folder.kind == "favorite") MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.onSurface) },
                trailingContent = { if (!folder.fixed) Box {
                  IconButton(enabled = !busy, onClick = { menu = true }) { Icon(Icons.RoundedFilled.MoreVert, "分类操作") }
                  DropdownMenu(expanded = menu, onDismissRequest = { menu = false }) {
                    DropdownMenuItem(text = { Text("重命名") }, onClick = { menu = false; editFolder = folder })
                    DropdownMenuItem(text = { Text("删除") }, onClick = { menu = false; deleteFolder = folder })
                  }
                } }, modifier = Modifier.clickable(enabled = !busy && selection.isEmpty()) { folderId = folder.id })
            }
            if (folders.isNotEmpty()) item(key = "unclassified", span = { GridItemSpan(maxLineSpan) }) {
              Text("未分类", Modifier.padding(8.dp), style = MaterialTheme.typography.titleSmall)
            }
          }
          if (!searching && enhanced && folderId == null) {
            if (presentation == "reading" && query.isBlank()) {
              item(key = "recent-header", span = { GridItemSpan(maxLineSpan) }) {
                sectionHeader("最近阅读", "recent", recentGrid, recentForDisplay.isNotEmpty())
              }
              item(key = "recent-content", span = { GridItemSpan(maxLineSpan) }) {
                if (recentForDisplay.isEmpty()) CollectionEmptyState("暂无阅读记录", "打开一本书，继续阅读的记录会显示在这里。", book = true, recent = true)
                else if (recentGrid) LazyRow(horizontalArrangement = Arrangement.spacedBy(16.dp), contentPadding = PaddingValues(vertical = 8.dp)) {
                  items(recentForDisplay, key = { it.id }) { file -> recentItem(file, Modifier.width(if (width < 360) 96.dp else 112.dp)) }
                }
              }
              if (!recentGrid) items(recentForDisplay, key = { "recent:${it.id}" }, span = { GridItemSpan(maxLineSpan) }) { file ->
                recentItem(file, Modifier.fillMaxWidth())
              }
              item(key = "recent-divider", span = { GridItemSpan(maxLineSpan) }) {
                HorizontalDivider(Modifier.padding(top = 12.dp), color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = .25f))
              }
            }
            if (presentation == "album") {
              val visibleCategories = categoryFolders.filter { query.isBlank() || it.name.contains(query.trim(), true) }
              item(key = "categories-header", span = { GridItemSpan(maxLineSpan) }) {
                sectionHeader("分类 (${categoryFolders.size})", "folders", folderGrid, categoryFolders.isNotEmpty())
              }
              items(visibleCategories, key = { "folder:${it.id}" }, span = { GridItemSpan(if (folderGrid) 12 / categoryGridColumns(width) else maxLineSpan) }) { folder ->
                val index = categoryFolders.indexOf(folder)
                CollectionFolderCard(folder, categoryContents[folder.id].orEmpty(), folderGrid, busy || selection.isNotEmpty(),
                  { folderId = folder.id }, { editFolder = folder }, { deleteFolder = folder },
                  if (index > 0) ({ reorderFolder(folder.id, -1) }) else null,
                  if (index < categoryFolders.lastIndex) ({ reorderFolder(folder.id, 1) }) else null)
              }
              if (categoryFolders.isEmpty() && query.isBlank()) item(key = "empty-categories", span = { GridItemSpan(maxLineSpan) }) {
                CollectionEmptyState("暂无分类", "创建分类后，会显示在这里。", folder = true)
              }
            }
            item(key = "files-header", span = { GridItemSpan(maxLineSpan) }) {
              sectionHeader(if (presentation == "reading") "我的书架 (${files.size})" else if (query.isNotBlank()) "搜索结果 (${files.size})" else "未分类 (${files.size})", "files", grid, files.isNotEmpty())
            }
          } else if (!searching && enhanced) item(key = "folder-files-header", span = { GridItemSpan(maxLineSpan) }) {
            sectionHeader("${if (presentation == "reading") "书籍" else "内容"} (${files.size})", "files", grid, files.isNotEmpty())
          }
          if (searching && (query.isBlank() || files.isEmpty())) item(key = "search-empty", span = { GridItemSpan(maxLineSpan) }) {
            SearchEmptyState(query.isNotBlank())
          }
          else if (!searching && files.isEmpty()) item(key = "empty", span = { GridItemSpan(maxLineSpan) }) {
            if (emptyContent != null && query.isBlank() && !busy) Box(Modifier.fillMaxWidth().heightIn(min = with(androidx.compose.ui.platform.LocalDensity.current) { viewport.height.toDp() }.coerceAtLeast(240.dp)), contentAlignment = Alignment.Center) { emptyContent(folderId) }
            else if (enhanced) CollectionEmptyState(if (query.isNotBlank()) "没有找到匹配内容" else "暂无内容",
              if (query.isNotBlank()) "试试其他关键词。" else if (presentation == "reading") "点击顶部加号添加书籍。" else "导入照片或视频后，会显示在这里。", book = presentation == "reading")
            else Text(if (query.isBlank()) "暂无内容，点击顶部加号添加" else "没有找到匹配内容", Modifier.padding(24.dp), color = MaterialTheme.colorScheme.onSurfaceVariant)
          }
          if (!searching || query.isNotBlank()) items(files, key = { "file:${it.id}" }, span = { file ->
            GridItemSpan(if (searching) maxLineSpan else if (!enhanced) 1 else if (!grid) maxLineSpan else collectionGridSpan(file.kind, presentation == "reading", width))
          }) { file -> renderFile(file)
          }
        }
      }
    }
  }
  if (showBookCategories) AlertDialog(onDismissRequest = { showBookCategories = false }, title = { Text("书籍分类") }, text = {
    androidx.compose.foundation.lazy.LazyColumn(Modifier.heightIn(max = 360.dp)) {
      items(categoryFolders.size) { index ->
        val folder = categoryFolders[index]; var menu by remember { mutableStateOf(false) }
        ListItem(headlineContent = { Text(folder.name) }, modifier = Modifier.combinedClickable(
          onClick = { folderId = folder.id; showBookCategories = false }, onLongClick = { menu = true }), trailingContent = { Box {
          IconButton(onClick = { menu = true }, modifier = Modifier.size(48.dp)) { Icon(Icons.RoundedFilled.MoreVert, "分类操作", Modifier.size(20.dp)) }
          DropdownMenu(menu, { menu = false }) {
            DropdownMenuItem(text = { Text("重命名") }, onClick = { menu = false; showBookCategories = false; editFolder = folder })
            DropdownMenuItem(text = { Text("删除") }, onClick = { menu = false; showBookCategories = false; deleteFolder = folder })
          }
        } })
      }
      item { TextButton(onClick = { showBookCategories = false; newFolder = true }) { Text("新建分类") } }
    }
  }, confirmButton = { TextButton(onClick = { showBookCategories = false }) { Text("关闭") } })
  if (newFolder || editFolder != null) LibraryNameDialog(if (playlist) "歌单名称" else "分类名称", editFolder?.name.orEmpty(), { newFolder = false; editFolder = null }) {
    onSaveFolder(editFolder?.id, it); newFolder = false; editFolder = null
  }
  rename?.let { file -> LibraryNameDialog("重命名显示名称", file.name, { rename = null }) { store.rename(file.sourceModule ?: module, file.sourceId ?: file.id, it); rename = null } }
  if (moving) AlertDialog(onDismissRequest = { moving = false }, title = { Text(if (playlist) "加入歌单" else "分类") }, text = {
    androidx.compose.foundation.lazy.LazyColumn(Modifier.heightIn(max = 360.dp)) {
      if (canMoveToRoot) item { ListItem(headlineContent = { Text("未分类") }, modifier = Modifier.clickable { onMove(selection, null); selection = emptySet(); moving = false }) }
      items(folders.filterNot { it.fixed }.size) { index -> val folder = folders.filterNot { it.fixed }[index]
        ListItem(headlineContent = { Text(folder.name) }, modifier = Modifier.clickable { onMove(selection, folder.id); selection = emptySet(); moving = false })
      }
      item { TextButton(onClick = { moving = false; newFolder = true }) { Text(if (playlist) "新建歌单" else "新建分类") } }
    }
  }, confirmButton = {}, dismissButton = { TextButton(onClick = { moving = false }) { Text("取消") } })
  if (deleting) AlertDialog(onDismissRequest = { deleting = false }, title = { Text("删除 ${selection.size} 项？") },
    text = { Text(if (playlist) "仅移除当前歌单、最近记录或本地音乐入口中的引用，保留原文件及云端账号内容。" else "删除应用中的文件副本，导入时的原文件保留。") },
    confirmButton = { TextButton(enabled = !busy, onClick = { onDelete(selection.toSet(), folderId); deleting = false; selection = emptySet() }) { Text("删除") } },
    dismissButton = { TextButton(onClick = { deleting = false }) { Text("取消") } })
  deleteFolder?.let { folder -> AlertDialog(onDismissRequest = { deleteFolder = null }, title = { Text("删除“${folder.name}”？") },
    text = { Text(if (playlist) "仅删除应用内歌单，原歌曲保留。" else "分类中的内容将回到未分类，原文件保留。") },
    confirmButton = { TextButton(onClick = { onDeleteFolder(folder.id); deleteFolder = null }) { Text("删除") } },
    dismissButton = { TextButton(onClick = { deleteFolder = null }) { Text("取消") } }) }
}

@Composable private fun ActionIcon(label: String, icon: AppIcon, enabled: Boolean, onClick: () -> Unit) {
  IconButton(enabled = enabled, onClick = onClick, modifier = Modifier.size(48.dp)) { Icon(icon, label) }
}

@Composable fun LibraryFileCard(file: LibraryFile, grid: Boolean, selected: Boolean, enabled: Boolean, onClick: () -> Unit, interactive: Boolean = true) {
  Surface(shape = MaterialTheme.shapes.medium, color = if (selected) MaterialTheme.colorScheme.surfaceVariant else MaterialTheme.colorScheme.surface,
    modifier = Modifier.fillMaxWidth().then(if (interactive) Modifier.clickable(enabled = enabled, onClick = onClick) else Modifier)) {
    @Composable fun art(modifier: Modifier) {
      Box(modifier.background(MaterialTheme.colorScheme.surfaceVariant), contentAlignment = Alignment.Center) {
        if (file.artwork != null) AsyncImage(model = file.artwork, contentDescription = null, modifier = Modifier.fillMaxSize(), contentScale = ContentScale.Crop)
        else Icon(when(file.kind) { "book" -> Icons.RoundedFilled.MenuBook; "music" -> Icons.RoundedFilled.Audiotrack; else -> Icons.RoundedFilled.InsertDriveFile }, null, modifier = Modifier.size(36.dp))
        if (selected) Icon(Icons.RoundedFilled.CheckCircle, "已选中", modifier = Modifier.align(Alignment.TopEnd).padding(8.dp))
      }
    }
    @Composable fun label(modifier: Modifier) {
      Column(modifier.padding(12.dp)) {
        Text(file.name, maxLines = 2, overflow = TextOverflow.Ellipsis, style = MaterialTheme.typography.titleSmall)
        if (file.subtitle.isNotBlank()) Text(file.subtitle, maxLines = 1, overflow = TextOverflow.Ellipsis, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
      }
    }
    if (grid) Column { art(Modifier.fillMaxWidth().aspectRatio(1f)); label(Modifier.fillMaxWidth()) }
    else Row(verticalAlignment = Alignment.CenterVertically) { art(Modifier.size(64.dp)); label(Modifier.weight(1f)) }
  }
}
