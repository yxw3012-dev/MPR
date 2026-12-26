/* SPDX-License-Identifier: AGPL-3.0-or-later */
package app.infinity.mpvz.music

import java.io.IOException
import java.io.EOFException
import javax.net.ssl.SSLException
import kotlinx.serialization.Serializable
import java.net.ConnectException
import java.net.UnknownHostException
import java.time.ZonedDateTime
import java.time.format.DateTimeFormatter
import kotlinx.coroutines.CancellationException

/** Failure category and reporting layer are orthogonal. HTTP 502 from a CDN is not a proxy crash. */
@Serializable
internal enum class MusicFailureKind {
  DNS, TCP, TLS, NETWORK, TIMEOUT, RATE_LIMIT, HTTP, SERVER, AUTH, PERMISSION,
  SEARCH_FAILED, SEARCH_EMPTY, MATCH_REJECTED, SCRIPT, PARSE, NOT_FOUND, PREVIEW, EXPIRED,
  INVALID_MEDIA, RANGE, STREAM_INTERRUPTED, PROXY, DECODE, AUDIO_OUTPUT, BUFFER_TIMEOUT,
  PLAYER, NO_ROUTE, BUDGET, CANCELLED;

  companion object {
    /** The retained P162 fallback helpers use this legacy source name for the same outcome. */
    val UNAVAILABLE: MusicFailureKind get() = NO_ROUTE
  }
}

@Serializable
internal enum class MusicLayer { UPSTREAM, SCRIPT, CACHE, PROXY, PLAYER, SCHEDULER }

internal class MusicResolutionException(
  val kind: MusicFailureKind,
  message: String,
  val retryAfterMillis: Long? = null,
  cause: Throwable? = null,
  val httpStatus: Int? = null,
  val businessCode: String? = null,
  val completeCatalogMiss: Boolean = false,
  val unsatisfiedSize: Long? = null,
) : IOException(message, cause)

internal fun musicFailure(error: Throwable, default: MusicFailureKind = MusicFailureKind.SCRIPT): MusicFailureKind {
  val causes = generateSequence(error) { it.cause }.take(8).toList()
  val typed = causes.filterIsInstance<MusicResolutionException>().firstOrNull()
  return when {
    error is kotlinx.coroutines.TimeoutCancellationException -> MusicFailureKind.TIMEOUT
    error is CancellationException -> MusicFailureKind.CANCELLED
    typed != null && typed.kind != MusicFailureKind.NETWORK -> typed.kind
    causes.any { it is UnknownHostException } -> MusicFailureKind.DNS
    causes.any { it is SSLException } -> MusicFailureKind.TLS
    causes.any { it is ConnectException } -> MusicFailureKind.TCP
    musicResolutionTimedOut(error) -> MusicFailureKind.TIMEOUT
    causes.any { it is EOFException || it is java.net.SocketException } -> MusicFailureKind.NETWORK
    causes.any { it is kotlinx.serialization.SerializationException } -> MusicFailureKind.PARSE
    else -> typed?.kind ?: default
  }
}

internal fun musicHttpError(status: Int, retryAfter: String? = null): MusicResolutionException =
  musicHttpFailure(status, retryAfter) ?: MusicResolutionException(
    when (status) {
      404 -> MusicFailureKind.NOT_FOUND
      410 -> MusicFailureKind.EXPIRED
      416 -> MusicFailureKind.RANGE
      else -> MusicFailureKind.HTTP
    }, "HTTP $status", httpStatus = status,
  )

internal fun musicBusinessError(code: String, message: String, fallback: MusicFailureKind): MusicResolutionException {
  val kind = when (code) {
    "-101", "301", "401", "1000" -> MusicFailureKind.AUTH
    "-403", "403" -> MusicFailureKind.PERMISSION
    "-404", "404" -> MusicFailureKind.NOT_FOUND
    "-412", "-352", "429" -> MusicFailureKind.RATE_LIMIT
    else -> fallback
  }
  return MusicResolutionException(kind, message, businessCode = code)
}

