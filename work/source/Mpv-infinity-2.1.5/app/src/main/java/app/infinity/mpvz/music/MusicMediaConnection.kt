/* SPDX-License-Identifier: AGPL-3.0-or-later */
package app.infinity.mpvz.music

import app.infinity.mpvz.data.network.proxy.HttpByteRange
import app.infinity.mpvz.network.awaitResponse
import java.io.Closeable
import java.io.EOFException
import java.io.FilterInputStream
import java.io.IOException
import java.io.InputStream
import java.util.concurrent.atomic.AtomicBoolean
import kotlinx.coroutines.*
import okhttp3.Call
import okhttp3.Response
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.HttpUrl.Companion.toHttpUrl
import java.util.concurrent.TimeUnit
import kotlin.coroutines.resume
import kotlin.coroutines.resumeWithException

internal data class MusicMedia(
  val response: Response, val call: Call, val whole: Boolean, val length: Long, val mime: String,
) : Closeable {
  val lifetime = MusicMediaLifetime.from(response)
  val allowsCaching: Boolean get() = lifetime.valid(System.currentTimeMillis())
  // A valid stream with no explicit freshness may serve seeks, never an automatic disk entry.
  val allowsPersistentCache: Boolean get() = allowsCaching &&
    (response.cacheControl.maxAgeSeconds > 0 || response.header("Expires") != null)
  override fun close() = response.close()

  fun stream(trace: MusicPlaybackTrace?, finished: () -> Unit, interrupted: (IOException) -> Unit): InputStream =
    object : FilterInputStream(response.body.byteStream()) {
      private val closed = AtomicBoolean()
      private var read = 0L
      private var failed = false
      private var ended = false
      private val started = System.nanoTime()

      private inline fun observe(block: () -> Int): Int {
        try {
          val n = block()
          if (n < 0 && length >= 0 && read < length) throw EOFException("媒体提前结束 $read/$length")
          if (n > 0) read += n else if (n < 0) ended = true
          return n
        } catch (e: IOException) {
          if (!failed && !call.isCanceled() && !closed.get()) {
            failed = true
            val problem = MusicResolutionException(MusicFailureKind.STREAM_INTERRUPTED,
              "上游媒体传输中断", cause = e, httpStatus = response.code)
            trace?.error(MusicPlaybackStage.STREAM, problem, nanos = System.nanoTime() - started,
              detail = "read=$read expected=$length cause=${musicFailure(e, MusicFailureKind.NETWORK)}")
            interrupted(e)
          }
          throw e
        }
      }

      override fun read(): Int {
        val one = ByteArray(1)
        return if (read(one, 0, 1) < 0) -1 else one[0].toInt() and 255
      }
      override fun read(b: ByteArray, off: Int, len: Int) = observe { `in`.read(b, off, len) }
      override fun close() {
        if (!closed.compareAndSet(false, true)) return
        try { super.close() } finally {
          finished()
          response.close()
          if (!failed) trace?.record(MusicPlaybackStage.STREAM,
            when {
              call.isCanceled() -> MusicPlaybackOutcome.CANCELLED
              read == length || ended -> MusicPlaybackOutcome.OK
              else -> MusicPlaybackOutcome.SKIPPED // The consumer closed a probe or sought elsewhere.
            }, System.nanoTime() - started, detail = "read=$read expected=$length")
        }
      }
    }
}

