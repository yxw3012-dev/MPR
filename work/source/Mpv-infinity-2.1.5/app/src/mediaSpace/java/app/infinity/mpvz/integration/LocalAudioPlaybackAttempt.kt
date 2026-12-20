package app.infinity.mpvz.integration

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withTimeoutOrNull

internal enum class LocalAudioPlaybackStage { VALIDATE, ENGINE, SERVICE, LOAD }

internal suspend fun <Track, Prepared> runLocalAudioPlaybackAttempt(
  validate: suspend () -> Track,
  initialize: suspend () -> Unit,
  prepare: suspend (Track) -> Prepared,
  commit: (Track, Prepared) -> Unit,
  pauseFailedLoad: () -> Unit,
  reportFailure: (LocalAudioPlaybackStage, Exception) -> Unit,
) {
  var stage = LocalAudioPlaybackStage.VALIDATE
  try {
    val track = validate()
    stage = LocalAudioPlaybackStage.ENGINE
    initialize()
    currentCoroutineContext().ensureActive()
    stage = LocalAudioPlaybackStage.SERVICE
    val prepared = prepare(track)
    currentCoroutineContext().ensureActive()
    stage = LocalAudioPlaybackStage.LOAD
    commit(track, prepared)
  } catch (error: CancellationException) {
    throw error
  } catch (error: Exception) {
    if (stage == LocalAudioPlaybackStage.LOAD) pauseFailedLoad()
    reportFailure(stage, error)
  }
}

internal class LocalAudioServiceTimeout(message: String) : IllegalStateException(message)

internal suspend fun <T : Any> awaitLocalAudioService(
  connect: suspend () -> T,
  isForegroundReady: (T) -> Boolean,
  releaseTimedOutBinding: () -> Unit,
  timeoutMillis: Long = 10_000L,
  remaining: () -> Long = { timeoutMillis },
): T {
  val service = withTimeoutOrNull(minOf(timeoutMillis, remaining())) { connect() }
  if (service == null) {
    releaseTimedOutBinding()
    throw LocalAudioServiceTimeout("播放服务连接超时，请重试")
  }
  withTimeoutOrNull(minOf(timeoutMillis, remaining())) {
    while (!isForegroundReady(service)) delay(50)
  } ?: throw LocalAudioServiceTimeout("后台播放服务启动超时，请重试并检查系统后台运行限制")
  return service
}
