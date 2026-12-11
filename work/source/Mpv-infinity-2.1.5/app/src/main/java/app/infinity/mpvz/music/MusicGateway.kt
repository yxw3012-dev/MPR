/* SPDX-License-Identifier: AGPL-3.0-or-later */
package app.infinity.mpvz.music

import android.content.Context
import fi.iki.elonen.NanoHTTPD
import kotlinx.coroutines.*
import okhttp3.OkHttpClient
import okhttp3.Request
import java.io.FilterInputStream
import java.io.IOException
import app.infinity.mpvz.network.awaitResponse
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
    val song=repo.find(identity) ?: return newFixedLengthResponse(Response.Status.NOT_FOUND,"text/plain","Song missing")
    val trace=MusicPlaybackTrace()
    val segment=session.parameters["segment"]?.firstOrNull()=="1"
    val pinned=if(segment&&ticket!=null)synchronized(clips){clips[ticket.id]}else null
    if(segment&&pinned==null)return newFixedLengthResponse(Response.Status.GONE,"text/plain","Segment expired")
    val snapshot=pinned?.second ?: repo.resolutionSnapshot()
    val failureKey=snapshot.failureKey(song)
    trace.record(MusicPlaybackStage.REQUEST,MusicPlaybackOutcome.START,0)
    if(!segment)repo.localAudio(identity)?.let{trace.record(MusicPlaybackStage.REQUEST,MusicPlaybackOutcome.LOCAL_HIT);return localResponse(session,it)}
    var prepared:Response?=null
    return try{runBlocking(Dispatchers.IO){
      val startup:suspend()->Response={
        val budget=musicStartupBudgetMillis(snapshot.options)
        val remaining=if(ticket!=null)repo.playbackRequests.remaining(ticket,budget) else budget
        repo.usingResolution(snapshot){withTimeout(remaining){
          repo.usingPlaybackAlternatives(song,snapshot,playback&&pinned==null,trace){serveRemote(session,song,snapshot,ticket,trace,playback,pinned?.first).also{prepared=it}}
        }}
      }
      if(ticket!=null)repo.playbackRequests.using(ticket,startup) else startup()
    }.also{prepared=null}} catch(e:CancellationException){
      prepared?.close()
      if(e is TimeoutCancellationException){
        if(playback)repo.playbackAttemptTimedOut(failureKey)
        trace.record(MusicPlaybackStage.REQUEST,MusicPlaybackOutcome.TIMEOUT)
        repo.status.value="本次点歌等待已超时，请稍后重试或切换音源"
      } else trace.record(MusicPlaybackStage.REQUEST,MusicPlaybackOutcome.CANCELLED)
      newFixedLengthResponse(Response.Status.SERVICE_UNAVAILABLE,"text/plain","Playback cancelled")
    } catch(e:Exception){
      prepared?.close()
      trace.failure(musicFailure(e))
      trace.record(MusicPlaybackStage.REQUEST,if(musicFailure(e)==MusicFailureKind.TIMEOUT)MusicPlaybackOutcome.TIMEOUT else MusicPlaybackOutcome.ERROR)
      repo.status.value="播放失败："+OnlineMusicRepository.safeMessage(e)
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
          val candidate=trace.measure(MusicPlaybackStage.CONNECT) { connect(builder.build(),config.timeoutSeconds,repo.sourcePlaybackClient(resolved,client)) }
          upstream=candidate
          trace.connected(candidate.code)
          val errorDocument=candidate.isSuccessful&&musicAudioResponseIsError(candidate.header("Content-Type"))
          val startOfAudio=candidate.code==200 || candidate.header("Content-Range").orEmpty().startsWith("bytes 0-")
          val shortAudio=candidate.isSuccessful&&!errorDocument&&session.method!=Method.HEAD&&startOfAudio&&withContext(Dispatchers.IO){
            val peek=candidate.body.source().peek()
            peek.request(MusicAudioContentCheck.PREFIX_BYTES.toLong())
            MusicAudioContentCheck.reject(peek.readByteArray(minOf(peek.buffer.size,MusicAudioContentCheck.PREFIX_BYTES.toLong())),song.duration)
          }
          if((candidate.isSuccessful&&!errorDocument&&!shortAudio)||candidate.code==416){
            repo.ensureResolutionCurrent(snapshot);currentCoroutineContext().ensureActive()
            if(ticket!=null && session.method==Method.GET && candidate.isSuccessful)repo.playbackRequests.connected(ticket)
            if(candidate.isSuccessful){
              repo.playbackLinkConnected(resolved)
              if(session.method==Method.GET)trace.candidate(musicCandidateRoute(resolved.source),MusicCandidateOutcome.USED)
            }
            if(pinned==null&&ticket!=null&&resolved.clipStartSeconds!=null&&resolved.clipEndSeconds!=null){
              synchronized(clips){clips[ticket.id]=resolved to snapshot}
              val raw="http://127.0.0.1:$listeningPort${session.uri}?segment=1"
              val edl=MusicAlternativeMatch.edl(raw,resolved.clipStartSeconds!!,resolved.clipEndSeconds!!)
              candidate.close();upstream=null
              return newFixedLengthResponse(Response.Status.OK,"text/x-edl",edl).also{it.addHeader("Cache-Control","no-store")}
            }
            break
          }
          failedStatus=if(candidate.isSuccessful)null else candidate.code
          failure=if(shortAudio)MusicResolutionException(MusicFailureKind.UNAVAILABLE,"音源返回短片段或授权提示音，已拒绝播放")
            else if(candidate.isSuccessful)MusicResolutionException(MusicFailureKind.UNAVAILABLE,"音源返回了错误页面，未提供音频")
            else musicHttpFailure(candidate.code,candidate.header("Retry-After")) ?: MusicResolutionException(MusicFailureKind.UNAVAILABLE,"音频请求失败（HTTP $failedStatus）")
          candidate.close();upstream=null
        } catch(e:CancellationException){throw e}
          catch(e:IOException){failure=if(e is MusicResolutionException)e else MusicResolutionException(if(musicResolutionTimedOut(e))MusicFailureKind.TIMEOUT else MusicFailureKind.NETWORK,"音频网络请求失败",cause=e)}
        val kind=musicFailure(failure)
        trace.candidate(musicCandidateRoute(resolved.source),MusicCandidateOutcome.REJECTED,kind)
        recordMusicCandidateConnectionFailure(resolved,kind)
        val retry=policy.afterFailure(resolved.source,failedStatus,attempt+1)
        repo.playbackLinkFailed(song,resolved,markSource=retry!=MusicConnectionRetry.REFRESH,error=failure)
        if(retry==MusicConnectionRetry.STOP)throw failure
        if(retry==MusicConnectionRetry.NEXT_SOURCE)excluded+=resolved.source
        if(fallback&&!musicSourceUsesBuiltinTransport(resolved.source))excluded+="primary.exhausted"
        trace.record(MusicPlaybackStage.CONNECT,MusicPlaybackOutcome.RETRY)
        resolved=repo.resolveInSnapshot(song,snapshot,force=true,exclude=excluded,playback=playback,trace=trace,manualRetry=ticket?.manualRetry==true)
      }
      val remote=upstream ?: error("音频链接不可用，换源次数已用完")
      val body=remote.body;val mime=body.contentType()?.toString() ?: "audio/mpeg";val length=body.contentLength()
      val incoming=object:FilterInputStream(body.byteStream()) {override fun close(){try{super.close()}finally{remote.close()}}}
      val range=remote.header("Content-Range").orEmpty()
      val whole=remote.code==200||(remote.code==206&&Regex("bytes 0-([0-9]+)/([0-9]+)").matchEntire(range)?.let{it.groupValues[1].toLong()+1==it.groupValues[2].toLong()}==true)
      val alternative=resolved.source=="bilibili"||resolved.source.startsWith("mv.")
      val stream=if(whole&&session.method==Method.GET&&!alternative)repo.audioCache.capture(song.identity,incoming,length) else incoming
      val status=Response.Status.lookup(remote.code) ?: Response.Status.OK
      val response=if(length>=0)newFixedLengthResponse(status,mime,stream,length) else newChunkedResponse(status,mime,stream)
      for(name in listOf("Content-Range","Accept-Ranges","Content-Length","Last-Modified","ETag"))remote.header(name)?.let{response.addHeader(name,it)}
      response.addHeader("Cache-Control","no-store")
      trace.record(MusicPlaybackStage.REQUEST,MusicPlaybackOutcome.OK)
      upstream=null // Ownership transfers to the streaming response; startup cancellation cannot cut it off.
      return response
    } finally { upstream?.close() }
  }
  private suspend fun connect(request:Request,timeoutSeconds:Int,http:OkHttpClient):okhttp3.Response {
    return connectMusicMedia(http.newCall(request),timeoutSeconds)
  }
  private fun localResponse(session:IHTTPSession,file:java.io.File):Response{
    val size=file.length();val range=session.headers["range"]
    val match=range?.let{Regex("bytes=(\\d*)-(\\d*)").matchEntire(it)}
    var start=0L;var end=size-1
    if(match!=null){
      val first=match.groupValues[1];val last=match.groupValues[2]
      if(first.isBlank()){val suffix=last.toLongOrNull()?:0;start=(size-suffix).coerceAtLeast(0)}else{start=first.toLongOrNull()?:size;end=last.toLongOrNull()?.coerceAtMost(size-1)?:size-1}
      if(start>=size||end<start)return newFixedLengthResponse(Response.Status.RANGE_NOT_SATISFIABLE,"text/plain","").also{it.addHeader("Content-Range","bytes */$size")}
    }
    val input=if(session.method==Method.HEAD)java.io.ByteArrayInputStream(ByteArray(0)) else file.inputStream().apply{var remaining=start;while(remaining>0){val n=skip(remaining);if(n<=0)break;remaining-=n}}
    return newFixedLengthResponse(if(match==null)Response.Status.OK else Response.Status.PARTIAL_CONTENT,"audio/mpeg",input,end-start+1).also{
      it.addHeader("Accept-Ranges","bytes");if(match!=null)it.addHeader("Content-Range","bytes $start-$end/$size")
    }
  }
  companion object{
    @Volatile private var instance:MusicGateway?=null
    fun get(context:Context)=instance ?: synchronized(this){instance ?: MusicGateway(context).also{it.start();instance=it}}
  }
}