/** Cover both header arrival and a blocking body probe. On success only the response owner may close it. */
internal suspend fun openMusicMedia(
  call: Call,
  timeoutMillis: Long,
  expectedSeconds: Int,
  trace: MusicPlaybackTrace?,
): MusicMedia {
  var acquired: Response? = null
  val transferred = AtomicBoolean(false)
  val started = System.nanoTime()
  try {
    return withTimeout(timeoutMillis) {
      val guard = launch(Dispatchers.IO, start = CoroutineStart.UNDISPATCHED) {
        try { awaitCancellation() } finally { if (!transferred.get()) call.cancel() }
      }
      try {
        val response = call.awaitResponse()
        acquired = response
        val head = response.request.method == "HEAD"
        val range = response.request.header("Range")
        if (response.headers("Content-Range").size > 1 || response.header("Content-Encoding")?.equals("identity", true) == false)
          throw MusicResolutionException(MusicFailureKind.INVALID_MEDIA, "媒体表示不明确", httpStatus = response.code)
        if (response.code == 416) {
          val evidence = response.header("Content-Range")
          if (!musicTrusted416(range, evidence))
            throw MusicResolutionException(MusicFailureKind.INVALID_MEDIA, "上游未证实越界", httpStatus = 416)
          throw MusicResolutionException(MusicFailureKind.RANGE, "请求超出媒体长度", httpStatus = 416,
            unsatisfiedSize = evidence?.trim()?.substringAfterLast('/')?.toLongOrNull())
        }
        if (response.code !in setOf(200, 206)) throw musicHttpError(response.code, response.header("Retry-After"))
        val mime = response.header("Content-Type")?.substringBefore(';')?.trim().orEmpty().ifBlank { "application/octet-stream" }
        if (musicAudioResponseIsError(mime)) {
          throw MusicResolutionException(MusicFailureKind.INVALID_MEDIA, "服务器返回错误文档", httpStatus = response.code)
        }
        val declared = if (head) response.header("Content-Length")?.toLongOrNull() ?: -1L else response.body.contentLength()
        val contentRange = response.header("Content-Range")
        val bounds = validateMusicRange(range, response.code, contentRange, declared, head)
        val length = if (declared < 0 && response.code == 206) {
          val span = requireNotNull(contentRange).trim().substringAfter(' ').substringBefore('/')
          span.substringAfter('-').toLong() - span.substringBefore('-').toLong() + 1
        } else declared
        if (!head) {
          withContext(Dispatchers.IO) {
            val source = response.body.source()
            if (!source.request(1)) throw MusicResolutionException(MusicFailureKind.INVALID_MEDIA, "媒体响应为空")
            trace?.record(MusicPlaybackStage.FIRST_BYTE, MusicPlaybackOutcome.OK, System.nanoTime() - started,
              detail = "$mime length=$length", status = response.code)
            if (bounds.first) {
              val peek = source.peek()
              peek.request(MusicAudioContentCheck.PREFIX_BYTES.toLong())
              ensureActive()
              val size = minOf(peek.buffer.size, MusicAudioContentCheck.PREFIX_BYTES.toLong())
              val prefix = peek.readByteArray(size)
              if (bounds.second && size < 12)
                throw MusicResolutionException(MusicFailureKind.INVALID_MEDIA, "媒体长度不足", httpStatus = response.code)
              if ((bounds.second || size >= 12) && MusicAudioContentCheck.reject(prefix, expectedSeconds)) {
                throw MusicResolutionException(MusicFailureKind.INVALID_MEDIA, "媒体为错误文档、无效数据或短试听", httpStatus = response.code)
              }
              if (size >= 12) trace?.record(MusicPlaybackStage.PREFIX, MusicPlaybackOutcome.OK, System.nanoTime() - started)
            }
          }
        }
        currentCoroutineContext().ensureActive()
        trace?.record(MusicPlaybackStage.CONNECT, MusicPlaybackOutcome.OK, System.nanoTime() - started,
          detail = "$mime length=$length", status = response.code)
        transferred.set(true)
        MusicMedia(response, call, bounds.second, length, mime)
      } catch (e: Exception) {
        // OkHttp may finish a blocked read with SocketException after the deadline cancels it.
        // Preserve the coroutine's timeout/cancellation cause ahead of that secondary socket error.
        currentCoroutineContext().ensureActive()
        throw e
      } finally {
        guard.cancel()
      }
    }
  } catch (e: Throwable) {
    call.cancel()
    acquired?.close()
    if (e is TimeoutCancellationException) {
      currentCoroutineContext().ensureActive()
      throw MusicResolutionException(MusicFailureKind.TIMEOUT, "等待媒体响应或首包超时", cause = e)
    }
    throw e
  }
}

/** Return (starts at zero, represents the whole file). Never splice two encodings on a seek. */
internal fun validateMusicRange(
  request: String?, status: Int, contentRange: String?, length: Long, head: Boolean = false,
): Pair<Boolean, Boolean> {
  fun reject(): Nothing = throw MusicResolutionException(MusicFailureKind.RANGE, "不一致的音频 Range 响应", httpStatus = status)
  if (status == 200) {
    if (contentRange != null) reject()
    if (request != null && !request.trim().equals("bytes=0-", ignoreCase = true)) {
      val bounds = HttpByteRange.parse(request, length) ?: reject()
      if (bounds.start != 0L || bounds.length != length) reject()
    }
    return true to true
  }
  if (status != 206) reject()
  val match = Regex("""bytes (\d+)-(\d+)/(\d+|\*)""", RegexOption.IGNORE_CASE)
    .matchEntire(contentRange?.trim().orEmpty()) ?: reject()
  val start = match.groupValues[1].toLongOrNull() ?: reject()
  val end = match.groupValues[2].toLongOrNull() ?: reject()
  val total = if (match.groupValues[3] == "*") null else match.groupValues[3].toLongOrNull() ?: reject()
  if (end < start || end == Long.MAX_VALUE || total != null && end >= total) reject()
  if (!head && length >= 0 && length != end - start + 1) reject()
  val requested = if (request == null) 0L else if (total != null) {
    val bounds = HttpByteRange.parse(request, total) ?: reject()
    if (end > bounds.endInclusive) reject()
    bounds.start
  } else {
    val requestedEnd = request.trim().substringAfter('-')
    if (requestedEnd.isNotEmpty() && end > (requestedEnd.toLongOrNull() ?: reject())) reject()
    HttpByteRange.parseStart(request) ?: reject()
  }
  if (start != requested || (request == null && (total == null || end + 1 != total))) reject()
  return (start == 0L) to (start == 0L && end + 1 == total)
}

