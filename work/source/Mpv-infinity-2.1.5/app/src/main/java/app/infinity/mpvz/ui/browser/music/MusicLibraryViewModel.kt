/*
 * SPDX-License-Identifier: AGPL-3.0-or-later
 */

package app.infinity.mpvz.ui.browser.music

import android.content.Context
import android.content.Intent
import android.net.Uri
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import app.infinity.mpvz.database.entities.PlaylistEntity
import app.infinity.mpvz.database.repository.PlaylistRepository
import app.infinity.mpvz.ui.player.PlaybackItem
import app.infinity.mpvz.ui.player.PreparedPlaybackLaunchStore
import app.infinity.mpvz.ui.player.PlayerActivity
import app.infinity.mpvz.utils.history.RecentlyPlayedOps
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.collect
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch
import org.koin.core.component.KoinComponent
import org.koin.core.component.inject

import app.infinity.mpvz.utils.media.MediaLibraryEvents
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.Job
import kotlinx.coroutines.CancellationException

class MusicLibraryViewModel : ViewModel(), KoinComponent {

  private val context: Context by inject()
  private val playlistRepository: PlaylistRepository by inject()
  private val browserPreferences: app.infinity.mpvz.preferences.BrowserPreferences by inject()
  private val foldersPreferences: app.infinity.mpvz.preferences.FoldersPreferences by inject()
  private val recentRepository: app.infinity.mpvz.domain.recentlyplayed.repository.RecentlyPlayedRepository by inject()
  private var refreshJob: Job? = null

