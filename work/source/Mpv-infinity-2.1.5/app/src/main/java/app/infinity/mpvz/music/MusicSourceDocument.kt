/* SPDX-License-Identifier: AGPL-3.0-or-later */
package app.infinity.mpvz.music

import android.content.ContentResolver
import android.net.Uri
import android.os.CancellationSignal
import java.io.InputStream
import kotlinx.coroutines.*

/** Uses the provider's cancellation signal while opening, then hands stream ownership to the reader. */
internal suspend fun openMusicSourceDocument(resolver: ContentResolver, uri: Uri): InputStream = coroutineScope {
  val signal = CancellationSignal()
  var stream: InputStream? = null
  var completed = false
  val guard = launch(start = CoroutineStart.UNDISPATCHED) {
    try { awaitCancellation() } finally { if(!completed)signal.cancel() }
  }
  try {
    val opened = withContext(Dispatchers.IO) {
      val descriptor = resolver.openAssetFileDescriptor(uri, "r", signal) ?: error("无法读取音源文件")
      try { descriptor.createInputStream().also { stream = it } } catch (error: Throwable) { descriptor.close(); throw error }
    }
    currentCoroutineContext().ensureActive()
    completed=true
    opened
  } catch (error: Throwable) { stream?.close(); throw error }
  finally { guard.cancelAndJoin() }
}
