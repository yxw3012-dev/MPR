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
  private fun media(source: String) = ResolvedMusic(original, "https://example.invalid/$source", source, "test")
  private val routes = listOf("account.wy", "bilibili", "fixture-script").mapIndexed { index, id ->
    MusicRoute(listOf(MusicProvider.ACCOUNT, MusicProvider.BILIBILI, MusicProvider.SCRIPT)[index],
      MusicResolutionRoute(if (index == 1) "bili" else "wy", id, "", "320k"), 100 - index, "test", index != 0)
  }

  private suspend fun race(
    hedge: Long = 10L,
    connect: suspend (ResolvedMusic) -> Unit = {},
    resolve: suspend (String) -> ResolvedMusic?,
  ): ResolvedMusic = withTimeout(2_000) {
    MusicSourceScheduler(MusicResolutionHealth(), MusicRouteBackoff(), MusicUpstreams(), hedge)
      .select(routes, MusicOptions(), MusicPlaybackTrace(), true,
        resolve = { route, _, offer -> resolve(route.source)?.let { offer.offer(it) } },
        open = { value, _ -> connect(value) }).resolved
  }

  @Test fun fastPrimaryDoesNotConsumeBackupQuota() = runBlocking {
    val started = mutableListOf<String>()
    val result = race(350) { source -> started += source; media(source) }
    assertEquals("account.wy", result.source)
    assertEquals(listOf("account.wy"), started)
  }

  @Test fun readyScriptCanWinAndCancelsSlowerBili() = runBlocking {
    val started = CompletableDeferred<Unit>()
    var cancelled = false
    val result = race { source ->
      when (source) {
        "account.wy" -> throw IOException("primary")
        "bilibili" -> try { started.complete(Unit); awaitCancellation() } finally { cancelled = true }
        else -> { started.await(); media(source) }
      }
    }
    assertEquals("fixture-script", result.source)
    assertTrue(cancelled)
  }

  @Test fun biliFailureFallsThroughToScript() = runBlocking {
    assertEquals("fixture-script", race { source -> if (source == "fixture-script") media(source) else throw IOException() }.source)
  }

  @Test fun preparedAlternativeSurvivesPrimaryConnectionFailure() = runBlocking {
    val ready = CompletableDeferred<Unit>()
    var requests = 0
    val opens = mutableListOf<String>()
    val result = race(connect = { value ->
      opens += value.source
      if (value.source == "account.wy") { ready.await(); throw musicHttpError(502) }
    }) { source ->
      if (source == "bilibili") { requests++; ready.complete(Unit) }
      media(source)
    }
    assertEquals("bilibili", result.source)
    assertEquals(1, requests)
    assertEquals(listOf("account.wy", "bilibili"), opens)
  }

  @Test fun switchingTracksCancelsAllInFlightTasksAndNeverStartsTheThird() = runBlocking {
    val ready = CompletableDeferred<Unit>()
    var started = 0
    var stopped = 0
    val task = launch {
      race {
        try { if (++started == 2) ready.complete(Unit); awaitCancellation() } finally { stopped++ }
      }
    }
    ready.await()
    task.cancelAndJoin()
    assertEquals(2, started)
    assertEquals(2, stopped)
  }

  @Test fun exhaustedRoutesPreserveTheMediaFailure() = runBlocking {
    val cause = runCatching {
      race(connect = { throw musicHttpError(502) }) { if (it == "account.wy") media(it) else null }
    }.exceptionOrNull()
    assertEquals(502, (cause as MusicResolutionException).httpStatus)
    assertEquals(MusicFailureKind.SERVER, cause.kind)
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
    assertEquals(2,rows.size);assertEquals(20.0,rows[1].second,0.0);assertEquals(231.0,rows[1].third,0.0)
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
    val response=Response.Builder().request(request).protocol(Protocol.HTTP_1_1).message("ok").code(200).body("ID3complete-audio".toResponseBody()).build()
    val call=Proxy.newProxyInstance(Call::class.java.classLoader,arrayOf(Call::class.java)){proxy,method,args->when(method.name){"enqueue"->{(args!![0] as Callback).onResponse(proxy as Call,response);Unit};"cancel"->{cancels++;Unit};else->error("Unused call operation")}} as Call
    openMusicMedia(call, 5_000, 180, null).use{assertEquals("ID3complete-audio",it.response.body.string())};assertEquals(0,cancels)
  }
  @Test fun cancelledConnectionCancelsTheUnderlyingCall()=runBlocking {
    val started=CompletableDeferred<Unit>();var cancels=0
    val call=Proxy.newProxyInstance(Call::class.java.classLoader,arrayOf(Call::class.java)){_,method,_->when(method.name){"enqueue"->{started.complete(Unit);Unit};"cancel"->{cancels++;Unit};else->error("Unused call operation")}} as Call
    val task=launch{openMusicMedia(call, 5_000, 180, null)};started.await();task.cancelAndJoin();assertTrue(cancels>=1)
  }
}
