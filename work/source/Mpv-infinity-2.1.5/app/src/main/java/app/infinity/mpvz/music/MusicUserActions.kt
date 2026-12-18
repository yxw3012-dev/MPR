/* SPDX-License-Identifier: AGPL-3.0-or-later */
package app.infinity.mpvz.music

import android.content.Context
import android.net.Uri
import app.infinity.mpvz.database.repository.PlaylistRepository
import app.infinity.mpvz.domain.download.AppDownloadManager
import app.infinity.mpvz.domain.download.DownloadMetadata
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.withContext
import org.koin.core.context.GlobalContext
import java.io.File

object MusicUserActions {
  /** Decode only the supported loopback routes. Never infer song identity from a display title. */
  fun stableIdentity(value:String):String?=MusicIdentity.stable(value)
  suspend fun repairOldFavorites(context:Context)=withContext(Dispatchers.IO){
    val repository=GlobalContext.get().get<PlaylistRepository>();val music=OnlineMusic.get(context)
    for(old in repository.observeAudioFavoritePaths().first()){
      val stable=stableIdentity(old)?.takeIf{it!=old}?:continue
      val song=music.find(stable)?:continue
      if(!repository.isFavorite(stable,true))repository.toggleFavorite(stable,song.title,true)
      if(repository.isFavorite(old,true))repository.toggleFavorite(old,song.title,true)
    }
  }
  suspend fun download(context:Context,song:OnlineSong):String=withContext(Dispatchers.IO){
    val repo=OnlineMusic.get(context);repo.rememberSong(song)
    val manager=GlobalContext.get().get<AppDownloadManager>()
    val existing=manager.downloads.value.firstOrNull{it.entity.sourceUrl==song.identity||it.entity.url==song.identity}
    if(existing?.isPlayable==true)return@withContext "这首歌曲已经下载"
    if(existing!=null&&existing.entity.status in listOf("QUEUED","RUNNING"))return@withContext "这首歌曲正在下载"
    val local=repo.localAudio(song.identity)
    val resolved=if(local==null)repo.resolve(song) else null
    val ext=resolved?.url?.let{Uri.parse(it).lastPathSegment?.substringAfterLast('.',"")?.lowercase()}
      ?.takeIf{it in listOf("mp3","m4a","aac","flac","ogg","opus","wav")} ?: if(song.platform=="bili")"m4a" else if(resolved?.quality in listOf("flac","flac24bit","hires"))"flac" else "mp3"
    val name=(song.title+" - "+song.artist).replace(Regex("[\\\\/:*?\"<>|\\p{Cntrl}]"),"_").take(100)+"-${song.platform}-${song.id.hashCode().toUInt()}.$ext"
    manager.enqueueVideo(song.identity,File(manager.locations.root(),"Music"),name,DownloadMetadata(title=song.title,posterUrl=song.cover,sourceUrl=song.identity,isAudio=true))
    "已加入下载"
  }
}
