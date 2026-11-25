package com.mediaspace.prototype

import kotlinx.coroutines.flow.StateFlow

/** Business identities and file access references are separate from all demo array indices. */
data class LocalAudioTrack(val id: String, val uri: String, val title: String, val artist: String,
  val durationMs: Long, val artworkPath: String? = null, val album: String? = null,
  val albumArtist: String = "")
enum class LocalAudioMode { SEQUENCE, SINGLE, SHUFFLE, REPEAT_ALL }
data class LocalAudioTimeline(val positionMs: Long = 0, val durationMs: Long = 0)
data class MusicPlaylistData(val id:Int,val name:String,val trackIds:List<String>,val count:Int)
data class LocalAudioSnapshot(
  val tracks: List<LocalAudioTrack> = emptyList(), val favorites: Set<String> = emptySet(),
  val imports: List<String> = emptyList(), val history: List<String> = emptyList(),
  val queue: List<String> = emptyList(), val currentId: String? = null,
  val playing: Boolean = false, val mode: LocalAudioMode = LocalAudioMode.SEQUENCE,
  val importing: Boolean = false, val error: String? = null,
  val indexingAlbums: Boolean = false,
)
interface LocalAudioBackend {
  suspend fun recoverArtwork(path:String):String?=null
  fun indexLocalAlbums()
  val state: StateFlow<LocalAudioSnapshot>
  val timeline: StateFlow<LocalAudioTimeline>
  val musicPlaylists:StateFlow<List<MusicPlaylistData>>
  fun createMusicPlaylist(name:String)
  fun importDocuments(uris: List<String>)
  fun play(id: String, queue: List<String>)
  fun togglePlayback()
  fun seek(fraction: Float)
  fun step(delta: Int)
  fun toggleFavorite(id: String)
  fun setMode(mode: LocalAudioMode)
  fun moveQueueItem(from: Int, to: Int)
  fun removeQueueItems(ids: Set<String>)
  fun removeImportRecords(ids: Set<String>)
  fun removeHistory(ids: Set<String>)
  fun clearError()
}
