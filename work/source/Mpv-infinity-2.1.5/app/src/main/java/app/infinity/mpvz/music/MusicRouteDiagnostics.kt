/* SPDX-License-Identifier: AGPL-3.0-or-later */
package app.infinity.mpvz.music

import kotlinx.serialization.Serializable

/** Diagnostic-only evidence from decisions actually made by the planner or scheduler. */
@Serializable
internal enum class MusicRouteDecision {
  NOT_APPLICABLE, ACCOUNT_NOT_CONFIGURED, FIXED_SOURCE, FIXED_SCRIPT_UNAVAILABLE,
  NO_SCRIPTS_CONFIGURED, SCRIPT_DISABLED, PLATFORM_UNSUPPORTED, QUALITY_UNSUPPORTED,
  PLAYBACK_FAMILY_OFF, ROUTE_EXCLUDED, DUPLICATE_ROUTE, BILIBILI_PATH_DISABLED, AUTO_SWITCH_OFF, CROSS_PLATFORM_OFF,
  CATALOG_REJECTED, COOLDOWN, OTHER_SOURCE_WON, ROUTE_LIMIT, MEDIA_LIMIT, REQUEST_ENDED,
  CANCELLED, SUPERSEDED, LINK_REJECTED, LINK_NOT_ADMITTED, MEDIA_SLOT_TIMEOUT,
}

internal const val MUSIC_ROUTE_PLAN_LIMIT = 4
internal const val MUSIC_ROUTE_COUNT_LIMIT = 9_999
private const val MUSIC_ROUTE_BUCKET_LIMIT = 48

@Serializable
internal data class MusicRouteDecisionCount(
  val provider: MusicProvider?,
  val reason: MusicRouteDecision,
  val count: Int,
)

@Serializable
internal data class MusicRoutePlanReport(
  // Null means this branch never examined the installed scripts.
  val configuredScripts: Int? = null,
  // Counts routes, not providers. One script can yield routes for several qualities and platforms.
  val candidates: Map<MusicProvider, Int> = emptyMap(),
  val excluded: List<MusicRouteDecisionCount> = emptyList(),
) {
  fun bounded() = copy(configuredScripts = configuredScripts?.coerceIn(0, MUSIC_ROUTE_COUNT_LIMIT),
    candidates = candidates.mapValues { (_, n) -> n.coerceIn(0, MUSIC_ROUTE_COUNT_LIMIT) },
    excluded = excluded.boundedRouteDecisions())
}

internal fun List<MusicRouteDecisionCount>.boundedRouteDecisions() =
  asSequence().take(MUSIC_ROUTE_BUCKET_LIMIT).filter { it.count > 0 }
    .map { it.copy(count = it.count.coerceAtMost(MUSIC_ROUTE_COUNT_LIMIT)) }.toList()

/** Bounded enum-keyed counters, deliberately independent of route IDs, metadata and URLs. */
internal class MusicRouteDecisionCounts {
  private val counts = linkedMapOf<Pair<MusicProvider?, MusicRouteDecision>, Int>()

  fun add(provider: MusicProvider?, reason: MusicRouteDecision, count: Int = 1) {
    val key = provider to reason
    val previous = counts[key]
    if (count <= 0 || previous == null && counts.size >= MUSIC_ROUTE_BUCKET_LIMIT) return
    counts[key] = ((previous ?: 0) + count.coerceAtMost(MUSIC_ROUTE_COUNT_LIMIT))
      .coerceAtMost(MUSIC_ROUTE_COUNT_LIMIT)
  }

  fun snapshot() = counts.map { (key, count) -> MusicRouteDecisionCount(key.first, key.second, count) }
}
