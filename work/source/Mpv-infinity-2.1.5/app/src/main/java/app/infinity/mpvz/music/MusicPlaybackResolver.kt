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
  private val songHistory = SongRouteHistory()
  private val backoff = MusicRouteBackoff()
  private val upstreams = MusicUpstreams()
  private val badLinks = MusicFailedLinks()
  private val video = repo.nativeVideo
  private val plan = video.plan(health, upstreams)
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
    songHistory.clear()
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
      val probe = ticket?.run?.probe
      val linked = if (playback && ticket != null && probe == null && snapshot.options.autoSwitch &&
          snapshot.options.crossPlatform && ticket.run.audition == null)
        repo.favoriteGroups.linked(song, snapshot.accountRevision) else emptyMap()
      val family = if (playback && ticket != null && probe == null && snapshot.options.crossPlatform &&
          snapshot.options.autoSwitch && ticket.run.audition == null)
        repo.favoriteGroups.family(song, snapshot.accountRevision) else emptyList()
      val metadata = song.copy(
        duration = song.duration.takeIf { it > 0 } ?: family.firstOrNull { it.duration > 0 }?.duration ?: 0,
        album = song.album.ifBlank { family.firstOrNull { it.album.isNotBlank() }?.album.orEmpty() })
      val videoTarget = family.firstOrNull { MusicFavoriteGroups.titles(it.title).size > 1 }
        ?.let { metadata.copy(title = it.title) } ?: metadata
      if (family.isNotEmpty()) trace?.record(MusicPlaybackStage.MATCH, MusicPlaybackOutcome.OK,
        count = family.size, detail = if (metadata.duration != song.duration) "family-duration" else "family")
      val sessions = if (snapshot.options.playbackFamilies.official && (probe == null || probe == MusicProvider.ACCOUNT))
        (linked.keys + song.platform).filter { it == "wy" || it == "tx" }.associateWith(repo::cookie)
          .filterValues { it.isNotBlank() } else emptyMap()
      current()
      val accounts = sessions.keys
      trace?.configuration(snapshot.revision, song.platform in accounts)
      trace?.profile(repo.accounts.value[song.platform]?.verified == true)
      val planning = if (probe == null) snapshot else snapshot.copy(options = snapshot.options.copy(
        playbackFamilies = snapshot.options.playbackFamilies.run {
          MusicPlaybackFamilies(official && probe == MusicProvider.ACCOUNT,
            scripts && probe == MusicProvider.SCRIPT, bili && probe == MusicProvider.BILIBILI)
        }))
      val routes = plan.routes(song, planning, accounts, playback, trace, exclude, linked.keys).toMutableList()
      if (probe != null) {
        routes.removeAll { it.provider != probe }
        trace?.record(MusicPlaybackStage.ROUTE, MusicPlaybackOutcome.START, detail = "isolated-probe=$probe")
      }
      val saved = if (ticket == null) SongRoutes() else
        snapshot.audioCacheScope?.let { repo.routeMemory.get(MusicPlaybackMemory.key(it.accountEpoch, song)) }
          ?: SongRoutes()
      val history = when {
        probe != null -> SongRoutes(denied = saved.denied)
        family.isEmpty() -> saved
        else -> {
          val epoch = snapshot.audioCacheScope?.accountEpoch
          val others = if (epoch == null) emptyList() else repo.favoriteGroups.routePeers(song, snapshot.accountRevision).map {
            repo.routeMemory.get(MusicPlaybackMemory.key(epoch, it))
          }
          saved.withPeers(others)
        }
      }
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
      val trackHistory = playback && ticket != null && probe == null && ticket.run.audition == null
      if (trackHistory && snapshot.options.autoSwitch && !force && ticket?.manualRetry != true)
        songHistory.prioritize(song,linked,snapshot.revision,routes)
      if (routes.firstOrNull()?.remembered == true)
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
          val historySong = linked[route.platform] ?: song
          var granted = false
          val safe = MusicOffer { candidate ->
            currentCoroutineContext().ensureActive()
            current()
            granted = true
            if (trackHistory) songHistory.granted(historySong,route,snapshot.revision)
            offer.offer(state.stamp(snapshot, candidate))
          }
          try {
            when (route.provider) {
              MusicProvider.CACHE -> {
                route.script?.let { code(it) }
                safe.offer(requireNotNull(route.cached))
              }
              MusicProvider.ACCOUNT -> {
                val target = if (route.platform == song.platform) song else linked.getValue(route.platform)
                val session = sessions.getValue(route.platform)
                if (target.platform == "tx") {
                  val actual = catalog.completeQqMedia(target, playback, child)
                  current()
                  if (target.platform == song.platform) child?.identify(actual)
                  repo.platformApi.playback.accountWithSession(actual, snapshot.options, child, session, safe)
                } else {
                  if (session.isBlank()) throw MusicResolutionException(MusicFailureKind.AUTH, "请登录网易云音乐")
                  val info = buildJsonObject { put("songmid", target.id) }
                  val resolved = wyAccountPlayback(target, snapshot.options, child) { quality ->
                    current()
                    repo.runtime.run("", "__lxAccountUrl($info,${JsonPrimitive(quality)})", timeout(snapshot.options, playback),
                      true, session, playback = playback, trace = child).jsonObject
                  }
                  safe.offer(resolved)
                }
              }
              MusicProvider.SCRIPT -> {
                val script = requireNotNull(route.script)
                val actual = if (route.platform == song.platform) song else linked[route.platform] ?: catalog.match(metadata, route.platform, playback, child)
                val raw = code(script)
                val link = child.measure(MusicPlaybackStage.SOURCE, MusicLayer.SCRIPT, MusicFailureKind.SCRIPT) {
                  val response = repo.runtime.runInstalledSource(
                    script.id, raw, actual, route.quality, musicInstalledSourcePlaybackTimeoutSeconds(snapshot.options, playback), playback, child,
                  )
                  scriptResult(script, actual, route.quality, response)
                }
                safe.offer(link)
              }
              MusicProvider.BILIBILI -> {
                val audition = ticket?.run?.audition
                if (audition != null) video.direct(audition, child, safe)
                else video.resolve(videoTarget, child, health, safe, history)
              }
            }
          } catch (e: MusicResolutionException) {
            if (trackHistory && !granted) {
              currentCoroutineContext().ensureActive()
              current()
              songHistory.failed(historySong,route,snapshot.revision,e)
            }
            throw e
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
        fun publishLinkState() {
          if (media != null && !media.allowsCaching) {
            state.invalidate(selection.resolved)
          } else if (remember && probe == null && selection.route.provider != MusicProvider.CACHE &&
            selection.route.provider != MusicProvider.BILIBILI && selection.route.platform !in linked) {
            state.remember(song, snapshot, selection.resolved, playback)
          }
        }
        // 切歌可能发生在上一次 current() 之后。只在当前票据锁内提交内存状态。
        if (ticket == null) publishLinkState()
        else if (!repo.playbackRequests.ifCurrent(ticket) { publishLinkState() })
          throw kotlinx.coroutines.CancellationException("superseded-generation")
        selection
      } catch (e: Throwable) {
        discard(selection.media)
        throw e
      }
    }
  }

  private fun timeout(options: MusicOptions, playback: Boolean) =
    if (playback) minOf(5, options.timeoutSeconds) else options.timeoutSeconds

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
