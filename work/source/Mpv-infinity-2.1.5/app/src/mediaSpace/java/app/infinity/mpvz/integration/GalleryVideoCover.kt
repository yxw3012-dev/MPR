package app.infinity.mpvz.integration

import android.content.Context
import android.graphics.Bitmap
import android.media.MediaMetadataRetriever
import android.net.Uri
import android.os.Build
import android.util.Size
import app.infinity.mpvz.domain.thumbnail.isMostlyDarkThumbnail
import app.infinity.mpvz.domain.thumbnail.isMostlySolidThumbnail
import app.infinity.mpvz.domain.thumbnail.scaleToThumbnailMax
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive

internal suspend fun loadGalleryVideoCover(context: Context, uri: Uri, side: Int): Bitmap? {
  if (Build.VERSION.SDK_INT >= 29 && side <= 512) {
    val thumbnail = runCatching {
      context.contentResolver.loadThumbnail(uri, Size(side, side), null)
    }.getOrNull()
    if (thumbnail != null) {
      if (thumbnail.hasVisibleContent()) return thumbnail
      thumbnail.recycle()
    }
  }

  val retriever = MediaMetadataRetriever()
  try {
    retriever.setDataSource(context, uri)
    val durationMs = retriever.extractMetadata(MediaMetadataRetriever.METADATA_KEY_DURATION)
      ?.toLongOrNull()?.coerceIn(0L, Long.MAX_VALUE / 1000L) ?: 0L
    val positions = if (durationMs > 0) {
      // Keep short clips in bounds and skip past black intros on longer clips.
      listOf(minOf(1000L, durationMs / 8), durationMs / 3, durationMs * 2 / 3, durationMs - durationMs / 8 - 1, 0L)
        .map { it.coerceIn(0L, durationMs - 1) }
        .distinct()
    } else {
      listOf(1000L, 3000L, 8000L, 0L)
    }

    for (position in positions) {
      currentCoroutineContext().ensureActive()
      val frame = runCatching {
        val timeUs = position * 1000
        val option = MediaMetadataRetriever.OPTION_CLOSEST
        if (Build.VERSION.SDK_INT >= 27) {
          retriever.getScaledFrameAtTime(timeUs, option, side, side)
        } else {
          retriever.getFrameAtTime(timeUs, option)?.scaleToThumbnailMax(side)
        }
      }.getOrNull() ?: continue

      if (frame.hasVisibleContent()) return frame
      frame.recycle()
    }
    return null
  } finally {
    retriever.release()
  }
}

private fun Bitmap.hasVisibleContent(): Boolean {
  val readable = if (config == Bitmap.Config.HARDWARE) copy(Bitmap.Config.ARGB_8888, false) ?: return false else this
  try {
    return !isMostlyDarkThumbnail(readable) || !isMostlySolidThumbnail(readable)
  } finally {
    if (readable !== this) readable.recycle()
  }
}
