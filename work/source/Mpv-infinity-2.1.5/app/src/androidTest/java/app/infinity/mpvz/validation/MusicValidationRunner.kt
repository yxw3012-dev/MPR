/* SPDX-License-Identifier: AGPL-3.0-or-later */
package app.infinity.mpvz.validation

import android.app.Activity
import android.app.Instrumentation
import android.os.Bundle
import android.graphics.pdf.PdfDocument
import android.graphics.Paint
import app.infinity.mpvz.music.LxRuntime
import app.infinity.mpvz.music.MusicAudioCache
import app.infinity.mpvz.ui.reader.PdfHandle
import java.net.ServerSocket
import java.net.InetAddress
import kotlinx.coroutines.*
import kotlinx.serialization.json.*
import java.io.File
import java.util.UUID

/** Native QuickJS/PDF checks only; no activities, personal accounts, source imports, or media deletion. */
class MusicValidationRunner:Instrumentation(){
  override fun onCreate(arguments:Bundle?){super.onCreate(arguments);start()}
  override fun onStart(){Thread{
    val result=Bundle()
    try{runBlocking{checkRuntime();checkPdf()};result.putString("stream","PASS V6: native protocol, HTTP headers/body, timers, cancellation, AES/RSA, PDF render\n");finish(Activity.RESULT_OK,result)}
    catch(e:Throwable){result.putString("stream","FAIL V6: ${android.util.Log.getStackTraceString(e)}\n");finish(Activity.RESULT_CANCELED,result)}
  }.start()}
  private suspend fun checkRuntime(){
    val runtime=LxRuntime(targetContext)
    // Use platform Java APIs for the fixture: release R8 may inline unused NanoHTTPD APIs.
    val fixture=ServerSocket(0,1,InetAddress.getByName("127.0.0.1"))
    val server=Thread{
      fixture.accept().use{socket->
        socket.soTimeout=5000
        val reader=socket.getInputStream().bufferedReader()
        while(true){val line=reader.readLine()?:break;if(line.isEmpty())break}
        Thread.sleep(1250)
        val body="{\"code\":200,\"url\":\"https://audio.example.test/song.mp3\"}".toByteArray()
        val header="HTTP/1.1 200 OK\r\nContent-Type: application/json\r\nX-Fixture: yes\r\nContent-Length: ${body.size}\r\nConnection: close\r\n\r\n"
        socket.getOutputStream().apply{write(header.toByteArray());write(body);flush()}
      }
    }.apply{isDaemon=true;start()}
    try{
      val script="""
        lx.on(lx.EVENT_NAMES.request, ({info})=>new Promise((resolve,reject)=>{
          lx.request('http://127.0.0.1:${fixture.localPort}/slow',{method:'GET'},(error,response,body)=>{
            if(error)return reject(error);
            if(response.statusCode!==200||response.headers['x-fixture']!=='yes'||body.code!==200)return reject(Error('Bad callback response'));
            resolve(body.url);
          });
        }));
        lx.send(lx.EVENT_NAMES.inited,{status:true,sources:{wy:{type:'music',actions:['musicUrl'],qualitys:['320k']}}});
        setInterval(()=>{},1000);
      """.trimIndent()
      val before=System.currentTimeMillis()
      val blocked=runCatching{runtime.run(script,"__sourceInfo()",10)}.exceptionOrNull()
      check(blocked is IllegalArgumentException && blocked.message.orEmpty().contains("候选脚本不能通过旧执行入口运行")){"Legacy candidate entry did not reject before evaluation"}
      val fixtureSong=app.infinity.mpvz.music.OnlineSong("wy","fixture","fixture",raw=buildJsonObject{put("songmid","fixture")})
      // Preserve the trusted local HTTP callback fixture on the builtin path. Extensions must reject loopback.
      val callback=runtime.run("", "__httpFetch('http://127.0.0.1:${fixture.localPort}/slow').promise.then(r=>{if(r.statusCode!==200||r.headers['x-fixture']!=='yes'||r.body.code!==200)throw Error('Bad callback response');return r.body.url})",10,true)
      check(callback.jsonPrimitive.content=="https://audio.example.test/song.mp3")
      val installedCode="lx.on('request',()=> 'https://audio.example.test/song.mp3'); lx.send('inited',{status:true,sources:{wy:{type:'music',actions:['musicUrl'],qualitys:['320k']}}}); setInterval(()=>{},1000);"
      val digest=app.infinity.mpvz.music.musicSourceDigest(installedCode.toByteArray())
      val grant=app.infinity.mpvz.music.MusicSourceAuthorization("fixture",digest,app.infinity.mpvz.music.MusicSourcePermissions(),app.infinity.mpvz.music.MUSIC_SOURCE_POLICY_VERSION,"fixture-consent",1)
      var installed:app.infinity.mpvz.music.MusicSource?=app.infinity.mpvz.music.MusicSource("fixture","fixture","1",digest=digest,authorization=grant)
      val restricted=LxRuntime(targetContext){installed}
      val initialized=restricted.initializeSource("fixture",installedCode)
      check(app.infinity.mpvz.music.musicSourceCompatiblePlatforms(initialized).containsKey("wy"))
      val value=restricted.runInstalledSource("fixture",installedCode,fixtureSong,"320k",10)
      installed=installed!!.copy(authorization=null)
      check(runCatching{restricted.runInstalledSource("fixture",installedCode,fixtureSong,"320k",10)}.isFailure)
      check(value.jsonPrimitive.content=="https://audio.example.test/song.mp3")
      check(System.currentTimeMillis()-before>=1100){"Request returned before delayed fixture"}
      val unicode=runtime.run("","Buffer.from('中文音源 📚').toString('utf8')",10,true)
      check(unicode.jsonPrimitive.content=="中文音源 📚")
      val crypto=runtime.run("","__require('utils/musicSdk/wy/utils/crypto').weapi({fixture:true})",10,true).jsonObject
      check(crypto["encSecKey"]!!.jsonPrimitive.content.length==256)
      val delayed=runtime.run("","new Promise(r=>setTimeout(()=>r('done'),100))",10,true)
      check(delayed.jsonPrimitive.content=="done")
      val cancelled=CoroutineScope(currentCoroutineContext()).async{runtime.run("","new Promise(()=>{})",10,true)}
      delay(150);cancelled.cancelAndJoin();check(cancelled.isCancelled)
    }finally{fixture.close();server.join(1000)}
  }
  private suspend fun checkPdf(){
    val file=File(targetContext.cacheDir,"v6-pdf-${UUID.randomUUID()}.pdf")
    try{
      val doc=PdfDocument()
      try{val page=doc.startPage(PdfDocument.PageInfo.Builder(400,600,1).create());page.canvas.drawText("V6 PDF fixture",25f,60f,Paint().apply{textSize=22f});doc.finishPage(page);file.outputStream().use{doc.writeTo(it)}}finally{doc.close()}
      PdfHandle(file).use{pdf->check(pdf.count==1);val bitmap=pdf.render(0,600);check(bitmap.width==600&&bitmap.height==900);bitmap.recycle()}
    }finally{file.delete()}
  }
}
