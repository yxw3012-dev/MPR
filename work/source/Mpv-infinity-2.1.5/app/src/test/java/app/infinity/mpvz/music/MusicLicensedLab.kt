/* SPDX-License-Identifier: AGPL-3.0-or-later */
package app.infinity.mpvz.music

import java.io.File
import java.net.InetSocketAddress
import java.net.Proxy
import java.net.URI
import java.util.Collections

/** One opt-in HTTPS request path to a fixed CC BY 3.0 sample, never an account or a script.
 * Uses the host's configured HTTPS proxy and trust store. No credentials or redirects. */
internal object MusicLicensedLab {
  private const val SAMPLE = "https://raw.githubusercontent.com/librosa/data/main/audio/Kevin_MacLeod_-_Vibe_Ace.ogg"
  private val track = OnlineSong("sample", "vibe-ace", "Vibe Ace", "Kevin MacLeod", "Jazz Sampler", duration = 61)

  private class LicensedOrigin : MusicProxyBackend {
    override val requests = MusicPlaybackRequests()
    val health = MusicResolutionHealth()
    val identity = "lxmusic://sample/vibe-ace"
    private val scheduler = MusicSourceScheduler(health, MusicRouteBackoff(), MusicUpstreams())
    private val media = MusicMediaTransport { value, base ->
      check(value.url == SAMPLE)
      val builder = base.newBuilder().followRedirects(false).followSslRedirects(false)
      (System.getenv("HTTPS_PROXY") ?: System.getenv("https_proxy"))?.takeIf { it.isNotBlank() }?.let { raw ->
        val proxy = URI(raw)
        require(proxy.scheme == "http" && proxy.host != null)
        builder.proxy(Proxy(Proxy.Type.HTTP, InetSocketAddress.createUnresolved(proxy.host, proxy.port.takeIf { it > 0 } ?: 80)))
      }
      builder.build()
    }
    override fun song(identity: String) = track.takeIf { this.identity == identity }
    override fun selected(request: MusicProxyRequest, source: MusicPlayingSource) = Unit
    override fun failed(error: Throwable) = Unit
    override suspend fun prepare(request: MusicProxyRequest): MusicProxyMedia {
      request.ticket?.source?.let { pinned ->
        return MusicProxyMedia(pinned, media.open(request, requireNotNull(pinned.resolved), pinned.trace, 4_000))
      }
      // The resolver is an explicit constant fixture. It cannot fetch or substitute another URL.
      val route = MusicRoute(MusicProvider.SCRIPT, MusicResolutionRoute("sample", "cc-by", "3", "vorbis"),
        100, "test fixture • CC BY 3.0 • HTTPS")
      val selection = scheduler.select(listOf(route), MusicOptions(), request.trace, true,
        resolve = { _, _, offer -> offer.offer(ResolvedMusic(track, SAMPLE, route.source, route.quality)) },
        open = { value, trace -> media.open(request, value, trace, 4_000) }, discard = MusicMedia::close)
      return MusicProxyMedia(MusicPlayingSource(requireNotNull(selection.trace), selection.resolved), selection.media)
    }
  }

  @JvmStatic fun main(args: Array<String>) {
    val directory = File(requireNotNull(System.getenv("MPR_LAB_DIR"))).apply { mkdirs() }
    val origin = LicensedOrigin()
    val gateway = MusicMediaProxy(origin).apply { start() }
    val reports = Collections.synchronizedList(mutableListOf<MusicDiagnosticReport>())
    val root = MusicPlaybackTrace(sink = { reports += it })
    root.identify(track)
    root.record(MusicPlaybackStage.REQUEST, MusicPlaybackOutcome.START,
      detail = "Linux MPV · SDL dummy · CC BY 3.0 · fixed HTTPS URL producer")
    val ticket = origin.requests.select(origin.identity, run = MusicPlaybackRun(root))
    root.bind(ticket.id, 0, 1, "repeat=OFF")
    fun trace() = ticket.source?.trace ?: root
    val monitor = MusicPlaybackMonitor(::trace)
    val evidence = MusicPlaybackEvidence(origin.requests, origin.health, ticket) { -1 }
    try {
      val observation = MusicPlaybackLab.probe(args.single(), gateway, ticket, monitor, evidence, length = 66)
      val reason = monitor.end(observation.status == 0, observation.nativeError, ticket.failure, observation.lastPosition)
      if (reason == null && monitor.confirmed) {
        trace().record(MusicPlaybackStage.END, MusicPlaybackOutcome.OK, detail = "full eof positionMs=${(observation.lastPosition * 1000).toLong()}")
        root.publish(MusicResult.ENDED)
      } else {
        val failure = reason ?: MusicFailureKind.PLAYER
        evidence.failed(failure)
        trace().error(MusicPlaybackStage.INTERRUPT, MusicResolutionException(failure, observation.nativeError ?: "premature EOF"),
          MusicLayer.PLAYER)
        root.publish(MusicResult.FAILED)
      }
      val report = reports.last().indexed()
      val text = MusicDiagnosticStore.export(report)
      check(!text.contains(SAMPLE) && !text.contains("127.0.0.1"))
      File(directory, "licensed-https.json").writeText(text)
      println("MPR-HTTPS result=${report.result} calls=${report.httpRequests} " +
        "firstByteMs=${report.attempts.firstOrNull()?.firstByteMs} loadedMs=${observation.loadedMs} " +
        "playedMs=${observation.playedMs} position=${observation.lastPosition} rssKiB=${observation.peakRssKiB} reason=$reason")
      check(report.result == MusicResult.ENDED && report.played && observation.playedMs != null &&
        observation.lastPosition > 58 && observation.status == 0 && report.media?.codec == "vorbis")
    } finally {
      origin.requests.cancelPending()
      gateway.stop()
    }
  }
}
