/* SPDX-License-Identifier: AGPL-3.0-or-later */
package app.infinity.mpvz.music

import java.io.Closeable
import java.net.HttpURLConnection
import java.net.Proxy
import java.net.URI
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.atomic.AtomicInteger
import kotlinx.coroutines.CompletableDeferred
import org.junit.Assert.*
import org.junit.Test

/**
 * A freshly selected track has no URL cache or local file. The real route planner, scheduler,
 * ticket-scoped loopback proxy and typed range transport run end to end. Provider decisions
 * and the media response are offline fixtures, not an entitlement or real-device assertion.
 */
class MusicColdStartByteSmokeTest {
    private class Backend(private val origin: MusicFixtureOrigin, private val offerGranted: Boolean) :
        MusicProxyBackend, Closeable {
        val catalogId = "lxmusic://tx/ColdFixture"
        private val track = OnlineSong("tx", "ColdFixture", "My Girl (亲爱的女孩)", "BIGBANG", duration = 185)
        val trace = MusicPlaybackTrace()
        override val requests = MusicPlaybackRequests()
        val ticket = requests.select(catalogId, run = MusicPlaybackRun(trace))
        private val health = MusicResolutionHealth()
        private val traffic = MusicUpstreams()
        private val plan = MusicSourcePlan(health, traffic, allowBili = true)
        private val scheduler = MusicSourceScheduler(health, MusicRouteBackoff(), traffic, hedgeMillis = 1)
        private val transport = MusicMediaTransport { _, base -> origin.client(base) }
        private val options = MusicOptions(attempts = 3, playbackFamilies = MusicPlaybackFamilies(bili = true))
        private val failing = MusicSource("fixture.script", "Configured fixture", "1",
            platforms = mapOf("tx" to listOf("320k"), "mg" to listOf("320k")), digest = "fixture-digest")
        private val snapshot = MusicResolutionSnapshot(1, options, listOf(failing), 0)
        private val proxy = MusicMediaProxy(this).apply { start() }
        val url = proxy.url(catalogId, ticket)
        val attempted = CopyOnWriteArrayList<Pair<MusicProvider, String>>()
        val opened = AtomicInteger()
        @Volatile var planned = emptyList<Pair<MusicProvider, String>>()
        @Volatile var found: MusicPlayingSource? = null
        @Volatile var failed: Throwable? = null
        override val audioCache: MusicAudioCache? get() = null

        override fun song(identity: String) = track.takeIf { identity == catalogId }

        override suspend fun prepare(request: MusicProxyRequest): MusicProxyMedia {
            val pinned = request.ticket?.source
            if (pinned != null) return MusicProxyMedia(pinned,
                transport.open(request, requireNotNull(pinned.resolved), pinned.trace, 2500L))
            // Record equivalent prior failures so the actual planner ranks the independent
            // route fourth. Bilibili is simulated locally with explicit test permission.
            repeat(4) { health.record("tx", "account.tx", MusicMetric.RESOLVE, false, MusicFailureKind.PERMISSION) }
            repeat(3) { health.record("tx", MusicRedaction.source(failing.id, failing.digest), MusicMetric.RESOLVE,
                false, MusicFailureKind.SERVER) }
            repeat(2) { health.record("bili", "bilibili", MusicMetric.RESOLVE, false, MusicFailureKind.SERVER) }
            val routes = plan.routes(track, snapshot, setOf("tx"), true, request.trace)
            planned = routes.map { it.provider to it.platform }
            val releaseAccount = CompletableDeferred<Unit>()
            val accountDone = CompletableDeferred<Unit>()
            val chosen = scheduler.select(routes, options, request.trace, playback = true, assessMedia = true,
                resolve = { route, _, offer ->
                    attempted += route.provider to route.platform
                    when {
                        route.provider == MusicProvider.ACCOUNT -> try {
                            releaseAccount.await()
                            throw MusicResolutionException(MusicFailureKind.PERMISSION, "Fixture account lacks a grant",
                                httpStatus = 200, businessCode = "104003")
                        } finally { accountDone.complete(Unit) }
                        route.provider == MusicProvider.SCRIPT && route.platform == "tx" -> {
                            val nonJson = MusicResolutionException(MusicFailureKind.PARSE, "Fixture non-JSON response")
                            throw MusicHttpFailureEvidence().apply { completed(musicHttpError(502)) }.scriptFailure(nonJson)
                        }
                        else -> {
                            releaseAccount.complete(Unit)
                            accountDone.await()
                            if (route.provider == MusicProvider.SCRIPT && route.platform == "mg")
                                throw MusicResolutionException(MusicFailureKind.TLS, "Fixture script alias TLS failure")
                            check(route.provider == MusicProvider.BILIBILI && route.platform == "bili")
                            if (!offerGranted)
                                throw MusicResolutionException(MusicFailureKind.PERMISSION, "Fixture independent source has no grant")
                            offer.offer(ResolvedMusic(track.copy(platform = "bili"), origin.link("ok"), route.source, route.quality))
                        }
                    }
                },
                open = { resolved, child ->
                    opened.incrementAndGet()
                    transport.open(request, resolved, child, 2500L)
                },
                discard = MusicMedia::close)
            return MusicProxyMedia(MusicPlayingSource(requireNotNull(chosen.trace), chosen.resolved, chosen.route.fallback,
                revision = snapshot.revision), chosen.media)
        }

        override fun selected(request: MusicProxyRequest, source: MusicPlayingSource) { found = source }
        override fun failed(error: Throwable) { failed = error }
        override fun close() { requests.cancelPending(); proxy.stop() }
    }