  val favoritePaths = playlistRepository.observeAudioFavoritePaths()
    .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), emptyList())
  val recentMusicHistory = RecentlyPlayedOps.observeRecentlyPlayed(limit = 1000)
    .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), emptyList())

  suspend fun removeFromCollection(items: List<MusicSong>, favorites: Boolean): Pair<Int, Int> {
    for (song in items) {
      if (favorites) {
        if (playlistRepository.isFavorite(song.path, isAudio = true))
          playlistRepository.toggleFavorite(song.path, song.title, isAudio = true)
      } else {
        recentRepository.deleteByFilePath(song.path)
        recentRepository.deleteByFilePath(song.uri.toString())
        recentRepository.deleteByFilePath(android.net.Uri.fromFile(java.io.File(song.path)).toString())
      }
    }
    return items.size to 0
  }

  private val pendingFavoriteUpdates = mutableSetOf<String>()
  fun toggleFavorite(song: MusicSong) {
    if (!pendingFavoriteUpdates.add(song.path)) return
    viewModelScope.launch {
      try {
        val added = playlistRepository.toggleFavorite(song.path, song.title, isAudio = true)
        android.widget.Toast.makeText(context, if (added) "已加入我喜欢" else "已取消收藏", android.widget.Toast.LENGTH_SHORT).show()
      } catch (e: CancellationException) {
        throw e
      } catch (e: Exception) {
        android.widget.Toast.makeText(context, "收藏更新失败，请重试", android.widget.Toast.LENGTH_SHORT).show()
      } finally {
        pendingFavoriteUpdates.remove(song.path)
      }
    }
  }

  // Keep the scan result so duration and folder filters can update without another storage scan.
  private val _allSongs = MutableStateFlow<List<MusicSong>>(emptyList())

  private val _songs = MutableStateFlow<List<MusicSong>>(emptyList())
  val playlists: StateFlow<List<PlaylistEntity>> =
    playlistRepository.observeAllPlaylists(isAudio = true)
      .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), emptyList())

  val sortField: StateFlow<MusicSortField> = browserPreferences.musicSortField.stateIn(viewModelScope)
  val sortOrder: StateFlow<MusicSortOrder> = browserPreferences.musicSortOrder.stateIn(viewModelScope)

  init {
    viewModelScope.launch {
      playlistRepository.getOrCreateFavoritesPlaylist(isAudio = true)
      app.infinity.mpvz.music.MusicUserActions.repairOldFavorites(context)
    }
    viewModelScope.launch {
      combine(
        browserPreferences.minimumAudioDurationSeconds.changes(),
        foldersPreferences.blacklistedAudioFolders.changes()
      ) { minimumSeconds, blacklist ->
        Pair(minimumSeconds, blacklist)
      }
        .distinctUntilChanged()
        .collect { (minimumSeconds, blacklist) -> applyFilters(minimumSeconds, blacklist) }
    }
    viewModelScope.launch {
      MediaLibraryEvents.changes.collectLatest {
        scanLibrary(context)
      }
    }
    scanLibrary(context)
  }

  val filteredSongs: StateFlow<List<MusicSong>> = combine(
    _songs, sortField, sortOrder, app.infinity.mpvz.music.OnlineMusic.get(context).songs
  ) { songList, field, order, onlineSongs ->
    val online = onlineSongs.map { song ->
      val keyBytes = java.security.MessageDigest.getInstance("SHA-256").digest(song.key.toByteArray())
      MusicSong(id = java.nio.ByteBuffer.wrap(keyBytes).long or Long.MIN_VALUE, title = song.title,
        artist = song.artist, album = song.album, albumId = -1, durationMs = song.duration * 1000L,
        path = song.identity, uri = Uri.parse(song.identity), dateAdded = 0,
        albumArtUri = song.cover.takeIf { it.startsWith("http") }?.let(Uri::parse))
    }
    val result = songList + online
    val sorted = when (field) {
      MusicSortField.TITLE -> result.sortedBy { it.title.lowercase() }
      MusicSortField.ARTIST -> result.sortedBy { it.artist.lowercase() }
      MusicSortField.ALBUM -> result.sortedBy { it.album.lowercase() }
      MusicSortField.DURATION -> result.sortedBy { it.durationMs }
      MusicSortField.DATE_ADDED -> result.sortedBy { it.dateAdded }
      MusicSortField.TRACK_COUNT, MusicSortField.YEAR -> result.sortedBy { it.year }
    }
    if (order == MusicSortOrder.DESCENDING) sorted.reversed() else sorted
  }.stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), emptyList())

  suspend fun refreshLibrary(context: Context) {
    try {
      _allSongs.value = MusicLibraryScanner.scanSongs(context.applicationContext)
      applyFilters(
        browserPreferences.minimumAudioDurationSeconds.get(),
        foldersPreferences.blacklistedAudioFolders.get()
      )
    } catch (e: CancellationException) {
      throw e
    } catch (e: Exception) {
      e.printStackTrace()
    }
  }

  /**
   * Minimum duration is a lower bound only. There is intentionally no upper bound: if the user
   * selects 30 seconds, every 30s, 3min, 30min, or multi-hour audio file remains in the library.
   * Also filters out songs whose path starts with any blacklisted audio folder path.
   */
  private fun applyFilters(minimumSeconds: Int, blacklist: Set<String>) {
    val minimumMs = minimumSeconds.coerceAtLeast(0).toLong() * 1000L
    val visibleSongs = _allSongs.value.filter { song ->
      val meetsDuration = (minimumMs == 0L || song.durationMs >= minimumMs)
      val isNotBlacklisted = blacklist.none { folderPath ->
        song.path.equals(folderPath, ignoreCase = true) ||
          song.path.startsWith(if (folderPath.endsWith("/")) folderPath else "$folderPath/", ignoreCase = true)
      }
      meetsDuration && isNotBlacklisted
    }

    _songs.value = visibleSongs
  }

  fun scanLibrary(context: Context? = null) {
    refreshJob?.cancel()
    refreshJob = viewModelScope.launch {
      refreshLibrary((context ?: this@MusicLibraryViewModel.context).applicationContext)
    }
  }

  override fun onCleared() {
    refreshJob?.cancel()
    refreshJob = null
    super.onCleared()
  }

  fun playSong(context: Context, song: MusicSong, songList: List<MusicSong> = _songs.value) {
    if (songList.isEmpty()) return
    val index = songList.indexOfFirst { it.id == song.id }.coerceAtLeast(0)

    val queueItems = songList.map { item ->
      PlaybackItem.fromUri(
        uri = item.uri.toString(),
        title = item.title,
        artist = item.artist,
        mimeType = "audio/*",
        artworkUri = item.albumArtUri?.toString(),
      )
    }
    val launchToken = PreparedPlaybackLaunchStore.stage(
      items = queueItems,
      currentIndex = index,
      isExplicitQueue = true,
    )

    val intent = Intent(Intent.ACTION_VIEW, song.uri).apply {
      setClass(context, PlayerActivity::class.java)
      addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
      putExtra("internal_launch", true)
      putExtra(PlayerActivity.EXTRA_PREPARED_PLAYBACK_QUEUE, true)
      putExtra(PlayerActivity.EXTRA_PREPARED_PLAYBACK_TOKEN, launchToken)
      putExtra("playlist_index", index)
      putExtra("launch_source", "music_library")
      putExtra("media_library_audio", true)
      putExtra("is_audio", true)
      putExtra("title", song.title)
    }
    context.startActivity(intent)
  }

}
