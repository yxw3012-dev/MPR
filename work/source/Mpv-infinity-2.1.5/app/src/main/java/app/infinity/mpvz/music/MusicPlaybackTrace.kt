/* SPDX-License-Identifier: AGPL-3.0-or-later */
package app.infinity.mpvz.music

import app.infinity.mpvz.BuildConfig
import java.util.UUID
import java.util.concurrent.atomic.AtomicInteger
import kotlinx.coroutines.CancellationException
import kotlinx.serialization.Serializable

enum class MusicPlaybackStage {
  REQUEST, QUEUE, ROUTE, RESOLVE_QUEUE, RESOLVE, ACCOUNT, SOURCE, SEARCH, MATCH, DETAIL, AUDIO,
  JS_QUEUE, JS_RUN, JS_PREPARE, JS_RESULT, HTTP_DNS, HTTP_CONNECT, HTTP_TLS, HTTP_HEADERS, HTTP_BODY,
  CACHE, CONNECT, FIRST_BYTE, SELECT, PROXY, STREAM, MPV_START, MPV_LOADED, MEDIA3_START, MEDIA3_LOADED, DECODE, AUDIO_OUTPUT,
  PREFIX, STABLE, PLAYBACK, BUFFER, INTERRUPT, RETRY, RECOVERY, HANDOFF, SKIP, END,
}

enum class MusicPlaybackOutcome {
  START, OK, ERROR, TIMEOUT, CANCELLED, CACHE_HIT, LOCAL_HIT, EXPIRED, REFRESH, RETRY, COOLDOWN,
  EMPTY, REJECTED, LEADING, SUPERSEDED, SKIPPED, REUSED, RANGE_UNSATISFIABLE, HEAD_RESPONSE,
}

@Serializable
internal enum class MusicTrigger { UNKNOWN, MANUAL, RESUME, QUEUE, FAILURE_SKIP, RETRY }

internal enum class MusicLogLevel { DEBUG, INFO, WARN, ERROR }

@Serializable
internal enum class MusicResult { PLAYING, RECOVERED, FAILED, SKIPPED, CANCELLED, ENDED, SEARCHED, READY }

@Serializable
internal data class MusicProblem(
  val layer: MusicLayer,
  val kind: MusicFailureKind,
  val message: String,
  val type: String,
  val stack: List<String> = emptyList(),
  val causeId: Int? = null,
)

@Serializable
internal data class MusicEvent(
  val atMs: Long,
  val stage: MusicPlaybackStage,
  val outcome: MusicPlaybackOutcome,
  val level: MusicLogLevel,
  val operation: Int = 0,
  val platform: String = "",
  val source: String = "",
  val quality: String = "",
  val http: Int = 0,
  val durationMs: Long? = null,
  val status: Int? = null,
  val code: String? = null,
  val count: Int? = null,
  val score: Int? = null,
  val detail: String = "",
  val error: MusicProblem? = null,
  val repeats: Int = 1,
  val relatedTraceId: String? = null,
  val cooldownKind: MusicFailureKind? = null,
  val cooldownMs: Long? = null,
  val routeProvider: MusicProvider? = null,
  val routeDecision: MusicRouteDecision? = null,
)

@Serializable
internal data class MusicAttemptSummary(
  val operation: Int,
  val platform: String,
  val source: String,
  val quality: String,
  val priority: Int?,
  val reason: String,
  val outcome: MusicPlaybackOutcome,
  val stage: MusicPlaybackStage,
  val elapsedMs: Long,
  val firstByteMs: Long?,
  val failure: MusicFailureKind?,
  val httpStatus: Int?,
  val businessCode: String?,
  val routeProvider: MusicProvider? = null,
  val routeDecision: MusicRouteDecision? = null,
  val routeStarted: Boolean? = null,
)

@Serializable
internal data class MusicMediaInfo(
  val container: String = "",
  val codec: String = "",
  val output: String = "",
  val sampleRateHz: Int? = null,
  val bitrateBps: Int? = null,
  val durationMs: Long? = null,
)