    private data class Received(val status: Int, val contentRange: String?, val body: ByteArray)
    private fun get(url: String, range: String? = null): Received {
        val client = URI.create(url).toURL().openConnection(Proxy.NO_PROXY) as HttpURLConnection
        client.connectTimeout = 2_000; client.readTimeout = 10_000
        if (range != null) client.setRequestProperty("Range", range)
        try {
            val code = client.responseCode
            val bytes = if (code in 200..299) client.inputStream.use { it.readBytes() } else byteArrayOf()
            return Received(code, client.getHeaderField("Content-Range"), bytes)
        } finally { client.disconnect() }
    }

    private val intendedOrder = listOf(MusicProvider.ACCOUNT to "tx", MusicProvider.SCRIPT to "tx",
        MusicProvider.SCRIPT to "mg", MusicProvider.BILIBILI to "bili")
    private val spentOrder = listOf(MusicProvider.ACCOUNT to "tx", MusicProvider.SCRIPT to "tx", MusicProvider.BILIBILI to "bili")

    @Test fun coldDenialNeverOpensMediaOrInventsAnAuthorizedRoute() {
        MusicFixtureOrigin(ByteArray(64 * 1024) { (it % 251).toByte() }).use { origin ->
            Backend(origin, offerGranted = false).use { fixture ->
                assertNull(fixture.ticket.source)
                assertEquals(503, get(fixture.url).status)
                assertEquals(intendedOrder, fixture.planned)
                assertEquals(spentOrder, fixture.attempted.toList())
                assertEquals(0, fixture.opened.get())
                assertTrue(origin.calls.isEmpty())
                assertNull(fixture.found)
                assertNotNull(fixture.failed)
            }
        }
    }

    @Test fun fourthRouteCanDeliverFirstBytesAndRangeWithoutAnyCacheAfterThe502() {
        val payload = ByteArray(64 * 1024) { (it % 251).toByte() }
        MusicFixtureOrigin(payload).use { origin ->
            Backend(origin, offerGranted = true).use { fixture ->
                assertNull(fixture.ticket.source)
                val received = get(fixture.url)
                assertEquals(200, received.status)
                assertEquals(intendedOrder, fixture.planned)
                assertEquals(spentOrder, fixture.attempted.toList())
                assertArrayEquals(payload, received.body)
                assertEquals(listOf("ok"), origin.calls.toList())
                assertEquals(1, fixture.opened.get())
                assertEquals("bilibili", fixture.found?.resolved?.source)
                assertNull(fixture.found?.local)
                assertNull(fixture.found?.cacheKey)
                val range = get(fixture.url, "bytes=100-499")
                assertEquals(206, range.status)
                assertEquals("bytes 100-499/${payload.size}", range.contentRange)
                assertArrayEquals(payload.copyOfRange(100, 500), range.body)
            }
        }
    }

    @Test fun graceAppliesOnlyToInstalledSourcesAndRemainsBelowTheRouteBudget() {
        assertEquals(7, musicInstalledSourcePlaybackTimeoutSeconds(MusicOptions(timeoutSeconds = 15), true))
        assertEquals(6, musicInstalledSourcePlaybackTimeoutSeconds(MusicOptions(timeoutSeconds = 6), true))
        assertEquals(5, musicInstalledSourcePlaybackTimeoutSeconds(MusicOptions(timeoutSeconds = 5), true))
        assertEquals(15, musicInstalledSourcePlaybackTimeoutSeconds(MusicOptions(timeoutSeconds = 15), false))
        assertEquals(15_000L, musicStartupBudgetMillis(MusicOptions()))
    }
}
