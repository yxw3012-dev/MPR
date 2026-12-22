/* SPDX-License-Identifier: AGPL-3.0-or-later */
package app.infinity.mpvz.music

/** A denial for one recording must not suppress other songs or revoke a provider. */
internal class SongRouteHistory(private val clock: () -> Long = { System.nanoTime()/1_000_000 }) {
  private data class Key(val song: String, val route: MusicResolutionRoute, val revision: Long)
  private val until = linkedMapOf<Key,Long>()

  @Synchronized fun failed(song: OnlineSong, route: MusicRoute, revision: Long, e: MusicResolutionException) {
    val ttl = when {
      route.provider == MusicProvider.ACCOUNT && e.kind == MusicFailureKind.PERMISSION &&
        ((route.source == "account.tx" && e.businessCode == "104003") ||
         (route.source == "account.wy" && e.businessCode == "-110")) -> 300_000L
      route.provider == MusicProvider.SCRIPT && e.kind in setOf(MusicFailureKind.NOT_FOUND,
        MusicFailureKind.PARSE,MusicFailureKind.SCRIPT) -> 60_000L
      else -> return
    }
    val key = Key(song.key,route.key,revision)
    until.remove(key)
    if (until.size >= 256) until.remove(until.keys.first())
    until[key] = clock()+ttl
  }

  @Synchronized fun granted(song: OnlineSong, route: MusicRoute, revision: Long) {
    until.remove(Key(song.key,route.key,revision))
  }

  @Synchronized fun clear() = until.clear()

  @Synchronized fun prioritize(song: OnlineSong, linked: Map<String,OnlineSong>, revision: Long,
      routes: MutableList<MusicRoute>) {
    val now = clock()
    until.entries.removeAll { it.value <= now }
    if (until.isEmpty() || routes.size < 2) return
    // Stable partition. If all alternatives fail the original route remains eligible.
    routes.sortBy { route ->
      val target = linked[route.platform] ?: song
      if (route.provider != MusicProvider.CACHE && Key(target.key,route.key,revision) in until) 1 else 0
    }
  }
}
