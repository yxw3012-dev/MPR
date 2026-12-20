/* SPDX-License-Identifier: AGPL-3.0-or-later */
package app.infinity.mpvz.music

import java.io.Closeable
import java.io.File
import java.net.HttpURLConnection
import java.net.Proxy
import java.net.URL
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger
import kotlinx.coroutines.*
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

internal class MusicFixtureBackend(
  private val origin: MusicFixtureOrigin,
  @Volatile var routes: List<String>,
  private val timeoutMs: Long = 2_000L,
  val track: OnlineSong = OnlineSong("tx", "fixture", "Fixture", "Test", duration = 61),
  val reports: MusicReportSink? = null,
  val race: String = "",
  val clip: Pair<Double, Double>? = null,
  private val videoApi: BilibiliMusicApi? = null,
  override val audioCache: MusicAudioCache? = null,
) : MusicProxyBackend, Closeable {
  val identity = "lxmusic://tx/fixture"
  val health = MusicResolutionHealth()
  private val scheduler = MusicSourceScheduler(health, MusicRouteBackoff(), MusicUpstreams())
  val transport = MusicMediaTransport { _, base -> origin.client(base) }
  val selected = AtomicInteger()
  val requested = AtomicInteger()
  var file: File? = null
  @Volatile var lastError: Throwable? = null
  override val requests = MusicPlaybackRequests()
  val gateway = MusicMediaProxy(this).apply { start() }
  val trace = MusicPlaybackTrace(reports)
  val ticket = requests.select(identity, run = MusicPlaybackRun(trace))
  val url = gateway.url(identity, ticket)

  init {
    trace.identify(track)
    trace.record(MusicPlaybackStage.REQUEST, MusicPlaybackOutcome.START, detail = "fixture")
    trace.bind(1, 0, 1, "repeat=OFF")
  }

  override fun song(identity: String) = track.takeIf { identity == this.identity }
  override suspend fun prepare(request: MusicProxyRequest): MusicProxyMedia {
    val pinned = request.ticket?.source
    file?.let { return MusicProxyMedia(MusicPlayingSource(request.trace.operation("tx", source = "download"), local = it)) }
    if (pinned != null) {
      return MusicProxyMedia(pinned, transport.open(request, requireNotNull(pinned.resolved), pinned.trace, timeoutMs))
    }
    val native = videoApi?.let { NativeVideoPlayback(it) }
    val opts = if (native == null) MusicOptions() else MusicOptions(crossPlatform = false, attempts = 2, playbackFamilies = MusicPlaybackFamilies(true, false, true))
    val paths = if (native != null) native.plan(health, MusicUpstreams()).routes(track,
      MusicResolutionSnapshot(1, opts, emptyList(), 1), setOf("tx"), true, request.trace)
    else routes.mapIndexed { i, _ ->
      val platform = listOf("tx", "bili", "wy")[i]
      val label = listOf("account.tx", "bilibili", "fixture-script")[i]
      MusicRoute(listOf(MusicProvider.ACCOUNT, MusicProvider.BILIBILI, MusicProvider.SCRIPT)[i],
        MusicResolutionRoute(platform, label, "", "fixture"), 100 - i, "controlled-fixture", i > 0)
    }
    val chosen = scheduler.select(paths, opts, request.trace, request.ticket != null,
      resolve = resolve@{ route, child, offer ->
        requested.incrementAndGet()
        val index = paths.indexOf(route)
        if (race.isNotBlank()) {
          delay(listOf(20L, 180L, 35L)[index])
          if (index == 0 && race == "blocked" || index == 1)
            throw MusicResolutionException(MusicFailureKind.NOT_FOUND, "fixture")
        }
        if (route.provider == MusicProvider.BILIBILI && native != null) {
          native.resolve(track, child, health, MusicOffer { grant ->
            // The metadata API is intercepted. Keep all grants on our controlled HTTP origin too.
            val kind = when (grant.song.id.substringBefore(':')) {
              "BVone" -> "document"
              "BVtwo" -> "ok"
              else -> error("Unexpected candidate")
            }
            offer.offer(grant.copy(url = origin.link(kind)))
          }, SongRoutes())
          return@resolve
        }
        val path = routes[index]
        val bounds = clip?.takeIf { route.provider == MusicProvider.BILIBILI }
        offer.offer(ResolvedMusic(track, origin.link(path), route.source, "fixture",
          clipStartSeconds = bounds?.first, clipEndSeconds = bounds?.second))
      },
      open = { resolved, child -> transport.open(request, resolved, child, timeoutMs) }, discard = MusicMedia::close)
    val eligible = audioCache != null && !request.head && request.ticket != null &&
      !chosen.route.fallback && chosen.media.whole && chosen.media.allowsCaching
    return MusicProxyMedia(MusicPlayingSource(requireNotNull(chosen.trace), chosen.resolved, chosen.route.fallback,
      cacheKey = identity.takeIf { eligible }, admission = if (eligible) MusicCacheAdmission() else null), chosen.media)
  }
  override fun selected(request: MusicProxyRequest, source: MusicPlayingSource) { selected.incrementAndGet() }
  override fun failed(error: Throwable) { lastError = error }
  override fun close() { requests.cancelPending(); gateway.stop() }
}

