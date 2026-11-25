package app.infinity.mpvz.integration

import java.security.MessageDigest

internal object OnlineScopePolicy {
  fun owner(uid:String?):String=MessageDigest.getInstance("SHA-256")
    .digest((uid?.takeIf{it.isNotBlank()}?.let{"uid:$it"}?:"public").toByteArray(Charsets.UTF_8))
    .joinToString(""){"%02x".format(it)}
  fun prefix(platform:String,uid:String?)="online:$platform:${owner(uid)}:"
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
