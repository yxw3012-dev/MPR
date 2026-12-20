/* SPDX-License-Identifier: AGPL-3.0-or-later */
package app.infinity.mpvz.music

import java.io.ByteArrayInputStream
import java.io.File
import java.security.MessageDigest
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class MusicAudioCacheIsolationTest {
  @get:Rule val folder=TemporaryFolder()
  private val scope=MusicAudioCacheScope("fixture-account-epoch",7,"320k",false)
  private val identity="fixture-song"
  private val payload=ByteArray(128){(it+1).toByte()}
  private fun newCache(dir:File)=MusicAudioCache(dir){1024L*1024}
  private fun capture(cache: MusicAudioCache, admission: MusicCacheAdmission = MusicCacheAdmission().apply { decide(true) }) =
    cache.capture(requireNotNull(scope.fileKey(identity)), ByteArrayInputStream(payload), payload.size.toLong(), admission)

  private fun admission(
    state: MusicResolutionState, requests: MusicPlaybackRequests, snapshot: MusicResolutionSnapshot,
    ticket: MusicPlaybackRequests.Ticket, dispatch: (() -> Unit) -> Unit = { it() },
  ) = MusicCacheAdmission(publishIfCurrent = { publish ->
    var accepted = false
    requests.ifCurrent(ticket) { accepted = state.ifCurrent(snapshot.revision, publish) }
    accepted
  }, dispatch = dispatch)

  @Test fun exactPersistentScopeSurvivesReopeningButOldFormatAndOtherContextsDoNotMatch(){
    val dir=folder.newFolder();val cache=newCache(dir)
    val oldKey=MessageDigest.getInstance("SHA-256").digest(identity.toByteArray()).joinToString(""){"%02x".format(it)}
    val legacy=File(dir,oldKey+".audio").apply{writeBytes(payload)}
    assertNull(cache.find(scope,identity))
    assertTrue(legacy.isFile)
    capture(cache).use{assertArrayEquals(payload,it.readBytes())}
    assertArrayEquals(payload,newCache(dir).find(scope.copy(),identity)!!.readBytes())
    assertNull(cache.find(scope.copy(configurationRevision=8),identity))
    assertNull(cache.find(scope.copy(accountEpoch="other-epoch"),identity))
    assertNull(cache.find(scope.copy(quality="flac"),identity))
    assertNull(cache.find(scope.copy(locked=true),identity))
    assertNull(cache.find(scope,"other-song"))
  }
  @Test fun onlyExactOriginalRecordingAndQualityCanWriteAutomaticCache(){
    val song=OnlineSong("tx","fixture","Example","Artist")
    val resolved=ResolvedMusic(song,"https://example.invalid/media","fixture-source","320k")
    assertTrue(scope.allowsCapture(song,resolved))
    assertFalse(scope.allowsCapture(song,resolved.copy(noStore=true)))
    assertFalse(scope.allowsCapture(song,resolved.copy(headers=mapOf("Cookie" to "fixture"))))
    assertFalse(scope.copy(locked=true).allowsCapture(song,resolved))
    assertFalse(scope.copy(quality="flac").allowsCapture(song,resolved))
    assertFalse(scope.allowsCapture(song,resolved.copy(quality="128k")))
    assertFalse(scope.allowsCapture(song,resolved.copy(song=song.copy(platform="wy"))))
    assertFalse(scope.allowsCapture(song,resolved.copy(source="bilibili")))
    assertFalse(scope.allowsCapture(song,resolved.copy(source="mv.wy")))
    assertFalse(scope.allowsCapture(song,resolved.copy(clipStartSeconds=1.0,clipEndSeconds=2.0)))
  }
  @Test fun explicitDownloadsRemainSeparateAndDoNotRequireAutomaticCache(){
    val dir=folder.newFolder();val cache=newCache(dir)
    val download=folder.newFile().apply{writeBytes(payload)}
    val found=musicLocalAudio({download}){error("download should short-circuit automatic cache")}
    assertEquals(download,found)
    assertNull(musicLocalAudio({null}){cache.find(scope.copy(locked=true),identity)})
    cache.clear()
    assertArrayEquals(payload,download.readBytes())
  }
  @Test fun configurationAndOldTicketRejectLateCachePublicationWithoutCuttingTheStream(){
    val dir=folder.newFolder();val cache=newCache(dir)
    val state=MusicResolutionState()
    val options=MusicOptions()
    val requests=MusicPlaybackRequests()
    val old=requests.select(identity)
    val first=state.snapshot({options},{emptyList<MusicSource>()},{0L},{scope})
    val stale=capture(cache,admission(state,requests,first,old).apply { decide(true) })
    assertArrayEquals(payload,stale.readBytes())
    requests.select("next-fixture")
    stale.close()
    assertNull(cache.find(scope,identity))
    val current=requests.select(identity)
    val changing=capture(cache,admission(state,requests,first,current).apply { decide(true) })
    assertArrayEquals(payload,changing.readBytes())
    state.change()
    changing.close()
    assertNull(cache.find(scope,identity))
    assertTrue(dir.listFiles().orEmpty().none{it.extension=="part"})
  }
  @Test fun bothOrdersOfConfirmationObeyTheGuardAtActualPublication(){
    val dir=folder.newFolder();val cache=newCache(dir)
    val state=MusicResolutionState();val requests=MusicPlaybackRequests()
    val delayed=mutableListOf<()->Unit>()
    val snapshot=state.snapshot({MusicOptions()},{emptyList<MusicSource>()},{0L},{scope})
    val first=requests.select(identity)
    val waiting=admission(state,requests,snapshot,first) { delayed += it }
    capture(cache,waiting).use { assertArrayEquals(payload,it.readBytes()) }
    assertNull(cache.find(scope,identity))
    waiting.decide(true)
    assertEquals(1,delayed.size)
    // MPV confirmed the old track, but the disk dispatcher has not run.
    requests.select(identity)
    delayed.removeAt(0).invoke()
    assertNull(cache.find(scope,identity))
    assertTrue(dir.listFiles().orEmpty().none { it.extension=="part" })

    val next=requests.select(identity)
    val fresh=admission(state,requests,snapshot,next) { delayed += it }
    capture(cache,fresh).use { assertArrayEquals(payload,it.readBytes()) }
    fresh.decide(true)
    assertEquals(1,delayed.size)
    delayed.removeAt(0).invoke()
    assertArrayEquals(payload,cache.find(scope,identity)!!.readBytes())
  }
  @Test fun partialAndClearedInFlightWritesNeverPublish(){
    val dir=folder.newFolder();val cache=newCache(dir)
    capture(cache).use{assertEquals(1,it.read())}
    assertNull(cache.find(scope,identity))
    val pending=capture(cache);assertArrayEquals(payload,pending.readBytes())
    cache.clear();pending.close()
    assertNull(cache.find(scope,identity))
    assertTrue(dir.listFiles().orEmpty().none{it.extension=="part"})
  }
}
