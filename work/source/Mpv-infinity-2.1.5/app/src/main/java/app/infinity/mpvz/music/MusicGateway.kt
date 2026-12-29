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
    run.trace.ticket(ticket.id)
    repo.find(identity)?.let { song ->
      run.trace.identify(song)
      repo.searchTrace(song)?.let { run.trace.record(MusicPlaybackStage.SEARCH, MusicPlaybackOutcome.REUSED, relatedTraceId = it) }
    }
    run.trace.record(MusicPlaybackStage.REQUEST, MusicPlaybackOutcome.START,
      detail = "ticket=${ticket.id} recovery=${run.retry} manual=$manualRetry")
    repo.playbackRequests.startupRemaining(ticket)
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
      val identity = request.song.identity
      val snapshot = repo.resolutionSnapshot()
      val file = pinned.local
      val cacheKey = pinned.cacheKey
      val available = if (cacheKey != null) {
        cacheKey == snapshot.audioCacheScope?.fileKey(identity) && repo.audioCache.available(file)
      } else {
        // Account ownership must still hold when a seek reopens a download.
        repo.downloadedAudio(identity) == file
      }
      if (snapshot.revision != pinned.revision || !available) {
        throw MusicResolutionException(MusicFailureKind.EXPIRED, "本地音频不可用或配置已变化")
      }
      ensureLocalContext(snapshot, ticket)
      return MusicProxyMedia(pinned)
    }
    // Downloads use the original recording, never a substitute video or a previous MPV selection.
    if (pinned == null && ticket?.run?.skipLocal != true && ticket?.run?.probe == null) {
      val snapshot = repo.resolutionSnapshot()
      val identity = request.song.identity
      val scope = snapshot.audioCacheScope
      val manual = ticket != null && scope != null && snapshot.options.playbackFamilies.bili &&
        repo.routeMemory.get(MusicPlaybackMemory.key(scope.accountEpoch, request.song)).bound != null
      val download = ticket?.takeUnless { manual }?.let { repo.downloadedAudio(it.identity) }
      val file = download ?: scope?.takeUnless { manual }?.let {
        repo.audioCache.find(it, identity, request.song.duration) {
          request.trace.record(MusicPlaybackStage.CACHE, MusicPlaybackOutcome.EXPIRED, detail = "audio")
        }
      }
      if (file != null) {
        ensureLocalContext(snapshot, ticket)
        val trace = request.trace.operation(request.song.platform, source = if (download != null) "download" else "cache")
        trace.record(MusicPlaybackStage.CACHE, MusicPlaybackOutcome.LOCAL_HIT, detail = "bytes=${file.length()}")
        return MusicProxyMedia(MusicPlayingSource(trace, local = file, revision = snapshot.revision,
          cacheKey = if (download == null) scope?.fileKey(identity) else null))
      }
      request.trace.record(MusicPlaybackStage.CACHE, MusicPlaybackOutcome.EMPTY, detail = "audio")
    }
    val snapshot = repo.readySnapshot().copy(groups = repo.favoriteGroups)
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
            val scope = snapshot.audioCacheScope
            val cache = if (!request.head && ticket != null && ticket.run.probe == null && scope != null && selection.media.whole &&
              selection.media.allowsPersistentCache &&
              repo.audioCache.accepts(selection.media.length) &&
              request.song.kind == "song" && scope.allowsCapture(request.song, value))
              scope.fileKey(ticket.identity) else null
            val source = MusicPlayingSource(
              selection.trace ?: request.trace, value, selection.route.fallback, revision = snapshot.revision,
              memory = if (ticket == null || request.head || (ticket.run.probe != null && ticket.run.audition == null)) null else
                snapshot.audioCacheScope?.let { scopeKey ->
                  MusicRouteEvidence(MusicPlaybackMemory.key(scopeKey.accountEpoch, request.song),
                    PlayedRoute(selection.route.platform, selection.route.source, selection.route.script?.digest.orEmpty()),
                    if (value.source == "bilibili" && request.song.platform != "bili")
                      VideoPart(value.song.id, value.clipStartSeconds, value.clipEndSeconds).takeIf { it.valid() }
                    else null, request.song.title, value.song.title,
                    peers = if (snapshot.options.crossPlatform && snapshot.options.autoSwitch && ticket.run.probe == null &&
                      ticket.run.audition == null) (snapshot.groups ?: MusicFavoriteGroups.EMPTY).routePeers(request.song, snapshot.accountRevision)
                        .map { MusicPlaybackMemory.key(scopeKey.accountEpoch, it) } else emptyList())
                },
              cacheKey = cache, admission = if (cache != null && ticket != null) repo.cacheAdmission(snapshot, ticket) else null,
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

  private suspend fun ensureLocalContext(snapshot: MusicResolutionSnapshot, ticket: MusicPlaybackRequests.Ticket?) {
    currentCoroutineContext().ensureActive()
    if (!repo.ifPlaybackContextCurrent(snapshot, ticket) {}) throw CancellationException("音乐播放请求已失效")
  }

  override fun current(source: MusicPlayingSource): Boolean =
    source.resolved != null && source.resolved.expiresAtMillis?.let { it <= System.currentTimeMillis() + 1000 } != true &&
      repo.resolutionSnapshot().revision == source.revision

  override fun selected(request: MusicProxyRequest, source: MusicPlayingSource) {
    val ticket = request.ticket ?: return
    source.resolved?.let { repo.selectedQuality(ticket.identity, it) }
    repo.status.value = ""
  }

  override val audioCache get() = repo.audioCache

  override fun failed(error: Throwable) {
    repo.status.value = musicTerminalMessage(musicFailure(error), httpStatus = musicFailureHttpStatus(error))
  }
}
