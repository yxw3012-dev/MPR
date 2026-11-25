/* SPDX-License-Identifier: AGPL-3.0-or-later */
package app.infinity.mpvz.music

import java.io.IOException
import java.net.ConnectException
import java.net.UnknownHostException
import java.time.ZonedDateTime
import java.time.format.DateTimeFormatter
import kotlinx.coroutines.CancellationException

internal enum class MusicFailureKind { TIMEOUT, NETWORK, RATE_LIMIT, SERVER, AUTH, SCRIPT, UNAVAILABLE }
internal class MusicResolutionException(
  val kind: MusicFailureKind, message: String, val retryAfterMillis: Long? = null, cause: Throwable? = null,
) : IOException(message, cause)

internal fun musicFailure(error: Throwable): MusicFailureKind =
  generateSequence(error) { it.cause }.take(8).filterIsInstance<MusicResolutionException>().firstOrNull()?.kind
    ?: when {
      musicResolutionTimedOut(error) -> MusicFailureKind.TIMEOUT
      generateSequence(error) { it.cause }.take(8).any { it is ConnectException || it is UnknownHostException } -> MusicFailureKind.NETWORK
      else -> MusicFailureKind.SCRIPT // Opaque script errors may mean a missing song; never ban a route for them.
    }

internal fun musicHttpFailure(status: Int, retryAfter: String?, now: Long = System.currentTimeMillis()): MusicResolutionException? {
  val kind = when (status) {
    401, 403 -> MusicFailureKind.AUTH
    429 -> MusicFailureKind.RATE_LIMIT
    in 500..599 -> MusicFailureKind.SERVER
    else -> return null
  }
  val delay = retryAfter?.trim()?.let { value ->
    value.toLongOrNull()?.coerceIn(0, 600)?.times(1_000)
      ?: runCatching { (ZonedDateTime.parse(value, DateTimeFormatter.RFC_1123_DATE_TIME).toInstant().toEpochMilli() - now).coerceIn(0, 600_000) }.getOrNull()
  }
  return MusicResolutionException(kind, "音源服务请求失败（HTTP $status）", delay)
}

/** One recovery probe per failed route, bounded memory and backoff; no delays on the UI thread. */
internal class MusicRouteBackoff(private val now: () -> Long = { System.nanoTime() / 1_000_000 }) {
  private data class State(var failures: Int, var until: Long, var kind: MusicFailureKind, var probe: Long = 0, var manualAfter: Long = 0)
  internal data class Permit(val route: MusicResolutionRoute, val id: Long)
  private var sequence=0L
  private val routes = linkedMapOf<MusicResolutionRoute, State>()
  @Synchronized fun clear() { routes.clear() }
  @Synchronized fun retainSources(versions:Map<String,String>) { routes.keys.removeAll{versions[it.source]!=it.digest} }
  @Synchronized fun available(route: MusicResolutionRoute, manual: Boolean = false): Boolean {
    val state = routes[route] ?: return true
    return state.probe == 0L && (now() >= state.until || (manual && state.kind != MusicFailureKind.RATE_LIMIT && now() >= state.manualAfter))
  }
  @Synchronized fun acquire(route: MusicResolutionRoute, manual: Boolean = false): Permit? {
    if (!available(route, manual)) return null
    val permit=Permit(route,++sequence)
    routes[route]?.let { it.probe = permit.id; it.manualAfter = now() + 10_000 }
    return permit
  }
  @Synchronized fun released(permit: Permit?) {
    if(permit!=null)routes[permit.route]?.let { if(it.probe==permit.id)it.probe=0 }
  }
  @Synchronized fun succeeded(route: MusicResolutionRoute) { routes.remove(route) }
  @Synchronized fun failed(route: MusicResolutionRoute, error: Throwable) {
    if (error is CancellationException) return
    val kind = musicFailure(error)
    val base = when (kind) {
      MusicFailureKind.TIMEOUT -> 30_000L
      MusicFailureKind.NETWORK -> 10_000L
      MusicFailureKind.SERVER -> 15_000L
      MusicFailureKind.RATE_LIMIT -> 30_000L
      else -> return
    }
    val previous = routes[route]
    val failures = if (previous == null || now() - previous.until > 600_000) 1 else (previous.failures + 1).coerceAtMost(4)
    val retryAfter = generateSequence(error) { it.cause }.take(8).filterIsInstance<MusicResolutionException>().firstOrNull()?.retryAfterMillis
    val delay = maxOf((base * (1L shl (failures - 1))).coerceAtMost(120_000), retryAfter?.coerceIn(0, 600_000) ?: 0)
    routes.remove(route)
    if (routes.size >= 128) routes.remove(routes.keys.first())
    routes[route] = State(failures, now() + delay, kind, manualAfter = now() + maxOf(10_000,retryAfter?.coerceIn(0,600_000) ?: 0))
  }
}

/** Native transport evidence survives JS promise/string wrapping. A later successful HTTP response
 * clears it; opaque script errors are deliberately not guessed from translated message text. */
internal class MusicHttpFailureEvidence {
  private var last: MusicResolutionException? = null
  @Synchronized fun completed(error: MusicResolutionException?) { last = error }
  @Synchronized fun failure(error: Exception): MusicResolutionException {
    if (error is MusicResolutionException) return error
    val transport=last
    return MusicResolutionException(transport?.kind ?: MusicFailureKind.SCRIPT,
      transport?.message ?: error.message.orEmpty().ifBlank { "音源执行失败" }, transport?.retryAfterMillis, error)
  }
}
