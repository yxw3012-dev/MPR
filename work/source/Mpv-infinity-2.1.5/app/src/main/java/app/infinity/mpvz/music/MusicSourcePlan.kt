/* SPDX-License-Identifier: AGPL-3.0-or-later */
package app.infinity.mpvz.music

import kotlinx.serialization.Serializable

@Serializable
internal enum class MusicProvider { ACCOUNT, SCRIPT, BILIBILI, CACHE }

internal data class MusicRoute(
  val provider: MusicProvider,
  val key: MusicResolutionRoute,
  val priority: Int,
  val reason: String,
  val fallback: Boolean = false,
  val script: MusicSource? = null,
  val cached: ResolvedMusic? = null,
  val needsCatalog: Boolean = false,
  val remembered: Boolean = false,
) {
  val platform get() = key.platform
  val source get() = key.source
  val quality get() = key.quality
  val label = MusicRedaction.source(source, key.digest)
  val group get() = if (script == null) platform else MusicRedaction.id(script.digest.ifBlank { script.id })
}

/**
 * Keep a few recent API origins per route. A media CDN and a metadata provider have independent
 * failure modes. Two quality ladders of the same script, or account and video on one platform,
 * are related even before any host was observed.
 */
internal class MusicUpstreams(private val now: () -> Long = { System.nanoTime() / 1_000_000 }) {
  private val observations = LinkedHashMap<String, LinkedHashMap<String, Long>>(32, .75f, true)

  @Synchronized fun observed(route: MusicRoute, hash: String) {
    val origins = observations.getOrPut(route.label) { linkedMapOf() }
    origins.remove(hash)
    if (origins.size >= 6) origins.remove(origins.keys.first())
    origins[hash] = now()
    while (observations.size > 96) observations.remove(observations.keys.first())
  }

  private fun active(route: MusicRoute): Set<String> {
    val origins = observations[route.label] ?: return emptySet()
    val cutoff = now() - 600_000
    origins.entries.removeAll { it.value <= cutoff }
    return origins.keys
  }

  @Synchronized fun related(a: MusicRoute, b: MusicRoute): Boolean =
    a.group == b.group || active(a).let { left -> active(b).any { it in left } }

  @Synchronized fun shared(label: String, others: List<String>): Boolean {
    val cutoff = now() - 600_000
    val recent = observations[label]?.filterValues { it > cutoff }?.keys ?: return false
    return others.any { other ->
      other != label && observations[other]?.any { (key, time) -> key in recent && time > cutoff } == true
    }
  }

  @Synchronized fun group(route: MusicRoute): String = active(route).firstOrNull() ?: route.group
  @Synchronized fun clear() { observations.clear() }
}

