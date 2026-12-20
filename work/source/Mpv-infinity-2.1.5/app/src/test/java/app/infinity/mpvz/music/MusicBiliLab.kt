/* SPDX-License-Identifier: AGPL-3.0-or-later */
package app.infinity.mpvz.music

import java.io.File

/** Intercept only the platform API and CDN. Preserve the entire candidate and native player pipeline. */
internal object MusicBiliLab {
  @JvmStatic fun main(args: Array<String>) {
    val directory = File(requireNotNull(System.getenv("MPR_LAB_DIR"))).apply { mkdirs() }
    val song = OnlineSong("tx", "fixture", "Vibe Ace", "Kevin MacLeod", "Jazz Sampler", duration = 61)
    MusicFixtureOrigin(MusicMpvHost.data()).use { origin ->
      val video = MusicSourceReplayTest.ApiFixture("licensed-sample")
      try {
        MusicFixtureBackend(origin, listOf("502", "ok"), track = song, videoApi = video.api).use { fixture ->
          val ticket = fixture.ticket
          val trace = ticket.trace
          val monitor = MusicPlaybackMonitor({ ticket.source?.trace ?: trace })
          val evidence = MusicPlaybackEvidence(fixture.requests, fixture.health, ticket) { -1 }
          trace.record(MusicPlaybackStage.REQUEST, MusicPlaybackOutcome.START, detail = "Linux MPV · intercepted video API")
          val result = MusicPlaybackLab.probe(args.single(), fixture.gateway, ticket, monitor, evidence, length = 12)
          println("MPR-BILI api=${video.calls.get()} search=${video.search.get()} play=${video.play.get()} " +
            "media=${origin.calls} status=${result.status} playedMs=${result.playedMs} position=${result.lastPosition}")
          check(video.search.get() == 1 && video.play.get() == 2)
          check(origin.calls.take(3) == listOf("502", "document", "ok"))
          check(result.status == 0 && result.playedMs != null && monitor.confirmed && monitor.stable && result.lastPosition > 10.0)
          val selected = requireNotNull(ticket.source)
          check(selected.fallback && selected.resolved?.song?.id?.substringBefore(':') == "BVtwo")
          selected.trace.record(MusicPlaybackStage.END, MusicPlaybackOutcome.OK, detail = "lab-stop 12s")
          val report = trace.report(MusicResult.ENDED).indexed()
          val json = MusicDiagnosticStore.export(report)
          check(report.played && report.selected == "bilibili" && !json.contains("fixtureSecret"))
          check(report.events.any { it.error?.kind == MusicFailureKind.INVALID_MEDIA && it.status == 200 })
          check(report.events.any { it.stage == MusicPlaybackStage.MATCH && it.score != null })
          check(report.events.any { it.stage == MusicPlaybackStage.SEARCH && it.count == 2 })
          check(fixture.health.snapshot("bili", "bilibili").fallback == MusicRate(1, 1))
          File(directory, "bili.json").writeText(json)
        }
      } finally {
        video.close()
      }
    }
  }
}