class MusicLoopbackTest {
  @get:Rule val root = TemporaryFolder()
  private val data = ByteArray(64 * 1024) { (it % 251).toByte() }
  private data class Reply(val status: Int, val range: String?, val body: ByteArray)
  private fun request(url: String, range: String? = null, head: Boolean = false): Reply {
    val http = URL(url).openConnection(Proxy.NO_PROXY) as HttpURLConnection
    http.connectTimeout = 2_000
    http.readTimeout = 4_000
    if (head) http.requestMethod = "HEAD"
    if (range != null) http.setRequestProperty("Range", range)
    try {
      val code = http.responseCode
      val content = if (code in 200..299) http.inputStream.use { it.readBytes() } else ByteArray(0)
      return Reply(code, http.getHeaderField("Content-Range"), content)
    } finally { http.disconnect() }
  }

  @Test fun compressedHeadFailureAndTruncatedTransfersNeverPolluteAGet() {
    MusicFixtureOrigin(data).use { origin ->
      val client = okhttp3.OkHttpClient.Builder().proxy(Proxy.NO_PROXY).readTimeout(3, TimeUnit.SECONDS).build()
      for (header in listOf(null, "Accept-Encoding" to "identity", "Connection" to "close")) repeat(3) {
        fun call(f: MusicFixtureBackend, head: Boolean = false, range: String? = null) =
          client.newCall(okhttp3.Request.Builder().url(f.url).apply {
            if (header != null) header(header.first, header.second)
            if (head) head()
            if (range != null) header("Range", range)
          }.build()).execute()
        MusicFixtureBackend(origin, listOf("head-error")).use { f ->
          call(f, true).use { assertEquals(503, it.code) }
          call(f).use { assertArrayEquals(data, it.body.bytes()) }
          call(f, range = "bytes=40-89").use { assertArrayEquals(data.copyOfRange(40, 90), it.body.bytes()) }
        }
        MusicFixtureBackend(origin, listOf("truncated")).use { f ->
          call(f).use {
            assertEquals(200, it.code)
            val failure = runCatching { it.body.bytes() }.exceptionOrNull()
            assertTrue(failure is java.io.IOException && failure !is java.net.SocketTimeoutException)
          }
        }
      }
      client.connectionPool.evictAll()
    }
  }

  @Test fun shortTextIsNotPlayable() {
    MusicFixtureOrigin(data).use { origin ->
      MusicFixtureBackend(origin, listOf("short-text")).use { f ->
        assertEquals(503, request(f.url).status)
        assertNull(f.ticket.source)
      }
    }
  }