internal class MusicSourcePlan(
  private val health: MusicResolutionHealth,
  private val upstreams: MusicUpstreams,
  private val allowBili: Boolean = false,
) {
  fun blockedReason(options: MusicOptions): String? {
    val families = options.playbackFamilies
    if (families.official || families.scripts) return null
    if (!families.bili) return "在线播放音源已全部关闭，请在音源管理中开启"
    return if (allowBili) null else "B 站原生播放通道尚未接通，请开启其他音源"
  }

  fun routes(
    song: OnlineSong,
    snapshot: MusicResolutionSnapshot,
    accounts: Set<String>,
    playback: Boolean,
    trace: MusicPlaybackTrace?,
    excluded: Set<String> = emptySet(),
    linkedFavorites: Set<String> = emptySet(),
  ): List<MusicRoute> {
    val options = snapshot.options
    val families = options.playbackFamilies
    // A suspended script family keeps its per-script choices, including a pin, for re-enable.
    val locked = if (families.scripts) options.lockedSource else ""
    // A preference cannot grant access to a missing provider.
    val biliUnavailable = when {
      !families.bili -> MusicRouteDecision.PLAYBACK_FAMILY_OFF
      !allowBili -> MusicRouteDecision.BILIBILI_PATH_DISABLED
      else -> null
    }
    val cross = options.autoSwitch && options.crossPlatform && locked.isEmpty()
    val linked = if (playback && options.autoSwitch && options.crossPlatform)
      linkedFavorites - song.platform else emptySet()
    val routes = mutableListOf<MusicRoute>()
    val evidence = mutableMapOf<Pair<String, String>, MusicHealthSnapshot>()
    val exclusions = if (trace != null) MusicRouteDecisionCounts() else null
    var configuredScripts: Int? = null

    fun excludedBy(provider: MusicProvider?, reason: MusicRouteDecision) {
      exclusions?.add(provider, reason)
    }

    fun recordPlan() {
      if (trace != null && exclusions != null) {
        trace.routePlan(MusicRoutePlanReport(configuredScripts, routes.groupingBy { it.provider }.eachCount(),
          exclusions.snapshot()))
      }
    }

    fun add(
      type: MusicProvider, platform: String, id: String, quality: String, base: Int, reason: String,
      script: MusicSource? = null, fallback: Boolean = false,
    ) {
      if (id in excluded) {
        excludedBy(type, MusicRouteDecision.ROUTE_EXCLUDED)
        return
      }
      val revision = script?.digest ?: if (type == MusicProvider.ACCOUNT) snapshot.accountRevision.toString() else ""
      val key = MusicResolutionRoute(platform, id, revision, quality)
      val stats = evidence.getOrPut(platform to id) { health.snapshot(platform, MusicRedaction.source(id, revision)) }
      val adjustment = stats.adjustment()
      routes += MusicRoute(type, key, base + adjustment,
        "$reason base=$base health=$adjustment plays=${stats.play.successes}/${stats.play.attempts}", fallback, script, needsCatalog = type == MusicProvider.SCRIPT && platform != song.platform && platform !in linked)
    }

    when {
      !MusicTrackScope.playable(song) -> {
        excludedBy(null, MusicRouteDecision.NOT_APPLICABLE)
        recordPlan()
        return emptyList()
      }
      song.platform == "bili" && !playback -> {
        excludedBy(MusicProvider.BILIBILI, MusicRouteDecision.NOT_APPLICABLE)
        recordPlan()
        return emptyList()
      }
      song.platform == "bili" && biliUnavailable != null -> {
        excludedBy(MusicProvider.BILIBILI, biliUnavailable)
        recordPlan()
        return emptyList()
      }
      song.platform == "bili" -> add(MusicProvider.BILIBILI, "bili", "bilibili", "dash", 100, "explicit-video")
      else -> {
        if (!families.official) {
          excludedBy(MusicProvider.ACCOUNT, MusicRouteDecision.PLAYBACK_FAMILY_OFF)
        } else if (song.platform in setOf("tx", "wy")) {
          val account = "account.${song.platform}"
          val q = accountQualities(song.platform, options).firstOrNull()
          if (song.platform in accounts && q != null) {
            add(MusicProvider.ACCOUNT, song.platform, account, q, 100, "authenticated-original")
          } else {
            val reason = if (q == null) MusicRouteDecision.QUALITY_UNSUPPORTED else MusicRouteDecision.ACCOUNT_NOT_CONFIGURED
            excludedBy(MusicProvider.ACCOUNT, reason)
            trace?.operation(song.platform, options.quality, account)?.record(MusicPlaybackStage.ACCOUNT,
              MusicPlaybackOutcome.SKIPPED, detail = if (q == null) "unsupported-quality" else "no-credentials",
              routeProvider = MusicProvider.ACCOUNT, routeDecision = reason)
          }
        } else {
          excludedBy(MusicProvider.ACCOUNT, MusicRouteDecision.NOT_APPLICABLE)
        }
        if (families.official) for (platform in linked) {
          if (platform !in setOf("wy","tx") || platform !in accounts) continue
          val quality = accountQualities(platform, options).firstOrNull() ?: continue
          add(MusicProvider.ACCOUNT, platform, "account.$platform", quality, 97, "linked-favorite", fallback = true)
        }
        val direct = routes.isNotEmpty()
        if (exclusions != null) configuredScripts = snapshot.sources.size
        val scripts = if (!families.scripts) {
          excludedBy(MusicProvider.SCRIPT, MusicRouteDecision.PLAYBACK_FAMILY_OFF)
          emptyList()
        } else snapshot.sources.filter { script ->
          val accepted = script.enabled && (locked.isEmpty() || script.id == locked)
          if (!accepted) excludedBy(MusicProvider.SCRIPT, if (!script.enabled) MusicRouteDecision.SCRIPT_DISABLED
            else MusicRouteDecision.FIXED_SOURCE)
          accepted
        }
        if (locked.isNotEmpty() && scripts.isEmpty()) {
          excludedBy(MusicProvider.SCRIPT, MusicRouteDecision.FIXED_SCRIPT_UNAVAILABLE)
        } else if (families.scripts && snapshot.sources.isEmpty()) {
          excludedBy(MusicProvider.SCRIPT, MusicRouteDecision.NO_SCRIPTS_CONFIGURED)
        }
        val platforms = listOf(song.platform) + if (cross) musicPlatforms.keys.filter {
          it != song.platform && it != "all" && it != "bili"
        } else emptyList()
        val seen = hashSetOf<Triple<String, String, String>>()
        for (platform in platforms) {
          val alternate = platform != song.platform
          for ((index, script) in scripts.withIndex()) {
            val declared = script.platforms[platform].orEmpty()
            val supported = musicResolutionQualities(options, declared)
            if (supported.isEmpty()) excludedBy(MusicProvider.SCRIPT, if (declared.isEmpty())
              MusicRouteDecision.PLATFORM_UNSUPPORTED else MusicRouteDecision.QUALITY_UNSUPPORTED)
            for ((step, quality) in supported.withIndex()) {
              val mapped = if (script.musicFree && quality in setOf("hires", "flac24bit")) "super" else quality
              if (!seen.add(Triple(platform, script.digest.ifBlank { script.id }, mapped))) {
                excludedBy(MusicProvider.SCRIPT, MusicRouteDecision.DUPLICATE_ROUTE)
                continue
              }
              val priority = when {
                alternate -> 76
                step > 0 -> 81
                else -> 94
              } - index.coerceAtMost(8) - step
              val reason = when {
                alternate -> "cross-platform"
                locked.isNotBlank() -> "user-locked"
                step > 0 || quality != options.quality -> "quality-fallback"
                else -> "configured-order"
              }
              add(MusicProvider.SCRIPT, platform, script.id, quality, priority, reason, script,
                fallback = direct || alternate || step > 0 || index > 0)
            }
          }
        }
        // The script pin and cross-catalogue lookup apply only to scripts.
        when {
          !playback -> excludedBy(MusicProvider.BILIBILI, MusicRouteDecision.NOT_APPLICABLE)
          biliUnavailable != null -> excludedBy(MusicProvider.BILIBILI, biliUnavailable)
          else -> add(MusicProvider.BILIBILI, "bili", "bilibili", "dash",
            if (routes.isEmpty()) 100 else 74, "independent-video", fallback = routes.isNotEmpty())
        }
      }
    }
    recordPlan()
    val ordered = routes.sortedByDescending { it.priority }.toMutableList()
    // Keep a genuinely separate built-in video path inside the user's attempt budget. If it is
    // unhealthy or shares a known origin, an independent healthy original provider takes precedence.
    if (!playback || ordered.size < 2 || !options.autoSwitch) return ordered
    val first = ordered.first()
    val distinct = ordered.indexOfFirst { !upstreams.related(it, first) }
    if (distinct > 1) {
      val route = ordered.removeAt(distinct)
      ordered.add(1, route.copy(reason = "independent-hedge ${route.reason}"))
    }
    val slots = options.attempts.coerceIn(1, 5)
    val video = ordered.indexOfFirst { it.provider == MusicProvider.BILIBILI && it.priority >= 65 }
    if (slots >= 2 && video >= slots && ordered.take(slots - 1).none { upstreams.related(it, ordered[video]) } &&
        (slots > 2 || upstreams.related(first, ordered[1]))) {
      val route = ordered.removeAt(video)
      ordered.add(slots - 1, route.copy(reason = "independent-reserve ${route.reason}"))
    }
    return ordered
  }
}