@Serializable
internal data class MusicDiagnosticReport(
  val schema: Int = 1,
  val versionCode: Int = 0,
  val buildSha: String = "",
  val adapterVersion: Int = 0,
  val trigger: MusicTrigger = MusicTrigger.UNKNOWN,
  val parent: String? = null,
  val chain: String? = null,
  val intentGeneration: Long = 0,
  val ticketGeneration: Long = 0,
  val configuration: Long? = null,
  val accountPresent: Boolean? = null,
  val stable: Boolean = false,
  val stages: Map<MusicPlaybackStage, MusicPlaybackOutcome> = emptyMap(),
  val traceId: String,
  val timeMillis: Long,
  val elapsedMs: Long,
  val platform: String,
  val title: String,
  val artist: String,
  val song: String,
  val durationSec: Int,
  val queueIndex: Int,
  val queueSize: Int,
  val generation: Long,
  val result: MusicResult,
  val played: Boolean,
  val selected: String,
  val startupMs: Long?,
  val httpRequests: Int,
  val recoveries: Int,
  val suppressed: Int,
  val events: List<MusicEvent>,
  val attempts: List<MusicAttemptSummary> = emptyList(),
  val retries: Int = 0,
  val selectedPlatform: String = "",
  val selectedQuality: String = "",
  val media: MusicMediaInfo? = null,
  val routePlans: List<MusicRoutePlanReport> = emptyList(),
  val routePlansOmitted: Int = 0,
  val routesNotStarted: List<MusicRouteDecisionCount> = emptyList(),
  val entry: String = "",
  val catalogId: String = "",
  val mediaMid: String = "",
  val songType: Int? = null,
  val profileVerified: Boolean? = null,
  val loginStage: String = "",
) {
  /** Build the compact index on the IO writer. Keep all individual attempts, including races. */
  fun indexed(): MusicDiagnosticReport {
    val ordered = events.sortedBy { it.atMs }
    val summaries = ordered.filter { it.operation > 0 }.groupBy { it.operation }.map { (operation, steps) ->
      val route = steps.firstOrNull { it.stage == MusicPlaybackStage.ROUTE } ?: steps.first()
      val last = steps.lastOrNull {
        it.stage in setOf(MusicPlaybackStage.PLAYBACK, MusicPlaybackStage.ROUTE, MusicPlaybackStage.SELECT,
          MusicPlaybackStage.RECOVERY, MusicPlaybackStage.INTERRUPT, MusicPlaybackStage.END) || it.error != null
      } ?: steps.last()
      val problem = if (last.error == null) null else steps.lastOrNull {
        it.stage != MusicPlaybackStage.ROUTE && it.error?.kind == last.error.kind
      } ?: last
      val result = problem ?: last
      // A player callback can repeat a known transport failure without its upstream status.
      val cause = result.error?.let { failure ->
        steps.lastOrNull { it.error?.kind == failure.kind && it.error.layer == failure.layer &&
          (it.status != null || it.code != null) }
      }
      val started = steps.any { it.stage == MusicPlaybackStage.ROUTE && it.outcome == MusicPlaybackOutcome.START }
      MusicAttemptSummary(operation, route.platform, route.source, route.quality, route.score, route.detail,
        result.outcome, result.stage, (last.atMs - route.atMs).coerceAtLeast(0),
        steps.firstOrNull { it.stage == MusicPlaybackStage.FIRST_BYTE }?.durationMs,
        result.error?.kind, result.status ?: cause?.status, result.code ?: cause?.code,
        routeProvider = route.routeProvider,
        routeDecision = last.routeDecision ?: result.routeDecision,
        routeStarted = when {
          started -> true
          route.routeDecision in setOf(MusicRouteDecision.CATALOG_REJECTED, MusicRouteDecision.COOLDOWN,
            MusicRouteDecision.ACCOUNT_NOT_CONFIGURED, MusicRouteDecision.QUALITY_UNSUPPORTED) -> false
          else -> null
        })
    }
    val milestones = listOf(MusicPlaybackStage.SEARCH, MusicPlaybackStage.MATCH, MusicPlaybackStage.RESOLVE,
      MusicPlaybackStage.HTTP_HEADERS, MusicPlaybackStage.PREFIX, MusicPlaybackStage.MPV_LOADED,
      MusicPlaybackStage.PLAYBACK, MusicPlaybackStage.STABLE)
    val timeline = milestones.associateWith { stage ->
      val observations = ordered.filter { it.stage == stage }
      observations.lastOrNull { it.outcome == MusicPlaybackOutcome.OK }?.outcome
        ?: observations.lastOrNull()?.outcome ?: MusicPlaybackOutcome.SKIPPED
    }
    return copy(stages = timeline, events = ordered, attempts = summaries, retries = events.filter { it.outcome == MusicPlaybackOutcome.RETRY }.sumOf { it.repeats })
  }

  fun matches(query: String, filterPlatform: String, failure: MusicFailureKind?, since: Long): Boolean =
    timeMillis >= since &&
      (filterPlatform.isBlank() || platform == filterPlatform || events.any { it.platform == filterPlatform }) &&
      (failure == null || events.any { it.error?.kind == failure }) &&
      (query.isBlank() || listOf(title, artist, song, traceId, selected).any { it.contains(query.trim(), true) } ||
        events.any { it.relatedTraceId?.contains(query.trim(), true) == true || it.source.contains(query.trim(), true) })
}

