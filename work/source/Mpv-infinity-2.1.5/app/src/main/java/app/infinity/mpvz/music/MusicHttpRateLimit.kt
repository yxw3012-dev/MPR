/* SPDX-License-Identifier: AGPL-3.0-or-later */
package app.infinity.mpvz.music

internal val musicSharedHttpRateLimits=MusicHttpRateLimit()

/** Shared across songs, platforms and JS evaluations; no request payloads are retained. */
internal class MusicHttpRateLimit(private val now:()->Long={System.nanoTime()/1_000_000}) {
  private val until=linkedMapOf<String,Long>()
  @Synchronized fun remaining(origin:String):Long {
    val remaining=(until[origin]?:return 0)-now()
    if(remaining<=0){until.remove(origin);return 0}
    return remaining
  }
  @Synchronized fun limited(origin:String,retryAfterMillis:Long?) {
    val time=now()
    until.entries.removeAll{it.value<=time}
    val delay=(retryAfterMillis?:60_000L).coerceIn(1_000L,600_000L)
    val deadline=maxOf(until[origin]?:0,time+delay)
    if(origin !in until&&until.size>=128)until.remove(until.keys.first())
    until[origin]=deadline
  }
}
