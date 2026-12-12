/* SPDX-License-Identifier: AGPL-3.0-or-later */
package app.infinity.mpvz.music

import android.util.Log
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.TimeoutCancellationException
import java.util.concurrent.atomic.AtomicLong

enum class MusicPlaybackStage { REQUEST, RESOLVE_QUEUE, RESOLVE, ACCOUNT, SOURCE, SEARCH, JS_QUEUE, JS_RUN, JS_PREPARE, JS_RESULT, HTTP_DNS, HTTP_CONNECT, HTTP_TLS, HTTP_HEADERS, HTTP_BODY, CONNECT }
enum class MusicPlaybackOutcome { START, OK, ERROR, TIMEOUT, CANCELLED, CACHE_HIT, LOCAL_HIT, RETRY, COOLDOWN, RANGE_UNSATISFIABLE, HEAD_RESPONSE }

private class MusicTraceState {
  val request = next.incrementAndGet()
  val started = System.nanoTime()
  val operations = AtomicLong()
  val requests = AtomicLong()
  companion object { private val next = AtomicLong() }
}

/** Monotonic timings only. Never logs URLs, cookies, source names, song IDs or script errors. */
class MusicPlaybackTrace private constructor(private val state: MusicTraceState, private val operation: Long, private val http: Long) {
  internal constructor() : this(MusicTraceState(), 0, 0)
  private val prefix get() = "request=${state.request} operation=$operation http=$http"
  fun record(stage: MusicPlaybackStage, outcome: MusicPlaybackOutcome, nanos: Long = System.nanoTime() - state.started) {
    Log.d("MusicStartup", "$prefix stage=${stage.name} result=${outcome.name} elapsedMs=${nanos / 1_000_000}")
  }
  fun connected(status: Int) {
    Log.d("MusicStartup", "$prefix stage=CONNECT status=${status.coerceIn(100, 599)}")
  }
  internal fun operation(platform: String, quality: String = ""): MusicPlaybackTrace {
    val child = MusicPlaybackTrace(state, state.operations.incrementAndGet(), 0)
    val safePlatform = platform.takeIf { it in setOf("wy", "tx", "kg", "kw", "mg", "bili") } ?: "other"
    val safeQuality = quality.takeIf { it in setOf("hires", "flac24bit", "flac", "320k", "128k") } ?: "none"
    Log.d("MusicStartup", "${child.prefix} stage=ROUTE platform=$safePlatform quality=$safeQuality")
    return child
  }
  internal val candidateObserver = MusicCandidateObserver { route, outcome, kind ->
    val failure=kind?.let{" kind=${it.name}"}.orEmpty()
    Log.d("MusicStartup", "$prefix stage=CANDIDATE route=${route.name} result=${outcome.name}$failure elapsedMs=${(System.nanoTime()-state.started)/1_000_000}")
  }
  internal fun candidate(route:MusicCandidateRoute,outcome:MusicCandidateOutcome,kind:MusicFailureKind?=null) =
    candidateObserver.record(route,outcome,kind)
  internal fun failure(kind:MusicFailureKind) { Log.d("MusicStartup", "$prefix stage=FAILURE kind=${kind.name}") }
  internal fun httpRequest() = MusicPlaybackTrace(state, operation, state.requests.incrementAndGet())
  internal fun response(status: Int) {
    Log.d("MusicStartup", "$prefix stage=HTTP_HEADERS status=${status.coerceIn(100, 599)}")
  }
}

internal suspend fun <T> MusicPlaybackTrace?.measure(stage: MusicPlaybackStage, block: suspend () -> T): T {
  if (this == null) return block()
  val started = System.nanoTime()
  record(stage, MusicPlaybackOutcome.START, 0)
  try {
    return block().also { record(stage, MusicPlaybackOutcome.OK, System.nanoTime() - started) }
  } catch (error: Exception) {
    val outcome = when (error) {
      is TimeoutCancellationException -> MusicPlaybackOutcome.TIMEOUT
      is CancellationException -> MusicPlaybackOutcome.CANCELLED
      else -> if (error.cause is TimeoutCancellationException) MusicPlaybackOutcome.TIMEOUT else MusicPlaybackOutcome.ERROR
    }
    record(stage, outcome, System.nanoTime() - started)
    throw error
  }
}
