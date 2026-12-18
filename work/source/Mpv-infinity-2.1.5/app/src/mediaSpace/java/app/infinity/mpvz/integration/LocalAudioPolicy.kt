package app.infinity.mpvz.integration

import com.mediaspace.prototype.LocalAudioTrack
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
