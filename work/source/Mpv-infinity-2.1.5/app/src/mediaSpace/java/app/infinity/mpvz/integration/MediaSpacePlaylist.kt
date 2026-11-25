package app.infinity.mpvz.integration

import android.net.Uri
import androidx.compose.runtime.*
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import app.infinity.mpvz.preferences.PlayerPreferences
import app.infinity.mpvz.ui.player.controls.components.sheets.PlaylistItem
import app.infinity.mpvz.ui.player.controls.components.sheets.PlaylistSheet
import kotlinx.collections.immutable.toImmutableList
import org.koin.compose.koinInject
import java.io.File
import java.util.Locale

/** The full player's actual sheet, projected from the same live/restored music queue. */
@Composable internal fun MediaSpacePlaylist(backend:LocalAudioRepository,onDismiss:()->Unit) {
  val state by backend.state.collectAsStateWithLifecycle()
  val preferences=koinInject<PlayerPreferences>()
  val tracks=remember(state.tracks){state.tracks.associateBy{it.id}}
  // Position ticks must not replace PlaylistSheet's temporary order during a drag.
  val items=remember(state.queue,state.tracks,state.currentId){state.queue.mapIndexedNotNull{index,id->tracks[id]?.let{track->
    val duration=track.durationMs
    PlaylistItem(uri=Uri.parse(track.uri),title=track.title,artist=track.artist,index=index,isPlaying=id==state.currentId,
      path=track.uri,duration=String.format(Locale.ROOT,"%d:%02d",duration/60_000,duration/1000%60),isAudio=true,
      tvgLogo=track.artworkPath?.let{Uri.fromFile(File(it)).toString()}.orEmpty())
  }}.toImmutableList()}
  LaunchedEffect(items.isEmpty()){if(items.isEmpty())onDismiss()}
  if(items.isNotEmpty())PlaylistSheet(
    playlist=items,onDismissRequest=onDismiss,
    onItemClick={item->state.queue.getOrNull(item.index)?.let{id->backend.play(id,state.queue)}},
    totalCount=items.size,playerPreferences=preferences,isAudioOnly=true,allowViewModeSwitch=false,
  )
}
