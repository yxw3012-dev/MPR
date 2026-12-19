/* SPDX-License-Identifier: AGPL-3.0-or-later */
package app.infinity.mpvz.music

import kotlinx.coroutines.TimeoutCancellationException
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.launch
import java.io.InterruptedIOException

internal const val MUSIC_STARTUP_MS = 15_000L

/** Startup only: shared by all resolutions, searches and connection retries in one request. */
internal fun musicStartupBudgetMillis(options: MusicOptions): Long {
  // Route count never multiplies the deadline. A player retry shares the original startup window.
  return MUSIC_STARTUP_MS
}

/** Give multi-step installed resolvers room to finish while leaving time to open the
 * media inside the scheduler's existing eight-second route budget. Account and catalog
 * request deadlines are unchanged. */
internal fun musicInstalledSourcePlaybackTimeoutSeconds(options: MusicOptions, playback: Boolean): Int =
  if (playback) minOf(7, options.timeoutSeconds) else options.timeoutSeconds

internal fun musicResolutionQualities(options: MusicOptions, supported: List<String>): List<String> {
  val ladder = listOf("hires", "flac24bit", "flac", "320k", "128k")
  val preference = if (options.downgrade) ladder.drop(ladder.indexOf(options.quality).coerceAtLeast(0)) else listOf(options.quality)
  return preference.distinct().filter { it in supported }
}

internal data class MusicResolutionRoute(val platform: String, val source: String, val digest: String, val quality: String)

internal fun musicResolutionTimedOut(error: Throwable): Boolean =
  generateSequence(error) { it.cause }.take(8).any { it is TimeoutCancellationException || it is InterruptedIOException }

/** Close a cancelled call promptly even if its body is blocking an IO worker. */
internal suspend fun <T> withMusicRequestCancellation(cancel: () -> Unit, block: suspend () -> T): T = coroutineScope {
  val guard = launch(start = CoroutineStart.UNDISPATCHED) { try { awaitCancellation() } finally { cancel() } }
  try { block() } finally { guard.cancelAndJoin() }
}

/** Bounded, monotonic, memory-only suppression. Checking a failure never extends its lifetime. */
internal class MusicResolutionCooldown<K>(
  private val ttlMillis: Long,
  private val capacity: Int = 128,
  private val now: () -> Long = { System.nanoTime() / 1_000_000 },
) {
  private val until = linkedMapOf<K, Long>()
  @Synchronized fun blocked(key: K): Boolean = until[key]?.let { it > now() } ?: false
  @Synchronized fun failed(key: K) {
    val current = now()
    until.entries.removeAll { it.value <= current }
    until.remove(key)
    if (until.size >= capacity) until.remove(until.keys.first())
    until[key] = current + ttlMillis
  }
  @Synchronized fun clear() { until.clear() }
  @Synchronized fun recovered(key: K) { until.remove(key) }
}
