/* SPDX-License-Identifier: AGPL-3.0-or-later */
package app.infinity.mpvz.music

import java.util.concurrent.ConcurrentHashMap

/** Only host-owned stages, numeric codes and bounded metadata can cross the JS diagnostic boundary. */
internal class MusicScriptDiagnostics(
  private val trace: MusicPlaybackTrace?,
  private val song: OnlineSong?,
  private val health: MusicResolutionHealth?,
) {
  private val requests = ConcurrentHashMap<String, MusicPlaybackTrace>()
  private var searchStarted = 0L
  private var matchStarted = 0L
  private var inspected = 0
  private var best = 0
  private var observed = false
  private var matched = false

  fun http(id: String?, child: MusicPlaybackTrace?) {
    if (id != null && child != null && requests.size < 16) requests[id] = child
  }

  fun status(id: String, code: String) {
    val request = requests.remove(id) ?: return
    if (code.matches(codePattern)) request.record(MusicPlaybackStage.HTTP_BODY, MusicPlaybackOutcome.OK, code = code)
  }

  fun stage(event: Int, value: Int) {
    val target = song ?: return
    when {
      event == 0 && searchStarted == 0L -> {
        searchStarted = System.nanoTime()
        trace?.record(MusicPlaybackStage.SEARCH, MusicPlaybackOutcome.START, detail = "${target.title} ${target.artist}")
      }
      event == 1 && !observed && searchStarted != 0L -> {
        observed = true
        val count = value.coerceIn(0, 100_000)
        trace?.record(MusicPlaybackStage.SEARCH, if (count == 0) MusicPlaybackOutcome.EMPTY else MusicPlaybackOutcome.OK,
          System.nanoTime() - searchStarted, count = count)
        if (count > 0) matchStarted = System.nanoTime()
        sample(MusicMetric.SEARCH, count > 0)
      }
      event == 2 && !matched && matchStarted != 0L -> {
        matched = true
        trace?.record(MusicPlaybackStage.MATCH, if (best > 0) MusicPlaybackOutcome.OK else MusicPlaybackOutcome.REJECTED,
          System.nanoTime() - matchStarted, score = best, count = inspected)
        sample(MusicMetric.MATCH, best > 0)
      }
    }
  }

  /** No plugin text goes into the log. Score from the original song supplied by the installed-source gate. */
  fun rank(title: String, artist: String, album: String, seconds: Int, sameId: Boolean): Int {
    val target = song ?: return 0
    if (matchStarted == 0L || matched || inspected >= 30) return 0
    val row = OnlineSong(target.platform, "candidate", title.take(256), artist.take(256), album.take(256),
      duration = seconds.coerceIn(0, 24 * 3600))
    val score = MusicRecordingMatch.plugin(target, row, sameId)
    inspected++
    trace?.record(MusicPlaybackStage.MATCH, if (score.accepted) MusicPlaybackOutcome.OK else MusicPlaybackOutcome.REJECTED,
      detail = "row=$inspected ${score.reason}", score = score.score)
    return if (score.accepted) score.score.also { best = maxOf(best, it) } else 0
  }

  fun failure(error: MusicResolutionException) {
    val stage = when {
      searchStarted != 0L && (!observed || error.kind == MusicFailureKind.SEARCH_EMPTY) -> MusicPlaybackStage.SEARCH
      error.kind == MusicFailureKind.MATCH_REJECTED -> MusicPlaybackStage.MATCH
      else -> MusicPlaybackStage.JS_RESULT
    }
    if (stage == MusicPlaybackStage.SEARCH && !observed) sample(MusicMetric.SEARCH, false)
    trace?.error(stage, error, if (error.httpStatus != null) MusicLayer.UPSTREAM else MusicLayer.SCRIPT)
  }

  private fun sample(metric: MusicMetric, success: Boolean) {
    if (trace != null) health?.record(trace.platform, trace.source, metric, success)
  }

  companion object {
    private val codePattern = Regex("-?[0-9]{1,12}")
    private val reported = setOf(MusicFailureKind.SEARCH_FAILED, MusicFailureKind.SEARCH_EMPTY, MusicFailureKind.PARSE,
      MusicFailureKind.MATCH_REJECTED, MusicFailureKind.PREVIEW, MusicFailureKind.PERMISSION, MusicFailureKind.NOT_FOUND)

    fun error(message: String, reportedKind: String?, code: String?, builtin: Boolean): MusicResolutionException {
      val fallback = reported.firstOrNull { it.name == reportedKind } ?: MusicFailureKind.SCRIPT
      return if (builtin && code != null && code.matches(codePattern)) musicBusinessError(code, message, fallback)
        else MusicResolutionException(fallback, message)
    }
  }
}
