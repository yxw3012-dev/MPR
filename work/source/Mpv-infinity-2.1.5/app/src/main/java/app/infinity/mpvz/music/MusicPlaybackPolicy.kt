/* SPDX-License-Identifier: AGPL-3.0-or-later */
package app.infinity.mpvz.music

import app.infinity.mpvz.ui.player.RepeatMode
import java.net.URI
import java.util.Base64

enum class AudioPlaybackMode(val repeat:RepeatMode,val shuffle:Boolean,val label:String){
  SEQUENTIAL(RepeatMode.OFF,false,"顺序播放"),
  REPEAT_ONE(RepeatMode.ONE,false,"单曲循环"),
  SHUFFLE(RepeatMode.OFF,true,"随机播放");
  fun next()=entries[(ordinal+1)%entries.size]
  companion object{
    fun from(repeat:RepeatMode,shuffle:Boolean)=when{shuffle->SHUFFLE;repeat==RepeatMode.ONE->REPEAT_ONE;else->SEQUENTIAL}
  }
}

object MusicIdentity {
  fun stable(value:String):String? {
    if(value.startsWith("lxmusic://"))return value
    return runCatching{
      val uri=URI(value);val parts=uri.path.orEmpty().split('/').filter{it.isNotEmpty()}
      if (uri.scheme != "http" || uri.host != "127.0.0.1" || uri.userInfo != null) return@runCatching null
      val expected = when (parts.size) {
        2 -> true // v1
        3 -> parts[1] == "download"
        4 -> parts[1] == "play" && parts[2].toLongOrNull() != null
        else -> false
      }
      if (!expected || parts.last().length > 4096) return@runCatching null
      String(Base64.getUrlDecoder().decode(parts.last()),Charsets.UTF_8).takeIf{it.startsWith("lxmusic://")}
    }.getOrNull()
  }
}
