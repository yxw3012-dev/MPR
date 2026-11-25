/* SPDX-License-Identifier: AGPL-3.0-or-later */
package app.infinity.mpvz.ui.browser.music

import android.app.Application
import android.content.Intent
import android.net.Uri
import android.provider.OpenableColumns
import android.widget.Toast
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.unit.dp
import androidx.compose.ui.platform.LocalContext
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import androidx.lifecycle.viewmodel.compose.viewModel
import app.infinity.mpvz.database.entities.PlaylistItemEntity
import app.infinity.mpvz.database.repository.PlaylistRepository
import app.infinity.mpvz.music.*
import app.infinity.mpvz.ui.library.*
import app.infinity.mpvz.ui.components.MusicSearchResultRow
import app.infinity.mpvz.ui.components.PlaylistSongItem
import app.infinity.mpvz.ui.components.PlaylistSongInformation
import app.infinity.mpvz.ui.icons.Icon
import app.infinity.mpvz.ui.icons.Icons
import app.infinity.mpvz.ui.utils.LocalBackStack
import app.infinity.mpvz.utils.storage.PrivateDocumentCopy
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.*
import org.json.JSONArray
import org.json.JSONObject
import org.koin.compose.koinInject
import java.io.File
import java.util.UUID

private fun referenceId(path: String): Long = java.nio.ByteBuffer.wrap(java.security.MessageDigest.getInstance("SHA-256").digest(path.toByteArray())).long or Long.MIN_VALUE

/** Persisted SAF references; copy only when a provider cannot grant lasting read access. */
class LocalMusicReferences(application: Application) : AndroidViewModel(application) {
  private val app = getApplication<Application>()
  private val prefs = app.getSharedPreferences("local_music_references_v8", 0)
  val revision = MutableStateFlow(0)
  val busy = MutableStateFlow(false)
  val message = MutableStateFlow<String?>(null)
  private var operation: Job? = null
  fun cancel() { operation?.cancel() }
  private fun rows(): List<JSONObject> = runCatching { val a = JSONArray(prefs.getString("items", "[]")); List(a.length()) { a.getJSONObject(it) } }.getOrDefault(emptyList())
  fun songs(): List<MusicSong> = rows().map { row ->
    val uri = Uri.parse(row.getString("uri")); val path = if (uri.scheme == "file") uri.path.orEmpty() else uri.toString()
    MusicSong(id = referenceId(path), title = row.getString("name"), artist = "", album = "", albumId = -1,
      durationMs = 0, path = path, uri = uri, dateAdded = row.optLong("time"))
  }
  fun hidden() = prefs.getStringSet("hidden", emptySet()).orEmpty().toSet()
  fun hide(paths: Set<String>) { prefs.edit().putStringSet("hidden", hidden() + paths).apply(); revision.value++ }
  fun add(uris: List<Uri>) {
    if (busy.value || uris.isEmpty()) return
    busy.value = true
    operation = viewModelScope.launch(Dispatchers.IO) {
      val rows = rows().toMutableList(); var failures = 0
      try {
      for (uri in uris) {
        try {
          ensureActive()
          val existing = rows.firstOrNull { it.optString("source") == uri.toString() || it.optString("uri") == uri.toString() }
          if (existing != null) {
            val old = Uri.parse(existing.getString("uri")); val path = if (old.scheme == "file") old.path.orEmpty() else old.toString()
            prefs.edit().putStringSet("hidden", hidden() - path).apply(); continue
          }
          var name = "歌曲"
          app.contentResolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)?.use { if (it.moveToFirst()) name = it.getString(0) ?: name }
          val persistent = runCatching { app.contentResolver.takePersistableUriPermission(uri, Intent.FLAG_GRANT_READ_URI_PERMISSION) }.isSuccess
          val stable = if (persistent) uri else {
            val dir = File(app.filesDir, "local_music_v8").apply { mkdirs() }
            val target = File(dir, UUID.randomUUID().toString() + "." + name.substringAfterLast('.', "audio").take(12))
            try { requireNotNull(app.contentResolver.openInputStream(uri)).use { input -> PrivateDocumentCopy.copy(input, target, null, { ensureActive() }) {} } }
            catch (e: Exception) { target.delete(); throw e }
            Uri.fromFile(target)
          }
          if (rows.none { it.optString("uri") == stable.toString() }) rows.add(JSONObject().put("uri", stable.toString()).put("source", uri.toString()).put("name", name).put("time", System.currentTimeMillis() / 1000))
          prefs.edit().putString("items", JSONArray(rows).toString()).apply()
          val path = if (stable.scheme == "file") stable.path.orEmpty() else stable.toString()
          prefs.edit().putStringSet("hidden", hidden() - path).apply()
        } catch (e: CancellationException) { throw e }
        catch (_: Exception) { failures++ }
      }
      message.value = "已添加 ${uris.size - failures} 首歌曲" + if (failures > 0) "，$failures 首失败" else ""
      } catch (e: CancellationException) { message.value = "添加已取消，已完成的歌曲保留"; throw e }
      finally { revision.update { it + 1 }; busy.value = false }
    }
  }
}

