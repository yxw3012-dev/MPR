/* SPDX-License-Identifier: AGPL-3.0-or-later */
package app.infinity.mpvz.music

import kotlinx.coroutines.*

/** Selection happens before HTTP opens. Late requests for an older selection cannot steal it back. */
internal class MusicPlaybackRequests(private val now: () -> Long = { System.nanoTime() / 1_000_000 }) {
  internal class Ticket(val id: Long, val identity: String, val manualRetry: Boolean) {
    internal val jobs = mutableSetOf<Job>()
    internal var deadline: Long? = null
    internal var connected = false
  }
  private var sequence = 0L
  private var selected: Ticket? = null
  fun select(identity: String, manualRetry: Boolean = false): Ticket {
    val (ticket, previous) = synchronized(this) {
      val next = Ticket(++sequence, identity, manualRetry)
      next to selected?.jobs.orEmpty().toList().also { selected = next }
    }
    previous.forEach { it.cancel(CancellationException("已切换歌曲")) }
    return ticket
  }
  fun cancelPending() {
    val cancelled=synchronized(this) { selected?.jobs.orEmpty().toList().also { selected=null } }
    cancelled.forEach { it.cancel(CancellationException("已停止解析")) }
  }
  @Synchronized fun ticket(id: Long, identity: String): Ticket? = selected?.takeIf { it.id == id && it.identity == identity }
  @Synchronized fun ensureCurrent(ticket: Ticket) {
    if (selected !== ticket) throw CancellationException("已切换歌曲")
  }
  @Synchronized fun ifCurrent(ticket: Ticket, block: () -> Unit): Boolean {
    if(selected !== ticket)return false
    block();return true
  }
  @Synchronized fun remaining(ticket: Ticket, budget: Long): Long {
    ensureCurrent(ticket)
    // A reopened failed URL shares its original deadline. Seeking an already connected song
    // gets a new connection budget; the existing stream is never timed out by this class.
    if (ticket.connected) return budget
    val deadline = ticket.deadline ?: (now() + budget).also { ticket.deadline = it }
    return (deadline - now()).takeIf { it > 0 } ?: throw MusicResolutionException(MusicFailureKind.TIMEOUT,"本次点歌等待已超时，请重新点播")
  }
  @Synchronized fun connected(ticket: Ticket) { ensureCurrent(ticket); ticket.connected = true }
  suspend fun <T> using(ticket: Ticket, block: suspend () -> T): T = coroutineScope {
    val job = currentCoroutineContext().job
    synchronized(this@MusicPlaybackRequests) { ensureCurrent(ticket); ticket.jobs += job }
    try { block() } finally { synchronized(this@MusicPlaybackRequests) { ticket.jobs -= job } }
  }
}
