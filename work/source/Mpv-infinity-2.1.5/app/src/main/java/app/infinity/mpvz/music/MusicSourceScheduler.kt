/* SPDX-License-Identifier: AGPL-3.0-or-later */
package app.infinity.mpvz.music

import java.util.concurrent.atomic.AtomicReference
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Job
import kotlinx.coroutines.TimeoutCancellationException
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withTimeout
import kotlinx.coroutines.selects.onTimeout
import kotlinx.coroutines.selects.select as awaitOne

internal fun interface MusicOffer {
  /** True only after the consumer has opened and validated the media, not merely parsed a URL. */
  suspend fun offer(value: ResolvedMusic): Boolean
}

internal data class MusicSelection<T>(
  val route: MusicRoute, val trace: MusicPlaybackTrace?, val resolved: ResolvedMusic, val media: T,
)

/** Two preparation slots, one media connection at a time. A failed candidate resumes its producer. */
internal class MusicSourceScheduler(
  private val health: MusicResolutionHealth,
  private val backoff: MusicRouteBackoff,
  private val upstreams: MusicUpstreams,
  private val hedgeMillis: Long = 350,
) {
  private data class Completion(val route: MusicRoute, val failure: Throwable?, val lastMedia: Boolean, val offered: Boolean)

  @OptIn(kotlinx.coroutines.ExperimentalCoroutinesApi::class)
  suspend fun <T : Any> select(
    routes: List<MusicRoute>,
    options: MusicOptions,
    trace: MusicPlaybackTrace?,
    playback: Boolean,
    manualRetry: Boolean = false,
    assessMedia: Boolean = playback,
    recovery: Boolean = false,
    quarantined: (ResolvedMusic) -> Boolean = { false },
    publish: (() -> Unit) -> Unit = { it() },
    resolve: suspend (MusicRoute, MusicPlaybackTrace?, MusicOffer) -> Unit,
    open: suspend (ResolvedMusic, MusicPlaybackTrace?) -> T,
    discard: (T) -> Unit = {},
    failed: (ResolvedMusic, Throwable) -> Unit = { _, _ -> },
    rejectedCatalogs: MutableSet<String> = mutableSetOf(),
  ): MusicSelection<T> {
    val selected = AtomicReference<MusicSelection<T>?>()
    try {
      return coroutineScope {
        val policy = MusicConnectionPolicy(options)
        val limit = policy.maxAttempts
        val jobs = mutableListOf<Job>()
        val media = Mutex()
        val completed = Channel<Completion>(Channel.UNLIMITED)
        val pending = routes.toMutableList()
        val active = mutableListOf<MusicRoute>()
        // A selection has a single target, query and immutable account/configuration snapshot.
        // Serialize only alternate catalogue lookups. Independent sources can still prepare.
        fun MusicRoute.catalog() = platform.takeIf { needsCatalog && provider == MusicProvider.SCRIPT }
        fun MusicRoute.catalogRejected() = catalog()?.let { it in rejectedCatalogs } == true
        var spent = 0
        var last: Throwable? = null
        val mediaFailure = AtomicReference<Throwable?>()
        val unattempted = if (trace != null) MusicRouteDecisionCounts() else null
        var detailedSkips = 0

        // Leave related active routes pending. On a pre-grant transport failure, use any
        // independent eligible route before spending another slot on the same script family.
        // This is a per-request ordering preference, not a prohibition on a configured source.
        val failedScriptGroups = mutableSetOf<String>()
        fun eligibleIndex(): Int {
          var deferred = -1
          for ((index, candidate) in pending.withIndex()) {
            if (active.any { running -> upstreams.related(candidate, running) ||
                (candidate.catalog() != null && candidate.catalog() == running.catalog()) }) continue
            if (candidate.provider != MusicProvider.SCRIPT || candidate.group !in failedScriptGroups) return index
            if (deferred < 0) deferred = index
          }
          return deferred
        }

        fun start(retry: Boolean = false): Boolean {
          while (pending.isNotEmpty() && spent < limit && !policy.exhausted && selected.get() == null) {
            val index = eligibleIndex()
            if (index < 0) return false
            val route = pending.removeAt(index)
            val child = trace?.operation(route.platform, route.quality, route.label) { hash ->
              publish { upstreams.observed(route, hash) }
            }
            if (route.catalogRejected()) {
              unattempted?.add(route.provider, MusicRouteDecision.CATALOG_REJECTED)
              if (child != null && detailedSkips < 8) {
                detailedSkips++
                child.record(MusicPlaybackStage.ROUTE, MusicPlaybackOutcome.SKIPPED, detail = "catalog-rejected",
                  routeProvider = route.provider, routeDecision = MusicRouteDecision.CATALOG_REJECTED)
              }
              continue
            }
            val cached = route.provider == MusicProvider.CACHE
            val permit = if (!playback || cached) null else backoff.acquire(route.key, manualRetry)
            if (playback && !cached && permit == null) {
              val cooldown = if (child != null) backoff.cooldown(route.key) else null
              unattempted?.add(route.provider, MusicRouteDecision.COOLDOWN)
              if (child != null && detailedSkips < 8) {
                detailedSkips++
                child.record(MusicPlaybackStage.ROUTE, MusicPlaybackOutcome.COOLDOWN, detail = "route-backoff",
                  cooldown = cooldown, routeProvider = route.provider, routeDecision = MusicRouteDecision.COOLDOWN)
              }
              continue
            }
            if (!cached) spent++
            if (retry) trace?.record(MusicPlaybackStage.RETRY, MusicPlaybackOutcome.RETRY,
              detail = "next=${route.label} active=${active.size}")
            // A single multi-CDN response must not consume every slot before another
            // independent provider gets a chance to try its first link.
            val reserved = if (!playback || cached) 0 else pending.asSequence()
              .filter { !it.catalogRejected() && !upstreams.related(route, it) && backoff.available(it.key, manualRetry) }
              .distinctBy { upstreams.group(it) }.take(minOf(2, limit - spent)).count()
            active.add(route)
            child?.record(MusicPlaybackStage.ROUTE, MusicPlaybackOutcome.START, score = route.priority,
              detail = "${route.reason} group=${upstreams.group(route)} attempt=$spent/$limit reserved=$reserved",
              routeProvider = route.provider)
            jobs += launch {
              val started = System.nanoTime()
              var offered = false
              var blocked = false
              var expired: MusicResolutionException? = null
              var waitingForMedia = false
              var opened = false
              var lastMedia = false
              var failure: Throwable? = null
              var lastCandidate: Throwable? = null
              val offer = MusicOffer { value ->
                currentCoroutineContext().ensureActive()
                if (selected.get() != null) throw CancellationException("another-source-won")
                if (quarantined(value)) {
                  blocked = true
                  child?.record(MusicPlaybackStage.CACHE, MusicPlaybackOutcome.REJECTED, detail = "failed-link")
                  return@MusicOffer false
                }
                if (value.expiresAtMillis?.let { it <= System.currentTimeMillis() + 1000 } == true) {
                  val error = MusicResolutionException(MusicFailureKind.EXPIRED, "地址已过期")
                  expired = error
                  child?.error(MusicPlaybackStage.CACHE, error, if (cached) MusicLayer.CACHE else MusicLayer.UPSTREAM)
                  return@MusicOffer false
                }
                if (!offered) {
                  offered = true
                  child?.record(MusicPlaybackStage.RESOLVE, MusicPlaybackOutcome.OK, System.nanoTime() - started,
                    detail = "granted=${value.quality}")
                  if (playback && !cached) publish {
                    health.record(route.platform, route.label, MusicMetric.RESOLVE, true)
                  }
                }
                waitingForMedia = true
                media.withLock {
                  waitingForMedia = false
                  currentCoroutineContext().ensureActive()
                  // A losing producer must never believe its untested candidate was accepted.
                  if (selected.get() != null) throw CancellationException("another-source-won")
                  if (value.expiresAtMillis?.let { it <= System.currentTimeMillis() + 1000 } == true) {
                    expired = MusicResolutionException(MusicFailureKind.EXPIRED, "排队时地址过期")
                    return@withLock false
                  }
                  if (!policy.admit(value.url, reserved)) {
                    child?.record(MusicPlaybackStage.CONNECT, MusicPlaybackOutcome.SKIPPED, detail = "duplicate-link",
                      routeProvider = route.provider, routeDecision = MusicRouteDecision.LINK_NOT_ADMITTED)
                    return@withLock false
                  }
                  opened = true
                  lastMedia = policy.exhausted
                  val start = System.nanoTime()
                  try {
                    val resource = open(value, child)
                    try {
                      currentCoroutineContext().ensureActive()
                    } catch (e: CancellationException) {
                      discard(resource)
                      throw e
                    }
                    // No suspension between ownership transfer and publication.
                    selected.set(MusicSelection(route, child, value, resource))
                    child?.record(MusicPlaybackStage.SELECT, MusicPlaybackOutcome.LEADING, System.nanoTime() - start,
                      detail = if (route.fallback) "fallback" else "original")
                    if (assessMedia) publish {
                      health.record(route.platform, route.label, MusicMetric.MEDIA, true)
                      if (!cached) backoff.succeeded(route.key)
                    }
                    true
                  } catch (e: CancellationException) {
                    throw e
                  } catch (e: Exception) {
                    currentCoroutineContext().ensureActive()
                    failed(value, e)
                    lastCandidate = e
                    mediaFailure.set(e)
                    child?.error(MusicPlaybackStage.CONNECT, e, default = MusicFailureKind.NETWORK,
                      nanos = System.nanoTime() - start)
                    if (policy.exhausted) throw MusicResolutionException(
                      MusicFailureKind.BUDGET, "已达到媒体连接上限", cause = e)
                    false
                  }
                }
              }
              try {
                val timeout = if (playback) minOf(options.timeoutSeconds * 1000L, 8_000L)
                  else options.timeoutSeconds * 1000L
                withTimeout(timeout.coerceAtLeast(1000)) {
                  resolve(route, child, offer)
                }
                if (selected.get() == null) {
                  when {
                    opened -> throw lastCandidate ?: MusicResolutionException(MusicFailureKind.NOT_FOUND, "媒体不可用")
                    expired != null -> throw requireNotNull(expired)
                    blocked || offered -> child?.record(MusicPlaybackStage.ROUTE, MusicPlaybackOutcome.SKIPPED,
                      System.nanoTime() - started, detail = if (blocked) "failed-link" else "duplicate-link",
                      routeProvider = route.provider, routeDecision = if (blocked) MusicRouteDecision.LINK_REJECTED
                        else MusicRouteDecision.LINK_NOT_ADMITTED)
                    else -> throw MusicResolutionException(MusicFailureKind.NOT_FOUND, "该路径没有可用媒体")
                  }
                }
              } catch (e: TimeoutCancellationException) {
                currentCoroutineContext().ensureActive()
                if (waitingForMedia) {
                  child?.record(MusicPlaybackStage.ROUTE, MusicPlaybackOutcome.SKIPPED, System.nanoTime() - started,
                    detail = "media-slot-timeout", routeProvider = route.provider,
                    routeDecision = MusicRouteDecision.MEDIA_SLOT_TIMEOUT)
                } else {
                  failure = MusicResolutionException(MusicFailureKind.TIMEOUT, "本次音源尝试超时", cause = e)
                }
              } catch (e: CancellationException) {
                if (selected.get() == null) child?.record(MusicPlaybackStage.ROUTE, MusicPlaybackOutcome.CANCELLED,
                  System.nanoTime() - started, detail = e.message.orEmpty(), routeProvider = route.provider,
                  routeDecision = MusicRouteDecision.CANCELLED)
                throw e
              } catch (e: Exception) {
                currentCoroutineContext().ensureActive()
                if (e is MusicResolutionException && e.kind == MusicFailureKind.BUDGET) {
                  child?.error(MusicPlaybackStage.CONNECT, e, MusicLayer.SCHEDULER)
                  failure = lastCandidate ?: e
                } else failure = e
              } finally {
                val error = failure
                val winner = selected.get()
                if (winner != null && winner.route !== route) {
                  child?.record(MusicPlaybackStage.ROUTE, MusicPlaybackOutcome.CANCELLED, System.nanoTime() - started,
                    detail = "another-source-won", routeProvider = route.provider,
                    routeDecision = MusicRouteDecision.OTHER_SOURCE_WON)
                } else if (error != null && winner == null) {
                  val kind = musicFailure(error, if (offered) MusicFailureKind.NETWORK else MusicFailureKind.PARSE)
                  val layer = when {
                    kind == MusicFailureKind.BUDGET -> MusicLayer.SCHEDULER
                    kind == MusicFailureKind.SCRIPT -> MusicLayer.SCRIPT
                    cached && !offered -> MusicLayer.CACHE
                    else -> MusicLayer.UPSTREAM
                  }
                  child?.error(MusicPlaybackStage.ROUTE, error, layer, kind, System.nanoTime() - started)
                  if (playback && (!offered || assessMedia) && kind !in setOf(
                      MusicFailureKind.BUDGET, MusicFailureKind.MATCH_REJECTED, MusicFailureKind.SEARCH_EMPTY,
                      MusicFailureKind.PERMISSION, MusicFailureKind.PREVIEW, MusicFailureKind.NOT_FOUND)) publish {
                    if (offered || !cached) {
                      health.record(route.platform, route.label, if (offered) MusicMetric.MEDIA else MusicMetric.RESOLVE, false, kind)
                      if (route.fallback) health.record(route.platform, route.label, MusicMetric.FALLBACK, false)
                      if (recovery && !cached) health.record(route.platform, route.label, MusicMetric.RECOVERY, false)
                    }
                    // A CDN 403 does not establish that the user's account has expired.
                    if (!cached && (!offered || kind != MusicFailureKind.AUTH)) backoff.failed(route.key, error)
                  }
                }
                completed.trySend(Completion(route, error, lastMedia, offered))
              }
            }.also { job -> job.invokeOnCompletion { backoff.released(permit) } }
            return true
          }
          return false
        }

        try {
          start()
          var accelerate = routes.firstOrNull()?.let { it.fallback && !it.remembered } == true
          while (active.isNotEmpty() && selected.get() == null) {
            val hedge = playback && !policy.exhausted && active.size == 1 && spent < limit && eligibleIndex() >= 0 &&
              active.single().provider != MusicProvider.CACHE
            if (hedge && accelerate) {
              if (start()) continue
            }
            // A cancellable receive wrapped in withTimeoutOrNull may lose a completed element
            // exactly at the boundary. Select commits either the receive or the hedge, atomically.
            val event = if (hedge) awaitOne<Completion?> {
              completed.onReceive { it }
              onTimeout(hedgeMillis) { null }
            } else completed.receive()
            if (event == null) {
              start()
              continue
            }
            active.remove(event.route)
            event.failure?.let {
              last = it
              if ((it as? MusicResolutionException)?.completeCatalogMiss == true)
                event.route.catalog()?.let(rejectedCatalogs::add)
              if (playback && event.route.provider == MusicProvider.SCRIPT && !event.offered &&
                musicFailure(it) in setOf(
                  MusicFailureKind.DNS, MusicFailureKind.TCP, MusicFailureKind.TLS, MusicFailureKind.NETWORK,
                  MusicFailureKind.TIMEOUT, MusicFailureKind.RATE_LIMIT, MusicFailureKind.SERVER,
                )
              ) failedScriptGroups += event.route.group
            }
            if (event.lastMedia) break
            accelerate = true
            if (selected.get() == null && (active.isEmpty() || playback)) start(retry = true)
          }
          selected.get() ?: throw (mediaFailure.get() ?: last ?: MusicResolutionException(
            MusicFailureKind.NO_ROUTE,
            when {
              !options.playbackFamilies.official && !options.playbackFamilies.scripts && !options.playbackFamilies.bili ->
                "在线播放音源已全部关闭，请在音源管理中开启"
              options.playbackFamilies.scripts && options.lockedSource.isNotBlank() -> "固定音源不可用，请检查授权、平台和音质"
              else -> "没有符合设置的可用音源"
            },
          ))
        } finally {
          if (trace != null && unattempted != null) {
            // Pending candidates did not start. Log fixed counters, not invented attempt IDs or another eligibility scan.
            val cancelled = !currentCoroutineContext().isActive
            for (route in pending) unattempted.add(route.provider, when {
              selected.get() != null -> MusicRouteDecision.OTHER_SOURCE_WON
              route.catalogRejected() -> MusicRouteDecision.CATALOG_REJECTED
              spent >= limit -> MusicRouteDecision.ROUTE_LIMIT
              policy.exhausted -> MusicRouteDecision.MEDIA_LIMIT
              cancelled -> MusicRouteDecision.CANCELLED
              else -> MusicRouteDecision.REQUEST_ENDED
            })
            trace.routesNotStarted(unattempted.snapshot())
          }
          jobs.forEach { if (it.isActive) it.cancel(CancellationException(
            when {
              selected.get() != null -> "another-source-won"
              policy.exhausted -> "media-budget-exhausted"
              else -> "request-ended"
            },
          )) }
        }
      }
    } catch (e: Throwable) {
      selected.get()?.let { discard(it.media) }
      throw e
    }
  }
}
