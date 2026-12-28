package com.mediaspace.prototype

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.util.LruCache
import androidx.compose.runtime.*
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.sync.withPermit

private val localArtworkCache = object : LruCache<String, Bitmap>(8 * 1024 * 1024) {
  override fun sizeOf(key: String, value: Bitmap) = value.allocationByteCount
}
internal val LocalArtworkRecovery=staticCompositionLocalOf<suspend (String)->String?>{{null}}
// Adjacent pages and outgoing transitions can request the same cover at once.
private val artworkLocks = Array(32) { Mutex() }
private val artworkDecoders = Semaphore(2)

private suspend fun decodeArtwork(path: String): Bitmap? = withContext(Dispatchers.IO) {
  artworkDecoders.withPermit {
    localArtworkCache.get(path)?.let { return@withPermit it }
    val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
    BitmapFactory.decodeFile(path, bounds)
    if (bounds.outWidth <= 0 || bounds.outHeight <= 0) return@withPermit null
    var sample = 1
    while (maxOf(bounds.outWidth, bounds.outHeight) / sample > 512) sample *= 2
    currentCoroutineContext().ensureActive()
    BitmapFactory.decodeFile(path, BitmapFactory.Options().apply { inSampleSize = sample })
      ?.also { localArtworkCache.put(path, it) }
  }
}

@Composable internal fun localArtwork(path: String?, recoverMissing: Boolean = true): Bitmap? {
  if (path.isNullOrBlank()) return null
  val recovery = LocalArtworkRecovery.current
  return key(path, recoverMissing) {
    val bitmap by produceState<Bitmap?>(initialValue = localArtworkCache.get(path), path) {
      if (value != null) return@produceState
      value = artworkLocks[(path.hashCode() and Int.MAX_VALUE) % artworkLocks.size].withLock {
        loadArtworkPreview(
          decode = { decodeArtwork(path) },
          recover = {
            val restored = if (recoverMissing) recovery(path) else null
            if (restored == null) null else decodeArtwork(restored)?.also {
              if (restored != path) localArtworkCache.put(path, it)
            }
          },
          releaseCache = { localArtworkCache.evictAll() },
        )
      }
    }
    bitmap
  }
}
