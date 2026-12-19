/* SPDX-License-Identifier: AGPL-3.0-or-later */
package app.infinity.mpvz.music

import kotlinx.serialization.Serializable
import kotlin.math.ceil

@Serializable
internal data class MusicRate(val successes: Int, val attempts: Int) {
  val value: Double? get() = if (attempts == 0) null else successes.toDouble() / attempts
  // Two virtual successes and failures prevent one cold-start observation from dominating ranking.
  val smoothed: Double get() = (successes + 2.0) / (attempts + 4.0)
}

internal enum class MusicMetric { SEARCH, MATCH, RESOLVE, MEDIA, PLAY, FALLBACK, RECOVERY, INTERRUPTION }

@Serializable
internal data class MusicHealthSnapshot(
  val platform: String,
  val source: String,
  val search: MusicRate,
  val match: MusicRate,
  val resolve: MusicRate,
  val media: MusicRate,
  val play: MusicRate,
  val fallback: MusicRate,
  val recovery: MusicRate,
  val averageStartupMs: Long?,
  val p95StartupMs: Long?,
  val consecutiveFailures: Int,
  val errors: Map<MusicFailureKind, Int>,
  val interruptions: Int,
) {
  /** Positive is better. For a new source the adjustment is exactly zero. */
  fun adjustment(): Int {
    val latency = if (play.successes < 3) 0 else ((averageStartupMs ?: 0) / 500).coerceAtMost(8).toInt()
    return ((play.smoothed - .5) * 44 + (media.smoothed - .5) * 22 + (resolve.smoothed - .5) * 16 +
      (match.smoothed - .5) * 8 - latency - 5 * consecutiveFailures.coerceAtMost(4)).toInt()
  }
}

/** Rolling process-local evidence, partitioned by platform and a versioned, non-secret provider ID. */
internal class MusicResolutionHealth(private val now: () -> Long = { System.nanoTime() / 1_000_000 }) {
  private data class Sample(
    val time: Long, val metric: MusicMetric, val success: Boolean,
    val error: MusicFailureKind?, val startupMs: Long?,
  )
  private val history = object : LinkedHashMap<Pair<String, String>, ArrayDeque<Sample>>(32, .75f, true) {
    override fun removeEldestEntry(eldest: MutableMap.MutableEntry<Pair<String, String>, ArrayDeque<Sample>>?) = size > 96
  }

  @Synchronized fun record(
    platform: String, source: String, metric: MusicMetric, success: Boolean,
    error: MusicFailureKind? = null, startupMs: Long? = null,
  ) {
    if (error == MusicFailureKind.CANCELLED || source.isEmpty()) return
    val rows = history.getOrPut(platform to source) { ArrayDeque() }
    while (rows.size >= 192) rows.removeFirst()
    rows.addLast(Sample(now(), metric, success, error, startupMs))
  }

  @Synchronized fun snapshot(platform: String, source: String): MusicHealthSnapshot {
    val rows = history[platform to source] ?: ArrayDeque()
    val oldest = now() - 15 * 60_000
    while (rows.isNotEmpty() && rows.first().time < oldest) rows.removeFirst()
    fun rate(metric: MusicMetric): MusicRate {
      val observations = rows.filter { it.metric == metric }
      return MusicRate(observations.count { it.success }, observations.size)
    }
    val timings = rows.filter { it.success && it.metric == MusicMetric.PLAY }.mapNotNull { it.startupMs }.sorted()
    val errors = rows.mapNotNull { it.error }.groupingBy { it }.eachCount()
    // A failed route ends at its first failing stage. Only real endpoints affect the streak.
    val streak = rows.asReversed().filter {
      it.metric == MusicMetric.PLAY || (!it.success && it.metric in setOf(MusicMetric.RESOLVE, MusicMetric.MEDIA, MusicMetric.INTERRUPTION))
    }.takeWhile { !it.success }.size
    return MusicHealthSnapshot(
      platform, source, rate(MusicMetric.SEARCH), rate(MusicMetric.MATCH), rate(MusicMetric.RESOLVE),
      rate(MusicMetric.MEDIA), rate(MusicMetric.PLAY), rate(MusicMetric.FALLBACK), rate(MusicMetric.RECOVERY),
      timings.takeIf { it.isNotEmpty() }?.average()?.toLong(),
      timings.getOrNull(ceil(timings.size * .95).toInt() - 1), streak, errors, rows.count { it.metric == MusicMetric.INTERRUPTION },
    )
  }

  @Synchronized fun snapshots() = history.keys.toList().map { (p, s) -> snapshot(p, s) }
    .filter { it.play.attempts + it.media.attempts + it.resolve.attempts + it.search.attempts + it.match.attempts > 0 }

  @Synchronized fun clear() { history.clear() }
}
