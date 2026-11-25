/* SPDX-License-Identifier: AGPL-3.0-or-later */
package app.infinity.mpvz.music

import kotlinx.coroutines.TimeoutCancellationException
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.launch
import java.io.InterruptedIOException

/** Startup only: shared by all resolutions, searches and connection retries in one request. */
internal fun musicStartupBudgetMillis(options: MusicOptions): Long {
  // Preparation runs concurrently (10 seconds); retain 5 seconds for the selected media connection.
  return 15_000L
}

internal fun musicResolutionQualities(options: MusicOptions, supported: List<String>): List<String> {
  val ladder = listOf("hires", "flac24bit", "flac", "320k", "128k")
  val preference = if (options.downgrade) ladder.drop(ladder.indexOf(options.quality).coerceAtLeast(0)) else listOf(options.quality)
  return preference.distinct().filter { it in supported }
}

internal data class MusicResolutionRoute(val platform: String, val source: String, val digest: String, val quality: String)

/** A changed account, source configuration or playback option must not inherit an old song failure. */
internal data class MusicPlaybackFailureKey(
  val song: String, val options: MusicOptions, val sources: List<MusicSource>, val accountRevision: Long, val contextRevision:Long=-1,
)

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
  private val now: () -> Long = { System.nanoTime() / 1_000_000 },
) {
  private val until = linkedMapOf<K, Long>()
  @Synchronized fun blocked(key: K): Boolean = until[key]?.let { it > now() } ?: false
  @Synchronized fun failed(key: K) {
    val current = now()
    until.entries.removeAll { it.value <= current }
    until.remove(key)
    if (until.size >= 128) until.remove(until.keys.first())
    until[key] = current + ttlMillis
  }
  @Synchronized fun clear() { until.clear() }
  @Synchronized fun recovered(key: K) { until.remove(key) }
}
