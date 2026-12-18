package app.infinity.mpvz.integration

import app.infinity.mpvz.music.MusicTrackScope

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
