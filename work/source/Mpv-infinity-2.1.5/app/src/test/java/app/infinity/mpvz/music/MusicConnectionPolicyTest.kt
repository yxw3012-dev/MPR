/* SPDX-License-Identifier: AGPL-3.0-or-later */
package app.infinity.mpvz.music

import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.Assert.*
import org.junit.Test

class MusicConnectionPolicyTest {
  @Test fun errorDocumentsAreNotAcceptedAsAudio() {
    for(type in listOf("application/json;charset=UTF-8","TEXT/HTML; charset=utf-8","application/problem+json","text/xml"))assertTrue(musicAudioResponseIsError(type))
    for(type in listOf(null,"audio/mpeg","audio/flac","application/octet-stream","text/plain"))assertFalse(musicAudioResponseIsError(type))
    assertEquals(MusicConnectionRetry.NEXT_SOURCE,MusicConnectionPolicy(true,3,"").afterFailure("a",null,1))
  }
  @Test fun expiredLinkRefreshesOnceBeforeChangingSource() {
    val policy = MusicConnectionPolicy(true, 5, "")
    assertEquals(MusicConnectionRetry.REFRESH, policy.afterFailure("a", 403, 1))
    assertEquals(MusicConnectionRetry.NEXT_SOURCE, policy.afterFailure("a", 403, 2))
    assertEquals(MusicConnectionRetry.REFRESH, policy.afterFailure("b", 410, 3))
  }

  @Test fun brokenConnectionsSkipTheFailedSource() {
    for (status in listOf(null, 404, 429, 500, 502, 503, 504)) {
      assertEquals(MusicConnectionRetry.NEXT_SOURCE, MusicConnectionPolicy(true, 3, "").afterFailure("a", status, 1))
    }
    assertEquals(MusicConnectionRetry.STOP, MusicConnectionPolicy(true, 3, "").afterFailure("a", 400, 1))
  }

  @Test fun fixedSourceCannotFallThroughToAnotherSource() {
    val policy = MusicConnectionPolicy(true, 5, "a")
    assertEquals(MusicConnectionRetry.REFRESH, policy.afterFailure("a", 401, 1))
    assertEquals(MusicConnectionRetry.STOP, policy.afterFailure("a", 401, 2))
    assertEquals(MusicConnectionRetry.STOP, policy.afterFailure("a", null, 2))
  }

  @Test fun disabledSwitchingAndAttemptLimitStopWithoutUnusedResolution() {
    val disabled = MusicConnectionPolicy(false, 5, "")
    assertEquals(1, disabled.maxAttempts)
    assertEquals(MusicConnectionRetry.STOP, disabled.afterFailure("a", 403, 1))
    val limited = MusicConnectionPolicy(true, 2, "")
    assertEquals(MusicConnectionRetry.STOP, limited.afterFailure("a", 403, 2))
    assertEquals(5, MusicConnectionPolicy(true, 99, "").maxAttempts)
  }

  @Test fun failedLinkQuarantineExpiresAndHasBoundedStorage() {
    var clock = 10L
    val links = MusicFailedLinks { clock }
    links.failed("old")
    assertTrue(links.blocked("old"))
    assertFalse(links.blocked("other"))
    clock += 30_000
    assertFalse(links.blocked("old"))
    repeat(65) { links.failed("link-$it") }
    assertFalse(links.blocked("link-0"))
    assertTrue(links.blocked("link-64"))
  }

  @Test fun backgroundWorkLeavesAPlaybackSlotAndCancellationReleasesIt() = runBlocking {
    withTimeout(3_000) {
      val gate = MusicRuntimeGate()
      val release = CompletableDeferred<Unit>()
      val started = List(2) { CompletableDeferred<Unit>() }
      val workers = started.map { ready -> launch(start = CoroutineStart.UNDISPATCHED) {
        gate.withSlot(false) { ready.complete(Unit); release.await() }
      } }
      started.forEach { it.await() }
      val waiting = CompletableDeferred<Unit>()
      val third = launch(start = CoroutineStart.UNDISPATCHED) {
        gate.withSlot(false) { waiting.complete(Unit) }
      }
      assertFalse(waiting.isCompleted)
      val playbackReady = CompletableDeferred<Unit>()
      val playback = launch(start = CoroutineStart.UNDISPATCHED) {
        gate.withSlot(true) { playbackReady.complete(Unit); release.await() }
      }
      playbackReady.await()
      assertFalse(waiting.isCompleted)
      third.cancelAndJoin()
      playback.cancelAndJoin()
      release.complete(Unit)
      workers.forEach { it.join() }
      // A cancelled waiter must not consume background or total permits.
      gate.withSlot(false) { gate.withSlot(false) { gate.withSlot(true) { } } }
    }
  }
}
