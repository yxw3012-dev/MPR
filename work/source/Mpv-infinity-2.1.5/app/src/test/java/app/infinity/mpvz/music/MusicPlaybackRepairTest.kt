/* SPDX-License-Identifier: AGPL-3.0-or-later */
package app.infinity.mpvz.music

import kotlinx.serialization.json.*
import okhttp3.*
import okhttp3.HttpUrl.Companion.toHttpUrl
import okhttp3.RequestBody.Companion.toRequestBody
import okio.Buffer
import org.junit.Assert.*
import org.junit.Test
import java.lang.reflect.Proxy
import java.io.IOException

class MusicPlaybackRepairTest {
  private class Body:ResponseBody(){var closed=false;private val buffer=Buffer().writeUtf8("audio");override fun contentType():MediaType?=null;override fun contentLength()=5L;override fun source()=buffer;override fun close(){closed=true;super.close()}}
  private fun chain(initial:Request,reply:(Request,Int)->Response):Pair<Interceptor.Chain,MutableList<Request>> {
    val calls=mutableListOf<Request>()
    val call=Proxy.newProxyInstance(Call::class.java.classLoader,arrayOf(Call::class.java)){_,method,_->if(method.name=="isCanceled")false else error("Unused call operation") } as Call
    val chain=Proxy.newProxyInstance(Interceptor.Chain::class.java.classLoader,arrayOf(Interceptor.Chain::class.java)){_,method,args->when(method.name){"request"->initial;"call"->call;"proceed"->{val request=args!![0] as Request;calls+=request;reply(request,calls.size)};else->error("Unused chain operation: ${method.name}")}} as Interceptor.Chain
    return chain to calls
  }
  private fun response(request:Request,status:Int,location:String?=null,body:Body=Body())=Response.Builder().request(request).protocol(Protocol.HTTP_1_1).code(status).message("test").body(body).apply{location?.let{header("Location",it)}}.build()
  private fun interceptor(onRedirect:()->Unit={})=MusicSourceRedirectInterceptor(MusicSourceNetworkPolicy(MusicSourcePermissions(publicInternet=true))::validate,onRedirect)
  @Test fun redirectStripsCrossOriginCredentialsAndClosesIntermediateBody(){
    val start=Request.Builder().url("https://example.com/start").header("Cookie","private").header("Authorization","private").header("X-Api-Key","private").header("Referer","private").header("Range","bytes=0-").header("User-Agent","player").build()
    val intermediate=Body();val final=Body()
    val (chain,calls)=chain(start){request,n->if(n==1)response(request,302,"https://cdn.example.org/audio",intermediate)else response(request,200,body=final)}
    interceptor().intercept(chain).use{assertEquals(200,it.code);assertFalse(final.closed)}
    assertTrue(intermediate.closed);assertTrue(final.closed)
    for(header in listOf("Cookie","Authorization","X-Api-Key","Referer"))assertNull(calls[1].header(header))
    assertEquals("bytes=0-",calls[1].header("Range"));assertEquals("player",calls[1].header("User-Agent"))
  }
  @Test fun relativeSameOriginRedirectKeepsCredentials(){
    val start=Request.Builder().url("https://example.com/a/start").header("Authorization","kept").build()
    val (chain,calls)=chain(start){request,n->response(request,if(n==1)302 else 200,if(n==1)"../audio"else null)}
    interceptor().intercept(chain).close();assertEquals("https://example.com/audio",calls[1].url.toString());assertEquals("kept",calls[1].header("Authorization"))
  }
  @Test fun post303BecomesGetBut307PreservesBody(){
    for(status in listOf(303,307,308)){
      val body="payload".toRequestBody();val start=Request.Builder().url("https://example.com/start").post(body).header("Content-Type","text/plain").build()
      val (chain,calls)=chain(start){request,n->response(request,if(n==1)status else 200,if(n==1)"/end"else null)}
      interceptor().intercept(chain).close()
      if(status==303){assertEquals("GET",calls[1].method);assertNull(calls[1].body);assertNull(calls[1].header("Content-Type"))}else{assertEquals("POST",calls[1].method);assertSame(body,calls[1].body)}
    }
  }
  @Test fun crossOriginRedirectCannotReplayCredentialsFromPostBody() {
    for (status in listOf(307, 308)) {
      val start = Request.Builder().url("https://example.com/auth").post("sensitive".toRequestBody()).build()
      val body = Body()
      val (chain, calls) = chain(start) { request, _ ->
        response(request, status, "https://cdn.example.org/result", body)
      }
      val error = assertThrows(MusicResolutionException::class.java) { interceptor().intercept(chain) }
      assertEquals(MusicFailureKind.PERMISSION, error.kind)
      assertEquals(1, calls.size)
      assertTrue(body.closed)
    }
  }

