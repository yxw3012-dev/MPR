/* SPDX-License-Identifier: AGPL-3.0-or-later */
/* JVM test seam only. Use the real ebaa23f Gateway/orderedMusicFallback/withMusicAlternativePreparation. */
@file:Suppress("UNUSED_PARAMETER")
package app.infinity.mpvz.music
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import java.io.File
import java.util.concurrent.atomic.AtomicInteger
import okhttp3.*

internal object OnlineMusic {
  val repo = OnlineMusicRepository()
  fun get(context:android.content.Context)=repo
}
internal class OnlineMusicRepository {
  val playbackRequests=MusicPlaybackRequests()
  val status=MutableStateFlow("")
  private val disk = System.getenv("MPR_DISK_CACHE") == "1"
  val audioCache = MusicAudioCache(File(System.getenv("MPR_LAB_DIR"), "baseline-cache")) {
    if (disk) 256L * 1024 * 1024 else 0L
  }
  lateinit var origin: MusicFixtureOrigin
  var scenario=""
  val metadata=AtomicInteger()
  val song=OnlineSong("tx","fixture","Vibe Ace","Kevin MacLeod","Jazz Sampler",duration=61)
  val state=MusicResolutionState()
  val blocked=MusicFailedLinks()
  fun resolutionSnapshot()=state.snapshot({MusicOptions()},{emptyList()},{0L})
  fun find(identity:String)=song.takeIf{identity=="lxmusic://tx/fixture"}
  fun localAudio(identity:String): File?=if (disk) audioCache.find(identity,song.duration) else null
  suspend fun <T> usingResolution(snapshot:MusicResolutionSnapshot,block:suspend()->T)=state.using(snapshot,block)
  fun ensureResolutionCurrent(snapshot:MusicResolutionSnapshot)=state.ensureCurrent(snapshot)
  fun playbackAttemptTimedOut(failureKey:MusicPlaybackFailureKey) {}
  fun playbackLinkFailed(song:OnlineSong,value:ResolvedMusic,markSource:Boolean,error:Throwable?) {
    state.invalidate(value); blocked.failed(value.url)
  }
  fun playbackLinkConnected(value:ResolvedMusic) {}
  fun sourcePlaybackClient(resolved: ResolvedMusic, client: OkHttpClient) = origin.client(client)
  private suspend fun resolveFixture(index:Int):ResolvedMusic?{
    metadata.incrementAndGet()
    val path=when(scenario){
      "fast","blocked"->{
        delay(listOf(20L,180L,35L)[index])
        if(index==1 || index==0 && scenario=="blocked") return null
        "ok"
      }
      "exhausted"->listOf("502","auth").getOrNull(index)
      else->listOf(scenario,"ok").getOrNull(index)
    } ?: return null
    return ResolvedMusic(song,origin.link(path),listOf("account.tx","bilibili","mv.wy")[index],"fixture")
  }
  suspend fun <T> usingPlaybackAlternatives(song:OnlineSong,snapshot:MusicResolutionSnapshot,playback:Boolean,block:suspend()->T):T {
    if(!playback||song.kind=="mv"||song.platform=="bili"||snapshot.options.lockedSource.isNotBlank())return block()
    return withMusicAlternativePreparation({resolveFixture(1)},{resolveFixture(2)},block)
  }
  suspend fun resolveInSnapshot(song:OnlineSong,snapshot:MusicResolutionSnapshot,force:Boolean=false,exclude:Set<String> = emptySet(),playback:Boolean=false,trace:MusicPlaybackTrace?=null,manualRetry:Boolean=false):ResolvedMusic {
    if(!force)state.cached(song,snapshot)?.let{return it}
    val result=orderedMusicFallback(
      primary={
        if(exclude.any{it in setOf("primary.exhausted","bilibili","mv.wy","mv.tx","account.tx")})error("excluded")
        resolveFixture(0) ?: error("fixture")
      },
      bili={if("bilibili" in exclude)null else preparedBilibiliAlternative{resolveFixture(1)}?.takeUnless{blocked.blocked(it.url)}},
      mv={preparedMvAlternative{resolveFixture(2)}?.takeUnless{it.source in exclude||blocked.blocked(it.url)}},
    )
    return state.remember(song,snapshot,result)
  }
  companion object { fun safeMessage(e:Throwable)=e.javaClass.simpleName }
}
internal object LegacyLab {
  @JvmStatic fun main(args:Array<String>) {
    val repo=OnlineMusic.repo
    val gateway=MusicGateway.get(android.content.Context())
    val data = MusicMpvHost.data()
    val csv = File(System.getenv("MPR_LAB_DIR"), "baseline.csv").apply { parentFile.mkdirs() }
    csv.writeText("scenario,index,requests,origins,firstByteMs,loadedMs,playedMs,peakRssKiB,exit,lastPosition,readBytes\n")
    val repeat = MusicMpvHost.rounds()
    try{
      for(i in 1..repeat) for(path in listOf("fast","blocked","502","document","auth","exhausted")){
        MusicFixtureOrigin(data).use{origin->
          repo.audioCache.clear()
          repo.origin=origin
          repo.scenario=path
          repo.state.change()
          repo.blocked.clear()
          repo.metadata.set(0)
          val url=gateway.url("lxmusic://tx/fixture")
          val result=MusicMpvHost.play(url,args.single())
          val first = result.firstByteMs(origin)
          val row=listOf(path,i,repo.metadata.get(),origin.calls.size,first,result.loadedMs,result.playedMs,result.peakRssKiB,result.status,result.lastPosition,origin.bytesRead.get()).joinToString(",")
          println("BASELINE $row")
          csv.appendText(row+"\n")
        }
      }
    }finally{gateway.stop(); repo.audioCache.clear()}
  }
}