  @Test fun chapterResolvesOnlyInsideTheCurrentTicket() {
    MusicFixtureOrigin(data).use { origin ->
      MusicFixtureBackend(origin, listOf("502", "ok"), clip = 12.0 to 15.0).use { f ->
        val segment = "${f.url}?segment=1"
        assertEquals(410, request(segment).status)
        val edl = request(f.url).body.toString(Charsets.UTF_8)
        assertEquals(MusicAlternativeMatch.edl(segment, 12.0, 15.0), edl)
        assertFalse(edl.contains("fixtureSecret"))
        val response = request(segment, "bytes=1024-8191")
        assertEquals(206, response.status)
        assertArrayEquals(data.copyOfRange(1024, 8192), response.body)
        assertEquals(2, f.requested.get())
        f.requests.cancel(f.ticket)
        assertEquals(410, request(segment).status)
      }
    }
  }

  @Test fun aCompleteLargeFileIsPrivateToItsTicketUntilPlaybackAndServesIndexReopens() {
    val bytes = ByteArray(1024 * 1024) { (it % 251).toByte() }
    val cache = MusicAudioCache(root.newFolder()) { 2_000_000L }
    MusicFixtureOrigin(bytes).use { origin ->
      MusicFixtureBackend(origin, listOf("ok"), audioCache = cache).use { f ->
        assertArrayEquals(bytes, request(f.url).body)
        val admission = requireNotNull(f.ticket.source?.admission)
        runBlocking {
          withTimeout(2_000) { while (cache.reuse(admission) { true } == null) delay(5) }
        }
        assertNull(cache.find(f.identity))
        assertArrayEquals(bytes.copyOfRange(20, bytes.size), request(f.url, "bytes=20-").body)
        assertEquals(1, origin.calls.size)
        admission.decide(true)
        assertArrayEquals(bytes, request(f.url, "bytes=0-").body)
        assertEquals(1, origin.calls.size)
        assertTrue(f.trace.report(MusicResult.READY).events.any { it.detail.startsWith("ticket-file") })
        f.requests.cancel(f.ticket)
        assertEquals(410, request(f.url).status)
      }
    }
  }

  @Test fun failedCandidateFallsThroughAndRangeReopensTheWinnerOnly() {
    for ((path, expected) in listOf("502" to MusicFailureKind.SERVER, "auth" to MusicFailureKind.AUTH,
        "document" to MusicFailureKind.INVALID_MEDIA, "bad-range" to MusicFailureKind.RANGE)) {
      MusicFixtureOrigin(data).use { origin ->
        MusicFixtureBackend(origin, listOf(path, "ok")).use { fixture ->
          val first = request(fixture.url)
          assertEquals(fixture.lastError?.toString(), 200, first.status)
          assertArrayEquals(data, first.body)
          assertFalse(fixture.ticket.connected)
          assertTrue(fixture.ticket.source!!.fallback)
          val next = request(fixture.url, "bytes=500-999")
          assertEquals(206, next.status)
          assertEquals("bytes 500-999/65536", next.range)
          assertArrayEquals(data.copyOfRange(500, 1_000), next.body)
          assertEquals(listOf(path, "ok"), origin.calls)
          assertEquals(2, fixture.requested.get())
          assertEquals(1, fixture.selected.get())
          val report = fixture.trace.report(MusicResult.READY)
          assertEquals("bilibili", report.selected)
          assertTrue(report.events.any { it.outcome == MusicPlaybackOutcome.CACHE_HIT && "ticket-suffix" in it.detail })
          assertTrue(report.events.any { it.stage == MusicPlaybackStage.FIRST_BYTE })
          assertTrue(report.events.any { it.error?.kind == expected })
          assertFalse("fixtureSecret" in MusicDiagnosticStore.export(report))
          assertFalse(report.played)
          assertTrue(fixture.ticket.streams.isEmpty())
        }
      }
    }
  }

