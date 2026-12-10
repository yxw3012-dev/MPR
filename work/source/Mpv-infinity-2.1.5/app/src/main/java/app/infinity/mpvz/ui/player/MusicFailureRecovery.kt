/* SPDX-License-Identifier: AGPL-3.0-or-later */
package app.infinity.mpvz.ui.player

import java.security.MessageDigest
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive

/** Only the MPR music library's local and online songs participate, not video or audiobooks. */
internal fun PlaybackItem.isMprMusic(): Boolean =
  isDefinitelyAudioOnly() && audiobook == null && directAudiobook == null &&
    (stableId.startsWith("local:saf:") || stableId.startsWith("local:download:") || stableId.startsWith("online:"))

/** Use the existing queue reducer (including shuffle order and repeat-all wrapping).
 * Repeat-one never retries the failed item; a failure chain visits each song at most once.
 */
internal fun nextUntriedMusicQueue(queue: PlaybackQueueState, failed: Set<String>): PlaybackQueueState? {
  var cursor = queue
  repeat(queue.items.size) {
    cursor = PlaybackQueueReducer.next(cursor) ?: return null
    val candidate = cursor.currentItem ?: return null
    if (!candidate.isMprMusic()) return null
    if (candidate.stableId !in failed) return cursor
  }
  return null
}

/** Preflight the library selection using exactly the queue order installed in the session. */
internal suspend fun validateMusicCandidates(
  initial: PlaybackQueueState,
  failed: MutableSet<String>,
  validate: suspend (PlaybackItem) -> Unit,
  onFailure: (PlaybackQueueState, Exception) -> Unit,
): PlaybackQueueState? {
  var cursor = initial
  while (true) {
    val item = cursor.currentItem ?: return null
    try {
      validate(item)
      currentCoroutineContext().ensureActive()
      return cursor
    } catch (error: CancellationException) {
      throw error
    } catch (error: Exception) {
      currentCoroutineContext().ensureActive()
      failed.add(item.stableId)
      onFailure(cursor, error)
      cursor = nextUntriedMusicQueue(cursor, failed) ?: return null
    }
  }
}

/** Owned by the playback session lock. Claim each generation once; success starts a fresh chain. */
internal class MusicFailureRecovery {
  private var generation: Long? = null
  private var claimed = false
  private val failed = linkedSetOf<String>()

  fun begin(generation: Long, previousFailures: Set<String> = emptySet()) {
    this.generation = generation
    claimed = false
    failed.clear()
    failed.addAll(previousFailures)
  }

  fun claim(generation: Long, id: String): Boolean {
    if (this.generation != generation || claimed) return false
    claimed = true
    failed.add(id)
    return true
  }

  fun isClaimed(generation: Long): Boolean = this.generation == generation && claimed

  fun succeeded(generation: Long) {
    if (this.generation == generation && !claimed) failed.clear()
  }

  fun history(): Set<String> = failed.toSet()

  fun invalidate() {
    generation = null
    claimed = false
    failed.clear()
  }
}

/** Native callbacks may be queued while a replacement is being requested. */
internal fun matchesMusicEndEvent(
  generation: Long,
  activeGeneration: Long,
  startedEntryId: Long?,
  endedEntryId: Long?,
): Boolean = generation == activeGeneration &&
  (startedEntryId == null || endedEntryId == null || startedEntryId == endedEntryId)

/** A stable, correlatable fingerprint; never include URI, account ID, header or exception text. */
internal fun musicFailureTrackKey(id: String): String =
  MessageDigest.getInstance("SHA-256").digest(id.toByteArray(Charsets.UTF_8))
    .joinToString("") { "%02x".format(it) }

internal fun musicFailureTimeoutMillis(item: PlaybackItem): Long =
  if (item.originalUri.startsWith("lxmusic://")) 20_000L else 15_000L
