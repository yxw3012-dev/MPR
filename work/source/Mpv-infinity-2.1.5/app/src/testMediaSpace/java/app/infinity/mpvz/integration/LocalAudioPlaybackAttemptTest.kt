package app.infinity.mpvz.integration

import app.infinity.mpvz.ui.player.PlaybackItem
import app.infinity.mpvz.ui.player.PlaybackQueueState
import app.infinity.mpvz.ui.player.validateMusicCandidates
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
  @Test fun foregroundWaitCannotRenewTheSelectionDeadline() = kotlinx.coroutines.runBlocking {
    var budget = 500L
    val result = runCatching {
      awaitLocalAudioService(
        connect = { budget = 0L; "service" },
        isForegroundReady = { true },
        releaseTimedOutBinding = { error("Connected binding must be retained") },
        remaining = { budget },
      )
    }
    assertTrue(result.exceptionOrNull() is LocalAudioServiceTimeout)
  }

  @Test fun unreadableSongSelectsNextThroughLibraryPlaybackAttempt() = runBlocking {
    val first = PlaybackItem.fromUri("file:///invalid.mp3", stableId = "local:saf:a", mimeType = "audio/*")
    val second = PlaybackItem.fromUri("file:///valid.mp3", stableId = "local:saf:b", mimeType = "audio/*")
    val initial = PlaybackQueueState(items = listOf(first, second), currentIndex = 0, isExplicitQueue = true)
    val failed = linkedSetOf<String>()
    val logged = mutableListOf<String>()
    var loaded: PlaybackItem? = null
    runLocalAudioPlaybackAttempt(
      validate = {
        requireNotNull(validateMusicCandidates(initial, failed, validate = { item ->
          if (item == first) throw FileNotFoundException()
        }, onFailure = { queue, _ -> logged += queue.currentItem!!.stableId }))
      },
      initialize = {},
      prepare = { requireNotNull(it.currentItem) },
      commit = { queue, item ->
        assertEquals(initial.items, queue.items)
        assertEquals(1, queue.currentIndex)
        loaded = item
      },
      pauseFailedLoad = { error("A successfully selected next song must not be paused") },
      reportFailure = { _, error -> throw error },
    )
    assertEquals(second, loaded)
    assertEquals(setOf(first.stableId), failed)
    assertEquals(listOf(first.stableId), logged)
  }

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
