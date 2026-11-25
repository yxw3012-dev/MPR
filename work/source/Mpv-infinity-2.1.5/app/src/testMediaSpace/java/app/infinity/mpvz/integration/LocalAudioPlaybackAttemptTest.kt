package app.infinity.mpvz.integration

import java.io.FileNotFoundException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class LocalAudioPlaybackAttemptTest {
  @Test fun unreadableFileKeepsCurrentQueueAndPlayback() = runBlocking {
    var playing = true
    var current = "old"
    var failure: LocalAudioPlaybackStage? = null
    runLocalAudioPlaybackAttempt<String, String>(
      validate = { throw FileNotFoundException() },
      initialize = { error("Validation must precede engine initialization") },
      prepare = { error("Validation must precede service preparation") },
      commit = { track, _ -> current = track },
      pauseFailedLoad = { playing = false },
      reportFailure = { stage, _ -> failure = stage },
    )
    assertEquals(LocalAudioPlaybackStage.VALIDATE, failure)
    assertEquals("old", current)
    assertTrue(playing)
  }

  @Test fun connectionDeadlineReportsRetryAndReleasesBinding() = runBlocking {
    val binder = CompletableDeferred<String>()
    var released = false
    val failure = runCatching {
      awaitLocalAudioService(
        connect = { binder.await() },
        isForegroundReady = { true },
        releaseTimedOutBinding = { released = true },
        timeoutMillis = 40,
      )
    }.exceptionOrNull()
    assertTrue(failure is LocalAudioServiceTimeout)
    assertEquals("播放服务连接超时，请重试", failure?.message)
    assertTrue(released)
  }

  @Test fun foregroundDeadlineReportsRetryAfterConnecting() = runBlocking {
    var released = false
    val failure = runCatching {
      awaitLocalAudioService(
        connect = { "bound service" },
        isForegroundReady = { false },
        releaseTimedOutBinding = { released = true },
        timeoutMillis = 40,
      )
    }.exceptionOrNull()
    assertTrue(failure is LocalAudioServiceTimeout)
    assertEquals("后台播放服务启动超时，请重试并检查系统后台运行限制", failure?.message)
    assertFalse(released)
  }

  @Test fun rapidSelectionCancellationLeavesBindingAvailableForNextTrack() = runBlocking {
    val binder = CompletableDeferred<String>()
    var released = false
    var firstFailure: Exception? = null
    var current = "old"

    suspend fun select(track: String) {
      runLocalAudioPlaybackAttempt(
        validate = { track },
        initialize = {},
        prepare = {
          awaitLocalAudioService(
            connect = { binder.await() },
            isForegroundReady = { true },
            releaseTimedOutBinding = { released = true },
          )
        },
        commit = { selected, _ -> current = selected },
        pauseFailedLoad = { error("A cancelled selection must not pause playback") },
        reportFailure = { _, error -> firstFailure = error },
      )
    }

    val previous = launch(start = CoroutineStart.UNDISPATCHED) { select("skipped") }
    previous.cancelAndJoin()
    assertEquals("old", current)
    assertFalse(released)
    assertNull(firstFailure)

    binder.complete("bound service")
    select("next")
    assertEquals("next", current)
    assertNull(firstFailure)
  }
}
