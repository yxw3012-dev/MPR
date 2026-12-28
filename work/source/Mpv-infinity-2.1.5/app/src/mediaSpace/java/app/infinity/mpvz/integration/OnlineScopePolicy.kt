package app.infinity.mpvz.integration

import app.infinity.mpvz.music.MusicTrackScope
import com.mediaspace.prototype.LocalAudioTrack

internal object OnlineScopePolicy {
  fun owner(uid:String?):String=MusicTrackScope.owner(uid)
  fun prefix(platform:String,uid:String?)=MusicTrackScope.prefix(platform,uid)
  fun current(id:String,platform:String,uid:String?)=id.startsWith(prefix(platform,uid))
}

/** Main-thread confined. Recompute only when that platform's account identity changes. */
internal class OnlineOwnerCache(private val digest:(String?)->String=OnlineScopePolicy::owner) {
  private data class Entry(val uid:String?,val owner:String)
  private val entries=mutableMapOf<Int,Entry>()
  fun owner(platform:Int,uid:String?):String {
    val normalized=uid?.takeIf{it.isNotBlank()}
    return entries[platform]?.takeIf{it.uid==normalized}?.owner
      ?:digest(normalized).also{entries[platform]=Entry(normalized,it)}
  }
}

/** Match a single account snapshot without running a full catalog search for every track.
 * Keep find()'s first match, local order and repetitions. Only retain requested entries. */
internal fun <T : Any> matchScopedCatalog(
  tracks: List<LocalAudioTrack>,
  activeScopes: Set<String>,
  catalog: List<T>,
  identity: (T) -> String,
): List<T> {
  if (catalog.isEmpty() || activeScopes.isEmpty()) return emptyList()
  val requested = tracks.mapNotNull { track ->
    track.uri.takeIf { track.id.startsWith("online:") && activeScopes.any(track.id::startsWith) }
  }
  if (requested.isEmpty()) return emptyList()
  val pending = requested.toHashSet()
  val matches = HashMap<String, T>()
  for (song in catalog) {
    val uri = identity(song)
    if (pending.remove(uri)) matches[uri] = song
    if (pending.isEmpty()) break
  }
  return requested.mapNotNull(matches::get)
}
