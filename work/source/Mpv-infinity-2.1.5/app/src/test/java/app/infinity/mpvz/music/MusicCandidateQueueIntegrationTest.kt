/* SPDX-License-Identifier: AGPL-3.0-or-later */
package app.infinity.mpvz.music

import app.infinity.mpvz.ui.player.*
import kotlinx.coroutines.*
import org.junit.Assert.*
import org.junit.Test

class MusicCandidateQueueIntegrationTest {
  private val fixture=OnlineSong("tx","fixture","Example Song","Example Artist",duration=180)
  private fun item(id:String)=PlaybackItem.fromUri(uri="file:///fixture/$id.mp3",stableId="local:saf:$id",mimeType="audio/*")
  private fun media()=ResolvedMusic(fixture,"https://example.invalid/fixture","bilibili","test")

  @Test fun aSongExhaustsItsCandidatesBeforeAdvancingTheExistingQueue()=runBlocking {
    val first=item("first");val next=item("next")
    val original=PlaybackQueueState(items=listOf(first,next),currentIndex=0,repeatMode=RepeatMode.OFF,isExplicitQueue=true)
    val failed=linkedSetOf<String>();val selected=mutableListOf<String>();val reported=mutableListOf<MusicFailureKind>()
    val ready=validateMusicCandidates(original,failed,validate={current->
      selected+=current.stableId
      if(current==first)orderedMusicFallback(
        primary={throw MusicResolutionException(MusicFailureKind.NETWORK,"fixture failure")},bili={null},script={null})
      else orderedMusicFallback(primary={throw MusicResolutionException(MusicFailureKind.UNAVAILABLE,"fixture miss")},bili={media()},script={null})
    },onFailure={_,error->reported+=musicFailure(error)})
    assertEquals(listOf(first.stableId,next.stableId),selected)
    assertEquals(listOf(MusicFailureKind.NETWORK),reported)
    assertEquals(setOf(first.stableId),failed)
    assertEquals(next,ready!!.currentItem)
    assertEquals(original.items,ready.items)
  }

  @Test fun replacingPlaybackCancelsPendingRoutesWithoutRecordingSelection()=runBlocking {
    val requests=MusicPlaybackRequests();val first=requests.select("fixture-first")
    val ready=List(3){CompletableDeferred<Unit>()};val selected=java.util.concurrent.atomic.AtomicInteger()
    val task=launch {
      requests.using(first) {
        orderedMusicFallback(primary={ready[0].complete(Unit);awaitCancellation()},
          bili={ready[1].complete(Unit);awaitCancellation()},script={ready[2].complete(Unit);awaitCancellation()},
          observer=MusicCandidateObserver{_,outcome,_->if(outcome==MusicCandidateOutcome.SELECTED)selected.incrementAndGet()})
      }
    }
    ready.forEach{it.await()}
    val replacement=requests.select("fixture-next");task.join()
    assertTrue(task.isCancelled);assertEquals(0,selected.get())
    assertNull(requests.ticket(first.id,"fixture-first"))
    assertSame(replacement,requests.ticket(replacement.id,"fixture-next"))
  }
}
