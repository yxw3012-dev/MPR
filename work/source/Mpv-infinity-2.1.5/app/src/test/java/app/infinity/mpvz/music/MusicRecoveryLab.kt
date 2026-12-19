/* SPDX-License-Identifier: AGPL-3.0-or-later */
package app.infinity.mpvz.music

import java.io.File
import java.util.Collections
import kotlin.math.abs

/**
 * A Linux process stands in for the Android MPV event driver. The real MPR loopback server, transport,
 * scheduler, progress monitor, retry policy and playback accounting are used for both native loads.
 */
internal object MusicRecoveryLab {
  @JvmStatic fun main(args: Array<String>) {
    val directory = File(requireNotNull(System.getenv("MPR_LAB_DIR"))).apply { mkdirs() }
    val data = MusicMpvHost.data()
    check(MusicMpvHost.format == "mp3" && data.size > 1_000_000)
    for (fault in listOf("corrupt", "truncated", "drop")) {
      MusicFixtureOrigin(data).use { origin ->
        val reports = Collections.synchronizedList(mutableListOf<MusicDiagnosticReport>())
        val track = OnlineSong("tx", "fixture", "Vibe Ace", "Kevin MacLeod", "Jazz Sampler", duration = 61)
        MusicFixtureBackend(origin, listOf(fault), track = track, reports = { reports += it }).use { fixture ->
          val run = fixture.ticket.run
          val trace = run.trace
          trace.record(MusicPlaybackStage.REQUEST, MusicPlaybackOutcome.START, detail = "Linux MPV · controlled $fault")
          fun monitor(ticket: MusicPlaybackRequests.Ticket) = MusicPlaybackMonitor({ ticket.source?.trace ?: trace })
          fun evidence(ticket: MusicPlaybackRequests.Ticket) =
            MusicPlaybackEvidence(fixture.requests, fixture.health, ticket) { -1 }
          val first = fixture.ticket
          val before = monitor(first)
          val previous = evidence(first)
          val result = MusicPlaybackLab.probe(args.single(), fixture.gateway, first, before, previous, 5) { seconds ->
            if (fault == "drop" && seconds >= .25) origin.unblock.countDown()
          }
          val reason = before.end(result.status == 0, result.nativeError, first.failure)
          println("MPR-FAULT $fault status=${result.status} error=${result.nativeError} cause=$reason " +
            "confirmed=${before.confirmed} position=${run.lastPosition} originRequests=${origin.calls.size}")
          checkNotNull(reason)
          if (fault == "corrupt") {
            check(!before.confirmed && result.status != 0 && result.playedMs == null)
          } else {
            if (fault == "drop") check(origin.droppedAfterPlayback && before.confirmed && run.lastPosition in .25..3.0)
            else check(!before.confirmed && result.playedMs == null && run.lastPosition == 0.0)
            check(trace.report(MusicResult.READY).events.any { it.error?.kind == MusicFailureKind.STREAM_INTERRUPTED })
          }
          val offset = run.lastPosition
          previous.failed(reason)
          first.source!!.trace.error(MusicPlaybackStage.INTERRUPT,
            MusicResolutionException(reason, result.nativeError ?: "early EOF"), first.failureLayer(reason), detail = "observer=mpv exit=${result.status} positionMs=${(offset * 1000).toLong()}")
          check(MusicRecoveryPolicy.beginRetry(first, reason, System.nanoTime() / 1_000_000))
          // The new URL producer offers a failed primary and a working alternate encoding.
          fixture.routes = listOf("502", "ok")
          val second = fixture.requests.select(fixture.identity, run = run)
          trace.bind(2, 0, 1, "repeat=OFF", recovery = true)
          check(fixture.requests.ticket(first.id, first.identity) == null)
          val resumed = monitor(second)
          val restart = MusicPlaybackLab.probe(args.single(), fixture.gateway, second, resumed, evidence(second), 2)
          val report = reports.last().indexed()
          println("MPR-RECOVERY $fault status=${restart.status} initial=${restart.initialPosition} " +
            "offset=$offset position=${run.lastPosition} result=${report.result} selected=${report.selected}")
          check(restart.status == 0 && restart.playedMs != null && resumed.confirmed)
          check(abs(requireNotNull(restart.initialPosition) - offset) < .20)
          check(run.lastPosition > offset + 1)
          check(report.result == MusicResult.RECOVERED && report.played && report.selected == "bilibili")
          check(report.recoveries == 1 && report.traceId == trace.id && report.generation == 2L)
          check(fixture.health.snapshot("bili", "bilibili").recovery == MusicRate(1, 1))
          File(directory, "recovery-$fault.json").writeText(MusicDiagnosticStore.export(report))
        }
      }
    }
  }
}
