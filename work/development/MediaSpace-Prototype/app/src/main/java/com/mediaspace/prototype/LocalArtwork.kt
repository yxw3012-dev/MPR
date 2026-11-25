package com.mediaspace.prototype

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.util.LruCache
import androidx.compose.runtime.*
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

private val localArtworkCache = object : LruCache<String, Bitmap>(8 * 1024 * 1024) {
  override fun sizeOf(key: String, value: Bitmap) = value.allocationByteCount
}
internal val LocalArtworkRecovery=staticCompositionLocalOf<suspend (String)->String?>{{null}}
@Composable internal fun localArtwork(path: String?): Bitmap? {
  val recovery=LocalArtworkRecovery.current
  return key(path) {
  val bitmap by produceState<Bitmap?>(initialValue = path?.let{localArtworkCache.get(it)}, path) {
    value = path?.let { withContext(Dispatchers.IO) {
      localArtworkCache.get(it) ?: runCatching {
        val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        BitmapFactory.decodeFile(it, bounds)
        var sample = 1
        while (bounds.outWidth / sample > 512 || bounds.outHeight / sample > 512) sample *= 2
        BitmapFactory.decodeFile(it, BitmapFactory.Options().apply { inSampleSize = sample })
          ?.also { bitmap -> localArtworkCache.put(it, bitmap) }
      }.getOrNull()
    } }
    if(value==null&&path!=null){
      val restored=recovery(path)
      if(restored!=null)value=withContext(Dispatchers.IO){
        val bounds=BitmapFactory.Options().apply{inJustDecodeBounds=true};BitmapFactory.decodeFile(restored,bounds)
        var sample=1;while(bounds.outWidth/sample>512||bounds.outHeight/sample>512)sample*=2
        BitmapFactory.decodeFile(restored,BitmapFactory.Options().apply{inSampleSize=sample})?.also{localArtworkCache.put(path,it);localArtworkCache.put(restored,it)}
      }
    }
  }
  bitmap
  }
}