internal fun musicHttpFailure(status: Int, retryAfter: String?, now: Long = System.currentTimeMillis()): MusicResolutionException? {
  val kind = when (status) {
    401, 403 -> MusicFailureKind.AUTH
    412, 429 -> MusicFailureKind.RATE_LIMIT
    in 500..599 -> MusicFailureKind.SERVER
    else -> return null
  }
  val delay = retryAfter?.trim()?.let { value ->
    value.toLongOrNull()?.coerceIn(0, 600)?.times(1_000)
      ?: runCatching { (ZonedDateTime.parse(value, DateTimeFormatter.RFC_1123_DATE_TIME).toInstant().toEpochMilli() - now).coerceIn(0, 600_000) }.getOrNull()
  }
  return MusicResolutionException(kind, "音源服务请求失败（HTTP $status）", delay, httpStatus = status)
}

/** Only typed, local text is shown for playback failures. HTTP 403 is access denied,
 * not proof of an expired login. Keep transport backoff semantics separate from UI advice. */
internal fun musicTerminalMessage(kind: MusicFailureKind, diagnosticId: String? = null, httpStatus: Int? = null): String {
  val advice = when {
    httpStatus == 403 -> "音源访问受限，请检查平台权限或当前账号可用范围"
    kind == MusicFailureKind.AUTH -> "账号验证失败，请确认账号登录状态和访问权限"
    kind == MusicFailureKind.PERMISSION -> "音源访问未获授权，请检查平台权限或音源设置"
    kind == MusicFailureKind.PREVIEW -> "当前音源仅提供试听，未获得完整播放权限"
    kind == MusicFailureKind.RATE_LIMIT -> "音源请求过于频繁，请稍后重试"
    kind in setOf(MusicFailureKind.DNS, MusicFailureKind.TCP, MusicFailureKind.NETWORK) -> "网络连接失败，请检查网络后重试"
    kind == MusicFailureKind.TLS -> "安全连接验证失败，请检查系统时间或更新应用"
    kind in setOf(MusicFailureKind.TIMEOUT, MusicFailureKind.BUFFER_TIMEOUT) -> "音源连接或缓冲超时，请稍后重试"
    kind == MusicFailureKind.SERVER -> "音源服务器暂时不可用，请稍后重试"
    kind == MusicFailureKind.HTTP -> "音源服务请求失败，请稍后重试"
    kind == MusicFailureKind.NOT_FOUND || kind == MusicFailureKind.SEARCH_EMPTY -> "暂无可用的播放资源"
    kind == MusicFailureKind.SEARCH_FAILED || kind == MusicFailureKind.MATCH_REJECTED -> "未找到匹配的播放资源"
    kind == MusicFailureKind.EXPIRED -> "播放资源已过期，请重试"
    kind == MusicFailureKind.SCRIPT || kind == MusicFailureKind.PARSE -> "音源响应异常，请检查音源配置"
    kind == MusicFailureKind.NO_ROUTE -> "没有符合设置的可用音源，请检查音源管理"
    kind == MusicFailureKind.BUDGET -> "本次音源尝试已结束，请稍后重试"
    kind == MusicFailureKind.INVALID_MEDIA || kind == MusicFailureKind.RANGE -> "音频资源无效或不完整，请重试"
    kind == MusicFailureKind.STREAM_INTERRUPTED -> "音频连接中断，请检查网络后重试"
    kind == MusicFailureKind.PROXY -> "本地播放连接异常，请重试"
    kind == MusicFailureKind.DECODE -> "音频解码失败，请检查文件或音质设置"
    kind == MusicFailureKind.AUDIO_OUTPUT -> "请检查音频输出设备"
    kind == MusicFailureKind.PLAYER -> "播放器发生异常，请重试"
    kind == MusicFailureKind.CANCELLED -> "本次播放已取消"
    else -> "请重试；若仍失败，请查看音源诊断"
  }
  // This value is generated by MusicPlaybackTrace, but keep even that input bounded.
  val shortId = diagnosticId?.take(8)?.takeIf { it.matches(Regex("[A-Za-z0-9-]{1,8}")) }
  return "播放失败，$advice" + (shortId?.let { "（诊断：$it）" } ?: "")
}

internal fun musicFailureHttpStatus(error: Throwable): Int? =
  generateSequence(error) { it.cause }.take(8).filterIsInstance<MusicResolutionException>()
    .firstNotNullOfOrNull { it.httpStatus }

