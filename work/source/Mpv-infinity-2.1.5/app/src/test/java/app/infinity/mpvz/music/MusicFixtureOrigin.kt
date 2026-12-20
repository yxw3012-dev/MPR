/* SPDX-License-Identifier: AGPL-3.0-or-later */
package app.infinity.mpvz.music

import app.infinity.mpvz.data.network.proxy.HttpByteRange
import fi.iki.elonen.NanoHTTPD
import java.io.ByteArrayInputStream
import java.io.Closeable
import java.net.Proxy
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicLong
import okhttp3.OkHttpClient
import okhttp3.ResponseBody
import okio.Buffer
import okio.ForwardingSource
import okio.buffer

/** The only substitute for an online service is a bound loopback origin and the URL producer. */
internal class MusicFixtureOrigin(val data: ByteArray) : NanoHTTPD("127.0.0.1", 0), Closeable {
  private val dispatcher = okhttp3.Dispatcher()
  private val connections = okhttp3.ConnectionPool()
  val firstAudio = AtomicLong()
  val bytesRead = AtomicLong()
  private val mime = when (data.take(4).toByteArray().decodeToString()) {
    "fLaC" -> "audio/flac"
    "OggS" -> "audio/ogg"
    else -> "audio/mpeg"
  }
  val calls = CopyOnWriteArrayList<String>()
  val entered = CountDownLatch(1)
  val unblock = CountDownLatch(1)
  @Volatile var droppedAfterPlayback = false
    private set

  init { start() }

  fun link(path: String) = "http://127.0.0.1:$listeningPort/$path?token=fixtureSecret"

  override fun serve(session: IHTTPSession): Response {
    val path = session.uri.removePrefix("/")
    calls += path
    val range = session.headers["range"]?.let { HttpByteRange.parse(it, data.size.toLong()) }
    when (path) {
      "short-text" -> return newFixedLengthResponse(Response.Status.OK, "audio/mpeg", "oops")
      "head-error" -> if (session.method == Method.HEAD) return newFixedLengthResponse(Response.Status.METHOD_NOT_ALLOWED, "text/plain", "")
      "502" -> return newFixedLengthResponse(object : Response.IStatus {
        override fun getRequestStatus() = 502
        override fun getDescription() = "502 Bad Gateway"
      }, "text/plain", "down")
      "auth" -> return newFixedLengthResponse(Response.Status.FORBIDDEN, "text/plain", "denied")
      "document" -> return newFixedLengthResponse(Response.Status.OK, "audio/mpeg", """{"msg":"denied"}""")
      "bad-range" -> return newFixedLengthResponse(Response.Status.PARTIAL_CONTENT, "audio/ogg",
        ByteArrayInputStream(data), data.size.toLong()).apply { addHeader("Content-Range", "bytes 0-5/10") }
    }
    val start = range?.start?.toInt() ?: 0
    val length = range?.length?.toInt() ?: data.size
    if (path == "drop" && unblock.count == 0L || path == "truncated" && start >= 5_000) {
      return newFixedLengthResponse(Response.Status.SERVICE_UNAVAILABLE, "text/plain", "interrupted")
    }
    val bytes = when (path) {
      // Enough non-document bytes to pass the bounded header probe, no decodable audio frames.
      "truncated" -> ByteArray(5_000) { ((it * 13 + 7) % 251).toByte() }
      "corrupt" -> ByteArray(data.size) { ((it * 13 + 7) % 251).toByte() }
      else -> data
    }
    val body = object : ByteArrayInputStream(bytes, start, length) {
      override fun read(b: ByteArray, off: Int, len: Int): Int {
        // Let MPV read any index at the very end, but hold the main transfer at ~2.5s of MP3.
        // A very fast local connection must not cut off the stream before the decoder can start.
        val cut = 96 * 1024
        if (path == "drop" && start < cut) {
          if (pos < cut) return super.read(b, off, minOf(len, cut - pos))
          if (unblock.await(6, TimeUnit.SECONDS)) droppedAfterPlayback = true
          return -1
        }
        if (path == "hang" || path == "one-byte") {
          if (path == "one-byte" && available() == length) return super.read(b, off, 1)
          entered.countDown()
          unblock.await(5, TimeUnit.SECONDS)
        }
        return super.read(b, off, len)
      }
    }
    val status = if (range != null) Response.Status.PARTIAL_CONTENT else Response.Status.OK
    return newFixedLengthResponse(status, mime, body, length.toLong()).apply {
      addHeader("Accept-Ranges", "bytes")
      addHeader("Connection", "close")
      if (range != null) addHeader("Content-Range", "bytes ${range.start}-${range.endInclusive}/${this@MusicFixtureOrigin.data.size}")
    }
  }

  // Identical client probe for old and new. Ignore the body of an error (including mislabelled JSON).
  fun client(base: OkHttpClient) = base.newBuilder().proxy(Proxy.NO_PROXY).dispatcher(dispatcher)
    .connectionPool(connections).addInterceptor { chain ->
      val response = chain.proceed(chain.request())
      if (chain.request().url.encodedPath != "/ok" || !response.isSuccessful) return@addInterceptor response
      val actual = response.body
      val measured = object : ForwardingSource(actual.source()) {
        override fun read(sink: Buffer, byteCount: Long): Long {
          val count = super.read(sink, byteCount)
          if (count > 0) {
            firstAudio.compareAndSet(0, System.nanoTime())
            bytesRead.addAndGet(count)
          }
          return count
        }
      }.buffer()
      response.newBuilder().body(object : ResponseBody() {
        override fun contentType() = actual.contentType()
        override fun contentLength() = actual.contentLength()
        override fun source() = measured
      }).build()
    }.build()

  override fun close() {
    unblock.countDown()
    stop()
    dispatcher.cancelAll()
    connections.evictAll()
    dispatcher.executorService.shutdown()
  }
}
