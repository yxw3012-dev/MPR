package app.infinity.mpvz.integration

import app.infinity.mpvz.music.MusicIdentity
import app.infinity.mpvz.music.MusicTrackScope
import com.mediaspace.prototype.LocalAudioSnapshot
import com.mediaspace.prototype.LocalAudioTimeline
import com.mediaspace.prototype.LocalAudioTrack
import org.json.JSONArray
import org.json.JSONObject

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
