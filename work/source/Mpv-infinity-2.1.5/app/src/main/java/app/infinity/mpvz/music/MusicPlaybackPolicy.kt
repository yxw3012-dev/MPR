/* SPDX-License-Identifier: AGPL-3.0-or-later */
package app.infinity.mpvz.music

import app.infinity.mpvz.ui.player.RepeatMode
import java.net.URI
import java.util.Base64
import java.util.Locale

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
      if(uri.scheme!="http"||uri.host!="127.0.0.1"||parts.size!=2)return@runCatching null
      String(Base64.getUrlDecoder().decode(parts[1]),Charsets.UTF_8).takeIf{it.startsWith("lxmusic://")}
    }.getOrNull()
  }
}

object MusicRecordingMatch {
  private fun normalized(value:String)=value.lowercase(Locale.ROOT).replace(Regex("[\\s\\p{Punct}、·]"),"")
  /** Preserve version words such as Live, remix and instrumental when comparing titles. */
  fun matches(title:String,artist:String,duration:Double,otherTitle:String,otherArtist:String,otherDuration:Double,tolerance:Double):Boolean =
    normalized(title).isNotBlank() && normalized(artist).isNotBlank() &&
      normalized(title)==normalized(otherTitle) && normalized(artist)==normalized(otherArtist) &&
      (duration<=0 || otherDuration>0 && kotlin.math.abs(duration-otherDuration)<=tolerance)
}
