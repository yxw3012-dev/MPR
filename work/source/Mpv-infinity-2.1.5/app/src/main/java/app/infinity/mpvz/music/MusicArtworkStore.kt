/* SPDX-License-Identifier: AGPL-3.0-or-later */
package app.infinity.mpvz.music

import android.content.Context
import android.graphics.BitmapFactory
import android.util.AtomicFile
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.size
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import app.infinity.mpvz.network.awaitResponse
import app.infinity.mpvz.ui.icons.Icon
import app.infinity.mpvz.ui.icons.Icons
import coil3.compose.AsyncImage
import kotlinx.coroutines.*
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit
import okhttp3.OkHttpClient
import okhttp3.Request
import java.io.File
import java.security.MessageDigest
import java.util.concurrent.TimeUnit

/** Bounded private disk cache shared by music lists and the player. */
object MusicArtworkStore {
  private val slots=Semaphore(3)
  private val locks=Array(16){Mutex()}
  private val client=OkHttpClient.Builder().callTimeout(15,TimeUnit.SECONDS).build()
  private fun file(context:Context,url:String):File {
    val key=MessageDigest.getInstance("SHA-256").digest(MusicArtworkCachePolicy.requestUrl(url).toByteArray()).joinToString(""){"%02x".format(it)}
    return File(context.filesDir,"music_covers/$key.image")
  }
  fun cached(context:Context,url:String)=file(context,url).takeIf{MusicArtworkCachePolicy.existing(it.path)!=null}?.also{it.setLastModified(System.currentTimeMillis())}
  /** A recoverable address, not a claim that the evictable cache file exists. */
  fun expectedPath(context:Context,url:String):String?=if(url.startsWith("https://")||url.startsWith("http://"))file(context,url).absolutePath else null
  suspend fun resolve(context:Context,coverUrl:String):File?=withContext(Dispatchers.IO){
    val url=MusicArtworkCachePolicy.requestUrl(coverUrl)
    if(!url.startsWith("https://")&&!url.startsWith("http://"))return@withContext null
    cached(context,url)?.let{return@withContext it}
    locks[(url.hashCode() and Int.MAX_VALUE)%locks.size].withLock{
      cached(context,url)?.let{return@withLock it}
      slots.withPermit{
        var pending:File?=null
        try{
          val request=Request.Builder().url(url).header("User-Agent","Mozilla/5.0").apply{if(url.contains("hdslb.com"))header("Referer","https://www.bilibili.com/")}.build()
          val target=file(context,url);target.parentFile!!.mkdirs()
          val download=File.createTempFile("cover-",".download",target.parentFile!!);pending=download
          client.newCall(request).awaitResponse().use{r->
            check(r.isSuccessful)
            r.body.byteStream().use{input->download.outputStream().use{output->
              MusicArtworkDownloadPolicy.copy(input,output,r.body.contentLength()){ensureActive()}
            }}
          }
          val bounds=BitmapFactory.Options().apply{inJustDecodeBounds=true};BitmapFactory.decodeFile(download.absolutePath,bounds)
          check(bounds.outWidth in 1..20000&&bounds.outHeight in 1..20000)
          val atomic=AtomicFile(target);val stream=atomic.startWrite()
          try{download.inputStream().use{it.copyTo(stream)};ensureActive();atomic.finishWrite(stream)}catch(e:Exception){atomic.failWrite(stream);throw e}
          trim(target.parentFile!!);target
        }catch(e:CancellationException){throw e}catch(_:Exception){null}finally{pending?.delete()}
      }
    }
  }
  private fun trim(dir:File)=MusicArtworkCachePolicy.trim(dir)
  fun decodePlayerImage(file:File):android.graphics.Bitmap? {
    val bounds=BitmapFactory.Options().apply{inJustDecodeBounds=true};BitmapFactory.decodeFile(file.absolutePath,bounds)
    val options=BitmapFactory.Options().apply{inSampleSize=1;while(bounds.outWidth/inSampleSize>1024||bounds.outHeight/inSampleSize>1024)inSampleSize*=2}
    return BitmapFactory.decodeFile(file.absolutePath,options)
  }
  suspend fun clear(context:Context)=withContext(Dispatchers.IO){File(context.filesDir,"music_covers").listFiles().orEmpty().filter{it.extension=="image"}.forEach{it.delete()}}
}

@Composable fun MusicCover(url:String?,modifier:Modifier=Modifier,description:String?=null){
  val context=LocalContext.current
  val image by produceState<File?>(initialValue=null,key1=url){value=null;value=url?.let{MusicArtworkStore.resolve(context,it)}}
  if(image!=null)AsyncImage(model=image,contentDescription=description,modifier=modifier,contentScale=ContentScale.Crop)
  else Box(modifier,contentAlignment=Alignment.Center){Icon(Icons.RoundedFilled.Audiotrack,description,modifier=Modifier.size(24.dp),tint=MaterialTheme.colorScheme.onSurfaceVariant)}
}
