/* SPDX-License-Identifier: AGPL-3.0-or-later */
package app.infinity.mpvz.music

import app.infinity.mpvz.network.awaitResponse
import kotlinx.coroutines.*
import okhttp3.Call
import okhttp3.Response
import java.io.IOException
import kotlin.coroutines.resume
import kotlin.coroutines.resumeWithException

/** Transfer the successful response to its streaming owner; cancellation is failure-only. */
internal suspend fun connectMusicMedia(call:Call,timeoutSeconds:Int):Response {
  var received:Response?=null
  return try {
    withTimeout(timeoutSeconds.coerceIn(5,30)*1000L){call.awaitResponse().also{received=it}}
  }catch(e:TimeoutCancellationException){
    call.cancel();runCatching{received?.close()};currentCoroutineContext().ensureActive();throw IOException("音频连接超时",e)
  }catch(e:Exception){call.cancel();runCatching{received?.close()};throw e}
}

internal data class MusicInspectedResponse(val response:Response,val decision:MusicMediaDecision)

/** Keep cancellation wired to the original OkHttp call during blocking prefix inspection.
 * A cancelled read closes the socket immediately; a successful response keeps its body for mpv. */
private suspend fun peekMusicMedia(call:Call,response:Response,limit:Int):ByteArray=coroutineScope {
  suspendCancellableCoroutine { continuation->
    continuation.invokeOnCancellation { call.cancel() }
    launch(Dispatchers.IO) {
      try {
        val peek=response.body.source().peek()
        peek.request(limit.toLong())
        continuation.resume(peek.readByteArray(minOf(peek.buffer.size,limit.toLong())))
      }catch(e:Exception){continuation.resumeWithException(e)}
    }
  }
}
internal suspend fun inspectMusicMedia(call:Call,timeoutSeconds:Int,requestedRange:String?,head:Boolean,expectedSeconds:Int):MusicInspectedResponse {
  val response=connectMusicMedia(call,timeoutSeconds)
  try {
    val headers=musicMediaHeaders(response,requestedRange,head)
    val decision=if(headers.prefixLimit>0)musicMediaPrefix(headers,peekMusicMedia(call,response,headers.prefixLimit),expectedSeconds)else headers
    currentCoroutineContext().ensureActive()
    return MusicInspectedResponse(response,decision)
  }catch(e:Exception){call.cancel();runCatching{response.close()};throw e}
}