internal fun interface MusicReportSink { fun submit(report: MusicDiagnosticReport) }

private class MusicTraceState(val sink: MusicReportSink?, val clock: () -> Long) {
  val id = UUID.randomUUID().toString()
  val timeMillis = System.currentTimeMillis()
  val started = clock()
  var trigger = MusicTrigger.UNKNOWN
  var parent: String? = null
  var chain: String? = null
  var intent = 0L
  var ticket = 0L
  var revision: Long? = null
  var account: Boolean? = null
  var entry = ""
  var catalogId = ""
  var mediaMid = ""
  var songType: Int? = null
  var profileVerified: Boolean? = null
  var loginStage = ""
  var stable = false
  val operations = AtomicInteger()
  val requests = AtomicInteger()
  // IDs are local to the report. Never retain an exception or its raw message for correlation.
  private val causes = java.util.WeakHashMap<Throwable, Int>()
  private var lastCause = 0
  @Synchronized fun causeId(error: Throwable): Int {
    val root = generateSequence(error) { it.cause }.take(8).last()
    return causes.getOrPut(root) { ++lastCause }
  }
  val events = ArrayList<MusicEvent>()
  val routePlans = ArrayList<MusicRoutePlanReport>(MUSIC_ROUTE_PLAN_LIMIT)
  var routePlansOmitted = 0
  val routesNotStarted = MusicRouteDecisionCounts()
  // A canceled job may never enter launch. Track the operation from dispatch to completion so
  // the frozen terminal snapshot can close it even if its coroutine has not run yet.
  val pending = mutableMapOf<Int, MusicEvent>()
  var platform = ""
  var title = ""
  var artist = ""
  var song = ""
  var seconds = 0
  var generation = 0L
  var queueIndex = -1
  var queueSize = 0
  var suppressed = 0
  var selected = ""
  var selectedPlatform = ""
  var selectedQuality = ""
  var startup: Long? = null
  var media: MusicMediaInfo? = null
  var recoveries = 0
  var terminal = false

  private fun MusicEvent.essential() = error != null || when (stage) {
    MusicPlaybackStage.REQUEST, MusicPlaybackStage.QUEUE, MusicPlaybackStage.ROUTE, MusicPlaybackStage.SELECT,
    MusicPlaybackStage.FIRST_BYTE, MusicPlaybackStage.PLAYBACK, MusicPlaybackStage.INTERRUPT,
    MusicPlaybackStage.RECOVERY, MusicPlaybackStage.HANDOFF, MusicPlaybackStage.SKIP, MusicPlaybackStage.END -> true
    else -> false
  }