/** One recovery probe per failed route, bounded memory and backoff; no delays on the UI thread. */
internal class MusicRouteBackoff(private val now: () -> Long = { System.nanoTime() / 1_000_000 }) {
  private data class State(var failures: Int, var until: Long, var kind: MusicFailureKind, var probe: Long = 0, var manualAfter: Long = 0)
  internal data class Permit(val route: MusicResolutionRoute, val id: Long)
  // Transport or credential failures apply across qualities of a provider. Missing recordings,
  // denied tiers, match failures and decoder failures never open this circuit.
  private val MusicResolutionRoute.endpoint get() = copy(quality = "")
  private var sequence = 0L
  private val routes = linkedMapOf<MusicResolutionRoute, State>()
  @Synchronized fun clear() { routes.clear() }
  @Synchronized fun retainSources(versions:Map<String,String>) { routes.keys.removeAll{versions[it.source]!=it.digest} }
  @Synchronized fun cooldown(route: MusicResolutionRoute): Pair<MusicFailureKind, Long>? =
    routes[route.endpoint]?.let { it.kind to (it.until - now()).coerceAtLeast(0) }

  @Synchronized fun available(route: MusicResolutionRoute, manual: Boolean = false): Boolean {
    val state = routes[route.endpoint] ?: return true
    return state.probe == 0L && (now() >= state.until || (manual && state.kind != MusicFailureKind.RATE_LIMIT && now() >= state.manualAfter))
  }
  @Synchronized fun acquire(route: MusicResolutionRoute, manual: Boolean = false): Permit? {
    if (!available(route, manual)) return null
    val permit=Permit(route,++sequence)
    routes[route.endpoint]?.let { it.probe = permit.id; it.manualAfter = now() + 10_000 }
    return permit
  }
  @Synchronized fun released(permit: Permit?) {
    if(permit!=null)routes[permit.route.endpoint]?.let { if(it.probe==permit.id)it.probe=0 }
  }
  @Synchronized fun succeeded(route: MusicResolutionRoute) { routes.remove(route.endpoint) }
  @Synchronized fun failed(route: MusicResolutionRoute, error: Throwable) {
    if (error is CancellationException) return
    val kind = musicFailure(error)
    val base = when (kind) {
      MusicFailureKind.TIMEOUT -> 30_000L
      MusicFailureKind.DNS, MusicFailureKind.TCP, MusicFailureKind.TLS, MusicFailureKind.NETWORK -> 10_000L
      MusicFailureKind.AUTH -> if (route.source.startsWith("account.")) 60_000L else return
      MusicFailureKind.SERVER -> 15_000L
      MusicFailureKind.RATE_LIMIT -> 30_000L
      else -> return
    }
    val previous = routes[route.endpoint]
    val failures = if (previous == null || now() - previous.until > 600_000) 1 else (previous.failures + 1).coerceAtMost(4)
    val retryAfter = generateSequence(error) { it.cause }.take(8).filterIsInstance<MusicResolutionException>().firstOrNull()?.retryAfterMillis
    val delay = maxOf((base * (1L shl (failures - 1))).coerceAtMost(120_000), retryAfter?.coerceIn(0, 600_000) ?: 0)
    routes.remove(route.endpoint)
    if (routes.size >= 128) routes.remove(routes.keys.first())
    routes[route.endpoint] = State(failures, now() + delay, kind, manualAfter = now() + maxOf(10_000,retryAfter?.coerceIn(0,600_000) ?: 0))
  }
}

/** Native transport evidence survives JS promise/string wrapping. A later successful HTTP response
 * clears it; opaque script errors are deliberately not guessed from translated message text. */
internal class MusicHttpFailureEvidence {
  private var last: MusicResolutionException? = null
  @Synchronized fun completed(error: MusicResolutionException?) { last = error }
  @Synchronized fun scriptFailure(reported: MusicResolutionException): MusicResolutionException {
    val transport = last ?: return reported
    return MusicResolutionException(transport.kind, transport.message.orEmpty(), transport.retryAfterMillis, reported,
      transport.httpStatus, reported.businessCode)
  }
  @Synchronized fun failure(error: Exception): MusicResolutionException {
    if (error is MusicResolutionException) return error
    val transport=last
    return MusicResolutionException(transport?.kind ?: musicFailure(error),
      transport?.message ?: error.message.orEmpty().ifBlank { "音源执行失败" }, transport?.retryAfterMillis, error, transport?.httpStatus, transport?.businessCode)
  }
}
