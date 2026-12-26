/* SPDX-License-Identifier: AGPL-3.0-or-later */
package app.infinity.mpvz.music

import app.infinity.mpvz.data.network.proxy.HttpByteRange
import fi.iki.elonen.NanoHTTPD
import java.io.ByteArrayInputStream
import java.io.File
import java.io.IOException
import java.security.SecureRandom
import java.util.Base64
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.TimeoutCancellationException
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withTimeout

internal data class MusicProxyRequest(
  val song: OnlineSong, val ticket: MusicPlaybackRequests.Ticket?, val trace: MusicPlaybackTrace,
  val head: Boolean, val range: String?, val segment: Boolean,
)

internal data class MusicProxyMedia(val source: MusicPlayingSource, val remote: MusicMedia? = null)

internal interface MusicProxyBackend {
  val requests: MusicPlaybackRequests
  fun song(identity: String): OnlineSong?
  suspend fun prepare(request: MusicProxyRequest): MusicProxyMedia
  fun selected(request: MusicProxyRequest, source: MusicPlayingSource)
  val audioCache: MusicAudioCache? get() = null
  fun current(source: MusicPlayingSource): Boolean = true
  fun failed(error: Throwable)
}

/**
 * Capability URL, scoped to a single playback generation. A seek reopens the selected representation,
 * never a different encoding at the old byte position. Downloads do not participate in selection.
 */
internal class MusicMediaProxy(private val backend: MusicProxyBackend) : NanoHTTPD("127.0.0.1", 0) {
  private val requests get() = backend.requests
  private val secret = Base64.getUrlEncoder().withoutPadding().encodeToString(ByteArray(32).also(SecureRandom()::nextBytes))

  fun url(identity: String, ticket: MusicPlaybackRequests.Ticket?): String {
    require(identity.startsWith("lxmusic://") && (ticket == null || ticket.identity == identity))
    val route = ticket?.let { "play/${it.id}" } ?: "download"
    val song = Base64.getUrlEncoder().withoutPadding().encodeToString(identity.toByteArray())
    return "http://127.0.0.1:$listeningPort/$secret/$route/$song"
  }

  // The loopback protocol serves identity bytes. NanoHTTPD otherwise writes gzip framing even for HEAD.
  override fun useGzipWhenAccepted(response: Response) = false

