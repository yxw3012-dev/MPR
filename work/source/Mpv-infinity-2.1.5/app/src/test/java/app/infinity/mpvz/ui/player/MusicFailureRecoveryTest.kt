/* SPDX-License-Identifier: AGPL-3.0-or-later */
package app.infinity.mpvz.ui.player

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Test

class MusicFailureRecoveryTest {
  private fun song(id: String) = PlaybackItem.fromUri(
    uri = "file:///music/$id.mp3", stableId = "local:saf:$id", mimeType = "audio/*",
  )

  private fun queue(vararg ids: String, index: Int = 0, repeat: RepeatMode = RepeatMode.OFF) =
    PlaybackQueueState(items = ids.map(::song), currentIndex = index, repeatMode = repeat, isExplicitQueue = true)

  @Test fun invalidSelectedFilePreflightContinuesToNextSongAndPreservesQueue() = runBlocking {
    val original = queue("a", "b", "c")
    val attempts = mutableListOf<String>()
    val errors = mutableListOf<String>()
    val failed = linkedSetOf<String>()
    val ready = validateMusicCandidates(original, failed, validate = {
      attempts += it.stableId
      if (it == song("a")) throw IllegalStateException("file not available")
    }, onFailure = { state, _ -> errors += state.currentItem!!.stableId })
    assertEquals(listOf(song("a").stableId, song("b").stableId), attempts)
    assertEquals(listOf(song("a").stableId), errors)
    assertEquals(original.items, ready!!.items)
    assertEquals(song("b"), ready.currentItem)
    assertEquals(setOf(song("a").stableId), failed)
  }

  @Test fun normalPreflightDoesNotAdvanceOrLog() = runBlocking {
    val original = queue("a", "b")
    val failed = linkedSetOf<String>()
    val ready = validateMusicCandidates(original, failed, validate = {}, onFailure = { _, _ -> fail("unexpected failure") })
    assertEquals(original, ready)
    assertTrue(failed.isEmpty())
  }

  @Test fun cancellationNeverReportsOrAdvances() = runBlocking {
    val failed = linkedSetOf<String>()
    val attempts = mutableListOf<String>()
    try {
      validateMusicCandidates(queue("a", "b"), failed, validate = {
        attempts += it.stableId
        throw CancellationException("new selection")
      }, onFailure = { _, _ -> fail("cancellation is not a failure") })
      fail("cancellation must propagate")
    } catch (_: CancellationException) {
      assertEquals(listOf(song("a").stableId), attempts)
      assertTrue(failed.isEmpty())
    }
  }

  @Test fun emptyLastSingleAndAllFailedQueuesStop() = runBlocking {
    assertNull(nextUntriedMusicQueue(PlaybackQueueState(), emptySet()))
    assertNull(nextUntriedMusicQueue(queue("a", "b", index = 1), setOf(song("b").stableId)))
    assertNull(nextUntriedMusicQueue(queue("a", repeat = RepeatMode.ONE), setOf(song("a").stableId)))
    assertEquals(song("b"), nextUntriedMusicQueue(queue("a", "b", repeat = RepeatMode.ONE), setOf(song("a").stableId))!!.currentItem)
    val failed = linkedSetOf<String>()
    val attempts = mutableListOf<String>()
    val ready = validateMusicCandidates(queue("a", "b", "c", index = 1, repeat = RepeatMode.ALL), failed,
      validate = { attempts += it.stableId; throw IllegalArgumentException() },
      onFailure = { _, _ -> })
    assertNull(ready)
    assertEquals(listOf(song("b").stableId, song("c").stableId, song("a").stableId), attempts)
    assertEquals(3, failed.size)
  }

  @Test fun recoveryPreservesShuffleOrderAndNeverRevisitsFailedSongs() {
    val shuffled = queue("a", "b", "c", repeat = RepeatMode.ALL)
      .copy(shuffleEnabled = true, shuffleOrder = listOf(0, 2, 1), shufflePosition = 0)
    val failed = setOf(song("a").stableId, song("c").stableId)
    val next = nextUntriedMusicQueue(shuffled, failed)!!
    assertEquals(song("b"), next.currentItem)
    assertEquals(listOf(0, 2, 1), next.shuffleOrder)
    assertNull(nextUntriedMusicQueue(next, failed + song("b").stableId))
  }

  @Test fun nativeFailureChainDeduplicatesAndClearsAfterSuccessfulPlayback() {
    val recovery = MusicFailureRecovery()
    recovery.begin(1)
    assertTrue(recovery.claim(1, song("a").stableId))
    assertFalse(recovery.claim(1, song("a").stableId))
    val next = nextUntriedMusicQueue(queue("a", "b", repeat = RepeatMode.ALL), recovery.history())!!
    assertEquals(song("b"), next.currentItem)
    recovery.begin(2, recovery.history())
    assertFalse(recovery.claim(1, song("a").stableId))
    recovery.succeeded(2)
    assertTrue(recovery.history().isEmpty())
    assertTrue(recovery.claim(2, song("b").stableId))
    assertEquals(song("a"), nextUntriedMusicQueue(next, recovery.history())!!.currentItem)
    recovery.invalidate()
    assertFalse(recovery.claim(2, song("b").stableId))
    assertFalse(recovery.isClaimed(2))
  }

  @Test fun nativeEntryAndGenerationRejectStaleEndCallbacks() {
    assertTrue(matchesMusicEndEvent(5, 5, 10, 10))
    assertFalse(matchesMusicEndEvent(5, 4, 10, 10))
    assertFalse(matchesMusicEndEvent(5, 5, 11, 10))
    assertTrue(matchesMusicEndEvent(5, 5, null, null))
  }

  @Test fun downloadedMprSongParticipatesInFailureRecovery() {
    val downloaded = PlaybackItem.fromUri("file:///music/download.mp3", stableId = "local:download:42", mimeType = "audio/*")
    assertTrue(downloaded.isMprMusic())
    assertEquals(downloaded, nextUntriedMusicQueue(
      PlaybackQueueState(items = listOf(song("a"), downloaded), currentIndex = 0, isExplicitQueue = true),
      setOf(song("a").stableId),
    )!!.currentItem)
  }

  @Test fun diagnosticFingerprintNeverIncludesPrivateIdentity() {
    val id = "online:scope:secret-token:https://example.test/signed"
    val key = musicFailureTrackKey(id)
    assertEquals(64, key.length)
    assertTrue(key.matches(Regex("[0-9a-f]{64}")))
    assertEquals(key, musicFailureTrackKey(id))
    assertNotEquals(key, musicFailureTrackKey("another"))
  }
}
