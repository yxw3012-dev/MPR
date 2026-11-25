package app.infinity.mpvz.music

import java.io.File
import java.io.IOException
import java.nio.file.Files
import kotlinx.coroutines.*
import org.junit.*
import org.junit.Assert.*

class PlatformBackgroundCacheTest {
  private lateinit var root:File
  private var clock=1_800_000_000_000L
  @Before fun setup(){root=Files.createTempDirectory("platform-background-").toFile()}
  @After fun cleanup(){root.deleteRecursively()}
  private fun cache()=PlatformPlaylistCache(root,now={clock})
  private fun key(owner:String="uid:A")=PlatformCacheKey("tx",owner,"liked","")
  private fun page(vararg ids:String,more:Boolean=false)=PlatformPage(songs=ids.map{OnlineSong("tx",it,"song-$it","Artist")},more=more)
  private fun files()=root.walkTopDown().filter{it.isFile}.associate{it.relativeTo(root).path to it.readText()}
  private fun ids(store:PlatformPageStore)=store.state.value.songs.map{it.id}
  private val error:(Throwable)->String={it.message.orEmpty()}

  @Test fun quickReentryDoesNotRepeatSuccessfulNetworkSync()=runBlocking {
    var calls=0
    val store=cache().store(key(),{calls++;page("1")},error)
    store.synchronize();store.synchronize();assertEquals(1,calls)
    clock+=60_001;store.synchronize();assertEquals(2,calls)
  }

  @Test fun unchangedMemoryRetriesDiskAfterAWriteFailure()=runBlocking {
    val store=cache().store(key(),{page("1")},error)
    root.deleteRecursively();root.writeText("temporarily unavailable")
    store.synchronize();assertEquals(listOf("1"),ids(store));assertTrue(store.state.value.cacheNotice.isNotBlank())
    root.delete();root.mkdirs();clock+=60_001
    store.synchronize();assertEquals("",store.state.value.cacheNotice)
    val restarted=cache().store(key(),{error("no network")},error)
    restarted.restore();assertEquals(listOf("1"),ids(restarted))
  }

  @Test fun restoreDoesNotWaitForTheBackgroundNetwork()=runBlocking {
    cache().store(key(),{page("old")},error).open()
    val started=CompletableDeferred<Unit>();val release=CompletableDeferred<Unit>();var calls=0
    val store=cache().store(key(),{calls++;started.complete(Unit);release.await();page("new")},error)
    store.restore();assertEquals(0,calls);assertEquals(listOf("old"),ids(store))
    val check=launch{store.synchronize()};started.await()
    assertEquals(listOf("old"),ids(store));assertFalse(store.state.value.loading)
    release.complete(Unit);check.join();assertEquals(listOf("new"),ids(store))
  }
  @Test fun unchangedContentKeepsTheSameListAndDoesNotRewriteDisk()=runBlocking {
    cache().store(key(),{page("1","2")},error).open()
    val before=files();clock+=1000
    val store=cache().store(key(),{page("1","2")},error);store.restore();val rows=store.state.value.songs
    store.synchronize();assertSame(rows,store.state.value.songs);assertEquals(before,files())
  }
  @Test fun equalCountsCannotHideAReplacementOnALaterPage()=runBlocking {
    val seed=cache().store(key(),{n->if(n==1)page("1",more=true)else page("2")},error);seed.open();seed.next()
    val later=CompletableDeferred<Unit>();val release=CompletableDeferred<Unit>()
    val store=cache().store(key(),{n->if(n==1)page("1",more=true)else{later.complete(Unit);release.await();page("3")}},error)
    store.restore();val check=launch{store.synchronize()};later.await();assertEquals(listOf("1","2"),ids(store))
    release.complete(Unit);check.join();assertEquals(listOf("1","3"),ids(store))
    val restart=cache().store(key(),{error("no network on restore")},error);restart.restore();assertEquals(listOf("1","3"),ids(restart))
  }
  @Test fun collectionNameAndCoverChangesAreNotLostWhenCountIsEqual()=runBlocking {
    cache().store(key(),{PlatformPage(items=listOf(PlatformCollection("7","old","old-cover")))},error).open()
    val store=cache().store(key(),{PlatformPage(items=listOf(PlatformCollection("7","new","new-cover")))},error)
    store.restore();store.synchronize();assertEquals("new",store.state.value.collections.single().title);assertEquals("new-cover",store.state.value.collections.single().cover)
  }
  @Test fun failedVerificationLeavesTheLocalSnapshotIntact()=runBlocking {
    cache().store(key(),{page("offline-copy")},error).open();val before=files()
    val store=cache().store(key(),{throw IOException("offline")},error);store.restore();store.synchronize()
    assertEquals(listOf("offline-copy"),ids(store));assertTrue(store.state.value.complete);assertEquals(before,files());assertFalse(store.state.value.loading)
  }
  @Test fun anotherOwnerNeverRestoresThePreviousOwnersList()=runBlocking {
    cache().store(key(),{page("private")},error).open()
    val other=cache().store(key("uid:B"),{error("not requested")},error);other.restore()
    assertTrue(ids(other).isEmpty());assertFalse(other.state.value.initialized)
  }
  @Test fun logoutInvalidatesPendingVerification()=runBlocking {
    val cache=cache();cache.store(key(),{page("private")},error).open()
    val started=CompletableDeferred<Unit>();val release=CompletableDeferred<Unit>()
    // New manager represents a restart, avoiding the existing store's loader binding.
    val restarted=cache();val store=restarted.store(key(),{started.complete(Unit);release.await();page("late-private")},error)
    store.restore();val check=launch{store.synchronize()};started.await();restarted.invalidatePlatform("tx");release.complete(Unit);check.join()
    assertTrue(ids(store).isEmpty());assertTrue(files().isEmpty())
  }
  @Test fun firstSuccessfulReadPersistsAllSequentialPages()=runBlocking {
    val snapshots=mutableListOf<List<String>>()
    val store=cache().store(key(),{n->if(n==1)page("1",more=true)else page("2")},error)
    store.synchronize{snapshots+=ids(store)}
    assertTrue(snapshots.contains(listOf("1")));assertTrue(store.state.value.complete)
    val restarted=cache().store(key(),{error("not requested")},error);restarted.restore();assertEquals(listOf("1","2"),ids(restarted))
  }
  @Test fun repeatedServerPagesStopWithoutDeletingGoodLocalData()=runBlocking {
    cache().store(key(),{page("old")},error).open();var calls=0
    val store=cache().store(key(),{calls++;page("repeated",more=true)},error)
    store.restore();store.synchronize();assertEquals(2,calls);assertEquals(listOf("old"),ids(store));assertNotNull(store.state.value.error)
  }
  @Test fun anEmptySavedListIsStillAValidImmediateSnapshot()=runBlocking {
    cache().store(key(),{page()},error).open();var calls=0
    val store=cache().store(key(),{calls++;page()},error);store.restore()
    assertTrue(store.state.value.initialized);assertTrue(store.state.value.complete);assertFalse(store.state.value.loading);assertEquals(0,calls)
    store.synchronize();assertEquals(1,calls);assertTrue(ids(store).isEmpty())
  }
}