  @Test fun privateDestinationAndDowngradeAreRejectedBeforeSecondRequest(){
    for(target in listOf("https://127.0.0.1/","https://[::1]/","https://198.18.0.6/","http://example.com/audio","https://user:secret@example.com/")){
      val intermediate=Body();val (chain,calls)=chain(Request.Builder().url("https://example.com/start").build()){request,_->response(request,302,target,intermediate)}
      assertThrows(IOException::class.java){interceptor().intercept(chain)};assertEquals(1,calls.size);assertTrue(intermediate.closed)
    }
  }
  @Test fun cyclesAndRedirectBudgetStopAndCloseResponses(){
    for(cycle in listOf(true,false)){
      val bodies=mutableListOf<Body>();val (chain,calls)=chain(Request.Builder().url("https://example.com/0").build()){request,n->val body=Body();bodies+=body;response(request,302,if(cycle)"/0" else "/$n",body)}
      assertThrows(IOException::class.java){interceptor().intercept(chain)};assertEquals(if(cycle)1 else 6,calls.size);assertTrue(bodies.all{it.closed})
    }
  }
  @Test fun authorizationRevocationStopsBeforeNextHop(){
    val body=Body();val (chain,calls)=chain(Request.Builder().url("https://example.com/a").build()){request,_->response(request,302,"/b",body)}
    assertThrows(IOException::class.java){interceptor{throw IllegalArgumentException("revoked")}.intercept(chain)};assertEquals(1,calls.size);assertTrue(body.closed)
  }
  @Test fun missingLocationFallsBackWithoutLeakingResponseOrLooping(){
    val body=Body();val (chain,calls)=chain(Request.Builder().url("https://example.com/start").build()){request,_->response(request,302,body=body)}
    val response=interceptor().intercept(chain);assertFalse(body.closed);response.close();assertTrue(body.closed);assertEquals(1,calls.size)
    assertEquals(MusicFailureKind.HTTP, musicHttpError(302).kind)
    assertEquals(302, musicHttpError(302).httpStatus)
  }
  private val song=OnlineSong("tx","songmid","Song",raw=buildJsonObject{put("strMediaMid","mediamid")})
  @Test fun qqAccountUsesNormalVkeyAndActualMediaId(){
    val request=QqAccountPlaybackCodec.requestQualities(song,listOf("320k"),"12345","W_X_test","98765")
    val rpc=request["req_0"]!!.jsonObject;assertEquals("music.vkey.GetVkey",rpc["module"]!!.jsonPrimitive.content)
    assertEquals("UrlGetVkey",rpc["method"]!!.jsonPrimitive.content);assertEquals("M800mediamid.mp3",rpc["param"]!!.jsonObject["filename"]!!.jsonArray[0].jsonPrimitive.content)
    assertEquals(1,request["comm"]!!.jsonObject["tmeLoginType"]!!.jsonPrimitive.int)
  }
  private fun reply(result:Int=0,path:String="file.mp3?test=1",mid:String="songmid",node:String="https://isure.stream.qqmusic.qq.com/")=buildJsonObject{
    put("code",0);putJsonObject("req_0"){put("code",0);putJsonObject("data"){put("expiration",7200);putJsonArray("sip"){add(node)};putJsonArray("midurlinfo"){add(buildJsonObject{put("result",result);put("songmid",mid);put("filename","M800mediamid.mp3");put("purl",path)})}}}
  }
  @Test fun qqResponseUsesReturnedCdnAndExpiryWithoutCookie(){
    val resolved=QqAccountPlaybackCodec.candidates(song,listOf("320k"),reply(),now=1000).first()
    assertEquals("https://isure.stream.qqmusic.qq.com/file.mp3?test=1",resolved.url);assertEquals(7201000L,resolved.expiresAtMillis)
    assertEquals("account.tx",resolved.source);assertFalse(resolved.headers.keys.any{it.equals("Cookie",true)||it.equals("Authorization",true)})
    assertTrue(QqAccountPlaybackCodec.candidates(song,listOf("320k"),reply(node="http://isure.stream.qqmusic.qq.com/")).first().url.startsWith("https://"))
  }
  @Test fun qqRefusesDeniedEmptyWrongSongAndForeignDestination(){
    for(reply in listOf(reply(result=104003),reply(path=""),reply(mid="other"),reply(node="https://example.org/"),reply(path="https://127.0.0.1/audio")))assertThrows(MusicResolutionException::class.java){QqAccountPlaybackCodec.candidates(song,listOf("320k"),reply)}
  }
}
