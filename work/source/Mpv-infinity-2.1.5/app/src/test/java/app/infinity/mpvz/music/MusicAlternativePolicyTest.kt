/* SPDX-License-Identifier: AGPL-3.0-or-later */
package app.infinity.mpvz.music

import kotlinx.coroutines.*
import okhttp3.*
import okhttp3.ResponseBody.Companion.toResponseBody
import org.junit.Assert.*
import org.junit.Test
import java.io.IOException
import java.lang.reflect.Proxy

class MusicAlternativePolicyTest {
  private val original=OnlineSong("wy","1959528822","紫荆花盛开","李荣浩、梁咏琪",duration=211)
  private fun media(source:String)=ResolvedMusic(original,"https://example.invalid/audio",source,"test")
  @Test fun bothBackupsStartImmediatelyAndAreCancelledWhenPrimarySucceeds()=runBlocking {
    val bStarted=CompletableDeferred<Unit>();val mStarted=CompletableDeferred<Unit>();var cancelled=0
    val result=withTimeout(2000){orderedMusicFallback(primary={bStarted.await();mStarted.await();media("account.wy")},bili={bStarted.complete(Unit);try{awaitCancellation()}finally{cancelled++}},mv={mStarted.complete(Unit);try{awaitCancellation()}finally{cancelled++}})}
    assertEquals("account.wy",result.source);assertEquals(2,cancelled)
  }
  @Test fun biliKeepsPriorityEvenWhenMvFinishesFirst()=runBlocking {
    val mvReady=CompletableDeferred<Unit>();val releaseBili=CompletableDeferred<Unit>()
    val job=async{orderedMusicFallback(primary={throw IOException("primary")},bili={releaseBili.await();media("bilibili")},mv={mvReady.complete(Unit);media("mv.wy")})}
    mvReady.await();yield();assertFalse(job.isCompleted);releaseBili.complete(Unit);assertEquals("bilibili",job.await().source)
  }
  @Test fun biliFailureFallsThroughToMv()=runBlocking {
    assertEquals("mv.wy",orderedMusicFallback(primary={throw IOException()},bili={throw IOException()},mv={media("mv.wy")}).source)
  }
  @Test fun preparedAlternativesSurviveUrlResolutionAndAreReusedAfterConnectionFailure()=runBlocking {
    val ready=CompletableDeferred<Unit>();var requests=0;var cancelled=false
    withMusicAlternativePreparation(bili={requests++;ready.complete(Unit);media("bilibili")},mv={try{awaitCancellation()}finally{cancelled=true}}){
      val primary=orderedMusicFallback(primary={ready.await();media("account.wy")},bili={preparedBilibiliAlternative{error("duplicate")}},mv={preparedMvAlternative{error("duplicate")}})
      assertEquals("account.wy",primary.source);assertFalse(cancelled)
      val next=orderedMusicFallback(primary={throw IOException("connection failed")},bili={preparedBilibiliAlternative{error("duplicate")}},mv={preparedMvAlternative{error("duplicate")}})
      assertEquals("bilibili",next.source);assertEquals(1,requests)
    }
    assertTrue(cancelled)
  }
  @Test fun switchingTracksCancelsEveryPendingTask()=runBlocking {
    val started=List(3){CompletableDeferred<Unit>()};var stopped=0
    val task=launch{orderedMusicFallback(primary={started[0].complete(Unit);try{awaitCancellation()}finally{stopped++}},bili={started[1].complete(Unit);try{awaitCancellation()}finally{stopped++}},mv={started[2].complete(Unit);try{awaitCancellation()}finally{stopped++}})}
    started.forEach{it.await()};task.cancelAndJoin();assertEquals(3,stopped)
  }
  @Test fun allUnavailableHasAnExplicitTerminalFailure()=runBlocking {
    var failure:Throwable?=null
    try{orderedMusicFallback(primary={throw IOException()},bili={null},mv={null})}catch(e:Throwable){failure=e}
    assertTrue(failure is IOException)
  }
  @Test fun matchesNamesVersionAndDurationInsteadOfUploaderName(){
    assertTrue(MusicAlternativeMatch.matches(original,"单曲循环【紫荆花盛开】李荣浩&梁咏琪","单曲循环【紫荆花盛开】李荣浩&梁咏琪",215.0))
    assertFalse(MusicAlternativeMatch.matches(original,"紫荆花盛开","紫荆花盛开 DJ叶阳",211.0))
    assertFalse(MusicAlternativeMatch.matches(original,"紫荆花盛开","李荣浩梁咏琪 翻唱 紫荆花盛开",211.0))
    assertFalse(MusicAlternativeMatch.matches(original,"紫荆花盛开【李荣浩 & 梁咏琪】动态鼓谱","紫荆花盛开【李荣浩 & 梁咏琪】动态鼓谱",200.0))
    assertFalse(MusicAlternativeMatch.matches(original,"李荣浩&梁咏琪《紫荆花盛开》百万豪装录音棚大声听【Hi-res】","李荣浩&梁咏琪《紫荆花盛开》百万豪装录音棚大声听【Hi-res】",209.0))
    assertFalse(MusicAlternativeMatch.matches(original,"紫荆花盛开","李荣浩梁咏琪",7200.0))
  }
  @Test fun multipartMatchUsesPartTitleAndParentArtistContext(){
    assertTrue(MusicAlternativeMatch.matches(original,"P12 紫荆花盛开","李荣浩梁咏琪作品合集 P12 紫荆花盛开",211.0))
    assertFalse(MusicAlternativeMatch.matches(original,"P13 其他歌","李荣浩梁咏琪合集",211.0))
  }
  @Test fun descriptionChaptersNeedAnOrderedUnambiguousTimeline(){
    val rows=MusicAlternativeMatch.descriptionSegments("00:00 开场\n00:20 紫荆花盛开\n03:51 下一首",500.0)
    assertEquals(3,rows.size);assertEquals(20.0,rows[1].second,0.0);assertEquals(231.0,rows[1].third,0.0)
    assertTrue(MusicAlternativeMatch.descriptionSegments("03:00 A\n01:00 B",500.0).isEmpty())
    assertTrue(MusicAlternativeMatch.descriptionSegments("01:00 一首歌",500.0).isEmpty())
  }
  @Test fun edlEscapesCapabilityUrlAndGivesZeroBasedBoundedTimeline(){
    val url="http://127.0.0.1:1234/secret/play/1/a?x=,;="
    val edl=MusicAlternativeMatch.edl(url,117.0,257.0)
    assertTrue(edl.contains("%${url.toByteArray().size}%$url,117.0,140.0"));assertTrue(edl.startsWith("# mpv EDL v0\n"))
    assertThrows(IllegalArgumentException::class.java){MusicAlternativeMatch.edl("https://example.com/",1.0,2.0)}
    assertThrows(IllegalArgumentException::class.java){MusicAlternativeMatch.edl(url,5.0,4.0)}
  }
  @Test fun successfulMediaConnectionDoesNotCancelItsResponseBody()=runBlocking {
    var cancels=0
    val request=Request.Builder().url("https://example.com/").build()
    val response=Response.Builder().request(request).protocol(Protocol.HTTP_1_1).message("ok").code(200).body("complete-audio".toResponseBody()).build()
    val call=Proxy.newProxyInstance(Call::class.java.classLoader,arrayOf(Call::class.java)){proxy,method,args->when(method.name){"enqueue"->{(args!![0] as Callback).onResponse(proxy as Call,response);Unit};"cancel"->{cancels++;Unit};else->error("Unused call operation")}} as Call
    connectMusicMedia(call,5).use{assertEquals("complete-audio",it.body.string())};assertEquals(0,cancels)
  }
  @Test fun cancelledConnectionCancelsTheUnderlyingCall()=runBlocking {
    val started=CompletableDeferred<Unit>();var cancels=0
    val call=Proxy.newProxyInstance(Call::class.java.classLoader,arrayOf(Call::class.java)){_,method,_->when(method.name){"enqueue"->{started.complete(Unit);Unit};"cancel"->{cancels++;Unit};else->error("Unused call operation")}} as Call
    val task=launch{connectMusicMedia(call,5)};started.await();task.cancelAndJoin();assertTrue(cancels>=1)
  }
}
