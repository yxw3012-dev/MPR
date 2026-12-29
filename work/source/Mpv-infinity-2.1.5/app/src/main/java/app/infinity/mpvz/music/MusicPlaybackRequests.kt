/* SPDX-License-Identifier: AGPL-3.0-or-later */
package app.infinity.mpvz.music

import java.io.File
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Job
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.job
import kotlinx.coroutines.sync.Mutex

/** Use the winning provider, never the platform of the item originally tapped. */
internal fun playbackPlatformName(resolved: ResolvedMusic?): String? {
  if (resolved == null) return null
  val code = when {
    resolved.source.startsWith("account.") -> resolved.source.removePrefix("account.")
    resolved.source == "bilibili" -> return null // Already named in the heading.
    else -> resolved.song.platform
  }
  return when (code) {
    "tx" -> "QQ 音乐"
    "wy" -> "网易云音乐"
    "kg" -> "酷狗音乐"
    "kw" -> "酷我音乐"
    "mg" -> "咪咕音乐"
    else -> null
  }
}

internal data class MusicPlayingSource(
  val trace: MusicPlaybackTrace,
  val resolved: ResolvedMusic? = null,
  val fallback: Boolean = false,
  val local: File? = null,
  val cacheKey: String? = null,
  val revision: Long = -1,
  val admission: MusicCacheAdmission? = null,
  val memory: MusicRouteEvidence? = null,
)

/** A request survives bounded MPV reloads. Its individual loopback URLs do not. */
internal class MusicPlaybackRun(
  val trace: MusicPlaybackTrace,
  val skipped: Set<String> = emptySet(),
  val probe: MusicProvider? = null,
  val audition: OnlineSong? = null,
) {
  @Volatile var skipLocal = false
  @Volatile var deadline: Long? = null
  @Volatile var retry = 0
  @Volatile var played = false
  @Volatile var lastPosition = 0.0
  val rejected = MusicFailedLinks()
  private var catalogKey: List<Any?>? = null
  private var misses = mutableSetOf<String>()

  // Per selection only. A new account, configuration or recording invalidates previous refusals.
  @Synchronized fun catalogMisses(song: OnlineSong, snapshot: MusicResolutionSnapshot): MutableSet<String> {
    val key = listOf(song.key, song.title, song.artist, song.album, song.duration, snapshot.revision, snapshot.accountRevision)
    if (key != catalogKey) {
      catalogKey = key
      misses = java.util.concurrent.ConcurrentHashMap.newKeySet()
    }
    return misses
  }
}

/** No callback from a previously selected URL may update the next selection, even for the same song. */
internal class MusicPlaybackRequests(private val now: () -> Long = { System.nanoTime() / 1_000_000 }) {
  internal class Ticket(
    val id: Long, val identity: String, val manualRetry: Boolean, val run: MusicPlaybackRun,
  ) {
    val trace get() = run.trace
    val gate = Mutex()
    val window = MusicRangeWindow()
    internal val jobs = mutableSetOf<Job>()
    internal val streams = mutableSetOf<() -> Unit>()
    internal var connected = false
    val visibleSource = kotlinx.coroutines.flow.MutableStateFlow<MusicPlayingSource?>(null)
    var source: MusicPlayingSource?
      get() = visibleSource.value
      set(value) { visibleSource.value = value }
    val stableSource = kotlinx.coroutines.flow.MutableStateFlow<MusicPlayingSource?>(null)
    @Volatile var unavailableReason: String? = null
    @Volatile var exhausted = false
    // A final upstream error can precede native progress (especially a truncated buffered file).
    // Retain its origin through this load, never carry it into a new playback ticket.
    private data class Issue(val kind: MusicFailureKind, val layer: MusicLayer, val httpStatus: Int?)
    @Volatile private var issue: Issue? = null
    val failure get() = issue?.kind
    fun failureLayer(kind: MusicFailureKind) = issue?.takeIf { it.kind == kind }?.layer ?: MusicLayer.PLAYER
    fun failureHttpStatus(kind: MusicFailureKind) = issue?.takeIf { it.kind == kind }?.httpStatus
    val failureSignal = kotlinx.coroutines.flow.MutableStateFlow(false)
    fun failed(kind: MusicFailureKind, layer: MusicLayer, httpStatus: Int? = null) {
      issue = Issue(kind, layer, httpStatus)
      failureSignal.value = true
    }
  }
  private var sequence = 0L
  val selection = kotlinx.coroutines.flow.MutableStateFlow<Ticket?>(null)
  private var selected: Ticket? = null

