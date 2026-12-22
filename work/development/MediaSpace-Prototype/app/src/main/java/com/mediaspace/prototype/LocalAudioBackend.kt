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
  val favoriteOrder:List<String> = emptyList(),
  val favoriteGroups:Map<String,List<String>> = emptyMap(),
){
  fun favoriteQueue(ids:List<String>,chosen:String):List<String> {
    val selectedGroup=favoriteGroups[chosen]
    return ids.distinctBy { favoriteGroups[it]?.lastOrNull() ?: it }.map {
      if(selectedGroup!=null && it in selectedGroup && chosen in ids) chosen else it
    }
  }

  fun filteredFavorites(query:String):List<LocalAudioTrack> {
    val rows=favoriteTracks()
    val terms=searchText(query).split(' ').filter { it.isNotBlank() }
    if(terms.isEmpty())return rows
    val byId=tracks.associateBy { it.id }
    return rows.filter { row ->
      val names=(favoriteGroups[row.id]?:listOf(row.id)).asSequence()
        .filter { it in favorites }.mapNotNull(byId::get)
        .joinToString(" ") { "${it.title} ${it.artist} ${it.album.orEmpty()} ${it.albumArtist}" }
      val index=searchText(names)
      terms.all { index.contains(it) }
    }
  }
  private fun searchText(text:String)=java.text.Normalizer.normalize(text,java.text.Normalizer.Form.NFKC)
    .lowercase(java.util.Locale.ROOT).trim()

  fun favoriteTracks():List<LocalAudioTrack> {
    val byId=tracks.associateBy{it.id}
    val seen=hashSetOf<String>()
    return (favoriteOrder+favorites).distinct().asSequence().filter{it in favorites}
      .mapNotNull(byId::get).mapNotNull { row ->
        val group=favoriteGroups[row.id]
        if(group==null) row else {
          // The oldest member keeps playback memory, the latest addition sets list position.
          val primary=group.lastOrNull { it in favorites && it in byId } ?: row.id
          if(!seen.add(primary))null else {
            val main=byId.getValue(primary)
            val peers=group.filter{it in favorites}.mapNotNull(byId::get)
            main.copy(artworkPath=main.artworkPath ?: peers.firstNotNullOfOrNull { it.artworkPath },
              durationMs=main.durationMs.takeIf { it>0 } ?: peers.firstOrNull { it.durationMs>0 }?.durationMs ?: 0L)
          }
        }
      }.distinctBy{if(it.id.startsWith("online:"))it.id else it.uri}.toList()
  }
}
data class BulkFavoriteResult(val added:Int,val skipped:Int)
interface LocalAudioBackend {
  suspend fun addFavoritesOrdered(ids:List<String>):BulkFavoriteResult = error("批量收藏暂不可用")
  suspend fun recoverArtwork(path:String):String?=null
  fun indexLocalAlbums()
  val state: StateFlow<LocalAudioSnapshot>
  val timeline: StateFlow<LocalAudioTimeline>
  val musicPlaylists:StateFlow<List<MusicPlaylistData>>
  fun createMusicPlaylist(name:String)
  fun importDocuments(uris: List<String>)
  fun play(id: String, queue: List<String>)
  fun playFrom(id:String,queue:List<String>,entry:String) = play(id,queue)
  fun togglePlayback()
  fun seek(fraction: Float)
  fun step(delta: Int)
  fun toggleFavorite(id: String)
  fun removeFavoriteRow(id:String) = setFavorite(id,false){}
  /** Frozen visible groups, validated again by the backend before one transaction. */
  fun removeFavoriteRows(groups:Map<String,List<String>>,onResult:(Boolean)->Unit = {})
  fun setFavorite(id:String,liked:Boolean,onResult:(Boolean)->Unit)
  fun setMode(mode: LocalAudioMode)
  fun moveQueueItem(from: Int, to: Int)
  fun removeQueueItems(ids: Set<String>)
  fun removeImportRecords(ids: Set<String>)
  fun removeHistory(ids: Set<String>)
  fun clearError()
}