  fun append(event: MusicEvent) {
    if (terminal) return
    if (event.operation != 0) {
      when (event.stage) {
        MusicPlaybackStage.ROUTE -> if (event.outcome == MusicPlaybackOutcome.START) {
          pending[event.operation] = event
        } else pending.remove(event.operation)
        MusicPlaybackStage.PLAYBACK -> if (event.outcome == MusicPlaybackOutcome.OK) pending.remove(event.operation)
        MusicPlaybackStage.INTERRUPT, MusicPlaybackStage.END -> pending.remove(event.operation)
        MusicPlaybackStage.AUDIO_OUTPUT, MusicPlaybackStage.DECODE, MusicPlaybackStage.BUFFER ->
          if (event.error != null) pending.remove(event.operation)
        else -> Unit
      }
    }
    val last = events.lastOrNull()
    if (last != null && event.atMs - last.atMs < 1000 &&
      last.copy(atMs = event.atMs, durationMs = event.durationMs, repeats = 1) == event
    ) {
      events[events.lastIndex] = last.copy(repeats = last.repeats + 1)
      return
    }
    // Preserve the request, route decisions, errors and final playback events ahead of wire timings.
    if (events.size == 320) {
      var index = events.indexOfFirst { it.level == MusicLogLevel.DEBUG }
      if (index < 0) {
        if (event.level == MusicLogLevel.DEBUG) { suppressed++; return }
        index = events.indexOfFirst { !it.essential() }
        if (index < 0 && !event.essential()) { suppressed++; return }
      }
      events.removeAt(if (index >= 0) index else 1)
      suppressed++
    }
    events.add(event)
  }
}

