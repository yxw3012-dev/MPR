/* SPDX-License-Identifier: AGPL-3.0-or-later */
package app.infinity.mpvz.music

import app.infinity.mpvz.network.awaitResponse
import kotlinx.coroutines.*
import okhttp3.Call
import okhttp3.Response
import java.io.IOException

/** Transfer the successful response to its streaming owner; cancellation is failure-only. */
internal suspend fun connectMusicMedia(call:Call,timeoutSeconds:Int):Response=try {
  withTimeout(timeoutSeconds.coerceIn(5,30)*1000L){call.awaitResponse()}
}catch(e:TimeoutCancellationException){call.cancel();currentCoroutineContext().ensureActive();throw IOException("音频连接超时",e)}
 catch(e:Exception){call.cancel();throw e}