  override fun serve(session: IHTTPSession): Response {
    val head = session.method == Method.HEAD
    if (!head && session.method != Method.GET) return plain(Response.Status.METHOD_NOT_ALLOWED)
    val path = session.uri.split('/')
    if (path.size !in 4..5 || path[0].isNotEmpty() || path[1] != secret || path.last().length > 4096)
      return plain(Response.Status.NOT_FOUND)
    val playback = path.size == 5 && path[2] == "play"
    if (!playback && !(path.size == 4 && path[2] == "download")) return plain(Response.Status.NOT_FOUND)
    val identity = try { Base64.getUrlDecoder().decode(path.last()).toString(Charsets.UTF_8) }
      catch (_: IllegalArgumentException) { return plain(Response.Status.NOT_FOUND) }
    if (!identity.startsWith("lxmusic://")) return plain(Response.Status.NOT_FOUND)
    val ticket = if (playback) path[3].toLongOrNull()?.let { requests.ticket(it, identity) }
      ?: return plain(Response.Status.GONE) else null
    val song = backend.song(identity) ?: run {
      ticket?.trace?.error(MusicPlaybackStage.PROXY, MusicResolutionException(MusicFailureKind.NOT_FOUND, "歌曲不在曲库中"), MusicLayer.PROXY)
      if (ticket != null) ticket.exhausted = true
      return plain(Response.Status.NOT_FOUND)
    }
    val range = session.headers["range"]
    if (range != null && (range.length > 64 || !validRange.matches(range))) return plain(Response.Status.RANGE_NOT_SATISFIABLE)
    val segment = session.parameters["segment"]?.firstOrNull() == "1"
    if (segment && ticket?.source?.resolved?.clipStartSeconds == null) return plain(Response.Status.GONE)
    val trace = ticket?.trace ?: MusicPlaybackTrace()
    trace.identify(song)
    val request = MusicProxyRequest(song, ticket, trace, head, range, segment)
    if (ticket?.exhausted == true) return plain(Response.Status.SERVICE_UNAVAILABLE)
    val start = System.nanoTime()
    val detail = "method=${session.method} range=${range ?: "full"} segment=$segment"
    trace.record(MusicPlaybackStage.PROXY, MusicPlaybackOutcome.START, detail = detail)
    var pending: Response? = null
    try {
      val result = runBlocking(Dispatchers.IO) {
        suspend fun prepare(): Response {
          if (ticket?.exhausted == true) return plain(Response.Status.SERVICE_UNAVAILABLE)
          val pinned = ticket?.source
          if (ticket != null && pinned != null && range != null && !head &&
            (segment || pinned.resolved?.clipStartSeconds == null) && backend.current(pinned)) {
            ticket.window.slice(range)?.let { cached ->
              requests.ensureCurrent(ticket)
              pinned.trace.record(MusicPlaybackStage.CACHE, MusicPlaybackOutcome.CACHE_HIT,
                System.nanoTime() - start, detail = "ticket-suffix $range", status = 206)
              return newFixedLengthResponse(Response.Status.PARTIAL_CONTENT, cached.mime, cached.input, cached.range.length)
                .noStore().apply {
                  addHeader("Accept-Ranges", "bytes")
                  addHeader("Content-Range", "bytes ${cached.range.start}-${cached.range.endInclusive}/${cached.total}")
                }
            }
          }
          if (ticket != null && pinned?.admission != null && !head && backend.current(pinned)) {
            backend.audioCache?.reuse(pinned.admission) { local(request, it) }?.let { cached ->
              pending = cached
              requests.ensureCurrent(ticket)
              val status = cached.status.requestStatus
              pinned.trace.record(MusicPlaybackStage.CACHE, if (status == 416) MusicPlaybackOutcome.REJECTED
                else MusicPlaybackOutcome.CACHE_HIT, System.nanoTime() - start,
                detail = "ticket-file ${range ?: "full"}", status = status)
              return cached
            }
          }
          val media = backend.prepare(request)
          try {
            currentCoroutineContext().ensureActive()
            if (ticket != null) requests.ensureCurrent(ticket)
            val response = respond(session, request, media)
            pending = response
            if (ticket != null && !head && response.status.requestStatus in 200..299) {
              requests.ifCurrent(ticket) {
                if (ticket.source == null) {
                  ticket.source = media.source
                  media.source.trace.selected(media.source.resolved?.quality.orEmpty())
                  backend.selected(request, media.source)
                }
              }
              requests.ensureCurrent(ticket)
            }
            if (response.status.requestStatus == 416) {
              media.source.trace.error(MusicPlaybackStage.PROXY,
                MusicResolutionException(MusicFailureKind.RANGE, "本地资源范围无效", httpStatus = 416),
                MusicLayer.PROXY, nanos = System.nanoTime() - start)
            } else {
              media.source.trace.record(MusicPlaybackStage.PROXY, MusicPlaybackOutcome.OK,
                System.nanoTime() - start, status = response.status.requestStatus)
            }
            return response
          } catch (e: Throwable) {
            media.remote?.close()
            throw e
          }
        }
        if (ticket == null) prepare() else requests.using(ticket) {
          withTimeout(requests.remaining(ticket, MUSIC_STARTUP_MS)) { ticket.gate.withLock { prepare() } }
        }
      }
      pending = null
      return result
    } catch (e: Exception) {
      val kind = musicFailure(e, MusicFailureKind.PROXY)
      val status = when {
        kind == MusicFailureKind.RANGE -> Response.Status.RANGE_NOT_SATISFIABLE
        e is CancellationException && e !is TimeoutCancellationException -> Response.Status.GONE
        else -> Response.Status.SERVICE_UNAVAILABLE
      }
      if (ticket != null) requests.ifCurrent(ticket) {
        val layer = when {
          kind == MusicFailureKind.PROXY -> MusicLayer.PROXY
          kind in setOf(MusicFailureKind.BUDGET, MusicFailureKind.NO_ROUTE) -> MusicLayer.SCHEDULER
          kind == MusicFailureKind.SCRIPT -> MusicLayer.SCRIPT
          ticket.source?.local != null -> MusicLayer.CACHE
          else -> MusicLayer.UPSTREAM
        }
        (ticket.source?.trace ?: trace).error(MusicPlaybackStage.PROXY, e, layer, kind, System.nanoTime() - start,
          "response=${status.requestStatus}")
        // A failed HEAD or a seek past EOF must not poison the following GET.
        if (!head && kind != MusicFailureKind.RANGE && kind != MusicFailureKind.CANCELLED) {
          ticket.failed(kind, layer, musicFailureHttpStatus(e))
          if (ticket.source == null) ticket.exhausted = true
          backend.failed(e)
        }
      }
      return plain(status).apply {
        (e as? MusicResolutionException)?.unsatisfiedSize?.let { addHeader("Content-Range", "bytes */$it") }
      }
    } finally {
      pending?.close()
    }
  }

