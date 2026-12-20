/* SPDX-License-Identifier: AGPL-3.0-or-later */
package app.infinity.mpvz.music

import java.io.File
import java.util.Collections
import kotlinx.coroutines.runBlocking

/**
 * Opt-in Linux integration run. Use the documented CC BY sample, offline on loopback.
 * Resolution metadata and HTTP failure responses are fixtures, the audio and player are real.
 */
internal object MusicPlaybackLab {
  @JvmStatic fun main(args: Array<String>) {
    val data = MusicMpvHost.data()
    val directory = File(requireNotNull(System.getenv("MPR_LAB_DIR"))).apply { mkdirs() }
    val repeat = MusicMpvHost.rounds()
    val disk = if (System.getenv("MPR_DISK_CACHE") == "1") {
      MusicAudioCache(File(directory, "candidate-cache")) { 256L * 1024 * 1024 }
    } else null
    val store = MusicDiagnosticStore(File(directory, "reports"))
    val csv = File(directory, "results.csv")
    csv.writeText("scenario,index,requests,origins,firstByteMs,loadedMs,playedMs,peakRssKiB,exit,lastPosition,readBytes\n")
    val track = OnlineSong("tx", "fixture", "Vibe Ace", "Kevin MacLeod", "Jazz Sampler", duration = 61)
    val cases = linkedMapOf(
      "fast" to listOf("ok", "ok", "ok"), "blocked" to listOf("ok", "ok", "ok"),
      "502" to listOf("502", "ok"), "document" to listOf("document", "ok"), "auth" to listOf("auth", "ok"),
      "exhausted" to listOf("502", "auth"),
    )
    var started = 0
    try {
      for (index in 1..repeat) for ((scenario, paths) in cases) {
        disk?.clear()
        val snapshots = Collections.synchronizedList(mutableListOf<MusicDiagnosticReport>())
        MusicFixtureOrigin(data).use { origin ->
          val sink = MusicReportSink { report -> store.submit(report); snapshots += report }
          MusicFixtureBackend(origin, paths, track = track, reports = sink, audioCache = disk,
            race = scenario.takeIf { it == "fast" || it == "blocked" }.orEmpty()).use { fixture ->
            val ticket = fixture.ticket
            val trace = ticket.trace
            val monitor = MusicPlaybackMonitor({ ticket.source?.trace ?: trace })
            val evidence = MusicPlaybackEvidence(fixture.requests, fixture.health, ticket) { -1 }
            trace.record(MusicPlaybackStage.REQUEST, MusicPlaybackOutcome.START,
              detail = "Linux MPV · SDL dummy · controlled $scenario")
            val result = probe(args.single(), fixture.gateway, ticket, monitor, evidence)
            if (!monitor.confirmed) {
              trace.error(MusicPlaybackStage.MPV_LOADED, MusicResolutionException(
                ticket.failure ?: MusicFailureKind.PLAYER, "mpv exit=${result.status}"), ticket.failureLayer(ticket.failure ?: MusicFailureKind.PLAYER), detail = "observer=mpv")
              trace.publish(MusicResult.FAILED)
            } else {
              ticket.source!!.trace.record(MusicPlaybackStage.END, MusicPlaybackOutcome.OK,
                detail = "lab-stop 1s exit=${result.status}")
              trace.publish(MusicResult.ENDED)
            }
            val report = snapshots.last().indexed()
            val first = result.firstByteMs(origin)
            val row = listOf(scenario, index, fixture.requested.get(), origin.calls.size, first,
              result.loadedMs, result.playedMs, result.peakRssKiB, result.status, result.lastPosition, origin.bytesRead.get()).joinToString(",")
            println("MPR-LAB $row")
            csv.appendText(row + "\n")
            check(!MusicDiagnosticStore.export(report).contains("fixtureSecret"))
            if (index == 1) File(directory, "$scenario.json").writeText(MusicDiagnosticStore.export(report))
            if (scenario == "exhausted") {
              check(!monitor.confirmed && result.status != 0 && !report.played)
            } else {
              check(first != null && first <= requireNotNull(result.loadedMs))
              check(result.status == 0 && result.playedMs != null && result.lastPosition > .4 && report.played)
              check(report.selected == when (scenario) {
                "fast" -> "account.tx"
                "blocked" -> "fixture-script"
                else -> "bilibili"
              })
              check(fixture.health.snapshots().sumOf { it.play.successes } == 1)
              started++
            }
          }
        }
      }
      println("MPR-LAB confirmed=$started scenarios=${repeat * cases.size}")
    } finally {
      disk?.clear()
      runBlocking { store.close() }
    }
  }

  fun probe(
    lua: String,
    gateway: MusicMediaProxy,
    ticket: MusicPlaybackRequests.Ticket,
    monitor: MusicPlaybackMonitor,
    evidence: MusicPlaybackEvidence,
    length: Int = 1,
    onAdvance: (Double) -> Unit = {},
  ): MusicMpvHost.Result {
    val url = gateway.url(ticket.identity, ticket)
    return MusicMpvHost.play(url, lua, ticket.run.lastPosition, length) { probe ->
      val trace = ticket.source?.trace ?: ticket.trace
      if (probe.event == "start") trace.record(MusicPlaybackStage.MPV_START, MusicPlaybackOutcome.START)
      else {
        if (probe.event == "loaded") monitor.loaded(probe.duration)
        if (probe.event == "restart") trace.record(MusicPlaybackStage.PLAYBACK,
          MusicPlaybackOutcome.START, detail = "mpv-restart")
        when (val decision = monitor.sample(MusicPlayerSample(probe.seconds,
          codec = probe.codec.takeUnless { it == "-" }, output = probe.ao.takeUnless { it == "-" },
          sampleRate = probe.sampleRate, bitrate = probe.bitrate, duration = probe.duration, format = probe.format))) {
          MusicPlaybackDecision.Started -> evidence.started(monitor.startupMs)
          is MusicPlaybackDecision.Failed -> error("MPV watchdog ${decision.kind}")
          MusicPlaybackDecision.Wait -> Unit
        }
        if (monitor.confirmed) {
          ticket.run.lastPosition = monitor.position
          onAdvance(monitor.position)
        }
      }
    }
  }
}
