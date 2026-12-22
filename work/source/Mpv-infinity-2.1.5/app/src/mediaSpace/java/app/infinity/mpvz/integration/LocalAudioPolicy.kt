package app.infinity.mpvz.integration

import com.mediaspace.prototype.LocalAudioTrack
import app.infinity.mpvz.music.MusicFavoriteGroups
import app.infinity.mpvz.music.MusicTrackScope
import app.infinity.mpvz.music.OnlineSong
import java.security.MessageDigest

internal object LocalAudioPolicy {
  fun canAttachFullPlayer(initialized:Boolean,connected:Boolean,phase:String,currentId:String?,selectedId:String?,selectionPending:Boolean):Boolean =
    initialized&&connected&&!currentId.isNullOrBlank()&&phase in setOf("LOADING","READY","BACKGROUND")&&(!selectionPending||selectedId==currentId)
  fun playlistTrackIndex(tracks:Map<String,String>):Map<String,String> {
    val result=tracks.keys.associateWith{it}.toMutableMap()
    val ambiguous=mutableSetOf<String>()
    tracks.forEach{(id,uri)->listOf(uri,favoriteKey(id,uri)).forEach{alias->
      if(alias !in tracks&&alias !in ambiguous){
        val previous=result[alias]
        if(previous==null||previous==id)result[alias]=id else {result.remove(alias);ambiguous.add(alias)}
      }
    }}
    return result
  }
  fun loadTimeoutMillis(uri:String):Long=if(uri.startsWith("lxmusic://"))20_000L else 15_000L
  fun favoriteKey(id:String,uri:String):String=if(id.startsWith("online:"))id else if(uri.startsWith("file://"))runCatching{java.net.URI(uri).path}.getOrNull()?:uri else uri
  fun favoriteTrackIds(tracks:List<LocalAudioTrack>, keys:Set<String>):Set<String> =
    tracks.asSequence().filter{favoriteKey(it.id,it.uri) in keys}.map{it.id}.toSet()

  fun orderedFavoriteTrackIds(tracks:List<LocalAudioTrack>,keys:List<String>,scopes:Set<String>):List<String>{
    val aliases=tracks.filter{!it.id.startsWith("online:")||scopes.any(it.id::startsWith)}
      .groupBy{favoriteKey(it.id,it.uri)}
    return keys.flatMap{aliases[it].orEmpty().map{track->track.id}}.distinct()
  }

  /** The order has already been filtered by the active ownership scopes. */
  fun favoriteRows(tracks:List<LocalAudioTrack>,order:List<String>):Map<String,List<String>> {
    val byId=tracks.associateBy { it.id }
    return MusicFavoriteGroups.displayRows(order.mapNotNull { id ->
      if (!MusicTrackScope.songId(id)) return@mapNotNull null
      val track=byId[id] ?: return@mapNotNull null
      val parts=id.split(':',limit=5)
      id to OnlineSong(parts[1],parts[4],track.title,track.artist,track.album.orEmpty(),
        duration=(track.durationMs/1000).toInt())
    })
  }

  /** Every newly linked provider in an existing visible group shares the original group anchor. */
  fun favoriteGroupAnchors(tracks:List<LocalAudioTrack>,incoming:List<String>,existingOrder:List<String>):Map<String,String> {
    val groups=favoriteRows(tracks,(incoming+existingOrder).distinct())
    val pending=incoming.toSet()
    val rank=existingOrder.withIndex().associate{it.value to it.index}
    return buildMap {
      groups.values.forEach { members ->
        val anchor=members.filter{it in rank}.minByOrNull{rank.getValue(it)} ?: return@forEach
        members.filter{it in pending && it!=anchor}.forEach{put(it,anchor)}
      }
    }
  }

  fun publicMusicUri(path:String):String? {
    if(path.startsWith("/storage/emulated/")||path.startsWith("/sdcard/")||path.startsWith("/storage/")&&
      path.substringAfter("/storage/").substringBefore("/").matches(Regex("[A-Fa-f0-9]{4}-[A-Fa-f0-9]{4}"))){
      if(path.split('/').any{it==".."||it.startsWith(".")}||"/Android/data/" in path)return null
      return java.io.File(path).toURI().toString().replaceFirst("file:/","file:///")
    }
    return runCatching{java.net.URI(path)}.getOrNull()?.takeIf{
      it.scheme=="content"&&it.authority in setOf("media","com.android.providers.media.documents")
    }?.toString()
  }
  fun favoriteOnlyId(path:String)="local:favorite:"+identity(path).substringAfterLast(':')
  fun identity(sourceUri:String)="local:saf:"+MessageDigest.getInstance("SHA-256")
    .digest(sourceUri.toByteArray(Charsets.UTF_8)).joinToString(""){"%02x".format(it)}

  /** Removing a queue entry never implies removing a library entry or its physical file. */
  fun remove(queue:List<String>,current:String?,removed:Set<String>):Pair<List<String>,String?> {
    val remaining=queue.filterNot{it in removed}
    if(remaining.isEmpty())return remaining to null
    if(current in remaining)return remaining to current
    val next=queue.drop((queue.indexOf(current)+1).coerceAtLeast(0)).firstOrNull{it in remaining}?:remaining.last()
    return remaining to next
  }
}
