/* SPDX-License-Identifier: AGPL-3.0-or-later */
package app.infinity.mpvz.music

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.grid.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.draw.clip
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.viewmodel.compose.viewModel
import app.infinity.mpvz.ui.browser.components.BrowserTopBar
import app.infinity.mpvz.ui.browser.selection.SelectionState
import app.infinity.mpvz.ui.components.PlaylistSongItem
import app.infinity.mpvz.ui.components.PlaylistSongInformation
import app.infinity.mpvz.ui.components.SearchEmptyState
import app.infinity.mpvz.ui.components.SearchHeader
import app.infinity.mpvz.ui.icons.Icon
import app.infinity.mpvz.ui.icons.Icons
import app.infinity.mpvz.ui.library.LibraryMetadata
import app.infinity.mpvz.ui.utils.LocalBackStack
import app.infinity.mpvz.ui.utils.popSafely
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.launch

@Composable internal fun PlatformPlaylistContent(platform: String, section: String, title: String, contentId: String) {
  val vm: OnlineMusicViewModel = viewModel(key = "platform-$platform-$section-$contentId")
  val accountRevision by vm.repo.platformAccountRevision.collectAsState()
  val accounts by vm.repo.accounts.collectAsState()
  // Recreate presentation state before reading a new account's flow; never show an old flow's initial frame.
  key(platform, section, contentId, accountRevision, accounts[platform]?.uid.orEmpty()) {
    AccountPlaylistContent(vm, platform, section, title, contentId)
  }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable private fun AccountPlaylistContent(vm: OnlineMusicViewModel, platform: String, section: String, title: String, contentId: String) {
  val repo = vm.repo
  val scope = rememberCoroutineScope(); val stack = LocalBackStack.current; val snack = remember { SnackbarHostState() }
  var store by remember { mutableStateOf<PlatformPageStore?>(null) }
  var accessError by remember { mutableStateOf<String?>(null) }; var accessAttempt by remember { mutableIntStateOf(0) }
  val empty = remember { MutableStateFlow(PlatformListState()) }
  val observed by (store?.state ?: empty).collectAsState()
  val state = if (accessError != null) observed.copy(loading = false, error = accessError) else observed
  val busy by vm.working.collectAsState(); val favorites by vm.favoritePaths.collectAsState(); val message by vm.message.collectAsState()
  val favoriteAccounts by vm.repo.accounts.collectAsState()
  val actionProgress by vm.actionProgress.collectAsState()
  val collectionPage = section in setOf("my", "sub", "albums", "artists", "new", "recommend")
  val metadata = remember { LibraryMetadata.get(vm.repo.context) }; val layoutRevision by metadata.revision.collectAsState()
  val layoutGroup = if (collectionPage) "platform-$section" else "playlist-details"
  val grid = remember(layoutRevision, layoutGroup) { metadata.groupGrid("music", layoutGroup, false) }
  var query by rememberSaveable { mutableStateOf("") }; var search by rememberSaveable { mutableStateOf(false) }
  var filter by remember { mutableStateOf("") }; var paused by remember { mutableStateOf(false) }
  var selection by remember { mutableStateOf(SelectionState<String>()) }
  val selecting = selection.isInSelectionMode
  val chosen = selection.selectedIds
  val list = rememberLazyGridState(); val searchList = rememberLazyGridState()
  val displayGrid = grid && !search
  LaunchedEffect(query) { delay(300); filter = query.trim() }
  val songs = remember(state.songs, filter, search, query.isBlank()) {
    if (search && query.isBlank()) emptyList() else if (filter.isBlank()) state.songs else state.songs.filter { it.title.contains(filter, true) || it.artist.contains(filter, true) || it.album.contains(filter, true) }
  }
  val collections = remember(state.collections, filter, search, query.isBlank()) {
    if (search && query.isBlank()) emptyList() else if (filter.isBlank()) state.collections else state.collections.filter { it.title.contains(filter, true) || it.subtitle.contains(filter, true) }
  }
  LaunchedEffect(accessAttempt) {
    accessError = null
    try {
      val private = section in setOf("liked", "my", "sub", "albums", "artists", "fm", "cloud", "daily", "heartbeat")
      val owner = vm.repo.platformCacheOwner(platform, private)
      store = repo.platformLists.store(PlatformCacheKey(platform, owner, if (platform == "kg" && section in setOf("my", "sub") || platform == "wy" && section == "playlist") "$section-v14" else section, contentId),
        { page -> repo.platformApi.load(platform, section, page, contentId) }, OnlineMusicRepository::safeMessage)
    } catch (e: CancellationException) { throw e }
    catch (e: Exception) { accessError = OnlineMusicRepository.safeMessage(e) }
  }
  LaunchedEffect(store) { selection = selection.clear(); store?.open() }
  LaunchedEffect(store, busy, paused) {
    store?.state?.collect { page ->
      if (PlatformContentCodec.shouldLoadNext(page.more, page.loading, page.error, busy || paused)) { delay(300); store?.next() }
    }
  }
  LaunchedEffect(message) { message?.let { vm.message.value = null; snack.showSnackbar(it) } }
  BackHandler(enabled = selecting && !busy) { selection = selection.clear() }
  BackHandler(enabled = search && !selecting) { search = false; query = ""; filter = "" }
  fun toggle(song: OnlineSong) { selection = selection.toggle(song.key) }
  Scaffold(topBar = {
    if (selecting) BrowserTopBar(title = title, isInSelectionMode = true, selectedCount = selection.selectedCount, totalCount = state.songs.size,
      onCancelSelection = { if (!busy) selection = selection.clear() },
      onSelectAll = if (busy) null else ({ selection = selection.selectAll(songs.map { it.key }) }),
      onInvertSelection = if (busy) null else ({ selection = selection.invertSelection(songs.map { it.key }) }),
      onDeselectAll = if (busy) null else ({ selection = selection.clear() }),
      additionalActions = { TextButton(enabled = !busy, onClick = { vm.addFavorites(state.songs.filter { it.key in chosen }) }) { Text("加入我喜欢") } })
    else if (search) SearchHeader(query, { query = it }, onBack = { search = false; query = ""; filter = "" }, placeholder = "搜索歌曲、歌手或专辑")
    else CenterAlignedTopAppBar(title = { Text(title, maxLines = 1, overflow = TextOverflow.Ellipsis) }, navigationIcon = {
      IconButton(enabled = !busy, onClick = { stack.popSafely() }) { Icon(Icons.RoundedFilled.ArrowBack, "返回", Modifier.size(22.dp)) }
    }, actions = {
      IconButton(onClick = { metadata.setGroupGrid("music", layoutGroup, !grid) }) {
        Icon(if (grid) Icons.RoundedFilled.GridView else Icons.RoundedFilled.ViewList, if (grid) "切换列表" else "切换双列网格", Modifier.size(20.dp))
      }
      IconButton(enabled = !busy, onClick = { search = true }) { Icon(Icons.RoundedFilled.Search, "歌单内搜索", Modifier.size(20.dp)) }
      IconButton(enabled = !busy && !state.loading && store != null, onClick = { selection = selection.clear(); paused = false; scope.launch { store?.refresh() } }) { Icon(Icons.RoundedFilled.Refresh, "刷新", Modifier.size(20.dp)) }
    })
  }, snackbarHost = { SnackbarHost(snack) }) { padding ->
    Column(Modifier.fillMaxSize().padding(padding).then(if (search) Modifier.imePadding() else Modifier)) {
      val preparing = store == null && accessError == null
      val syncing = state.loading || state.more && state.error == null && !paused
      val count = if (collectionPage) state.loadedCollections else state.loadedSongs
      val unit = if (collectionPage) "项" else "首"
      val status = when {
        preparing -> "正在准备歌单…"
        syncing -> "已加载 $count $unit · 加载中"
        state.error != null -> "已加载 $count $unit · 加载中断"
        state.more && paused -> "已加载 $count $unit · 已暂停"
        state.complete -> "共 ${if (collectionPage) state.collections.size else state.songs.size} $unit"
        state.initialized -> "已加载 $count $unit"
        else -> "正在读取缓存…"
      }
      Text(status, Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 8.dp), textAlign = TextAlign.Center,
        style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
      if (syncing || preparing) LinearProgressIndicator(Modifier.fillMaxWidth().padding(horizontal = 16.dp))
      if (filter.isNotBlank()) Text("匹配 ${songs.size + collections.size} 项", Modifier.padding(horizontal = 16.dp, vertical = 4.dp), style = MaterialTheme.typography.bodySmall)
      if (busy) {
        LinearProgressIndicator(Modifier.fillMaxWidth())
        Row(Modifier.fillMaxWidth().padding(horizontal = 16.dp), verticalAlignment = Alignment.CenterVertically) {
          Text(actionProgress.ifBlank { "正在处理…" }, Modifier.weight(1f)); TextButton(onClick = vm::cancelAction) { Text("取消操作") }
        }
      }
      val emptyContent = state.initialized && !preparing && !syncing && !busy && !search && state.error == null && !state.more && state.songs.isEmpty() && state.collections.isEmpty()
      if (emptyContent) Box(Modifier.weight(1f).fillMaxWidth(), contentAlignment = Alignment.Center) { MusicEmptyState(section, title) }
      else LazyVerticalGrid(columns = GridCells.Fixed(if (displayGrid) 2 else 1), state = if (search) searchList else list,
        modifier = Modifier.weight(1f), contentPadding = PaddingValues(start = if (displayGrid) 16.dp else 0.dp, end = if (displayGrid) 16.dp else 0.dp, top = 12.dp, bottom = 32.dp),
        horizontalArrangement = Arrangement.spacedBy(12.dp), verticalArrangement = Arrangement.spacedBy(if (displayGrid) 14.dp else 0.dp)) {
        items(songs, key = { "song:" + it.key }) { song ->
          PlatformPlaylistSong(song, displayGrid, vm.favoriteKey(song,favoriteAccounts[song.platform]?.uid) in favorites, selection.isSelected(song.key), selecting, !busy,
            onClick = { if (selecting) toggle(song) else vm.play(song, songs) },
            onSelect = { if (!selection.isSelected(song.key)) toggle(song) }, onPlay = { vm.play(song, songs) },
            onFavorite = { vm.favorite(song) }, onDownload = { vm.download(song) })
        }
        items(collections, key = { "collection:" + it.kind + ":" + it.id }) { entry ->
          Column(Modifier.fillMaxWidth().clickable(enabled = !busy) { stack.add(PlatformContentScreen(platform, entry.kind, entry.title, entry.id)) }) {
            if (displayGrid) {
              MusicCover(entry.cover, Modifier.fillMaxWidth().aspectRatio(1f).clip(androidx.compose.foundation.shape.RoundedCornerShape(12.dp)))
              Text(entry.title, Modifier.padding(top = 6.dp), style = MaterialTheme.typography.bodyMedium, maxLines = 2, overflow = TextOverflow.Ellipsis)
              if (entry.subtitle.isNotBlank()) Text(entry.subtitle, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant, maxLines = 1)
            } else {
              ListItem(headlineContent = { Text(entry.title, maxLines = 2, overflow = TextOverflow.Ellipsis) }, supportingContent = { if (entry.subtitle.isNotBlank()) Text(entry.subtitle, maxLines = 2) },
                leadingContent = { MusicCover(entry.cover, Modifier.size(54.dp)) }, trailingContent = { Icon(Icons.RoundedFilled.ChevronRight, null, Modifier.size(20.dp)) })
              app.infinity.mpvz.ui.components.QuietListDivider()
            }
          }
        }
        state.error?.let { error -> item(key = "error", span = { GridItemSpan(maxLineSpan) }) {
          Column(Modifier.padding(20.dp)) { Text(error, color = MaterialTheme.colorScheme.error)
            TextButton(enabled = !busy, onClick = { if (accessError != null) accessAttempt++ else scope.launch { store?.retry() } }) { Text("重试") }
          }
        } }
        if (state.cacheNotice.isNotBlank()) item(key = "cache-notice", span = { GridItemSpan(maxLineSpan) }) { Text(state.cacheNotice, Modifier.padding(16.dp), style = MaterialTheme.typography.bodySmall) }
        if (search && query.isBlank()) item(key = "search-prompt", span = { GridItemSpan(maxLineSpan) }) { SearchEmptyState(false) }
        else if (state.initialized && !state.loading && state.error == null && songs.isEmpty() && collections.isEmpty() && !state.more) item(key = "empty", span = { GridItemSpan(maxLineSpan) }) {
          if (search) SearchEmptyState(true) else Text("平台暂无可显示内容", Modifier.padding(24.dp), color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
        if (state.more && state.error == null) item(key = "load-control", span = { GridItemSpan(maxLineSpan) }) {
          Box(Modifier.fillMaxWidth(), contentAlignment = Alignment.Center) {
            TextButton(enabled = !busy, onClick = { paused = !paused }) { Text(if (paused) "继续加载" else "暂停加载") }
          }
        }
        if (state.endNotice.isNotBlank()) item(key = "end", span = { GridItemSpan(maxLineSpan) }) { Text(state.endNotice, Modifier.padding(20.dp), style = MaterialTheme.typography.bodySmall) }
      }
    }
  }
}

@Composable private fun PlatformPlaylistSong(song: OnlineSong, grid: Boolean, favorite: Boolean, selected: Boolean, selecting: Boolean, enabled: Boolean,
  onClick: () -> Unit, onSelect: () -> Unit, onPlay: () -> Unit, onFavorite: () -> Unit, onDownload: () -> Unit) {
  var menu by remember { mutableStateOf(false) }; var info by remember { mutableStateOf(false) }
  Box {
    PlaylistSongItem(song.title, song.artist, song.duration.toLong(), grid, favorite, selected, enabled,
      onClick = onClick, onLongClick = { onSelect(); menu = true }, onFavorite = if (selecting) null else onFavorite,
      artwork = { MusicCover(song.cover, Modifier.fillMaxSize(), song.title) })
    DropdownMenu(expanded = menu, onDismissRequest = { menu = false }) {
      DropdownMenuItem(text = { Text("播放") }, enabled = enabled, onClick = { menu = false; onPlay() })
      DropdownMenuItem(text = { Text("下载") }, enabled = enabled, onClick = { menu = false; onDownload() })
      DropdownMenuItem(text = { Text(if (favorite) "取消收藏" else "收藏") }, enabled = enabled, onClick = { menu = false; onFavorite() })
      DropdownMenuItem(text = { Text("歌曲信息") }, onClick = { menu = false; info = true })
    }
  }
  if (info) PlaylistSongInformation(song.title, song.artist, song.album, song.duration.toLong(), song.key) { info = false }
}
