package app.infinity.mpvz.music

import java.io.File

/** A persisted reference is not proof that an evictable image still exists. */
object MusicArtworkCachePolicy {
  const val MAX_DISK_BYTES=500L*1024*1024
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
