/* SPDX-License-Identifier: AGPL-3.0-or-later */
package app.infinity.mpvz.music

import app.infinity.mpvz.network.awaitResponse
import kotlinx.coroutines.*
import okhttp3.OkHttpClient
import okhttp3.Request
import java.util.concurrent.TimeUnit

/** Phase A preserves existing transport limits; destination and redirect policies remain future work. */
internal class MusicSourceRemoteFetcher(private val client: OkHttpClient = defaultClient) {
  suspend fun fetch(raw: String): MusicSourceRemoteContent = musicSourceStaticOperation {
    val call = client.newCall(Request.Builder().url(validateMusicSourceUrl(raw)).build())
    withMusicRequestCancellation(call::cancel) {
      call.awaitResponse().use { response ->
        check(response.isSuccessful) { "音源下载失败（HTTP ${response.code}）" }
        require(response.body.contentLength() <= 2L * 1024 * 1024) { "音源文件最大支持 2 MiB" }
        val urls=generateSequence(response){it.priorResponse}.map{it.request.url.toString()}.toList().asReversed()
        MusicSourceRemoteContent(response.body.byteStream().use { readMusicSourceBytes(it) }, response.request.url.toString(),urls)
      }
    }
  }
  companion object {
    internal val defaultClient = OkHttpClient.Builder().connectTimeout(10, TimeUnit.SECONDS).callTimeout(25, TimeUnit.SECONDS).build()
  }
}