  private fun respond(session: IHTTPSession, request: MusicProxyRequest, media: MusicProxyMedia): Response {
    val source = media.source
    source.local?.let { return local(request, it) }
    val remote = requireNotNull(media.remote)
    val value = requireNotNull(source.resolved)
    val ticket = request.ticket
    if (ticket != null && !request.segment && value.clipStartSeconds != null && value.clipEndSeconds != null) {
      remote.close()
      val raw = "http://127.0.0.1:$listeningPort${session.uri}?segment=1"
      val edl = MusicAlternativeMatch.edl(raw, value.clipStartSeconds, value.clipEndSeconds)
      return newFixedLengthResponse(Response.Status.OK, "text/x-edl", edl).noStore()
    }
    var interrupted = false
    val stream = if (request.head) {
      remote.close()
      ByteArrayInputStream(ByteArray(0))
    } else {
      val release = ticket?.let { requests.stream(it, remote.call::cancel) } ?: {}
      val incoming = remote.stream(source.trace, release) {
        interrupted = true
        if (ticket != null) requests.ifCurrent(ticket) { ticket.failed(MusicFailureKind.STREAM_INTERRUPTED, MusicLayer.UPSTREAM) }
      }
      try {
        val lifetime = remote.lifetime.limitedBy(value.expiresAtMillis)
        val windowed = ticket?.window?.takeUnless { value.noStore }?.capture(remote, incoming, allowFull = source.admission == null,
          lifetime = lifetime) ?: incoming
        val cache = backend.audioCache
        if (cache != null && remote.whole && ticket?.source == null && source.admission != null &&
          source.cacheKey != null && remote.allowsCaching)
          cache.capture(source.cacheKey, windowed, remote.length, source.admission, lifetime) else windowed
      } catch (e: Throwable) {
        incoming.close()
        throw e
      }
    }
    val status = if (remote.response.code == 206) Response.Status.PARTIAL_CONTENT else Response.Status.OK
    // NanoHTTPD swallows read exceptions after writing the status. Close only the damaged
    // downstream socket so a truncated response cannot wait for another request or timeout.
    val response = object : Response(status, remote.mime, stream, remote.length) {
      override fun send(outputStream: java.io.OutputStream) {
        try { super.send(outputStream) } finally {
          if (interrupted) runCatching { outputStream.close() }
          runCatching { stream.close() }
        }
      }
    }
    for (name in listOf("Content-Range", "Accept-Ranges", "Last-Modified", "ETag")) {
      remote.response.header(name)?.let { response.addHeader(name, it) }
    }
    return response.noStore()
  }

  private fun local(request: MusicProxyRequest, file: File): Response {
    val size = file.length()
    val range = request.range?.let { HttpByteRange.parse(it, size) }
    if (size <= 0 || (request.range != null && range == null)) {
      return plain(Response.Status.RANGE_NOT_SATISFIABLE).apply { addHeader("Content-Range", "bytes */$size") }
    }
    val stream = if (request.head) ByteArrayInputStream(ByteArray(0)) else file.inputStream().apply {
      try { channel.position(range?.start ?: 0L) } catch (e: IOException) { close(); throw e }
    }
    val status = if (range == null) Response.Status.OK else Response.Status.PARTIAL_CONTENT
    return newFixedLengthResponse(status, "application/octet-stream", stream, range?.length ?: size).noStore().apply {
      addHeader("Accept-Ranges", "bytes")
      if (range != null) addHeader("Content-Range", "bytes ${range.start}-${range.endInclusive}/$size")
    }
  }

  private fun Response.noStore() = apply { addHeader("Cache-Control", "no-store") }
  private fun plain(status: Response.Status) = newFixedLengthResponse(status, "text/plain", "").noStore()

  private companion object {
    val validRange = Regex("""bytes=(?:\d+-\d*|-\d+)""", RegexOption.IGNORE_CASE)
  }
}
