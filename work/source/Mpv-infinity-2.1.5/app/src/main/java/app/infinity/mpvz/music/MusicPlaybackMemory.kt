/* SPDX-License-Identifier: AGPL-3.0-or-later */
package app.infinity.mpvz.music

import kotlinx.serialization.Serializable
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json

/** No URLs, headers, raw platform responses or runtime tickets cross this boundary. */
@Serializable
internal data class VideoPart(val id: String, val from: Double? = null, val until: Double? = null) {
  fun valid() = id.matches(Regex("BV[a-zA-Z0-9]+:[1-9][0-9]*")) &&
    ((from == null && until == null) ||
      (from != null && until != null && from >= 0 && until > from && until.isFinite()))
}

@Serializable
internal data class PlayedRoute(val platform: String, val source: String, val digest: String) {
  fun matches(route: MusicRoute) = platform == route.platform && source == route.source &&
    digest == route.script?.digest.orEmpty()
}

@Serializable
internal data class SongRoutes(
  val preferred: VideoPart? = null,
  val denied: Set<VideoPart> = emptySet(),
  val recent: List<PlayedRoute> = emptyList(),
  val bound: VideoPart? = null,
) {
  fun bind(part: VideoPart): SongRoutes {
    require(part.valid())
    return copy(bound = part, denied = denied - part)
  }

  fun withPeers(peers: List<SongRoutes>): SongRoutes {
    if (peers.isEmpty()) return this
    val blocked = (denied + peers.flatMap { it.denied }) - listOfNotNull(bound, preferred).toSet()
    val shared = peers.mapNotNull { it.preferred }.distinct().singleOrNull()
    return copy(preferred = preferred ?: shared?.takeUnless { it in blocked }, denied = blocked,
      recent = (recent + peers.flatMap { it.recent }).distinct().take(8))
  }

  fun resetChoices() = SongRoutes(denied = denied)

  fun stable(route: PlayedRoute) = if (route.platform == "bili") this
    else copy(recent = (listOf(route) + recent).distinct().take(8))

  fun feedback(part: VideoPart, correct: Boolean): SongRoutes {
    require(part.valid())
    return if (correct) copy(preferred = part, denied = denied - part)
      else copy(bound = bound?.takeUnless { it == part }, preferred = preferred?.takeUnless { it == part }, denied = denied + part)
  }

  // Only reorder eligible routes. Never synthesize a route, revive a revoked script or
  // let yesterday's quality jump ahead of the current quality policy.
  fun prioritize(routes: MutableList<MusicRoute>) {
    val first = mutableListOf<MusicRoute>()
    if (bound != null || preferred != null) routes.firstOrNull { it.provider == MusicProvider.BILIBILI }?.let { first.add(it) }
    for (item in recent) routes.firstOrNull { item.matches(it) }?.let { first.add(it) }
    if (first.isEmpty()) return
    routes.removeAll(first.toSet())
    routes.addAll(0, first.distinct().map { it.copy(remembered = true, reason = "remembered " + it.reason) })
  }
}

internal class MusicPlaybackMemory(
  private val read: (String) -> String?,
  private val write: (String, String) -> Unit,
) {
  companion object {
    // Use the repository's existing song identity and opaque account scope. Never merge by title.
    fun key(epoch: String, song: OnlineSong) = "song-routes-v2." +
      MusicTrackScope.owner(listOf(epoch, song.kind, song.platform, song.id).joinToString("\u0000"))
  }

  @Synchronized fun get(key: String): SongRoutes = runCatching {
    val saved = read(key)
    if (saved != null) Json.decodeFromString<SongRoutes>(saved)
    else if (key.startsWith("song-routes-v2.")) {
      // v1 的 preferred/recent 可能来自其他条目，保留原数据供重新确认。
      // bound 只能由本条目手动绑定。沿用拒绝记录，避免重新启用已否定的片段。
      read(key.replaceFirst("song-routes-v2.", "song-routes-v1."))?.let {
        val old = Json.decodeFromString<SongRoutes>(it)
        SongRoutes(bound = old.bound?.takeIf { part -> part.valid() && part !in old.denied },
          denied = old.denied)
      }
    } else null
  }.getOrNull() ?: SongRoutes()

  @Synchronized fun change(key: String, update: (SongRoutes) -> SongRoutes) {
    val before = get(key)
    val after = update(before)
    if (after != before) write(key, Json.encodeToString(after))
  }
}

internal data class MusicRouteEvidence(
  val key: String,
  val route: PlayedRoute,
  val part: VideoPart?,
  val title: String,
  val candidate: String,
  val peers: List<String> = emptyList(),
)

internal fun pastedBvid(input: String): String? {
  val value = input.trim()
  if (Regex("BV[A-Za-z0-9]{10}").matches(value)) return value
  return Regex("""https?://(?:(?:www|m)\.)?bilibili\.com/video/(BV[A-Za-z0-9]{10})(?=[/?#\s]|$)""")
    .find(value)?.groupValues?.get(1)
}

internal data class MusicQuestion(val ticket: Long, val evidence: MusicRouteEvidence)
internal object MusicFeedback {
  val pending = kotlinx.coroutines.flow.MutableStateFlow<MusicQuestion?>(null)
  fun clear(ticket: Long) {
    val old = pending.value ?: return
    if (old.ticket == ticket) pending.compareAndSet(old, null)
  }
}

/** Native playback for permitted media. Never substitute the catalogue or a script for a grant. */
internal class NativeVideoPlayback(private val api: BilibiliMusicApi) {
  fun plan(health: MusicResolutionHealth, upstreams: MusicUpstreams) =
    MusicSourcePlan(health, upstreams, allowBili = true)

  suspend fun resolve(song: OnlineSong, trace: MusicPlaybackTrace?, health: MusicResolutionHealth,
    offer: MusicOffer, history: SongRoutes) {
    if (song.platform == "bili") direct(song, trace, offer)
    else fallbackCandidates(song, trace, health, offer, history)
  }

  suspend fun direct(song: OnlineSong, trace: MusicPlaybackTrace?, offer: MusicOffer) =
    api.direct(song, trace, offer)

  suspend fun fallbackCandidates(song: OnlineSong, trace: MusicPlaybackTrace?,
    health: MusicResolutionHealth, offer: MusicOffer, history: SongRoutes) =
    api.fallbackCandidates(song, trace, health, offer, history)
}
