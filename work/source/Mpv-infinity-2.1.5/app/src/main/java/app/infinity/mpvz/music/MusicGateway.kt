/* SPDX-License-Identifier: AGPL-3.0-or-later */
package app.infinity.mpvz.music

import android.content.Context
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withTimeout

/** The Android adapter owns repository and credential access. The loopback server owns stream lifetime. */
class MusicGateway private constructor(context: Context) {
  private val repo = OnlineMusic.get(context)
  private val proxy = MusicMediaProxy(RepositoryProxyBackend(repo)).apply { start() }

  fun url(identity: String, forDownload: Boolean = false, manualRetry: Boolean = false): String {
    if (forDownload) return proxy.url(identity, null)
    return startPlayback(identity, MusicPlaybackRun(MusicPlaybackTrace(repo.diagnostics)), manualRetry)
  }

  internal fun startPlayback(identity: String, run: MusicPlaybackRun, manualRetry: Boolean = false): String {
    val ticket = repo.playbackRequests.select(identity, manualRetry, run)
    repo.find(identity)?.let { song ->
      run.trace.identify(song)
      repo.searchTrace(song)?.let { run.trace.record(MusicPlaybackStage.SEARCH, MusicPlaybackOutcome.REUSED, relatedTraceId = it) }
    }
    run.trace.record(MusicPlaybackStage.REQUEST, MusicPlaybackOutcome.START,
      detail = "ticket=${ticket.id} recovery=${run.retry} manual=$manualRetry")
    repo.playbackRequests.remaining(ticket, MUSIC_STARTUP_MS)
    return proxy.url(identity, ticket)
  }

  companion object {
    @Volatile private var instance: MusicGateway? = null
    fun get(context: Context): MusicGateway = instance ?: synchronized(this) {
      instance ?: MusicGateway(context.applicationContext).also { instance = it }
    }
  }
}

private class RepositoryProxyBackend(private val repo: OnlineMusicRepository) : MusicProxyBackend {
  override val requests get() = repo.playbackRequests
  override fun song(identity: String) = repo.find(identity)
  private val transport = MusicMediaTransport(repo::sourcePlaybackClient)

  override suspend fun prepare(request: MusicProxyRequest): MusicProxyMedia {
    val ticket = request.ticket
    val pinned = ticket?.source
    if (pinned?.local != null) {
      if (pinned.cacheKey != null &&
        (pinned.cacheKey != repo.audioKey(ticket.identity) || !repo.audioCache.available(pinned.local))) {
        throw MusicResolutionException(MusicFailureKind.EXPIRED, "本地音频缓存已过期或配置已变化")
      }
      return MusicProxyMedia(pinned)
    }
    // Downloads use the original recording, never a substitute video or a previous MPV selection.
    if (pinned == null && ticket?.run?.skipLocal != true) {
      val key = repo.audioKey(request.song.identity)
      val download = ticket?.let { repo.downloaded(it.identity) }?.takeIf { it.isFile && it.length() > 0 }
      val file = download ?: repo.audioCache.find(key, request.song.duration) {
        request.trace.record(MusicPlaybackStage.CACHE, MusicPlaybackOutcome.EXPIRED, detail = "audio")
      }
      if (file != null) {
        val trace = request.trace.operation(request.song.platform, source = if (download != null) "download" else "cache")
        trace.record(MusicPlaybackStage.CACHE, MusicPlaybackOutcome.LOCAL_HIT, detail = "bytes=${file.length()}")
        return MusicProxyMedia(MusicPlayingSource(trace, local = file, cacheKey = if (download == null) key else null))
      }
      request.trace.record(MusicPlaybackStage.CACHE, MusicPlaybackOutcome.EMPTY, detail = "audio")
    }
    val snapshot = repo.readySnapshot()
    val timeout = snapshot.options.timeoutSeconds * 1000L
    val startup = if (ticket != null) MUSIC_STARTUP_MS else (timeout * snapshot.options.attempts + 10_000L).coerceAtMost(90_000L)
    val mediaTimeout = if (ticket == null) timeout else timeout.coerceIn(1_000L, 4_000L)
    var owned: MusicMedia? = null
    try {
      val result = repo.usingResolution(snapshot) {
        withTimeout(startup) {
          if (pinned != null) {
            if (pinned.revision != snapshot.revision) throw CancellationException("音源配置已变化")
            val value = requireNotNull(pinned.resolved)
            val remote = transport.open(request, value, pinned.trace, mediaTimeout)
            owned = remote
            MusicProxyMedia(pinned, remote)
          } else {
            val selection = repo.resolver.select(
              request.song, snapshot, ticket != null, request.trace, ticket,
              discard = MusicMedia::close, remember = !request.head,
            ) { value, trace -> transport.open(request, value, trace, mediaTimeout) }
            owned = selection.media
            val value = selection.resolved
            val cache = if (!request.head && ticket != null && selection.media.whole &&
              selection.media.allowsCaching && repo.audioCache.accepts(selection.media.length) &&
              value.song.key == request.song.key &&
              value.source != "bilibili" && !value.source.startsWith("mv.") && request.song.kind != "mv")
              repo.audioKey(ticket.identity) else null
            val source = MusicPlayingSource(
              selection.trace ?: request.trace, value, selection.route.fallback, revision = snapshot.revision,
              cacheKey = cache, admission = if (cache == null) null else repo.cacheAdmission(),
            )
            MusicProxyMedia(source, selection.media)
          }
        }
      }
      currentCoroutineContext().ensureActive()
      repo.ensureResolutionCurrent(snapshot)
      owned = null
      return result
    } finally {
      owned?.close()
    }
  }

  override fun current(source: MusicPlayingSource): Boolean =
    source.resolved != null && repo.resolutionSnapshot().revision == source.revision

  override fun selected(request: MusicProxyRequest, source: MusicPlayingSource) {
    val ticket = request.ticket ?: return
    source.resolved?.let { repo.selectedQuality(ticket.identity, it) }
    repo.status.value = ""
  }

  override val audioCache get() = repo.audioCache

  override fun failed(error: Throwable) {
    repo.status.value = "播放失败，" + OnlineMusicRepository.safeMessage(error)
  }
}
