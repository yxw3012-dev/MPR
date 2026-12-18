/* SPDX-License-Identifier: AGPL-3.0-or-later */
package app.infinity.mpvz.music

internal enum class MusicProvider { ACCOUNT, SCRIPT, BILIBILI, MV, CACHE }

internal data class MusicRoute(
  val provider: MusicProvider,
  val key: MusicResolutionRoute,
  val priority: Int,
  val reason: String,
  val fallback: Boolean = false,
  val script: MusicSource? = null,
  val cached: ResolvedMusic? = null,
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

  @Synchronized fun group(route: MusicRoute): String = active(route).firstOrNull() ?: route.group
  @Synchronized fun clear() { observations.clear() }
}

internal class MusicSourcePlan(
  private val health: MusicResolutionHealth,
  private val upstreams: MusicUpstreams,
) {
  fun routes(
    song: OnlineSong,
    snapshot: MusicResolutionSnapshot,
    accounts: Set<String>,
    playback: Boolean,
    trace: MusicPlaybackTrace?,
    excluded: Set<String> = emptySet(),
  ): List<MusicRoute> {
    val options = snapshot.options
    val locked = options.lockedSource
    val cross = options.autoSwitch && options.crossPlatform && locked.isEmpty()
    val routes = mutableListOf<MusicRoute>()
    val evidence = mutableMapOf<Pair<String, String>, MusicHealthSnapshot>()

    fun add(
      type: MusicProvider, platform: String, id: String, quality: String, base: Int, reason: String,
      script: MusicSource? = null, fallback: Boolean = false,
    ) {
      if (id in excluded) return
      val revision = script?.digest ?: if (type == MusicProvider.ACCOUNT) snapshot.accountRevision.toString() else ""
      val key = MusicResolutionRoute(platform, id, revision, quality)
      val stats = evidence.getOrPut(platform to id) { health.snapshot(platform, MusicRedaction.source(id, revision)) }
      val adjustment = stats.adjustment()
      routes += MusicRoute(type, key, base + adjustment,
        "$reason base=$base health=$adjustment plays=${stats.play.successes}/${stats.play.attempts}", fallback, script)
    }

    when {
      song.kind == "mv" -> add(MusicProvider.MV, song.platform, "mv.${song.platform}", "mv", 100, "explicit-mv")
      song.platform == "bili" -> add(MusicProvider.BILIBILI, "bili", "bilibili", "dash", 100, "explicit-video")
      else -> {
        if (locked.isEmpty() && song.platform in setOf("tx", "wy")) {
          val account = "account.${song.platform}"
          val qualities = if (song.platform == "tx") listOf("flac", "320k", "128k")
            else listOf("hires", "flac", "320k", "128k")
          val q = musicResolutionQualities(options, qualities).firstOrNull()
          if (song.platform in accounts && q != null) {
            add(MusicProvider.ACCOUNT, song.platform, account, q, 100, "authenticated-original")
          } else {
            trace?.operation(song.platform, options.quality, account)?.record(MusicPlaybackStage.ACCOUNT,
              MusicPlaybackOutcome.SKIPPED, detail = if (q == null) "unsupported-quality" else "no-credentials")
          }
        }
        val direct = routes.isNotEmpty()
        val scripts = snapshot.sources.filter { it.enabled && (locked.isEmpty() || it.id == locked) }
        val platforms = listOf(song.platform) + if (cross) musicPlatforms.keys.filter {
          it != song.platform && it != "all" && it != "bili"
        } else emptyList()
        val seen = hashSetOf<Triple<String, String, String>>()
        for (platform in platforms) {
          val alternate = platform != song.platform
          for ((index, script) in scripts.withIndex()) {
            val supported = musicResolutionQualities(options, script.platforms[platform].orEmpty())
            for ((step, quality) in supported.withIndex()) {
              if (!seen.add(Triple(platform, script.digest.ifBlank { script.id }, quality))) continue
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
        if (playback && options.autoSwitch && locked.isEmpty()) {
          val linked = song.platform == "tx" && (song.raw["vid"] as? kotlinx.serialization.json.JsonPrimitive)
            ?.content?.matches(Regex("[A-Za-z0-9]+")) == true
          if (linked) add(MusicProvider.MV, "tx", "mv.tx", "mv", 79, "linked-video", fallback = true)
          if (cross) add(MusicProvider.BILIBILI, "bili", "bilibili", "dash", 74, "independent-video", fallback = true)
          if (song.platform == "wy" || cross) {
            add(MusicProvider.MV, "wy", "mv.wy", "mv", 72, "verified-video", fallback = true)
          }
        }
      }
    }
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
        ordered.take(slots).none { it.provider == MusicProvider.MV && !upstreams.related(it, first) } &&
        (slots > 2 || upstreams.related(first, ordered[1]))) {
      val route = ordered.removeAt(video)
      ordered.add(slots - 1, route.copy(reason = "independent-reserve ${route.reason}"))
    }
    return ordered
  }
}
