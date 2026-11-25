package app.infinity.mpvz.integration

import com.mediaspace.prototype.LocalAudioSnapshot
import com.mediaspace.prototype.LocalAudioTimeline
import com.mediaspace.prototype.LocalAudioTrack
import org.json.JSONArray
import org.json.JSONObject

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
