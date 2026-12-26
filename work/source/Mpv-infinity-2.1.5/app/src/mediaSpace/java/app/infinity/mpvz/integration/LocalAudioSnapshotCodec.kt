package app.infinity.mpvz.integration

import app.infinity.mpvz.music.MusicIdentity
import app.infinity.mpvz.music.MusicTrackScope
import com.mediaspace.prototype.LocalAudioSnapshot
import com.mediaspace.prototype.LocalAudioMode
import com.mediaspace.prototype.LocalAudioTimeline
import com.mediaspace.prototype.LocalAudioTrack
import org.json.JSONArray
import org.json.JSONObject
import java.security.MessageDigest

/** Project the legacy snapshot without editing the original preferences or downloaded files. */
internal fun restoreAudioQueue(
  saved: LocalAudioSnapshot, timeline: LocalAudioTimeline,
): Pair<LocalAudioSnapshot, LocalAudioTimeline> {
  val tracks = saved.tracks.filter { MusicTrackScope.validTrack(it.id, it.uri) }.map { track ->
    MusicIdentity.stable(track.uri)?.let { track.copy(uri = it) } ?: track
  }
  val valid = tracks.mapTo(hashSetOf()) { it.id }
  val queue = saved.queue.filter(valid::contains)
  val reset = saved.currentId != null && saved.currentId !in valid
  val current = if (reset) queue.firstOrNull() else saved.currentId
  return saved.copy(
    tracks = tracks, queue = queue, currentId = current, playing = false,
    imports = saved.imports.filter(valid::contains), history = saved.history.filter(valid::contains),
  ) to if (reset) LocalAudioTimeline() else timeline
}

/** Decode only complete, supported snapshots before allowing the persistence consumer to write. */
internal fun decodeLocalAudioSnapshot(json:JSONObject):Pair<LocalAudioSnapshot,LocalAudioTimeline> {
  json.validateSnapshotSchema()
  val seen=mutableSetOf<String>()
  val tracks=json.snapshotArray("tracks")?.let { rows -> List(rows.length()) { i ->
    val row=rows.getJSONObject(i)
    val id=row.snapshotString("id",true)!!
    require(id.isNotBlank()&&seen.add(id)) { "Invalid track id" }
    val uri=row.snapshotString("uri",true)!!
    val title=row.snapshotString("title",true)!!
    LocalAudioTrack(id,uri,title,row.snapshotString("artist").orEmpty(),row.snapshotNumber("duration")?:0L,
      row.snapshotString("artwork")?.takeIf{it.isNotBlank()},album=row.snapshotString("album"),
      albumArtist=row.snapshotString("albumArtist").orEmpty())
  } }.orEmpty()
  val mode=json.snapshotString("mode")?.let{LocalAudioMode.valueOf(it)} ?: LocalAudioMode.SEQUENCE
  return restoreAudioQueue(
    LocalAudioSnapshot(tracks=tracks,imports=json.snapshotStrings("imports"),history=json.snapshotStrings("history"),
      queue=json.snapshotStrings("queue"),currentId=json.snapshotString("current")?.takeIf{it.isNotBlank()},mode=mode),
    LocalAudioTimeline(json.snapshotNumber("position")?:0L,json.snapshotNumber("duration")?:0L),
  )
}

/** The durable catalog schema is unchanged; live UI-only state must not cause a disk write. */
internal fun samePersistentAudioState(previous:LocalAudioSnapshot,current:LocalAudioSnapshot):Boolean =
  previous.tracks==current.tracks && previous.imports==current.imports && previous.history==current.history &&
    previous.queue==current.queue && previous.currentId==current.currentId && previous.mode==current.mode

/** Exact state_v2 bytes bind progress even if an older application subsequently rewrites the catalog. */
internal fun audioSnapshotRevision(generation:String,encoded:String):String = generation+":"+
  MessageDigest.getInstance("SHA-256").digest(encoded.toByteArray(Charsets.UTF_8)).joinToString(""){"%02x".format(it)}

internal data class LocalAudioProgressCheckpoint(
  val revision:String,val currentId:String,val timeline:LocalAudioTimeline,
)

/** A progress-only write is usable only for the exact committed catalog and song. */
internal fun restoreAudioProgress(
  saved:Pair<LocalAudioSnapshot,LocalAudioTimeline>,revision:String?,checkpoint:LocalAudioProgressCheckpoint?,
):Pair<LocalAudioSnapshot,LocalAudioTimeline> {
  val timeline=checkpoint?.timeline
  return if(!revision.isNullOrBlank() && saved.first.currentId!=null && checkpoint?.revision==revision &&
    checkpoint.currentId==saved.first.currentId && timeline!=null && timeline.positionMs>=0L && timeline.durationMs>=0L)
    saved.first to timeline else saved
}

/** Confined to the persistence consumer. Position ticks reuse the unchanged catalog JSON. */
internal class LocalAudioSnapshotCodec {
  private var encodedTracks=emptyList<LocalAudioTrack>()
  private var catalog="[]"
  fun encode(s:LocalAudioSnapshot,t:LocalAudioTimeline):String {
    if(s.tracks!=encodedTracks){
      catalog=JSONArray(s.tracks.map{track->JSONObject().put("id",track.id).put("uri",track.uri)
        .put("title",track.title).put("artist",track.artist).put("duration",track.durationMs).put("artwork",track.artworkPath?:"")
        .put("album",track.album).put("albumArtist",track.albumArtist.takeIf{it.isNotEmpty()})}).toString()
      encodedTracks=s.tracks
    }
    val metadata=JSONObject().put("schema",1).put("imports",JSONArray(s.imports)).put("history",JSONArray(s.history))
      .put("queue",JSONArray(s.queue)).put("current",s.currentId?:"")
      .put("position",t.positionMs).put("duration",t.durationMs).put("mode",s.mode.name).toString()
    return metadata.dropLast(1)+",\"tracks\":"+catalog+"}"
  }
}

