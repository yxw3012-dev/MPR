package app.infinity.mpvz.integration

import com.mediaspace.prototype.LocalAudioTrack
import org.junit.Assert.*
import org.junit.Test

class LocalAudioPolicyTest {
  @Test fun favoriteProjectionIncludesTracksThatArriveAfterTheSavedFavorite(){
    val track=LocalAudioTrack("local:download:1","file:///storage/Music/a%20b.mp3","A","",0L)
    val keys=setOf("/storage/Music/a b.mp3")
    assertTrue(LocalAudioPolicy.favoriteTrackIds(emptyList(),keys).isEmpty())
    assertEquals(setOf(track.id),LocalAudioPolicy.favoriteTrackIds(listOf(track),keys))
    assertTrue(LocalAudioPolicy.favoriteTrackIds(listOf(track),emptySet()).isEmpty())
  }
  @Test fun fullPlayerCanAttachWhileAudioIsStillLoading(){
    assertTrue(LocalAudioPolicy.canAttachFullPlayer(true,true,"LOADING","song","song",true))
    assertTrue(LocalAudioPolicy.canAttachFullPlayer(true,true,"READY","song",null,false))
    assertTrue(LocalAudioPolicy.canAttachFullPlayer(true,true,"BACKGROUND","song",null,false))
  }
  @Test fun fullPlayerDoesNotOpenThePreviousTrackDuringSelection(){
    assertFalse(LocalAudioPolicy.canAttachFullPlayer(true,true,"READY","old","new",true))
    assertFalse(LocalAudioPolicy.canAttachFullPlayer(true,true,"LOADING",null,"new",true))
  }
  @Test fun fullPlayerRestoresInsteadOfAttachingToAnUnavailableEngine(){
    assertFalse(LocalAudioPolicy.canAttachFullPlayer(false,true,"READY","song",null,false))
    assertFalse(LocalAudioPolicy.canAttachFullPlayer(true,false,"READY","song",null,false))
    listOf("IDLE","ERROR","STOPPING","INITIALIZING").forEach{phase->assertFalse(LocalAudioPolicy.canAttachFullPlayer(true,true,phase,"song",null,false))}
  }
  @Test fun onlineResolutionIsNotCutOffByTheLocalFileDeadline(){
    assertEquals(20_000L,LocalAudioPolicy.loadTimeoutMillis("lxmusic://wy/7"))
  }
  @Test fun unreadableLocalFilesKeepTheShortRecoveryDeadline(){
    assertEquals(15_000L,LocalAudioPolicy.loadTimeoutMillis("content://provider/document/7"))
    assertEquals(15_000L,LocalAudioPolicy.loadTimeoutMillis("file:///storage/Music/test.mp3"))
  }
  @Test fun downloadedFileFavoriteUsesTheSameKeyAsRoom(){assertEquals("/storage/Music/a b.mp3",LocalAudioPolicy.favoriteKey("local:download:1","file:///storage/Music/a%20b.mp3"))}
  @Test fun onlineFavoriteRetainsOwnerInsteadOfSharingPlaybackUri(){val uri="lxmusic://wy/7";assertNotEquals(LocalAudioPolicy.favoriteKey("online:wy:owner-a:song:7",uri),LocalAudioPolicy.favoriteKey("online:wy:owner-b:song:7",uri));assertEquals("content://provider/document/7",LocalAudioPolicy.favoriteKey("local:saf:7","content://provider/document/7"))}
  @Test fun removingCurrentChoosesNextSurvivingTrack(){
    assertEquals(listOf("a","d") to "d",LocalAudioPolicy.remove(listOf("a","b","c","d"),"b",setOf("b","c")))
  }
  @Test fun removingLastCurrentFallsBackToPrevious(){
    assertEquals(listOf("a","b") to "b",LocalAudioPolicy.remove(listOf("a","b","c"),"c",setOf("c")))
  }
  @Test fun removingOtherItemsKeepsCurrentIdentity(){
    assertEquals(listOf("b","c") to "b",LocalAudioPolicy.remove(listOf("a","b","c"),"b",setOf("a")))
  }
  @Test fun removingEveryItemLeavesNoCurrent(){
    assertEquals(emptyList<String>() to null,LocalAudioPolicy.remove(listOf("a"),"a",setOf("a")))
  }
  @Test fun repeatedRemovalIsIdempotent(){
    val once=LocalAudioPolicy.remove(listOf("a","b","c"),"b",setOf("b"))
    assertEquals(once,LocalAudioPolicy.remove(once.first,once.second,setOf("b")))
  }
  @Test fun documentIdentityIsStableAndDistinctFromMediaStoreOrDemoIndices(){
    val source="content://provider/document/12"
    assertEquals(LocalAudioPolicy.identity(source),LocalAudioPolicy.identity(source))
    assertNotEquals(LocalAudioPolicy.identity(source),LocalAudioPolicy.identity("content://other/document/12"))
    assertNotEquals(LocalAudioPolicy.identity(source),"12")
    assertTrue(LocalAudioPolicy.identity(source).matches(Regex("local:saf:[0-9a-f]{64}")))
  }
}
