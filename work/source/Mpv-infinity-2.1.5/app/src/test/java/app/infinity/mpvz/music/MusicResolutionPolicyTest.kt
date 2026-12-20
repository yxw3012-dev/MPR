/* SPDX-License-Identifier: AGPL-3.0-or-later */
package app.infinity.mpvz.music

import java.io.IOException
import java.net.SocketTimeoutException
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import kotlinx.coroutines.*
import org.junit.Assert.*
import org.junit.Test

class MusicResolutionPolicyTest {
  @Test fun startupBudgetIncludesConnectionAndDoesNotGrowWithEveryRetry() {
    assertEquals(15_000L, musicStartupBudgetMillis(MusicOptions()))
    assertEquals(15_000L, musicStartupBudgetMillis(MusicOptions(attempts=5)))
    assertEquals(15_000L, musicStartupBudgetMillis(MusicOptions(autoSwitch=false)))
    assertEquals(15_000L, musicStartupBudgetMillis(MusicOptions(timeoutSeconds=30, attempts=5)))
  }

  @Test fun cooldownIsIsolatedByPlatformQualityAndSourceRevision() {
    val cooldown = MusicResolutionCooldown<MusicResolutionRoute>(60_000) { 0 }
    val route = MusicResolutionRoute("wy", "source", "v1", "flac")
    cooldown.failed(route)
    assertTrue(cooldown.blocked(route))
    assertFalse(cooldown.blocked(route.copy(platform="tx")))
    assertFalse(cooldown.blocked(route.copy(quality="320k")))
    assertFalse(cooldown.blocked(route.copy(digest="v2")))
    cooldown.recovered(route)
    assertFalse(cooldown.blocked(route))
  }

  @Test fun repeatedPlayerChecksCannotExtendAFailureForever() {
    var clock = 0L
    val cooldown = MusicResolutionCooldown<String>(15_000) { clock }
    cooldown.failed("song")
    clock=14_999
    repeat(10) { assertTrue(cooldown.blocked("song")) }
    clock=15_000
    assertFalse(cooldown.blocked("song"))
    repeat(129) { cooldown.failed("song-$it") }
    assertFalse(cooldown.blocked("song-0"))
    assertTrue(cooldown.blocked("song-128"))
  }

  @Test fun accountOrSettingsChangesDoNotReuseASongFailure() {
    val state = MusicResolutionState()
    val source = MusicSource("source", "source", "1", digest = "v1")
    val song = OnlineSong("wy", "1", "song")
    val initial = state.snapshot({ MusicOptions() }, { listOf(source) }, { 1 })
    val link = ResolvedMusic(song, "https://cdn.example/song", source.id, "320k")
    state.remember(song, initial, link)
    assertNull(state.cached(song, initial))
    state.remember(song, initial, link.copy(expiresAtMillis = Long.MAX_VALUE, noStore = true))
    assertNull(state.cached(song, initial))
    state.remember(song, initial, link.copy(expiresAtMillis = Long.MAX_VALUE))
    assertNotNull(state.cached(song, initial))
    assertNull(state.cached(song.copy(id = "2"), initial))
    assertNull(state.cached(song, initial.copy(accountRevision = 2)))
    assertNull(state.cached(song, initial.copy(options = MusicOptions(quality = "flac"))))
    state.change()
    val current = state.snapshot({ MusicOptions() }, { listOf(source.copy(digest = "v2")) }, { 2 })
    assertNull(state.cached(song, current))
    assertThrows(CancellationException::class.java) { state.remember(song, initial, link) }
  }

  @Test fun qualityFallbackStillObeysTheOriginalPreference() {
    val all=listOf("flac", "320k", "128k")
    assertEquals(listOf("flac","320k","128k"), musicResolutionQualities(MusicOptions(quality="flac"),all))
    assertEquals(listOf("320k","128k"), musicResolutionQualities(MusicOptions(quality="320k"),all))
    assertEquals(listOf("flac"), musicResolutionQualities(MusicOptions(quality="flac",downgrade=false),all))
    assertEquals(emptyList<String>(), musicResolutionQualities(MusicOptions(quality="hires",downgrade=false),all))
  }

  @Test fun songUnavailableDoesNotPoisonAnEntireRouteAsATimeout() {
    assertFalse(musicResolutionTimedOut(IllegalStateException("song unavailable")))
    assertFalse(musicResolutionTimedOut(IOException("network refused")))
    assertTrue(musicResolutionTimedOut(IOException("wrapped",SocketTimeoutException())))
  }

  @Test fun cancellingStartupUnblocksABlockingBodyReader() = runBlocking {
    withTimeout(3_000) {
      val entered=CompletableDeferred<Unit>()
      val release=CountDownLatch(1)
      val job=launch {
        withMusicRequestCancellation({ release.countDown() }) {
          withContext(Dispatchers.IO) {
            entered.complete(Unit)
            check(release.await(2,TimeUnit.SECONDS)) { "Call cancellation did not release the reader" }
          }
        }
      }
      entered.await()
      job.cancelAndJoin()
      assertEquals(0L,release.count)
    }
  }

  @Test fun successfulBodyReadReturnsItsValueAndClosesTheGuard() = runBlocking {
    var cancelled=false
    assertEquals("body",withMusicRequestCancellation({ cancelled=true }) { "body" })
    assertTrue(cancelled)
  }
}