@Composable fun MusicHomeBrowser(vm: MusicLibraryViewModel) {
  val context = LocalContext.current; val stack = LocalBackStack.current; val scope = rememberCoroutineScope()
  val store = remember { LibraryMetadata.get(context) }; val revision by store.revision.collectAsState()
  val local: LocalMusicReferences = viewModel(); val localRevision by local.revision.collectAsState(); val importing by local.busy.collectAsState()
  val online: OnlineMusicViewModel = viewModel(key = "online-music-search")
  val repo: PlaylistRepository = koinInject()
  val allSongs by vm.filteredSongs.collectAsState(); val favorites by vm.favoritePaths.collectAsState(); val recent by vm.recentMusicHistory.collectAsState()
  val playlists by vm.playlists.collectAsState(); val localMessage by local.message.collectAsState(); val onlineMessage by online.message.collectAsState()
  val onlineMode by online.online.collectAsState(); val platform by online.platform.collectAsState()
  var platformTab by rememberSaveable { mutableStateOf(false) }
  var accountPlatform by rememberSaveable { mutableStateOf("wy") }
  var homeRequest by remember { mutableIntStateOf(0) }
  val songsScroll = rememberLazyListState()
  val playlistsScroll = rememberLazyListState()
  val platformsScroll = rememberLazyListState()
  var localFolder by remember { mutableStateOf<String?>(null) }
  var information by remember { mutableStateOf<MusicSong?>(null) }
  var query by remember { mutableStateOf("") }; var searching by remember { mutableStateOf(false) }
  val swipeRouter = app.infinity.mpvz.ui.browser.LocalMusicSwipeRouter.current
  val onTabSwipe by rememberUpdatedState<(Boolean) -> Unit>({ forward ->
    if (!searching && platformTab != forward) { platformTab = forward; homeRequest++ }
  })
  DisposableEffect(swipeRouter) {
    swipeRouter?.changeTab = { onTabSwipe(it) }
    onDispose { swipeRouter?.changeTab = null }
  }
  var searchRequest by remember { mutableIntStateOf(0) }
  var requestedQuery by remember { mutableStateOf("") }
  var references by remember { mutableStateOf(emptyMap<Int, List<PlaylistItemEntity>>()) }
  LaunchedEffect(playlists) {
    if (playlists.isEmpty()) references = emptyMap()
    else combine(playlists.map { repo.observePlaylistItems(it.id) }) { rows -> playlists.mapIndexed { index, playlist -> playlist.id to rows[index] }.toMap() }.collect { references = it }
  }
  LaunchedEffect(localMessage, onlineMessage) {
    (localMessage ?: onlineMessage)?.let { Toast.makeText(context, it, Toast.LENGTH_LONG).show(); local.message.value = null; online.message.value = null }
  }
  LaunchedEffect(query, searching, onlineMode, platform) {
    online.cancelSearch()
    if (searching && onlineMode) { online.searchPending.value = query.isNotBlank(); delay(400); online.search(query) }
  }
  fun identity(path: String) = if (path.startsWith("file://")) Uri.parse(path).path ?: path else path
  val songs = remember(allSongs, localRevision, references) {
    val known = (allSongs + local.songs()).distinctBy { identity(it.path) }.toMutableList()
    val paths = known.map { identity(it.path) }.toSet()
    references.values.flatten().filter { identity(it.filePath) !in paths }.distinctBy { identity(it.filePath) }.forEach { ref ->
      val path = identity(ref.filePath)
      known.add(MusicSong(id = referenceId(path), title = ref.fileName, artist = "", album = "", albumId = -1, durationMs = 0,
        path = path, uri = if (path.startsWith("/")) Uri.fromFile(File(path)) else Uri.parse(path), dateAdded = 0))
    }
    known
  }
  val songMap = remember(songs) { songs.associateBy { identity(it.path) } }
  val customPlaylists = playlists.filterNot(repo::isProtectedPlaylist)
  val hidden = remember(localRevision) { local.hidden() }
  val localSongs = songs.filter { !it.path.startsWith("lxmusic:") && (it.uri.scheme == "file" || it.uri.scheme == "content") && identity(it.path) !in hidden }
  val localSearchIds = remember(localSongs) { localSongs.map { identity(it.path) }.toSet() }
  val assigned = customPlaylists.flatMap { references[it.id].orEmpty() }.map { identity(it.filePath) }.toSet()
  fun files(folder: String?): List<LibraryFile> {
    val selected = when (folder) {
      ":recent" -> recent.sortedByDescending { it.timestamp }.mapNotNull { songMap[identity(it.filePath)] }.distinctBy { identity(it.path) }
      ":favorite" -> favorites.mapNotNull { songMap[identity(it)] }.distinctBy { identity(it.path) }
      ":local" -> localSongs
      null, ":unclassified" -> localSongs.filter { identity(it.path) !in assigned }
      else -> references[folder.toIntOrNull()].orEmpty().sortedBy { it.position }.mapNotNull { songMap[identity(it.filePath)] }.distinctBy { identity(it.path) }
    }
    return selected.map { LibraryFile(identity(it.path), it.title, if (searching) listOf(it.artist, it.album).filter { text -> text.isNotBlank() }.joinToString(" · ") else it.artist, artwork = it.albumArtUri, kind = "music", exportable = it.uri.scheme in listOf("file", "content")) }
  }
  val exporter = rememberLibraryExporter()
  val picker = rememberLauncherForActivityResult(ActivityResultContracts.OpenMultipleDocuments(), local::add)
  fun perform(block: suspend () -> Unit) { scope.launch { try { block() } catch (e: CancellationException) { throw e } catch (_: Exception) { Toast.makeText(context, "操作失败，请重试", Toast.LENGTH_LONG).show() } } }
  val session by app.infinity.mpvz.ui.player.PlaybackSession.state.collectAsState()
  LibraryBrowser(module = "music", title = "音乐", addLabel = "添加本地歌曲", playlist = true, canMoveToRoot = false, busy = importing, onCancel = local::cancel,
    folders = listOf(LibraryFolder(":recent", "最近听过", fixed = true, kind = "recent", reorderable = false, orderHint = "最近听过按播放时间排列，暂不支持拖动排序"),
      LibraryFolder(":favorite", "我喜欢", fixed = true, kind = "favorite", reorderable = false, orderHint = "我喜欢汇总应用收藏，暂不支持拖动排序"),
      LibraryFolder(":local", "本地音乐", fixed = true, kind = "local"),
      LibraryFolder(":unclassified", "未分类歌曲", fixed = true, kind = "local")) + customPlaylists.map { LibraryFolder(it.id.toString(), it.name) },
    filesForFolder = ::files,
    allFilesForSearch = songs.filter { identity(it.path) !in hidden }.map { LibraryFile(identity(it.path), it.title, listOf(it.artist, it.album).filter { text -> text.isNotBlank() }.joinToString(" · "), artwork = it.albumArtUri, kind = "music", exportable = it.uri.scheme in listOf("file", "content")) },
    onOpen = { id, ids -> songMap[id]?.let { song ->
      val queue = ids.mapNotNull(songMap::get).map { it.copy(title = store.name("music", identity(it.path), it.title)) }
      vm.playSong(context, song.copy(title = store.name("music", id, song.title)), queue)
    } },
    onImport = { if (platformTab || searching && onlineMode) Toast.makeText(context, "平台不可添加，请切换到本地音乐", Toast.LENGTH_LONG).show() else picker.launch(arrayOf("audio/*")) },
    onSettings = { stack.add(app.infinity.mpvz.ui.preferences.PreferencesScreen) },
    onSaveFolder = { id, name -> perform {
      require(!name.equals(PlaylistRepository.FAVORITES_PLAYLIST_NAME, true) && name !in listOf("最近听过", "我喜欢", "本地"))
      if (id == null) repo.createPlaylist(name, isAudio = true) else customPlaylists.firstOrNull { it.id.toString() == id }?.let { repo.updatePlaylist(it.copy(name = name)) }
    } },
    onDeleteFolder = { id -> customPlaylists.firstOrNull { it.id.toString() == id }?.let { perform { repo.deletePlaylist(it) } } },
    onMove = { ids, folder -> folder?.toIntOrNull()?.let { playlistId -> perform {
      val existing = repo.getPlaylistItems(playlistId).map { identity(it.filePath) }.toSet()
      repo.addItemsToPlaylist(playlistId, ids.filterNot { it in existing }.mapNotNull { songMap[it] }.map { it.path to it.title })
    } } },
    onExport = { ids -> exporter(ids.mapNotNull(songMap::get).map { song ->
      val name = if (song.uri.scheme == "file") File(song.path).name else runCatching { context.contentResolver.query(song.uri, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)?.use { if (it.moveToFirst()) it.getString(0) else null } }.getOrNull() ?: song.title
      LibraryExport(song.uri, name, "audio/*")
    }) },
    onDelete = { ids, folder -> perform {
      when(folder) {
        ":recent", ":favorite" -> vm.removeFromCollection(ids.mapNotNull(songMap::get), folder == ":favorite")
        null, ":local", ":unclassified" -> local.hide(ids)
        else -> repo.removeItemsFromPlaylist(references[folder.toIntOrNull()].orEmpty().filter { identity(it.filePath) in ids })
      }
    } },
    onFolderChange = { localFolder = it },
    onRefresh = { scope.launch { vm.refreshLibrary(context) } },
    onFileInfo = { file -> information = songMap[file.id] },
    searchFileFilter = { it.id in localSearchIds },
    searchRequest = searchRequest, externalQuery = requestedQuery,
    onSearchChange = { text, active -> query = text; searching = active },
    homeRequest = homeRequest,
    onSearchEnter = { if (platformTab) { online.platform.value = accountPlatform; online.online.value = true } },
    homeContent = { actions -> MusicSongsHome(customPlaylists.map { LibraryFolder(it.id.toString(), it.name) },
      filesForFolder = ::files, actions = actions, busy = importing, state = songsScroll, playlistState = playlistsScroll) },
    emptyContent = { folder -> app.infinity.mpvz.music.MusicEmptyState(folder ?: ":local", "歌曲") },
    topContent = { MusicHomeTabs(platformTab) { selected -> platformTab = selected; homeRequest++ } },
    searchOptions = { MusicSearchOptions(online) {} },
    customContent = if (platformTab) ({ MusicPlatformsContent(accountPlatform,
      onPlatformChange = { accountPlatform = it }, state = platformsScroll) }) else null,
    onlineResults = if (onlineMode) ({ OnlineSearchContent(online, query) { text -> requestedQuery = text; searchRequest++ } }) else null,
    itemContent = { file, grid, selected, selecting, click, longClick ->
      val song = songMap[file.id]
      if (song != null) {
        val favorite = favorites.any { identity(it) == file.id }
        if (localFolder != null) PlaylistSongItem(file.name, song.artist, song.durationMs / 1000, grid, favorite, selected, !importing,
          click, longClick, onFavorite = if (selecting) null else ({ vm.toggleFavorite(song) }), interactive = false,
          artwork = { LocalAlbumArtImage(song.albumArtUri, file.name, androidx.compose.ui.Modifier.fillMaxSize()) })
        else if (searching) MusicSearchResultRow(file.name,
          listOf(song.artist, song.album).filter { it.isNotBlank() }.joinToString(" · "), favorite,
          onFavorite = if (selecting) null else ({ vm.toggleFavorite(song) }), onClick = click, onLongClick = longClick,
          onMore = longClick, artwork = { LocalAlbumArtImage(song.albumArtUri, file.name, androidx.compose.ui.Modifier.fillMaxSize()) },
          interactive = false, selected = selected, enabled = !importing, showMore = !selecting)
        else if (grid) Column {
          LibraryFileCard(file, true, selected, !importing, click, interactive = false)
          if (!selecting) IconButton(onClick = { vm.toggleFavorite(song) }) { Icon(if (favorite) Icons.RoundedFilled.Favorite else Icons.RoundedFilled.FavoriteBorder,
            if (favorite) "取消收藏" else "收藏", tint = if (favorite) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.onSurfaceVariant) }
        }
        else SharedMusicTrackListItem(title = file.name, subtitle = song.artist, albumArtUri = song.albumArtUri,
          isSelected = selected, isPlaying = session.currentItem?.originalUri == song.uri.toString(),
          isFavorite = favorite, onFavoriteClick = if (selecting) null else ({ vm.toggleFavorite(song) }), onClick = click, interactive = false)
      }
    })
  information?.let { song -> PlaylistSongInformation(song.title, song.artist, song.album, song.durationMs / 1000, song.path) { information = null } }
}
