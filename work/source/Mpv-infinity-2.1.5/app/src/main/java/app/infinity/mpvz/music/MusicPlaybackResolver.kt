/* SPDX-License-Identifier: AGPL-3.0-or-later */
package app.infinity.mpvz.music

import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.serialization.json.*

/** The single route factory used by URL lookup, actual playback, and downloads. */
internal class MusicPlaybackResolver(
  private val repo: OnlineMusicRepository,
  private val state: MusicResolutionState,
  private val catalog: MusicCatalogSearch,
  private val health: MusicResolutionHealth,
) {
  private val backoff = MusicRouteBackoff()
  private val upstreams = MusicUpstreams()
  private val badLinks = MusicFailedLinks()
  // Only a provisioned adapter may expose native video playback. Search access is independent.
  private val video = repo.nativeVideo
  val hasVideoPlayback get() = video != null
  private val plan = MusicSourcePlan(health, upstreams, allowBili = hasVideoPlayback)
  private val scheduler = MusicSourceScheduler(health, backoff, upstreams)
  private val locks = Array(32) { Mutex() }

  fun sourceStatus(source: MusicSource, installed: List<MusicSource>): String {
    if (!source.enabled || runCatching { source.requireAuthorization() }.isFailure) return source.status
    val label = MusicRedaction.source(source.id, source.digest)
    val platforms = source.platforms.filterValues { it.isNotEmpty() }.keys
    val cooling = platforms.filter { !backoff.available(MusicResolutionRoute(it, source.id, source.digest, "")) }
    val started = platforms.filter { health.snapshot(it, label).play.successes > 0 }
    val peers = installed.filter { it.enabled }.map { MusicRedaction.source(it.id, it.digest) }
    return buildList {
      add(when {
        platforms.isEmpty() -> "未声明播放能力"
        started.isEmpty() -> "播放未验证"
        else -> "近期完整启动 " + started.joinToString("、") { musicPlatforms[it] ?: it }
      })
      if (cooling.isNotEmpty()) add("冷却中 " + cooling.joinToString("、") { musicPlatforms[it] ?: it })
      if (upstreams.shared(label, peers)) add("共用上游")
    }.joinToString(" · ")
  }

  fun reset() {
    health.clear()
    upstreams.clear()
    badLinks.clear()
    catalog.clear()
    backoff.retainSources(repo.sources.value.associate { it.id to it.digest } +
      listOf("account.wy", "account.tx").associateWith { repo.platformAccountRevision.value.toString() })
  }

  fun reject(value: ResolvedMusic, quarantine: Boolean = true) {
    state.invalidate(value)
    if (quarantine) state.ifCurrent(value.contextRevision) { badLinks.failed(value.url) }
  }

  suspend fun <T : Any> select(
    song: OnlineSong,
    snapshot: MusicResolutionSnapshot,
    playback: Boolean,
    trace: MusicPlaybackTrace?,
    ticket: MusicPlaybackRequests.Ticket? = null,
    force: Boolean = false,
    exclude: Set<String> = emptySet(),
    discard: (T) -> Unit = {},
    remember: Boolean = true,
    open: suspend (ResolvedMusic, MusicPlaybackTrace?) -> T,
  ): MusicSelection<T> {
    val start = System.nanoTime()
    // Metadata-only requests and background downloads must not hold up foreground playback.
    val index = ((song.key.hashCode() and Int.MAX_VALUE) % 16) + if (playback) 0 else 16
    return locks[index].withLock {
      fun current() {
        state.ensureCurrent(snapshot)
        if (ticket != null) repo.playbackRequests.ensureCurrent(ticket)
      }
      current()
      trace?.record(MusicPlaybackStage.RESOLVE_QUEUE, MusicPlaybackOutcome.OK, System.nanoTime() - start)
      val accounts = if (snapshot.options.playbackFamilies.official && song.platform in setOf("wy", "tx") && repo.cookie(song.platform).isNotBlank())
        setOf(song.platform) else emptySet()
      trace?.configuration(snapshot.revision, accounts.isNotEmpty())
      val probe = ticket?.run?.probe
      val planning = if (probe == null) snapshot else snapshot.copy(options = snapshot.options.copy(
        playbackFamilies = snapshot.options.playbackFamilies.run {
          MusicPlaybackFamilies(official && probe == MusicProvider.ACCOUNT,
            scripts && probe == MusicProvider.SCRIPT, bili && probe == MusicProvider.BILIBILI)
        }))
      val routes = plan.routes(song, planning, accounts, playback, trace, exclude).toMutableList()
      if (probe != null) {
        routes.removeAll { it.provider != probe }
        trace?.record(MusicPlaybackStage.ROUTE, MusicPlaybackOutcome.START, detail = "isolated-probe=$probe")
      }
      val history = if (ticket == null || probe != null) SongRoutes() else
        snapshot.audioCacheScope?.let { repo.routeMemory.get(MusicPlaybackMemory.key(it.accountEpoch, song)) }
          ?: SongRoutes()
      if (ticket != null && routes.isEmpty()) ticket.unavailableReason =
        plan.blockedReason(planning.options) ?: if (probe != null) "指定音源没有可用的播放路径" else null
      val cached = if (force || probe != null) null else state.cached(song, snapshot, playback, trace)
      if (cached != null && cached.source !in exclude && !badLinks.blocked(cached.url) &&
        ticket?.run?.rejected?.blocked(cached.url) != true
      ) {
        val origin = routes.firstOrNull { it.source == cached.source && it.platform == cached.song.platform }
        if (origin != null && origin.provider != MusicProvider.BILIBILI) {
          routes.add(0, origin.copy(provider = MusicProvider.CACHE, priority = 150, key = origin.key.copy(quality = cached.quality),
            cached = cached, reason = "cached-link"))
          trace?.record(MusicPlaybackStage.CACHE, MusicPlaybackOutcome.CACHE_HIT, detail = "link")
        }
      } else {
        trace?.record(MusicPlaybackStage.CACHE, MusicPlaybackOutcome.REFRESH, detail = "link")
      }
      history.prioritize(routes)
      if (routes.firstOrNull()?.reason?.startsWith("remembered ") == true)
        trace?.record(MusicPlaybackStage.ROUTE, MusicPlaybackOutcome.REUSED, detail = "stable-source")
      if (playback && !snapshot.options.autoSwitch && routes.isNotEmpty()) {
        val chosen = routes.first()
        routes.removeAll { it.source != chosen.source || it.platform != chosen.platform }
      }
      val loaded = mutableMapOf<String, String>()
      val codeLock = Mutex()
      suspend fun code(script: MusicSource): String = codeLock.withLock {
        loaded[script.id] ?: repo.resolutionCode(script, snapshot).also { loaded[script.id] = it }
      }
      val selection = scheduler.select(
        routes, snapshot.options, trace, playback, ticket?.manualRetry == true,
        assessMedia = ticket != null && remember,
        rejectedCatalogs = ticket?.run?.catalogMisses(song, snapshot) ?: mutableSetOf(),
        recovery = (ticket?.run?.retry ?: 0) > 0,
        quarantined = { badLinks.blocked(it.url) || ticket?.run?.rejected?.blocked(it.url) == true },
        publish = { action ->
          if (ticket == null) state.ifCurrent(snapshot.revision, action)
          else repo.playbackRequests.ifCurrent(ticket) { state.ifCurrent(snapshot.revision, action) }
        },
        resolve = { route, child, offer ->
          current()
          val safe = MusicOffer { candidate ->
            currentCoroutineContext().ensureActive()
            current()
            offer.offer(state.stamp(snapshot, candidate))
          }
          when (route.provider) {
            MusicProvider.CACHE -> {
              route.script?.let { code(it) }
              safe.offer(requireNotNull(route.cached))
            }
            MusicProvider.ACCOUNT -> if (song.platform == "tx") {
              repo.platformApi.playback.account(song, snapshot.options, child, safe)
            } else {
              safe.offer(wyAccount(song, route.quality, snapshot.options, playback, child))
            }
            MusicProvider.SCRIPT -> {
              val script = requireNotNull(route.script)
              val actual = if (route.platform == song.platform) song else catalog.match(song, route.platform, playback, child)
              val raw = code(script)
              val link = child.measure(MusicPlaybackStage.SOURCE, MusicLayer.SCRIPT, MusicFailureKind.SCRIPT) {
                val response = repo.runtime.runInstalledSource(
                  script.id, raw, actual, route.quality, musicInstalledSourcePlaybackTimeoutSeconds(snapshot.options, playback), playback, child,
                )
                scriptResult(script, actual, route.quality, response)
              }
              safe.offer(link)
            }
            MusicProvider.BILIBILI -> if (song.platform == "bili") {
              requireNotNull(video).direct(song, child, safe)
            } else {
              requireNotNull(video).fallbackCandidates(song, child, health, safe, history)
            }
          }
        },
        open = open, discard = discard,
        failed = { value, error ->
          current()
          reject(value, musicFailure(error) !in setOf(MusicFailureKind.TIMEOUT, MusicFailureKind.NETWORK))
          ticket?.run?.rejected?.failed(value.url)
        },
      )
      try {
        currentCoroutineContext().ensureActive()
        current()
        // A hit must not renew a signed URL's absolute or monotonic lifetime.
        val media = selection.media as? MusicMedia
        if (media != null && !media.allowsCaching) {
          state.invalidate(selection.resolved)
        } else if (remember && probe == null && selection.route.provider != MusicProvider.CACHE) {
          state.remember(song, snapshot, selection.resolved, playback)
        }
        selection
      } catch (e: Throwable) {
        discard(selection.media)
        throw e
      }
    }
  }

  private fun timeout(options: MusicOptions, playback: Boolean) =
    if (playback) minOf(5, options.timeoutSeconds) else options.timeoutSeconds

  private suspend fun wyAccount(
    song: OnlineSong, quality: String, options: MusicOptions, playback: Boolean, trace: MusicPlaybackTrace?,
  ) = trace.measure(MusicPlaybackStage.ACCOUNT, detail = "requested=$quality") {
    val info = JsonObject(song.raw + ("songmid" to JsonPrimitive(song.id)))
    val response = repo.runtime.run("", "__lxAccountUrl($info,${JsonPrimitive(quality)})", timeout(options, playback),
      true, repo.cookie("wy"), playback = playback, trace = trace).jsonObject
    val url = MusicMediaUrl.secureUrl(PlatformContentCodec.text(response, "url"), "wy")
      ?: throw MusicResolutionException(MusicFailureKind.PARSE, "网易云账号未返回安全播放地址")
    val granted = when (PlatformContentCodec.text(response, "level")) {
      "hires" -> "hires"
      "lossless" -> "flac"
      "exhigh" -> "320k"
      "standard" -> "128k"
      else -> "platform"
    }
    if (!options.downgrade && granted != quality) {
      throw MusicResolutionException(MusicFailureKind.PERMISSION, "账号未获得所选音质")
    }
    val ttl = (response["expi"] as? JsonPrimitive)?.longOrNull?.takeIf { it > 0 }?.coerceAtMost(3600)
    ResolvedMusic(song, url, "account.wy", granted, expiresAtMillis = ttl?.let { System.currentTimeMillis() + it * 1000 })
  }

  private fun scriptResult(source: MusicSource, song: OnlineSong, quality: String, response: JsonElement): ResolvedMusic {
    val obj = response as? JsonObject
    if (obj != null) MusicGrantPolicy.check(obj)
    val url = ((response as? JsonPrimitive) ?: (obj?.get("url") as? JsonPrimitive))
      ?.takeIf { it.isString }?.contentOrNull.orEmpty()
    if (url.isBlank()) throw MusicResolutionException(MusicFailureKind.NOT_FOUND, "音源未返回可用地址")
    try {
      MusicSourceNetworkPolicy(source.requireAuthorization().permissions).validate(url)
    } catch (e: IllegalArgumentException) {
      throw MusicResolutionException(MusicFailureKind.PERMISSION, "音源返回的地址未通过授权检查", cause = e)
    }
    val declared = (obj?.get("quality") as? JsonPrimitive)?.contentOrNull
    val actual = declared?.takeIf { it in setOf("128k", "320k", "flac", "flac24bit", "hires") }
      ?: if (source.musicFree) "platform" else quality
    return ResolvedMusic(song, url, source.id, actual, noStore = (obj?.get("noStore") as? JsonPrimitive)?.booleanOrNull == true,
      headers = musicSourcePlaybackHeaders(obj?.get("headers")),
      expiresAtMillis = (obj?.get("expiresAtMillis") as? JsonPrimitive)?.longOrNull)
  }
}
