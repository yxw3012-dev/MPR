/* SPDX-License-Identifier: AGPL-3.0-or-later */
package app.infinity.mpvz.music

import kotlinx.coroutines.*
import okhttp3.*
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.ResponseBody.Companion.toResponseBody
import okio.Buffer
import okio.BufferedSource
import okio.Source
import okio.Timeout
import okio.buffer
import org.junit.Assert.*
import org.junit.Test
import java.io.IOException
import java.lang.reflect.Proxy
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger

class MusicMediaResponsePolicyTest {
  private val bytes=byteArrayOf(0x49,0x44,0x33,0,0,0,0,0)
  private fun response(code:Int,range:String?=null,reported:String?=null,head:Boolean=false,
    body:ResponseBody=bytes.toResponseBody("audio/mpeg".toMediaType()),lengthHeader:Long?=null):Response {
    val request=Request.Builder().url("https://example.invalid/media").apply{if(range!=null)header("Range",range);if(head)this.head()}.build()
    return Response.Builder().request(request).protocol(Protocol.HTTP_1_1).code(code).message("fixture").body(body)
      .apply{if(reported!=null)header("Content-Range",reported);if(lengthHeader!=null)header("Content-Length",lengthHeader.toString())}.build()
  }
  private fun call(response:Response,onCancel:()->Unit={}):Call =
    Proxy.newProxyInstance(Call::class.java.classLoader,arrayOf(Call::class.java)){proxy,method,args->
      when(method.name){
        "enqueue"->{(args!![0] as Callback).onResponse(proxy as Call,response);Unit}
        "cancel"->{onCancel();Unit}
        else->error("Unexpected fake call operation")
      }
    } as Call
  private fun body(source:Source,length:Long=-1):ResponseBody=object:ResponseBody(){
    private val buffered=source.buffer()
    override fun contentType()="audio/mpeg".toMediaType()
    override fun contentLength()=length
    override fun source():BufferedSource=buffered
  }
  @Test fun validUnsatisfiableRangeIsRelayedButNotAudioOrChapter()=runBlocking {
    val request="bytes=100-"
    val response=response(416,request,"bytes */100")
    val checked=inspectMusicMedia(call(response),5,request,false,180)
    checked.response.use {
      assertEquals(MusicMediaOutcome.RANGE_UNSATISFIABLE,checked.decision.outcome)
      assertEquals(MusicPlaybackOutcome.RANGE_UNSATISFIABLE,checked.decision.traceOutcome)
      assertEquals("bytes */100",it.header("Content-Range"))
      assertFalse(checked.decision.verifiedAudio);assertFalse(checked.decision.canBuildEdl)
      assertEquals(0,checked.decision.prefixLimit)
    }
    assertTrue(musicTrusted416("bytes=-0","bytes */100"))
    assertTrue(musicTrusted416("bytes=101-102,200-","bytes */100"))
    assertFalse(musicTrusted416("bytes=0-10,200-","bytes */100"))
  }
  @Test fun untrusted416IsRejectedAndOnlyPermittedPolicyCanTryAnotherCandidate()=runBlocking {
    for((range,reported) in listOf(null to "bytes */100","bytes=0-" to "bytes */100",
      "bytes=100-" to null,"bytes=100-" to "bytes 0-1/100","bytes=0-" to "bytes */0")){
      val checked=inspectMusicMedia(call(response(416,range,reported)),5,range,false,180)
      checked.response.use{
        assertEquals(MusicMediaOutcome.REJECTED,checked.decision.outcome)
        assertEquals(MusicPlaybackOutcome.ERROR,checked.decision.traceOutcome)
        assertEquals(MusicMediaRejection.INVALID_RANGE,checked.decision.rejection)
        assertFalse(checked.decision.canBuildEdl)
        assertEquals(MusicConnectionRetry.NEXT_SOURCE,MusicConnectionPolicy(true,4,"",false).afterFailure("fixture",checked.decision.retryStatus,1))
        assertEquals(MusicConnectionRetry.STOP,MusicConnectionPolicy(true,4,"fixture").afterFailure("fixture",checked.decision.retryStatus,1))
        assertEquals(MusicConnectionRetry.STOP,MusicConnectionPolicy(true,1,"").afterFailure("fixture",checked.decision.retryStatus,1))
      }
    }
  }
  @Test fun malformedClientRangeDoesNotConsumeAnotherCandidate()=runBlocking {
    val range="bytes=9-2"
    val checked=inspectMusicMedia(call(response(416,range,"bytes */8")),5,range,false,180)
    checked.response.use{
      assertEquals(MusicMediaOutcome.REJECTED,checked.decision.outcome)
        assertEquals(MusicPlaybackOutcome.ERROR,checked.decision.traceOutcome)
      assertFalse(checked.decision.canBuildEdl)
      assertEquals(MusicConnectionRetry.STOP,MusicConnectionPolicy(true,4,"",false).afterFailure("fixture",checked.decision.retryStatus,1))
    }
  }
  @Test fun coherent206And200KeepPrefixIntactAndOnlyWholeMediaCanBeCached()=runBlocking {
    val range="bytes=10-17"
    val partial=inspectMusicMedia(call(response(206,range,"bytes 10-17/100")),5,range,false,180)
    partial.response.use{
      assertTrue(partial.decision.verifiedAudio);assertFalse(partial.decision.whole)
      assertEquals(8L,partial.decision.declaredLength)
      assertArrayEquals(bytes,it.body.bytes())
    }
    val zero="bytes=0-"
    val complete=inspectMusicMedia(call(response(206,zero,"bytes 0-7/8")),5,zero,false,180)
    complete.response.use{
      assertTrue(complete.decision.whole);assertTrue(complete.decision.canBuildEdl)
      assertArrayEquals(bytes,it.body.bytes())
    }
    val normal=inspectMusicMedia(call(response(200)),5,null,false,180)
    normal.response.use{assertTrue(normal.decision.verifiedAudio);assertTrue(normal.decision.whole);assertArrayEquals(bytes,it.body.bytes())}
  }
  @Test fun malformedPartialEmptySuccessAndErrorDocumentCannotBeSelectedAsAudio()=runBlocking {
    val cases=listOf(
      response(206,"bytes=10-17","bytes 0-7/100"),
      response(206,"bytes=0-","bytes 0-12/13"),
      response(206,null,"bytes 0-7/8"),
      response(200,reported="bytes 0-7/20"),
      response(204,body=ByteArray(0).toResponseBody()),
      response(200,body=ByteArray(0).toResponseBody()),
      response(200,body=body(Buffer())),
      response(200,body="{\"error\":true}".toResponseBody("application/octet-stream".toMediaType())),
      response(200,body="oops".toResponseBody("application/json".toMediaType())))
    for(r in cases){
      val checked=inspectMusicMedia(call(r),5,r.request.header("Range"),false,180)
      checked.response.use{
        assertEquals(MusicMediaOutcome.REJECTED,checked.decision.outcome)
        assertEquals(MusicPlaybackOutcome.ERROR,checked.decision.traceOutcome)
        assertFalse(checked.decision.canBuildEdl)
      }
    }
  }
  @Test fun headIsMetadataNotAConnectedCandidateOrEdl()=runBlocking {
    val head=response(200,head=true,body=ByteArray(0).toResponseBody(),lengthHeader=100)
    val result=inspectMusicMedia(call(head),5,null,true,180)
    result.response.use{
      assertEquals(MusicMediaOutcome.HEAD,result.decision.outcome)
      assertEquals(MusicPlaybackOutcome.HEAD_RESPONSE,result.decision.traceOutcome)
      assertFalse(result.decision.verifiedAudio);assertFalse(result.decision.canBuildEdl)
    }
  }
  @Test fun readFailureClosesFailedResponseAndDoesNotCancelSuccessfulTransfer()=runBlocking {
    val closed=AtomicInteger();val cancelled=AtomicInteger()
    val broken=object:Source{
      override fun timeout()=Timeout.NONE
      override fun read(sink:Buffer,byteCount:Long):Long=throw IOException("fixture read failure")
      override fun close(){closed.incrementAndGet()}
    }
    try{inspectMusicMedia(call(response(200,body=body(broken))){cancelled.incrementAndGet()},5,null,false,180);fail("expected IO error")}
    catch(_:IOException){}
    assertTrue(closed.get()>0);assertTrue(cancelled.get()>0)
    val goodCancelled=AtomicInteger()
    val good=inspectMusicMedia(call(response(200)){goodCancelled.incrementAndGet()},5,null,false,180)
    good.response.use{assertArrayEquals(bytes,it.body.bytes())}
    assertEquals(0,goodCancelled.get())
  }
  @Test fun cancellingBlockedPrefixCancelsCallAndClosesResponse()=runBlocking {
    val entered=CompletableDeferred<Unit>();val release=CountDownLatch(1);val cancelled=AtomicInteger();val closed=AtomicInteger()
    val blocked=object:Source{
      override fun timeout()=Timeout.NONE
      override fun read(sink:Buffer,byteCount:Long):Long {
        entered.complete(Unit)
        if(!release.await(5,TimeUnit.SECONDS))throw IOException("fixture deadline")
        throw IOException("fixture cancelled")
      }
      override fun close(){closed.incrementAndGet();release.countDown()}
    }
    val task=launch { inspectMusicMedia(call(response(200,body=body(blocked))){cancelled.incrementAndGet();release.countDown()},5,null,false,180) }
    try {
      withTimeout(2_000){entered.await();task.cancelAndJoin()}
      assertTrue(task.isCancelled);assertTrue(cancelled.get()>0);assertTrue(closed.get()>0)
    }finally{release.countDown();task.cancelAndJoin()}
  }
}