  fun select(identity: String, manualRetry: Boolean = false, run: MusicPlaybackRun = MusicPlaybackRun(MusicPlaybackTrace())): Ticket {
    val (ticket, cleanup) = synchronized(this) {
      val next = Ticket(++sequence, identity, manualRetry, run)
      next to replace(next)
    }
    cleanup()
    return ticket
  }

  private fun replace(next: Ticket?): () -> Unit {
    val previous = selected
    previous?.let { MusicFeedback.clear(it.id) }
    selected = next
    selection.value = next
    val jobs = previous?.jobs.orEmpty().toList()
    val streams = previous?.streams.orEmpty().toList()
    return {
      previous?.window?.close()
      previous?.source?.admission?.decide(false)
      if (previous != null && previous.run !== next?.run) {
        previous.trace.retire(previous.run.played, if (next == null) "user-stop" else "track-changed")
      }
      jobs.forEach { it.cancel(CancellationException(if (next == null) "user-stop" else "superseded-generation")) }
      streams.forEach { it() }
    }
  }

  fun cancel(ticket: Ticket) {
    val cleanup = synchronized(this) { if (selected === ticket) replace(null) else null }
    cleanup?.invoke()
  }
  fun cancelPending() = synchronized(this) { replace(null) }.invoke()
  @Synchronized fun ticket(id: Long, identity: String): Ticket? = selected?.takeIf { it.id == id && it.identity == identity }
  @Synchronized fun current(run: MusicPlaybackRun): Ticket? = selected?.takeIf { it.run === run }
  @Synchronized fun ensureCurrent(ticket: Ticket) {
    if (selected !== ticket) throw CancellationException("superseded-generation")
  }
  @Synchronized fun ifCurrent(ticket: Ticket, block: () -> Unit): Boolean {
    if(selected !== ticket)return false
    block();return true
  }
  // 唯一加锁顺序为票据 → 配置。回调只提交内存状态。
  fun publishCurrent(ticket: Ticket?, state: MusicResolutionState, revision: Long, action: () -> Unit): Boolean {
    if (ticket == null) return state.ifCurrent(revision, action)
    var accepted = false
    ifCurrent(ticket) { accepted = state.ifCurrent(revision, action) }
    return accepted
  }

  /** Include time spent building the queue. Only confirmed playback earns a recovery budget. */
  @Synchronized fun startupRemaining(ticket: Ticket): Long =
    remaining(ticket, MUSIC_STARTUP_MS - if (ticket.run.played) 0L else ticket.trace.elapsedMs)

  @Synchronized fun remaining(ticket: Ticket, budget: Long): Long {
    ensureCurrent(ticket)
    if (ticket.connected) return budget
    val deadline = ticket.run.deadline ?: (now() + budget).also { ticket.run.deadline = it }
    return (deadline - now()).takeIf { it > 0 }
      ?: throw MusicResolutionException(MusicFailureKind.TIMEOUT, "本次点歌等待已超时")
  }
  @Synchronized fun connected(ticket: Ticket) {
    ensureCurrent(ticket)
    ticket.connected = true
    ticket.window.started()
  }

  /** Streaming outlives startup. Keep only a transport cancellation handle, never the startup job. */
  @Synchronized fun stream(ticket: Ticket, cancel: () -> Unit): () -> Unit {
    ensureCurrent(ticket)
    ticket.streams += cancel
    return { synchronized(this) { ticket.streams.remove(cancel) } }
  }

  suspend fun <T> using(ticket: Ticket, block: suspend () -> T): T = coroutineScope {
    val job = currentCoroutineContext().job
    synchronized(this@MusicPlaybackRequests) { ensureCurrent(ticket); ticket.jobs += job }
    try { block() } finally { synchronized(this@MusicPlaybackRequests) { ticket.jobs -= job } }
  }
}