  @Test fun headDoesNotSelectCountPlaybackOrPreventTheFollowingGet() {
    MusicFixtureOrigin(data).use { origin ->
      MusicFixtureBackend(origin, listOf("ok")).use { f ->
        assertEquals(200, request(f.url, head = true).status)
        assertNull(f.ticket.source)
        assertFalse(f.ticket.connected)
        assertEquals(0, f.selected.get())
        assertArrayEquals(data, request(f.url).body)
        assertEquals(1, f.selected.get())
        assertEquals(0, f.health.snapshot("tx", "account.tx").play.attempts)
        assertEquals("lxmusic://tx/fixture", MusicIdentity.stable(f.url))
        assertEquals(404, request(f.url.replace(Regex("/[^/]+/play/"), "/wrong/play/")).status)
        f.requests.select(f.identity)
        assertEquals(410, request(f.url).status)
      }
    }
  }

  @Test fun localSuffixAndInvalidRangesNeverFallIntoTheNetwork() {
    MusicFixtureOrigin(data).use { origin ->
      MusicFixtureBackend(origin, listOf("ok")).use { f ->
        f.file = root.newFile().apply { writeBytes(data) }
        assertEquals(416, request(f.url, "bytes=500000-").status)
        assertEquals(416, request(f.url, "bytes=1-2,4-6").status)
        val reply = request(f.url, "bytes=-3")
        assertEquals(206, reply.status)
        assertArrayEquals(data.takeLast(3).toByteArray(), reply.body)
        assertTrue(origin.calls.isEmpty())
        assertFalse(f.ticket.exhausted)
      }
    }
  }

  @Test fun exhaustedRequestsDoNotRepeatAndDownloadDoesNotSupersedePlayback() {
    MusicFixtureOrigin(data).use { origin ->
      MusicFixtureBackend(origin, listOf("502")).use { f ->
        assertEquals(503, request(f.url).status)
        assertEquals(503, request(f.url).status)
        assertEquals(1, origin.calls.size)
        assertEquals(MusicFailureKind.SERVER, f.ticket.failure)
        assertEquals(503, request(f.gateway.url(f.identity, null)).status)
        assertSame(f.ticket, f.requests.current(f.ticket.run))
        assertEquals(2, origin.calls.size)
      }
    }
  }

  @Test fun aBodyThatNeverArrivesTimesOutAndReleasesTheNextSource() {
    MusicFixtureOrigin(data).use { origin ->
      MusicFixtureBackend(origin, listOf("hang", "ok"), 600).use { f ->
        val start = System.nanoTime()
        val result = request(f.url)
        assertEquals(f.lastError?.toString(), 200, result.status)
        assertArrayEquals(data, result.body)
        assertTrue((System.nanoTime() - start) / 1_000_000 < 3_000)
        val failures = f.trace.report(MusicResult.READY).events.mapNotNull { it.error }
        assertTrue(failures.toString(), failures.any { it.kind == MusicFailureKind.TIMEOUT })
      }
    }
  }

  @Test fun rapidSelectionCancelsAStuckPeekAndLeavesNoNegativeSample() = runBlocking {
    MusicFixtureOrigin(data).use { origin ->
      MusicFixtureBackend(origin, listOf("one-byte", "ok"), 4_000).use { f ->
        val read = async(Dispatchers.IO) { request(f.url) }
        assertTrue(origin.entered.await(2, TimeUnit.SECONDS))
        val replacement = f.requests.select(f.identity)
        assertEquals(410, withTimeout(2_000) { read.await() }.status)
        assertSame(replacement, f.requests.current(replacement.run))
        assertNull(f.lastError)
        assertTrue(f.health.snapshots().all { it.consecutiveFailures == 0 && it.errors.isEmpty() })
        assertTrue(f.ticket.jobs.isEmpty())
        assertTrue(f.ticket.streams.isEmpty())
      }
    }
  }
}
