/* SPDX-License-Identifier: AGPL-3.0-or-later */
package app.infinity.mpvz.music

import java.io.File

/** The player must stop at the advertised chapter boundary, even when the source is much longer. */
internal object MusicClipLab {
  @JvmStatic fun main(args: Array<String>) {
    val directory = File(requireNotNull(System.getenv("MPR_LAB_DIR"))).apply { mkdirs() }
    val track = OnlineSong("tx", "fixture", "Vibe Ace", "Kevin MacLeod", "Jazz Sampler", duration = 3)
    MusicFixtureOrigin(MusicMpvHost.data()).use { origin ->
      MusicFixtureBackend(origin, listOf("502", "ok"), track = track, clip = 12.0 to 15.0).use { fixture ->
        val ticket = fixture.ticket
        val trace = ticket.trace
        val monitor = MusicPlaybackMonitor({ ticket.source?.trace ?: trace })
        val evidence = MusicPlaybackEvidence(fixture.requests, fixture.health, ticket) { -1 }
        val result = MusicPlaybackLab.probe(args.single(), fixture.gateway, ticket, monitor, evidence, 6)
        val reason = monitor.end(result.status == 0, result.nativeError, ticket.failure, result.lastPosition)
        val duration = trace.report(MusicResult.READY).media?.durationMs
        println("MPR-CLIP format=${MusicMpvHost.format} status=${result.status} error=${result.nativeError} " +
          "cause=$reason durationMs=$duration position=${result.lastPosition} playedMs=${result.playedMs} " +
          "origins=${origin.calls.size} bytes=${origin.bytesRead.get()}")
        check(result.status == 0 && result.playedMs != null && reason == null && monitor.confirmed)
        check(duration != null && duration in 2980..3020 && result.lastPosition in 2.4..3.1)
        check(fixture.requested.get() == 2 && fixture.selected.get() == 1)
        ticket.source!!.trace.record(MusicPlaybackStage.END, MusicPlaybackOutcome.OK, detail = "chapter-eof")
        val report = trace.report(MusicResult.ENDED).indexed()
        check(report.played && report.selected == "bilibili")
        check(report.events.any { it.stage == MusicPlaybackStage.PROXY && "segment=true" in it.detail })
        File(directory, "clip.json").writeText(MusicDiagnosticStore.export(report))
      }
    }
  }
}
