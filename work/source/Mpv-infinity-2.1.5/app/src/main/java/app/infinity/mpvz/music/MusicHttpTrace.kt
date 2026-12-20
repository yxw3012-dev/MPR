/* SPDX-License-Identifier: AGPL-3.0-or-later */
package app.infinity.mpvz.music

import java.io.IOException
import java.net.InetAddress
import java.net.InetSocketAddress
import java.net.Proxy
import java.util.concurrent.TimeUnit
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.jsonObject
import okhttp3.Call
import okhttp3.Connection
import okhttp3.EventListener
import okhttp3.Handshake
import okhttp3.OkHttpClient
import okhttp3.Protocol
import okhttp3.Request
import okhttp3.Response
import app.infinity.mpvz.network.awaitResponse

/** Listener lifetime is exactly one call, including redirects and connection reuse. */
internal class MusicHttpTrace(private val trace: MusicPlaybackTrace?) : EventListener() {
  private var dns = 0L
  private var connect = 0L
  private var tls = 0L
  private var headers = 0L
  private var network = false

  private fun finish(stage: MusicPlaybackStage, start: Long, error: IOException? = null) {
    if (start == 0L) return
    val duration = System.nanoTime() - start
    if (error != null) trace?.error(stage, error, default = MusicFailureKind.NETWORK, nanos = duration)
    else trace?.record(stage, MusicPlaybackOutcome.OK, duration)
  }
  override fun dnsStart(call: Call, domainName: String) { dns = System.nanoTime() }
  override fun dnsEnd(call: Call, domainName: String, inetAddressList: List<InetAddress>) {
    finish(MusicPlaybackStage.HTTP_DNS, dns)
    dns = 0
  }
  override fun connectStart(call: Call, inetSocketAddress: InetSocketAddress, proxy: Proxy) {
    network = true
    connect = System.nanoTime()
  }
  override fun secureConnectStart(call: Call) {
    // TCP handshake has finished. Excluding TLS here avoids double counting.
    finish(MusicPlaybackStage.HTTP_CONNECT, connect)
    connect = 0
    tls = System.nanoTime()
  }
  override fun secureConnectEnd(call: Call, handshake: Handshake?) {
    finish(MusicPlaybackStage.HTTP_TLS, tls)
    tls = 0
  }
  override fun connectEnd(call: Call, inetSocketAddress: InetSocketAddress, proxy: Proxy, protocol: Protocol?) {
    finish(MusicPlaybackStage.HTTP_CONNECT, connect)
    connect = 0
  }
  override fun connectionAcquired(call: Call, connection: Connection) {
    if (!network) trace?.record(MusicPlaybackStage.HTTP_CONNECT, MusicPlaybackOutcome.REUSED)
    network = false
  }
  override fun connectFailed(call: Call, inetSocketAddress: InetSocketAddress, proxy: Proxy, protocol: Protocol?, ioe: IOException) {
    if (!call.isCanceled()) {
      finish(MusicPlaybackStage.HTTP_CONNECT, connect, ioe)
      finish(MusicPlaybackStage.HTTP_TLS, tls, ioe)
    }
    connect = 0
    tls = 0
  }
  override fun requestHeadersStart(call: Call) { headers = System.nanoTime() }
  override fun responseHeadersEnd(call: Call, response: Response) {
    val duration = if (headers != 0L) System.nanoTime() - headers else null
    trace?.record(MusicPlaybackStage.HTTP_HEADERS,
      if (response.code !in 200..299) MusicPlaybackOutcome.ERROR else MusicPlaybackOutcome.OK, duration, status = response.code)
    headers = 0
  }
  override fun callFailed(call: Call, ioe: IOException) {
    if (call.isCanceled()) return
    finish(MusicPlaybackStage.HTTP_DNS, dns, ioe)
    finish(MusicPlaybackStage.HTTP_HEADERS, headers, ioe)
    dns = 0
    headers = 0
  }
}

internal fun OkHttpClient.musicCall(request: Request, trace: MusicPlaybackTrace?): Call =
  (if (trace == null) this else newBuilder().eventListener(MusicHttpTrace(trace)).build()).newCall(request)

/** Small JSON APIs only. Never apply this body guard to a streaming response handed to MPV. */
internal suspend fun OkHttpClient.musicJson(
  request: Request, json: Json, trace: MusicPlaybackTrace?, timeoutMs: Long = 15_000,
  httpFailure: (Response) -> MusicResolutionException = { musicHttpError(it.code, it.header("Retry-After")) },
): JsonObject = withContext(Dispatchers.IO) {
  val origin = request.url.let { "${it.scheme}://${it.host}:${it.port}" }
  musicSharedHttpRateLimits.remaining(origin).takeIf { it > 0 }?.let {
    throw MusicResolutionException(MusicFailureKind.RATE_LIMIT, "平台服务限流", it)
  }
  val network = trace?.httpRequest(request.url.host)
  val call = musicCall(request, network).also { it.timeout().timeout(timeoutMs, TimeUnit.MILLISECONDS) }
  withMusicRequestCancellation(call::cancel) {
    call.awaitResponse().use { response ->
      network?.record(MusicPlaybackStage.HTTP_BODY, MusicPlaybackOutcome.START, status = response.code)
      val start = System.nanoTime()
      try {
        if (!response.isSuccessful) {
          val error = httpFailure(response)
          if (error.kind == MusicFailureKind.RATE_LIMIT || error.retryAfterMillis != null) {
            musicSharedHttpRateLimits.limited(origin, error.retryAfterMillis)
          }
          throw error
        }
        val input = response.body.source()
        val limit = 4L * 1024 * 1024
        if (response.body.contentLength() > limit || input.request(limit + 1)) {
          throw MusicResolutionException(MusicFailureKind.PARSE, "平台响应过大")
        }
        currentCoroutineContext().ensureActive()
        val text = input.readUtf8().trim().removePrefix("MusicJsonCallback(").removeSuffix(");")
        val result = json.parseToJsonElement(text).jsonObject
        val code = (result["code"] as? kotlinx.serialization.json.JsonPrimitive)?.content
        network?.record(MusicPlaybackStage.HTTP_BODY, MusicPlaybackOutcome.OK, System.nanoTime() - start, code = code)
        result
      } catch (e: Exception) {
        // Reading the body can itself time out or be cancelled after successful headers.
        val failure = try {
          currentCoroutineContext().ensureActive()
          e
        } catch (cancelled: kotlinx.coroutines.CancellationException) {
          cancelled
        }
        val kind = if (failure is IOException) MusicFailureKind.NETWORK else MusicFailureKind.PARSE
        network?.error(MusicPlaybackStage.HTTP_BODY, failure, default = kind, nanos = System.nanoTime() - start,
          detail = "headers=${response.code}")
        throw failure
      }
    }
  }
}
