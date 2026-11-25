package app.infinity.mpvz.integration

import com.mediaspace.prototype.*
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test

class LocalAudioSnapshotCodecTest {
  private val track=LocalAudioTrack("online:tx:owner:song:7","lxmusic://tx/7","歌曲\"一\"\n🎵","歌手",123456,"/private/cover.png")
  @Test fun savePreservesTheExistingSchemaAndEscapedMetadata(){
    val state=LocalAudioSnapshot(tracks=listOf(track),imports=listOf("local:1"),history=listOf(track.id),queue=listOf(track.id),currentId=track.id,mode=LocalAudioMode.SINGLE)
    val json=JSONObject(LocalAudioSnapshotCodec().encode(state,LocalAudioTimeline(6789,123456)))
    assertEquals(1,json.getInt("schema"));assertEquals(track.id,json.getString("current"))
    assertEquals(track.title,json.getJSONArray("tracks").getJSONObject(0).getString("title"))
    assertEquals(track.uri,json.getJSONArray("tracks").getJSONObject(0).getString("uri"))
    assertEquals(6789L,json.getLong("position"));assertEquals(123456L,json.getLong("duration"))
    assertEquals("SINGLE",json.getString("mode"));assertEquals(track.id,json.getJSONArray("queue").getString(0))
    assertEquals(track.id,json.getJSONArray("history").getString(0));assertEquals("local:1",json.getJSONArray("imports").getString(0))
  }
  @Test fun progressChangesWithoutChangingTheCatalogOrPreviousSnapshot(){
    val codec=LocalAudioSnapshotCodec();val state=LocalAudioSnapshot(tracks=listOf(track))
    val first=codec.encode(state,LocalAudioTimeline(100,123456));val second=codec.encode(state,LocalAudioTimeline(900,123456))
    assertEquals(100L,JSONObject(first).getLong("position"));assertEquals(900L,JSONObject(second).getLong("position"))
    assertEquals(JSONObject(first).getJSONArray("tracks").toString(),JSONObject(second).getJSONArray("tracks").toString())
  }
  @Test fun changedArtworkAndMetadataReplaceTheCachedCatalog(){
    val codec=LocalAudioSnapshotCodec();codec.encode(LocalAudioSnapshot(tracks=listOf(track)),LocalAudioTimeline())
    val changed=track.copy(title="new title",artworkPath="/private/new.png")
    val row=JSONObject(codec.encode(LocalAudioSnapshot(tracks=listOf(changed)),LocalAudioTimeline())).getJSONArray("tracks").getJSONObject(0)
    assertEquals(changed.title,row.getString("title"));assertEquals(changed.artworkPath,row.getString("artwork"))
  }
  @Test fun clearingTheCatalogDoesNotResurrectCachedSongs(){
    val codec=LocalAudioSnapshotCodec();codec.encode(LocalAudioSnapshot(tracks=listOf(track)),LocalAudioTimeline())
    val json=JSONObject(codec.encode(LocalAudioSnapshot(),LocalAudioTimeline()))
    assertEquals(0,json.getJSONArray("tracks").length());assertEquals("",json.getString("current"));assertEquals(0,json.getJSONArray("queue").length())
  }
}