/** Redirects for a built-in route are confined to its own HTTPS media hosts. */
internal fun OkHttpClient.builtinMediaClient(source: String): OkHttpClient =
  newBuilder().followRedirects(false).followSslRedirects(false).retryOnConnectionFailure(false)
    .addInterceptor(MusicSourceRedirectInterceptor({ raw ->
      val secure = when (source) {
        "bilibili" -> BilibiliAudio.secure(raw)
        "account.tx" -> MusicMediaUrl.secureUrl(raw, "tx")
        "account.wy" -> MusicMediaUrl.secureUrl(raw, "wy")
        else -> null
      }
      if (secure == null || !raw.startsWith("https://")) {
        throw MusicResolutionException(MusicFailureKind.PERMISSION, "媒体目标未获授权")
      }
      secure.toHttpUrl()
    })).build()

internal class MusicMediaTransport(
  private val clientFor: (ResolvedMusic, OkHttpClient) -> OkHttpClient,
) {
  private val client = OkHttpClient.Builder().connectTimeout(4, TimeUnit.SECONDS)
    .readTimeout(15, TimeUnit.SECONDS).retryOnConnectionFailure(false).build()

  suspend fun open(
    request: MusicProxyRequest, value: ResolvedMusic, trace: MusicPlaybackTrace?, timeoutMs: Long,
  ): MusicMedia {
    if (value.expiresAtMillis?.let { it <= System.currentTimeMillis() + 1000 } == true)
      throw MusicResolutionException(MusicFailureKind.EXPIRED, "媒体授权已过期")
    val http = try {
      clientFor(value, client)
    } catch (e: CancellationException) {
      throw e
    } catch (e: IllegalArgumentException) {
      throw MusicResolutionException(MusicFailureKind.PERMISSION, "媒体地址未获授权", cause = e)
    } catch (e: IllegalStateException) {
      throw MusicResolutionException(MusicFailureKind.PERMISSION, "音源配置或授权已变化", cause = e)
    }
    val builder = Request.Builder().url(value.url)
      .header("User-Agent", "Mozilla/5.0 (Linux; Android 13) AppleWebKit/537.36 Chrome/123.0 Mobile Safari/537.36")
    value.headers.forEach { (name, field) -> builder.header(name, field) }
    builder.header("Accept-Encoding", "identity")
    request.range?.let { builder.header("Range", it) }
    if (request.head) builder.head()
    val upstream = builder.build()
    val call = http.musicCall(upstream, trace?.httpRequest(upstream.url.host, media = true))
    return openMusicMedia(call, timeoutMs, request.song.duration, trace)
  }
}

/** Transfer the successful response to its streaming owner; cancellation is failure-only. */
internal suspend fun connectMusicMedia(call:Call,timeoutSeconds:Int):Response {
  var received:Response?=null
  return try {
    withTimeout(timeoutSeconds.coerceIn(5,30)*1000L){call.awaitResponse().also{received=it}}
  }catch(e:TimeoutCancellationException){
    call.cancel();runCatching{received?.close()};currentCoroutineContext().ensureActive();throw IOException("音频连接超时",e)
  }catch(e:Exception){call.cancel();runCatching{received?.close()};throw e}
}

internal data class MusicInspectedResponse(val response:Response,val decision:MusicMediaDecision)

/** Keep cancellation wired to the original OkHttp call during blocking prefix inspection.
 * A cancelled read closes the socket immediately; a successful response keeps its body for mpv. */
private suspend fun peekMusicMedia(call:Call,response:Response,limit:Int):ByteArray=coroutineScope {
  suspendCancellableCoroutine { continuation->
    continuation.invokeOnCancellation { call.cancel() }
    launch(Dispatchers.IO) {
      try {
        val peek=response.body.source().peek()
        peek.request(limit.toLong())
        continuation.resume(peek.readByteArray(minOf(peek.buffer.size,limit.toLong())))
      }catch(e:Exception){continuation.resumeWithException(e)}
    }
  }
}
internal suspend fun inspectMusicMedia(call:Call,timeoutSeconds:Int,requestedRange:String?,head:Boolean,expectedSeconds:Int):MusicInspectedResponse {
  val response=connectMusicMedia(call,timeoutSeconds)
  try {
    val headers=musicMediaHeaders(response,requestedRange,head)
    val decision=if(headers.prefixLimit>0)musicMediaPrefix(headers,peekMusicMedia(call,response,headers.prefixLimit),expectedSeconds)else headers
    currentCoroutineContext().ensureActive()
    return MusicInspectedResponse(response,decision)
  }catch(e:Exception){call.cancel();runCatching{response.close()};throw e}
}