/** Shared by every resolver, HTTP reopen and MPV generation for one user/queue selection. */
class MusicPlaybackTrace private constructor(
  private val state: MusicTraceState,
  private val operation: Int = 0,
  private val http: Int = 0,
  internal val platform: String = "",
  internal val source: String = "",
  internal val quality: String = "",
  private val observedOrigin: ((String) -> Unit)? = null,
) {
  internal constructor(sink: MusicReportSink? = null, clock: () -> Long = System::nanoTime) :
    this(MusicTraceState(sink, clock))

  internal val id get() = state.id
  internal val expectedSeconds get() = synchronized(state) { state.seconds }
  internal val elapsedMs get() = ((state.clock() - state.started) / 1_000_000).coerceAtLeast(0)

  internal fun intent(trigger: MusicTrigger, generation: Long, previous: MusicPlaybackTrace? = null) {
    val root = previous?.let { synchronized(it.state) { it.state.chain ?: it.id } }
    synchronized(state) {
      state.trigger = trigger
      state.intent = generation
      state.parent = previous?.id
      state.chain = root
    }
  }
  internal fun ticket(id: Long) = synchronized(state) { state.ticket = id }
  internal fun configuration(revision: Long, account: Boolean) = synchronized(state) {
    state.revision = revision
    state.account = account
  }
  internal fun routePlan(plan: MusicRoutePlanReport) = synchronized(state) {
    if (state.terminal) return@synchronized
    if (state.routePlans.size < MUSIC_ROUTE_PLAN_LIMIT) state.routePlans.add(plan.bounded())
    else {
      // Keep the earliest observations and the latest re-resolution, not an unbounded history.
      state.routePlans[MUSIC_ROUTE_PLAN_LIMIT - 1] = plan.bounded()
      state.routePlansOmitted = (state.routePlansOmitted + 1).coerceAtMost(MUSIC_ROUTE_COUNT_LIMIT)
    }
    Unit
  }

  internal fun routesNotStarted(counts: List<MusicRouteDecisionCount>) = synchronized(state) {
    if (!state.terminal) counts.forEach { state.routesNotStarted.add(it.provider, it.reason, it.count) }
  }

  internal fun stable() = synchronized(state) {
    if (!state.stable && !state.terminal) {
      state.stable = true
      record(MusicPlaybackStage.STABLE, MusicPlaybackOutcome.OK)
      if (state.startup != null) publish(if (state.recoveries > 0) MusicResult.RECOVERED else MusicResult.PLAYING)
    }
  }

  internal fun entry(value: String) = synchronized(state) { state.entry = diagnosticEntry(value) }
  internal fun profile(verified: Boolean) = synchronized(state) { state.profileVerified = verified }
  internal fun login(platform: String, stage: String, present: Boolean, verified: Boolean) = synchronized(state) {
    state.platform = platform
    state.loginStage = stage
    state.account = present
    state.profileVerified = verified
  }

  internal fun identify(song: OnlineSong) = synchronized(state) {
    state.platform = song.platform.takeIf { it in musicPlatforms }.orEmpty()
    state.title = MusicRedaction.clean(song.title, 120)
    state.artist = MusicRedaction.clean(song.artist, 100)
    state.song = MusicRedaction.id(song.key)
    state.catalogId = diagnosticSongId(song.platform, song.id)
    state.mediaMid = if (song.platform == "tx") AccountSongMetadata.mediaIds(song.raw).singleOrNull().orEmpty() else ""
    state.songType = if (song.platform == "tx") AccountSongMetadata.songType(song.raw) else null
    state.seconds = song.duration
  }

  internal fun bind(generation: Long, index: Int, size: Int, mode: String, recovery: Boolean = false) {
    synchronized(state) {
      state.generation = generation
      state.queueIndex = index
      state.queueSize = size
      // A retry has its own output even if the player reuses the same URL.
      // Keep earlier observations in the event timeline, never in the new renderer's fields.
      state.media = null
      if (recovery) state.recoveries++
    }
    record(MusicPlaybackStage.QUEUE, MusicPlaybackOutcome.START, detail = "generation=$generation index=$index size=$size $mode")
  }

  internal fun operation(
    platform: String, quality: String = "", source: String = this.source,
    origin: ((String) -> Unit)? = observedOrigin,
  ) = MusicPlaybackTrace(
    state, state.operations.incrementAndGet(), 0, platform.takeIf { it in musicPlatforms } ?: "other",
    if (source.matches(Regex("js\\.[a-f0-9]{12}"))) source else MusicRedaction.source(source),
    MusicRedaction.clean(quality, 24), origin,
  )

  internal fun httpRequest(host: String = "", media: Boolean = false): MusicPlaybackTrace {
    val child = MusicPlaybackTrace(state, operation, state.requests.incrementAndGet(), platform, source, quality)
    if (host.isNotBlank()) {
      val origin = MusicRedaction.id(host)
      if (!media) observedOrigin?.invoke(origin)
      child.record(MusicPlaybackStage.HTTP_HEADERS, MusicPlaybackOutcome.START,
        detail = "origin=$origin type=${if (media) "media" else "api"}")
    }
    return child
  }
  internal fun failure(kind: MusicFailureKind) {
    val outcome = when (kind) {
      MusicFailureKind.CANCELLED -> MusicPlaybackOutcome.CANCELLED
      MusicFailureKind.TIMEOUT, MusicFailureKind.BUFFER_TIMEOUT -> MusicPlaybackOutcome.TIMEOUT
      else -> MusicPlaybackOutcome.ERROR
    }
    record(MusicPlaybackStage.RESOLVE, outcome, detail = "kind=" + kind.name)
  }

  internal fun response(status: Int) {
    record(MusicPlaybackStage.HTTP_HEADERS, MusicPlaybackOutcome.OK,
      status = status.coerceIn(100, 599))
  }

  internal fun selected(grantedQuality: String = quality) = synchronized(state) {
    state.selected = source
    state.selectedPlatform = platform
    state.selectedQuality = MusicRedaction.clean(grantedQuality, 24)
  }

  internal fun media(sample: MusicPlayerSample) = synchronized(state) {
    val previous = state.media ?: MusicMediaInfo()
    state.media = previous.copy(
      container = MusicRedaction.clean(sample.format, 48).ifBlank { previous.container },
      codec = MusicRedaction.clean(sample.codec, 48).ifBlank { previous.codec },
      output = MusicRedaction.clean(sample.output, 48).ifBlank { previous.output },
      sampleRateHz = sample.sampleRate?.takeIf { it > 0 } ?: previous.sampleRateHz,
      bitrateBps = sample.bitrate?.takeIf { it > 0 } ?: previous.bitrateBps,
      durationMs = sample.duration?.takeIf { it.isFinite() && it > 0 }?.let { (it * 1000).toLong() } ?: previous.durationMs,
    )
  }

  internal fun record(
    stage: MusicPlaybackStage,
    outcome: MusicPlaybackOutcome,
    nanos: Long? = null,
    detail: String = "",
    status: Int? = null,
    code: String? = null,
    count: Int? = null,
    score: Int? = null,
    problem: MusicProblem? = null,
    relatedTraceId: String? = null,
    cooldown: Pair<MusicFailureKind, Long>? = null,
    routeProvider: MusicProvider? = null,
    routeDecision: MusicRouteDecision? = null,
  ) {
    val level = when {
      outcome == MusicPlaybackOutcome.ERROR || outcome == MusicPlaybackOutcome.TIMEOUT -> MusicLogLevel.ERROR
      outcome in setOf(MusicPlaybackOutcome.RETRY, MusicPlaybackOutcome.COOLDOWN, MusicPlaybackOutcome.REJECTED,
        MusicPlaybackOutcome.EMPTY, MusicPlaybackOutcome.EXPIRED) -> MusicLogLevel.WARN
      stage.name.startsWith("HTTP_") || stage.name.startsWith("JS_") -> MusicLogLevel.DEBUG
      else -> MusicLogLevel.INFO
    }
    val event = MusicEvent(elapsedMs, stage, outcome, level, operation, platform, source, quality, http,
      nanos?.let { (it / 1_000_000).coerceAtLeast(0) }, status, code?.takeIf { it.matches(businessCode) },
      count, score, MusicRedaction.clean(detail, 220), problem,
      cooldownKind = cooldown?.first, cooldownMs = cooldown?.second,
      relatedTraceId = relatedTraceId?.takeIf { it.matches(traceReference) },
      routeProvider = routeProvider, routeDecision = routeDecision)
    synchronized(state) { state.append(event) }
  }

  internal fun error(
    stage: MusicPlaybackStage, error: Throwable,
    layer: MusicLayer = MusicLayer.UPSTREAM, default: MusicFailureKind = MusicFailureKind.PARSE,
    nanos: Long? = null, detail: String = "",
  ) {
    val kind = musicFailure(error, default)
    if (kind == MusicFailureKind.CANCELLED) {
      record(stage, MusicPlaybackOutcome.CANCELLED, nanos, detail.ifBlank { error.message.orEmpty() })
      return
    }
    val causes = generateSequence(error) { it.cause }.take(8).toList()
    val typed = causes.filterIsInstance<MusicResolutionException>().firstOrNull()
    val innermostFirst = causes.asReversed()
    val type = innermostFirst.firstNotNullOfOrNull { diagnosticExceptionType(it.javaClass.simpleName) }
      ?: error.javaClass.simpleName.take(80)
    val frames = if (kind in setOf(MusicFailureKind.SEARCH_EMPTY, MusicFailureKind.MATCH_REJECTED,
        MusicFailureKind.NOT_FOUND, MusicFailureKind.PREVIEW)) emptyList() else innermostFirst.asSequence()
      .flatMap { it.stackTrace.asSequence() }
      .filter { it.className.startsWith("app.infinity.mpvz.") || it.className.startsWith("okhttp3.") }
      .map { "${it.className.substringAfterLast('.')}.${it.methodName}:${it.lineNumber}".take(100) }
      .distinct().take(4).toList()
    val message = causes.take(3).map { MusicRedaction.clean(it.message, 150) }
      .filter { it.isNotBlank() }.distinct().joinToString(" ← ").take(240)
    record(stage, when (kind) {
      MusicFailureKind.TIMEOUT, MusicFailureKind.BUFFER_TIMEOUT -> MusicPlaybackOutcome.TIMEOUT
      MusicFailureKind.SEARCH_EMPTY -> MusicPlaybackOutcome.EMPTY
      MusicFailureKind.MATCH_REJECTED -> MusicPlaybackOutcome.REJECTED
      else -> MusicPlaybackOutcome.ERROR
    }, nanos, detail, typed?.httpStatus, typed?.businessCode,
      problem = MusicProblem(layer, kind, message, type, frames, state.causeId(error)))
  }

  internal fun report(result: MusicResult): MusicDiagnosticReport = synchronized(state) {
    if (result == MusicResult.PLAYING || result == MusicResult.RECOVERED) {
      if (state.startup == null) state.startup = elapsedMs
    }
    MusicDiagnosticReport(
      schema = 2, versionCode = BuildConfig.VERSION_CODE, buildSha = BuildConfig.GIT_SHA, adapterVersion = 2,
      trigger = state.trigger, parent = state.parent, chain = state.chain, intentGeneration = state.intent,
      ticketGeneration = state.ticket, configuration = state.revision, accountPresent = state.account, stable = state.stable,
      traceId = state.id, timeMillis = state.timeMillis, elapsedMs = elapsedMs,
      entry = state.entry, catalogId = state.catalogId, mediaMid = state.mediaMid, songType = state.songType,
      profileVerified = state.profileVerified, loginStage = state.loginStage,
      platform = state.platform, title = state.title, artist = state.artist, song = state.song,
      durationSec = state.seconds, queueIndex = state.queueIndex, queueSize = state.queueSize,
      generation = state.generation, result = result, played = state.startup != null,
      selected = state.selected, selectedPlatform = state.selectedPlatform, selectedQuality = state.selectedQuality,
      startupMs = state.startup, httpRequests = state.requests.get(),
      recoveries = state.recoveries, suppressed = state.suppressed, events = state.events.toList(), media = state.media,
      routePlans = state.routePlans.toList(), routePlansOmitted = state.routePlansOmitted,
      routesNotStarted = state.routesNotStarted.snapshot(),
    )
  }

  internal fun retire(played: Boolean, reason: String) = synchronized(state) {
    if (state.terminal) return@synchronized
    val at = elapsedMs
    for (route in state.pending.values.toList()) {
      state.append(route.copy(atMs = at, outcome = MusicPlaybackOutcome.CANCELLED,
        durationMs = at - route.atMs, score = null, detail = MusicRedaction.clean(reason),
        routeDecision = MusicRouteDecision.SUPERSEDED))
    }
    record(MusicPlaybackStage.END, MusicPlaybackOutcome.SUPERSEDED, detail = reason)
    publish(if (played) MusicResult.ENDED else MusicResult.CANCELLED)
  }

  private companion object {
    // Only numeric provider and native error codes are part of the adapters' schema.
    val businessCode = Regex("-?[0-9]{1,12}")
    val traceReference = Regex("[0-9a-f]{8}-[0-9a-f]{4}-4[0-9a-f]{3}-[89ab][0-9a-f]{3}-[0-9a-f]{12}")
  }

  /** Only snapshots cross into the writer, never throwables or active requests. */
  internal fun publish(result: MusicResult, keepOpen: Boolean = false) = synchronized(state) {
    if (state.terminal) return@synchronized
    val snapshot = report(result)
    state.terminal = !keepOpen && result in setOf(MusicResult.FAILED, MusicResult.SKIPPED, MusicResult.ENDED,
      MusicResult.CANCELLED, MusicResult.SEARCHED)
    state.sink?.submit(snapshot)
    Unit
  }
}

internal suspend fun <T> MusicPlaybackTrace?.measure(
  stage: MusicPlaybackStage,
  layer: MusicLayer = MusicLayer.UPSTREAM,
  kind: MusicFailureKind = MusicFailureKind.PARSE,
  detail: String = "",
  block: suspend () -> T,
): T {
  if (this == null) return block()
  val started = System.nanoTime()
  record(stage, MusicPlaybackOutcome.START, detail = detail)
  try {
    return block().also { record(stage, MusicPlaybackOutcome.OK, System.nanoTime() - started) }
  } catch (e: Exception) {
    error(stage, e, layer, kind, System.nanoTime() - started)
    throw e
  }
}
