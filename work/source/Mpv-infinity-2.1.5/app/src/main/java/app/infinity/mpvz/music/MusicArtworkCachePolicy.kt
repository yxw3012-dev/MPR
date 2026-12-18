package app.infinity.mpvz.music

import java.io.File
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull

/** A persisted reference is not proof that an evictable image still exists. */
object MusicArtworkCachePolicy {
  const val MAX_DISK_BYTES=500L*1024*1024
  /** NetEase catalog results commonly return large cleartext artwork URLs. */
  internal fun requestUrl(url: String): String {
    val candidate = if (url.startsWith("//")) "https:$url" else url
    val parsed = candidate.toHttpUrlOrNull() ?: return url
    if (parsed.host != "music.126.net" && !parsed.host.endsWith(".music.126.net")) return url
    if (parsed.encodedUsername.isNotEmpty() || parsed.encodedPassword.isNotEmpty()) return url
    val secure = parsed.newBuilder().scheme("https").port(443)
    if (parsed.queryParameter("param") == null) secure.addQueryParameter("param", "500y500")
    return secure.build().toString()
  }
  fun existing(path:String?):String?=path?.takeIf{File(it).let{file->file.isFile&&file.length()>0}}
  @Synchronized fun trim(dir:File){
    val files=dir.listFiles().orEmpty().filter{it.extension=="image"}
    var total=files.sumOf{it.length()}
    for(file in files.sortedBy{it.lastModified()}){
      if(total<=MAX_DISK_BYTES)break
      val size=file.length();if(file.delete())total-=size
    }
  }
}
