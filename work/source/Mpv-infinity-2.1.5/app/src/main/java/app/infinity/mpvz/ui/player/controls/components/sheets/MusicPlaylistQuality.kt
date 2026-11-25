package app.infinity.mpvz.ui.player.controls.components.sheets

import androidx.compose.runtime.*
import androidx.compose.ui.platform.LocalContext
import app.infinity.mpvz.music.OnlineMusic
import app.infinity.mpvz.music.musicAudioFormatLabel
import app.infinity.mpvz.ui.player.PlaybackSession
import app.infinity.mpvz.ui.player.PlaybackPhase

@Composable internal fun musicPlaylistQuality(item:PlaylistItem):String? {
  if(!app.infinity.mpvz.BuildConfig.MEDIA_SPACE_INTEGRATION)return null
  val identity=item.uri.toString()
  val online=identity.startsWith("lxmusic://")
  if(!item.isAudio&&!online)return null
  if(item.isPlaying){
    val phase by PlaybackSession.state.collectAsState()
    val codec by PlaybackSession.propString["audio-codec-name"].collectAsState()
    val bitrate by PlaybackSession.propInt["audio-bitrate"].collectAsState()
    if(phase.phase in setOf(PlaybackPhase.READY,PlaybackPhase.BACKGROUND))musicAudioFormatLabel(codec,bitrate?:0)?.let{return it}
  }
  val repo=OnlineMusic.get(LocalContext.current)
  val labels by repo.playbackQualities.collectAsState()
  val extension=identity.substringBefore('?').substringAfterLast('.').lowercase(java.util.Locale.ROOT)
  return labels[identity]?:when(extension){"mp3"->"MP3";"flac"->"FLAC";"wav"->"WAV";"m4a"->"M4A";"aac"->"AAC";"ogg"->"OGG";"opus"->"Opus";else->"待识别"}
}
