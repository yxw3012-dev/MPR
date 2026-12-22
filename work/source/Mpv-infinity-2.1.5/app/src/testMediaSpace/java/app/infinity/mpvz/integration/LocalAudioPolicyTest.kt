package app.infinity.mpvz.integration

import com.mediaspace.prototype.LocalAudioTrack
import com.mediaspace.prototype.LocalAudioSnapshot
import com.mediaspace.prototype.LocalAudioTimeline
import org.junit.Assert.*
import org.junit.Test

class LocalAudioPolicyTest {
  @Test fun everyIncomingProviderKeepsAnExistingFavoriteGroupAnchor(){
    val old=LocalAudioTrack(OnlineScopePolicy.prefix("tx","a")+"song:1","lxmusic://tx/1","Same song","Same artist",220000L)
    val wy=old.copy(id=OnlineScopePolicy.prefix("wy","b")+"song:2",uri="lxmusic://wy/2")
    val kg=old.copy(id=OnlineScopePolicy.prefix("kg","c")+"song:3",uri="lxmusic://kg/3")
    val other=old.copy(id=OnlineScopePolicy.prefix("tx","a")+"song:4",title="Different song")
    assertEquals(mapOf(wy.id to old.id,kg.id to old.id),
      LocalAudioPolicy.favoriteGroupAnchors(listOf(old,wy,kg,other),listOf(wy.id,kg.id),listOf(other.id,old.id)))
  }

  @Test fun batchFavoriteRemovalRetainsOnlyViewportRows(){
    val previous=(1..892).map{it.toString()}
    val viewport=(401..410).map{it.toString()}.toSet()
    val active=listOf("405","850")
    val removed=com.mediaspace.prototype.batchFavoriteRemovalRows(previous,active,viewport)
    assertEquals((401..410).filter{it!=405}.map{it.toString()},removed)
    assertTrue(com.mediaspace.prototype.batchFavoriteRemovalRows(previous,emptyList(),emptySet()).isEmpty())
    assertEquals(viewport.size,com.mediaspace.prototype.batchFavoriteRemovalRows(previous,emptyList(),viewport).size)
  }

  @Test fun removedCurrentDoesNotDonateProgressOrHideItsNamesakeAndDownload() {
    val owner = OnlineScopePolicy.prefix("tx","account")
    val song = LocalAudioTrack(owner+"song:42","lxmusic://tx/42","A","B",240000)
    val old = song.copy(id = owner+"mv:42", uri = "lxmusic://tx/mv%3A42")
    val download = song.copy(id = "local:download:42", uri = "file:///Music/mv/42.mp3")
    val rows = listOf(old,song,download)
    val ids = rows.map { it.id }
    val saved = LocalAudioSnapshot(tracks=rows,queue=ids,imports=ids,history=ids,currentId=old.id,playing=true)
    val position = LocalAudioTimeline(8000,240000)
    val (result,time) = restoreAudioQueue(saved,position)
    assertEquals(ids.drop(1),result.queue)
    assertEquals(result.queue,result.imports)
    assertEquals(result.queue,result.history)
    assertEquals(song.id,result.currentId)
    assertFalse(result.playing)
    assertEquals(LocalAudioTimeline(),time)
    assertEquals(old.id,saved.currentId)
    assertNull(restoreAudioQueue(saved.copy(queue=listOf(old.id)),position).first.currentId)
    assertEquals(position,restoreAudioQueue(saved.copy(currentId=download.id),position).second)
  }

  @Test fun favoriteProjectionIncludesTracksThatArriveAfterTheSavedFavorite(){
    val track=LocalAudioTrack("local:download:1","file:///storage/Music/a%20b.mp3","A","",0L)
    val keys=setOf("/storage/Music/a b.mp3")
    assertTrue(LocalAudioPolicy.favoriteTrackIds(emptyList(),keys).isEmpty())
    assertEquals(setOf(track.id),LocalAudioPolicy.favoriteTrackIds(listOf(track),keys))
    assertTrue(LocalAudioPolicy.favoriteTrackIds(listOf(track),emptySet()).isEmpty())
  }
  @Test fun homepageSongsUseSameScopedKeysAsThePlayersHeartAndLatestComesFirst(){
    val owner=OnlineScopePolicy.prefix("wy","account-a")
    val foreign=OnlineScopePolicy.prefix("wy","account-b")
    val online=LocalAudioTrack(owner+"song:1","lxmusic://wy/1","newest","artist",0L)
    val local=LocalAudioTrack("local:download:42","file:///storage/emulated/0/Music/example.mp3","saved","artist",0L)
    val other=LocalAudioTrack(foreign+"song:1","lxmusic://wy/1","other","artist",0L)
    val tracks=listOf(local,other,online)
    val rows=LocalAudioPolicy.orderedFavoriteTrackIds(tracks,listOf(online.id,local.uri.removePrefix("file://"),other.id),setOf(owner))
    val snapshot=com.mediaspace.prototype.LocalAudioSnapshot(tracks=tracks,favorites=rows.toSet(),favoriteOrder=rows,currentId=online.id)
    assertTrue(snapshot.currentId in snapshot.favorites)
    assertEquals(listOf(online,local),snapshot.favoriteTracks())
    val afterUnlike=LocalAudioPolicy.orderedFavoriteTrackIds(tracks,listOf(other.id),setOf(owner))
    assertTrue(afterUnlike.isEmpty())
  }

  @Test fun localFavoritesCannotAutoImportPrivateOrRemotePaths(){
    assertEquals("file:///storage/emulated/0/Music/Half%20Light.mp3",LocalAudioPolicy.publicMusicUri("/storage/emulated/0/Music/Half Light.mp3"))
    assertNull(LocalAudioPolicy.publicMusicUri("/storage/emulated/0/Android/data/app/cache/private.mp3"))
    assertNull(LocalAudioPolicy.publicMusicUri("/data/user/0/app/files/vault/dummy.mp3"))
    assertNull(LocalAudioPolicy.publicMusicUri("lxmusic://wy/1"))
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
