package app.infinity.mpvz.integration

import com.mediaspace.prototype.*
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test

class MusicSnapshotSafetyTest {
  private val track=LocalAudioTrack("local:1","file:///tmp/example.wav","Test","",100)
  private fun local(raw:String?)=MusicSnapshotRestore.read({raw},{LocalAudioSnapshot() to LocalAudioTimeline()},::decodeLocalAudioSnapshot)
  private fun online(raw:String?)=MusicSnapshotRestore.read({raw},{JSONObject()},::validateOnlineMusicSnapshot)

  @Test fun deeplyNestedTruncatedCatalogIsReadOnlyForBothRestorePaths() {
    val broken = "{\"tracks\":" + "[".repeat(16_384)
    assertFalse(local(broken).canWrite)
    assertFalse(online(broken).canWrite)
    assertTrue(local(null).canWrite)
  }

  @Test fun firstLaunchAndCompleteLocalSnapshotsRemainWritable(){
    assertTrue(local(null).canWrite)
    val saved=LocalAudioSnapshot(tracks=listOf(track),queue=listOf(track.id),currentId=track.id)
    val result=local(LocalAudioSnapshotCodec().encode(saved,LocalAudioTimeline(50,100)))
    assertTrue(result.canWrite)
    assertEquals(listOf(track.id),result.value.first.queue)
    assertEquals(50L,result.value.second.positionMs)
  }

  @Test fun malformedLocalRowsAndMetadataBlockWritesWithoutReturningPartialData(){
    val rows=JSONArray().put(JSONObject().put("id",track.id).put("uri",track.uri).put("title",track.title))
      .put(JSONObject().put("id","local:2"))
    val input=JSONObject().put("tracks",rows).toString()
    val result=local(input)
    assertFalse(result.canWrite)
    assertTrue(result.value.first.tracks.isEmpty())
    listOf("{","{\"tracks\":null}","{\"history\":[{\"id\":1}]}","{\"schema\":2}","{} nonsense","{\"mode\":{}}").forEach {
      assertFalse("expected write guard for $it",local(it).canWrite)
    }
  }

  @Test fun completeOnlineStateRemainsWritableButAnyMalformedNestedRowBlocksWholeState(){
    val valid=JSONObject().put("schema",1).put("saved",JSONArray(listOf("online:tx:test:playlist:0")))
      .put("members",JSONObject().put("online:tx:test:local:1",JSONArray(listOf("online:tx:test:song:1"))))
    assertTrue(online(valid.toString()).canWrite)
    listOf(
      valid.toString().dropLast(1),
      JSONObject(valid.toString()).put("remoteEntities",JSONArray().put("broken")).toString(),
      JSONObject(valid.toString()).put("members",JSONObject().put("id",JSONArray().put(JSONObject()))).toString(),
      JSONObject(valid.toString()).put("recordedDownloads",JSONArray().put("bad")).toString(),
      JSONObject(valid.toString()).put("downloadOwners",JSONArray()).toString()
    ).forEach {
      val result=online(it)
      assertFalse(result.canWrite)
      assertEquals(0,result.value.length())
    }
  }

  @Test fun preferenceReadFailureCannotBecomeAnEmptyWritableSnapshot(){
    val result=MusicSnapshotRestore.read<JSONObject>({throw ClassCastException()}, {JSONObject()},::validateOnlineMusicSnapshot)
    assertFalse(result.canWrite)
  }

  @Test fun progressCheckpointCannotAttachToDifferentCatalogOrSong(){
    val saved=LocalAudioSnapshot(tracks=listOf(track),currentId=track.id,queue=listOf(track.id)) to LocalAudioTimeline(10,100)
    val encoded=LocalAudioSnapshotCodec().encode(saved.first,saved.second)
    val revision=audioSnapshotRevision("generation-1",encoded)
    val other=audioSnapshotRevision("generation-1",LocalAudioSnapshotCodec().encode(saved.first,saved.second.copy(positionMs=11)))
    val progress=LocalAudioProgressCheckpoint(revision,track.id,LocalAudioTimeline(75,100))
    assertNotEquals(revision,other)
    assertNotEquals(revision,audioSnapshotRevision("generation-2",encoded))
    assertEquals(saved,restoreAudioProgress(saved,audioSnapshotRevision("generation-2",encoded),progress))
    assertEquals(75L,restoreAudioProgress(saved,revision,progress).second.positionMs)
    assertEquals(saved,restoreAudioProgress(saved,other,progress))
    assertEquals(saved,restoreAudioProgress(saved,null,progress))
    assertEquals(saved,restoreAudioProgress(saved,revision,progress.copy(currentId="local:wrong")))
    assertEquals(saved,restoreAudioProgress(saved,revision,progress.copy(timeline=LocalAudioTimeline(-1,100))))
    val noSong=saved.first.copy(currentId=null) to saved.second
    assertEquals(noSong,restoreAudioProgress(noSong,revision,progress))
  }

  @Test fun onlyPersistentCatalogFieldsTriggerLargeWrites(){
    val original=LocalAudioSnapshot(tracks=listOf(track),currentId=track.id,queue=listOf(track.id))
    assertTrue(samePersistentAudioState(original,original.copy(playing=true,favorites=setOf(track.id),error="temporary",importing=true)))
    assertFalse(samePersistentAudioState(original,original.copy(currentId=null)))
    assertFalse(samePersistentAudioState(original,original.copy(mode=LocalAudioMode.SINGLE)))
    assertFalse(samePersistentAudioState(original,original.copy(tracks=listOf(track.copy(title="Changed")))))
    assertFalse(samePersistentAudioState(original,original.copy(history=listOf(track.id))))
    assertFalse(samePersistentAudioState(original,original.copy(imports=listOf(track.id))))
  }

}
