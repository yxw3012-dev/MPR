/* SPDX-License-Identifier: AGPL-3.0-or-later */
package app.infinity.mpvz.music

import kotlinx.coroutines.*

/** Immutable inputs for one startup, shared by initial resolution and connection retries. */
internal data class MusicResolutionSnapshot(
  val revision: Long, val options: MusicOptions, val sources: List<MusicSource>, val accountRevision: Long,
  val audioCacheScope: MusicAudioCacheScope? = null,
  val groups: MusicFavoriteGroups? = null,
)

internal data class MusicLinkKey(val song: String, val revision: Long, val accountRevision: Long, val quality: String, val playback: Boolean,
  val title: String = "", val artist: String = "", val album: String = "", val duration: Int = 0,
  val evidence: List<RecordingEvidence> = emptyList())

/** Process-local only: no signed URL, cookie or credential is written to disk. */
internal class MusicResolutionState(
  private val now: () -> Long = { System.nanoTime() / 1_000_000 },
  private val wallTime: () -> Long = System::currentTimeMillis,
) {
  private data class Entry(val created: Long, val value: ResolvedMusic)
  private var revision = 0L
  private val jobs = mutableSetOf<Job>()
  private val links = linkedMapOf<MusicLinkKey, Entry>()
  @Synchronized fun snapshot(
    options: () -> MusicOptions, sources: () -> List<MusicSource>, account: () -> Long,
    audioCacheScope: () -> MusicAudioCacheScope? = { null },
  ) = MusicResolutionSnapshot(revision, options(), sources().toList(), account(), audioCacheScope())

  /** Publish all related state together; an old operation cannot commit after this point. */
  fun change(publish: () -> Unit = {}) {
    var cancelled = emptyList<Job>()
    try {
      synchronized(this) {
        try { publish() } finally { revision++; links.clear(); cancelled=jobs.toList(); jobs.clear() }
      }
    } finally { cancelled.forEach { it.cancel(CancellationException("音乐账号或音源配置已变化")) } }
  }
  @Synchronized fun ensureCurrent(snapshot: MusicResolutionSnapshot) {
    if (snapshot.revision != revision) throw CancellationException("音乐账号或音源配置已变化")
  }
  suspend fun <T> using(snapshot: MusicResolutionSnapshot, block: suspend () -> T): T = coroutineScope {
    val job = currentCoroutineContext().job
    synchronized(this@MusicResolutionState) { ensureCurrent(snapshot); jobs += job }
    try { block() } finally { synchronized(this@MusicResolutionState) { jobs -= job } }
  }
  private fun key(song: OnlineSong, snapshot: MusicResolutionSnapshot, playback: Boolean, context: MusicRecordingContext?) =
    // 临时链接依赖解析时的版本与时长证据。补全元数据后重新验证，保留原平台身份。
    MusicLinkKey(song.key, snapshot.revision, snapshot.accountRevision, snapshot.options.quality, playback,
      song.title, song.artist, song.album, song.duration, context?.evidence.orEmpty())

  @Synchronized fun cached(song: OnlineSong, snapshot: MusicResolutionSnapshot, playback: Boolean = true, trace: MusicPlaybackTrace? = null,
    context: MusicRecordingContext? = null): ResolvedMusic? {
    ensureCurrent(snapshot)
    val key = key(song, snapshot, playback, context)
    val entry = links[key] ?: return null
    // Short conservative TTL; an explicitly supplied expiry can only shorten it.
    if (now() - entry.created >= 300_000 || entry.value.expiresAtMillis?.let { it <= wallTime() + 15_000 } == true) {
      links.remove(key)
      trace?.record(MusicPlaybackStage.CACHE, MusicPlaybackOutcome.EXPIRED, detail = "link")
      return null
    }
    return entry.value
  }
  @Synchronized fun stamp(snapshot: MusicResolutionSnapshot, value: ResolvedMusic): ResolvedMusic {
    ensureCurrent(snapshot)
    // Expiry is a per-candidate gate in the scheduler. Throwing here would abort all the
    // other URLs in a batch before the producer can offer a still valid grant.
    return value.copy(contextRevision = snapshot.revision,
      sourceDigest = snapshot.sources.firstOrNull { it.id == value.source }?.digest.orEmpty())
  }

  @Synchronized fun remember(song: OnlineSong, snapshot: MusicResolutionSnapshot, value: ResolvedMusic, playback: Boolean = true,
    context: MusicRecordingContext? = null): ResolvedMusic {
    val stamped = stamp(snapshot, value)
    val key = key(song, snapshot, playback, context)
    links.remove(key)
    // A validated stream can outlive the right to reopen its signed URL.
    if (stamped.noStore || stamped.expiresAtMillis == null || stamped.expiresAtMillis <= wallTime() + 15_000) return stamped
    if (links.size >= 64) links.remove(links.keys.first())
    links[key] = Entry(now(), stamped)
    return stamped
  }
  @Synchronized fun invalidate(value: ResolvedMusic) { links.entries.removeAll { it.value.value == value } }
  @Synchronized fun ifCurrent(revision:Long,block:()->Unit):Boolean { if(this.revision!=revision)return false;block();return true }
  @Synchronized fun isCurrent(value: ResolvedMusic) = value.contextRevision == revision
}
