/* SPDX-License-Identifier: AGPL-3.0-or-later */
package app.infinity.mpvz.music

import android.content.Context
import fi.iki.elonen.NanoHTTPD
import kotlinx.coroutines.*
import okhttp3.OkHttpClient
import okhttp3.Request
import java.io.FilterInputStream
import java.io.IOException
import java.security.SecureRandom
import java.util.concurrent.TimeUnit

/** A process-local capability URL preserves song identity and resolves afresh for next/seek/retry. */
class MusicGateway private constructor(context:Context):NanoHTTPD("127.0.0.1",0){
  private val repo=OnlineMusic.get(context)
  private val secret=ByteArray(24).also{SecureRandom().nextBytes(it)}.joinToString(""){"%02x".format(it)}
  private val client=OkHttpClient.Builder().connectTimeout(5,TimeUnit.SECONDS).readTimeout(30,TimeUnit.SECONDS).build()
  private val clips=object:LinkedHashMap<Long,Pair<ResolvedMusic,MusicResolutionSnapshot>>(4,.75f,true){override fun removeEldestEntry(e:MutableMap.MutableEntry<Long,Pair<ResolvedMusic,MusicResolutionSnapshot>>?)=size>4}
  /** Each selected playback gets a ticket. Downloads use a separate route and never cancel playback. */
  fun url(identity:String,forDownload:Boolean=false,manualRetry:Boolean=false):String {
    val ticket=if(forDownload)null else repo.playbackRequests.select(identity,manualRetry)
    return "http://127.0.0.1:$listeningPort/$secret/"+(ticket?.let{"play/${it.id}/"} ?: "download/")+
      android.util.Base64.encodeToString(identity.toByteArray(),android.util.Base64.NO_WRAP or android.util.Base64.URL_SAFE or android.util.Base64.NO_PADDING)
  }
  override fun serve(session:IHTTPSession):Response{
    if(session.method !in listOf(Method.GET,Method.HEAD))return newFixedLengthResponse(Response.Status.METHOD_NOT_ALLOWED,"text/plain","Method not allowed")
    val prefix="/$secret/";if(!session.uri.startsWith(prefix))return newFixedLengthResponse(Response.Status.NOT_FOUND,"text/plain","")
    val path=session.uri.removePrefix(prefix).split('/')
    val playback=path.size==3&&path[0]=="play"
    if(!playback && !(path.size==2&&path[0]=="download"))return newFixedLengthResponse(Response.Status.NOT_FOUND,"text/plain","")
    val identity=runCatching{String(android.util.Base64.decode(path.last(),android.util.Base64.URL_SAFE or android.util.Base64.NO_WRAP))}.getOrNull() ?: return newFixedLengthResponse(Response.Status.NOT_FOUND,"text/plain","")
    val ticket=if(playback)path[1].toLongOrNull()?.let{repo.playbackRequests.ticket(it,identity)} else null
    if(playback&&ticket==null)return newFixedLengthResponse(Response.Status.GONE,"text/plain","Playback superseded")
    val song=repo.find(identity)
    val trace=MusicPlaybackTrace()
    val segment=session.parameters["segment"]?.firstOrNull()=="1"
    val pinned=if(segment&&ticket!=null)synchronized(clips){clips[ticket.id]}else null
    if(segment&&pinned==null)return newFixedLengthResponse(Response.Status.GONE,"text/plain","Segment expired")
    val snapshot=pinned?.second ?: repo.resolutionSnapshot()
    val failureKey=song?.let{snapshot.failureKey(it)}
    trace.record(MusicPlaybackStage.REQUEST,MusicPlaybackOutcome.START,0)
    var prepared:Response?=null
    return try{runBlocking(Dispatchers.IO){
      val startup:suspend()->Response={
        val budget=musicStartupBudgetMillis(snapshot.options)
        val remaining=if(ticket!=null)repo.playbackRequests.remaining(ticket,budget) else budget
        repo.usingResolution(snapshot){withTimeout(remaining){
          // Local files must obey the same ticket/snapshot cancellation as network candidates.
          if(!segment){
            val local=repo.localAudio(identity,snapshot)
            if(local!=null){
              val opened=try{localResponse(session,local)}catch(_:IOException){null}
              if(opened!=null){
                val (response,outcome)=opened
                prepared=response
                currentCoroutineContext().ensureActive()
                if(!repo.ifPlaybackContextCurrent(snapshot,ticket){
                  if(ticket!=null&&outcome==MusicMediaOutcome.AUDIO)repo.playbackRequests.connected(ticket)
                })throw CancellationException("音乐播放请求已失效")
                trace.record(MusicPlaybackStage.REQUEST,when(outcome){
                  MusicMediaOutcome.RANGE_UNSATISFIABLE->MusicPlaybackOutcome.RANGE_UNSATISFIABLE
                  MusicMediaOutcome.HEAD->MusicPlaybackOutcome.HEAD_RESPONSE
                  else->MusicPlaybackOutcome.LOCAL_HIT
                })
                return@withTimeout response
              }
            }
          }
          if(song==null)return@withTimeout newFixedLengthResponse(Response.Status.NOT_FOUND,"text/plain","Song missing")
          repo.usingPlaybackAlternatives(song,snapshot,playback&&pinned==null,trace){serveRemote(session,song,snapshot,ticket,trace,playback,pinned?.first).also{prepared=it}}
        }}
      }
      if(ticket!=null)repo.playbackRequests.using(ticket,startup) else startup()
    }.also{prepared=null}} catch(e:CancellationException){
      prepared?.close()
      if(e is TimeoutCancellationException){
        repo.ifPlaybackContextCurrent(snapshot,ticket){
          if(playback&&failureKey!=null)repo.playbackAttemptTimedOut(failureKey)
          repo.status.value="本次点歌等待已超时，请稍后重试或切换音源"
        }
        trace.record(MusicPlaybackStage.REQUEST,MusicPlaybackOutcome.TIMEOUT)
      } else trace.record(MusicPlaybackStage.REQUEST,MusicPlaybackOutcome.CANCELLED)
      newFixedLengthResponse(Response.Status.SERVICE_UNAVAILABLE,"text/plain","Playback cancelled")
    } catch(e:Exception){
      prepared?.close()
      trace.failure(musicFailure(e))
      trace.record(MusicPlaybackStage.REQUEST,if(musicFailure(e)==MusicFailureKind.TIMEOUT)MusicPlaybackOutcome.TIMEOUT else MusicPlaybackOutcome.ERROR)
      repo.ifPlaybackContextCurrent(snapshot,ticket){repo.status.value="播放失败："+OnlineMusicRepository.safeMessage(e)}
      newFixedLengthResponse(Response.Status.INTERNAL_ERROR,"text/plain","Unable to resolve audio")
    }
  }
  private suspend fun serveRemote(session:IHTTPSession,song:OnlineSong,snapshot:MusicResolutionSnapshot,ticket:MusicPlaybackRequests.Ticket?,trace:MusicPlaybackTrace,playback:Boolean,pinned:ResolvedMusic?=null):Response {
    val config=snapshot.options
    val fallback=playback&&song.kind!="mv"&&song.platform!="bili"&&config.lockedSource.isBlank()&&pinned==null
    val policy=if(fallback)MusicConnectionPolicy(true,4,"",false)else MusicConnectionPolicy(config.autoSwitch,if(pinned!=null)1 else config.attempts,config.lockedSource)
    var resolved=pinned ?: repo.resolveInSnapshot(song,snapshot,playback=playback,trace=trace,manualRetry=ticket?.manualRetry==true)
    val excluded=mutableSetOf<String>()
    var upstream:okhttp3.Response?=null
    var accepted:MusicMediaDecision?=null
    try {
      for(attempt in 0 until policy.maxAttempts){
        repo.ensureResolutionCurrent(snapshot);currentCoroutineContext().ensureActive()
        if(ticket!=null)repo.playbackRequests.ensureCurrent(ticket)
        val builder=Request.Builder().url(resolved.url).header("User-Agent","Mozilla/5.0 (Linux; Android 13) AppleWebKit/537.36 Chrome/123.0 Mobile Safari/537.36")
        resolved.headers.forEach{(name,value)->builder.header(name,value)}
        session.headers["range"]?.let{builder.header("Range",it)}
        if(session.method==Method.HEAD)builder.head()
        var failedStatus:Int?=null
        var failure:IOException?=null
        try {
          val connectStarted=System.nanoTime()
          trace.record(MusicPlaybackStage.CONNECT,MusicPlaybackOutcome.START,0)
          val inspected=try {
            inspectMusicMedia(repo.sourcePlaybackClient(resolved,client).newCall(builder.build()),config.timeoutSeconds,
              session.headers["range"],session.method==Method.HEAD,song.duration)
          }catch(e:Exception){
            val outcome=when {
              e is TimeoutCancellationException->MusicPlaybackOutcome.TIMEOUT
              e is CancellationException->MusicPlaybackOutcome.CANCELLED
              musicFailure(e)==MusicFailureKind.TIMEOUT->MusicPlaybackOutcome.TIMEOUT
              else->MusicPlaybackOutcome.ERROR
            }
            trace.record(MusicPlaybackStage.CONNECT,outcome,System.nanoTime()-connectStarted)
            throw e
          }
          val candidate=inspected.response
          val decision=inspected.decision
          upstream=candidate
          trace.connected(candidate.code)
          trace.record(MusicPlaybackStage.CONNECT,decision.traceOutcome,System.nanoTime()-connectStarted)
          if(decision.outcome==MusicMediaOutcome.RANGE_UNSATISFIABLE){
            repo.ensureResolutionCurrent(snapshot);currentCoroutineContext().ensureActive()
            if(ticket!=null)repo.playbackRequests.ensureCurrent(ticket)
            val contentRange=candidate.header("Content-Range")!!
            candidate.close();upstream=null
            trace.record(MusicPlaybackStage.REQUEST,MusicPlaybackOutcome.RANGE_UNSATISFIABLE)
            return rangeResponse(contentRange)
          }
          if(decision.outcome==MusicMediaOutcome.AUDIO||decision.outcome==MusicMediaOutcome.HEAD){
            currentCoroutineContext().ensureActive()
            if(!repo.ifPlaybackContextCurrent(snapshot,ticket){
              if(decision.verifiedAudio){
                if(ticket!=null)repo.playbackRequests.connected(ticket)
                repo.playbackLinkConnected(resolved)
                trace.candidate(musicCandidateRoute(resolved.source),MusicCandidateOutcome.USED)
              }
            })throw CancellationException("音乐播放请求已失效")
            if(decision.canBuildEdl&&pinned==null&&ticket!=null&&resolved.clipStartSeconds!=null&&resolved.clipEndSeconds!=null){
              synchronized(clips){clips[ticket.id]=resolved to snapshot}
              val raw="http://127.0.0.1:$listeningPort${session.uri}?segment=1"
              val edl=MusicAlternativeMatch.edl(raw,resolved.clipStartSeconds!!,resolved.clipEndSeconds!!)
              candidate.close();upstream=null
              trace.record(MusicPlaybackStage.REQUEST,MusicPlaybackOutcome.OK)
              return newFixedLengthResponse(Response.Status.OK,"text/x-edl",edl).also{it.addHeader("Cache-Control","no-store")}
            }
            accepted=decision
            break
          }
          // Malformed 416/206 and empty successful responses are unavailable media, not a
          // verified range response. Existing retry policy still bounds the same-song fallback.
          failedStatus=decision.retryStatus
          failure=when(decision.rejection){
            MusicMediaRejection.SHORT_AUDIO->MusicResolutionException(MusicFailureKind.UNAVAILABLE,"音源返回短片段或授权提示音，已拒绝播放")
            MusicMediaRejection.INVALID_RANGE->MusicResolutionException(MusicFailureKind.UNAVAILABLE,"音源返回无效的字节范围")
            MusicMediaRejection.NO_AUDIO->MusicResolutionException(MusicFailureKind.UNAVAILABLE,"音源未提供音频内容")
            MusicMediaRejection.ERROR_DOCUMENT->MusicResolutionException(MusicFailureKind.UNAVAILABLE,"音源返回了错误页面，未提供音频")
            else->musicHttpFailure(candidate.code,candidate.header("Retry-After")) ?: MusicResolutionException(MusicFailureKind.UNAVAILABLE,"音频请求失败（HTTP $failedStatus）")
          }
          candidate.close();upstream=null
        } catch(e:CancellationException){throw e}
          catch(e:IOException){
            runCatching{upstream?.close()};upstream=null
            failure=if(e is MusicResolutionException)e else MusicResolutionException(if(musicResolutionTimedOut(e))MusicFailureKind.TIMEOUT else MusicFailureKind.NETWORK,"音频网络请求失败",cause=e)
          }
        currentCoroutineContext().ensureActive()
        repo.ensureResolutionCurrent(snapshot)
        if(ticket!=null)repo.playbackRequests.ensureCurrent(ticket)
        val kind=musicFailure(failure)
        trace.candidate(musicCandidateRoute(resolved.source),MusicCandidateOutcome.REJECTED,kind)
        recordMusicCandidateConnectionFailure(resolved,kind)
        val retry=policy.afterFailure(resolved.source,failedStatus,attempt+1)
        if(!repo.ifPlaybackContextCurrent(snapshot,ticket){
          repo.playbackLinkFailed(song,resolved,markSource=retry!=MusicConnectionRetry.REFRESH,error=failure)
        })throw CancellationException("音乐播放请求已失效")
        if(retry==MusicConnectionRetry.STOP)throw failure
        if(retry==MusicConnectionRetry.NEXT_SOURCE)excluded+=resolved.source
        if(fallback&&!musicSourceUsesBuiltinTransport(resolved.source))excluded+="primary.exhausted"
        trace.record(MusicPlaybackStage.CONNECT,MusicPlaybackOutcome.RETRY)
        resolved=repo.resolveInSnapshot(song,snapshot,force=true,exclude=excluded,playback=playback,trace=trace,manualRetry=ticket?.manualRetry==true)
      }
      val remote=upstream ?: error("音频链接不可用，换源次数已用完")
      val decision=accepted ?: error("音频响应未通过检查")
      val body=remote.body;val mime=body.contentType()?.toString() ?: "audio/mpeg";val length=body.contentLength()
      val incoming=object:FilterInputStream(body.byteStream()) {override fun close(){try{super.close()}finally{remote.close()}}}
      val scope=snapshot.audioCacheScope
      val stream=if(decision.verifiedAudio&&decision.whole&&scope!=null&&scope.allowsCapture(song,resolved))
        repo.audioCache.capture(scope,song.identity,incoming,decision.declaredLength?:length){publish->repo.ifPlaybackContextCurrent(snapshot,ticket,publish)}
      else incoming
      val status=Response.Status.lookup(remote.code) ?: Response.Status.OK
      val response=if(length>=0)newFixedLengthResponse(status,mime,stream,length) else newChunkedResponse(status,mime,stream)
      for(name in listOf("Content-Range","Accept-Ranges","Content-Length","Last-Modified","ETag"))remote.header(name)?.let{response.addHeader(name,it)}
      response.addHeader("Cache-Control","no-store")
      trace.record(MusicPlaybackStage.REQUEST,decision.traceOutcome)
      upstream=null // Ownership transfers to the streaming response; startup cancellation cannot cut it off.
      return response
    } finally { upstream?.close() }
  }
  private fun rangeResponse(contentRange:String):Response =
    newFixedLengthResponse(Response.Status.RANGE_NOT_SATISFIABLE,"text/plain","").also{
      it.addHeader("Content-Range",contentRange);it.addHeader("Accept-Ranges","bytes");it.addHeader("Cache-Control","no-store")
    }
  private fun localResponse(session:IHTTPSession,file:java.io.File):Pair<Response,MusicMediaOutcome>?{
    if(!file.isFile)return null
    val size=file.length()
    if(size<=0)return null
    val ranges=musicByteRanges(session.headers["range"])
    if(ranges?.all{it.unsatisfiable(size)}==true)return rangeResponse("bytes */$size") to MusicMediaOutcome.RANGE_UNSATISFIABLE
    val single=ranges?.singleOrNull()
    val bounds=single?.bounds(size)
    val start=bounds?.first?:0L;val end=bounds?.second?:size-1
    val head=session.method==Method.HEAD
    val input=if(head)java.io.ByteArrayInputStream(ByteArray(0)) else file.inputStream().apply{
      try{
        var remaining=start
        while(remaining>0){val n=skip(remaining);if(n<=0)throw IOException("本地音频范围不可读");remaining-=n}
      }catch(e:IOException){close();throw e}
    }
    val response=newFixedLengthResponse(if(bounds==null)Response.Status.OK else Response.Status.PARTIAL_CONTENT,"audio/mpeg",input,end-start+1).also{
      it.addHeader("Accept-Ranges","bytes");it.addHeader("Cache-Control","no-store")
      if(bounds!=null)it.addHeader("Content-Range","bytes $start-$end/$size")
    }
    return response to if(head)MusicMediaOutcome.HEAD else MusicMediaOutcome.AUDIO
  }
  companion object{
    @Volatile private var instance:MusicGateway?=null
    fun get(context:Context)=instance ?: synchronized(this){instance ?: MusicGateway(context).also{it.start();instance=it}}
  }
}
