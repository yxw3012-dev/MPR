/* SPDX-License-Identifier: AGPL-3.0-or-later */
package app.infinity.mpvz.music

import android.app.Application
import android.content.Intent
import android.net.Uri
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import app.infinity.mpvz.database.repository.PlaylistRepository
import app.infinity.mpvz.ui.player.*
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.*
import org.koin.core.context.GlobalContext

class OnlineMusicViewModel(application:Application):AndroidViewModel(application){
  val repo=OnlineMusic.get(application)
  val results=MutableStateFlow<List<OnlineSong>>(emptyList())
  val loading=MutableStateFlow(false)
  val searchPending=MutableStateFlow(false)
  val searchError=MutableStateFlow<String?>(null)
  val working=MutableStateFlow(false)
  val actionProgress=MutableStateFlow("")
  val message=MutableStateFlow<String?>(null)
  val platform=MutableStateFlow("all")
  val online=MutableStateFlow(false)
  val hasMore=MutableStateFlow(false)
  val biliParts=MutableStateFlow<List<OnlineSong>?>(null)
  var biliDownload=false
  fun chooseBiliPart(song:OnlineSong){biliParts.value=null;if(biliDownload)download(song)else play(song,listOf(song))}
  private fun chooseBili(song:OnlineSong,download:Boolean){perform{biliDownload=download;biliParts.value=repo.bilibili.parts(song);"请选择视频分集"}}

  private var request:Job?=null
  private var requestGeneration=0
  private var action:Job?=null
  private var page=0;private var currentQuery=""
  private val favorites=GlobalContext.get().get<PlaylistRepository>()
  val favoritePaths=favorites.observeAudioFavoritePaths().stateIn(viewModelScope,SharingStarted.WhileSubscribed(5000),emptyList())
  fun cancelSearch(){requestGeneration++;request?.cancel();loading.value=false;searchPending.value=false}
  fun search(query:String,more:Boolean=false){
    val generation=++requestGeneration;request?.cancel();val q=query.trim();searchError.value=null
    if(q.isBlank()){results.value=emptyList();hasMore.value=false;loading.value=false;searchPending.value=false;return}
    val p=if(more&&q==currentQuery)page+1 else 1;currentQuery=q
    val selectedPlatform=platform.value
    loading.value=true;searchPending.value=false
    request=viewModelScope.launch {try{
      val result=repo.search(q,selectedPlatform,p)
      if(generation!=requestGeneration)return@launch
      results.value=if(p==1)result.songs else (results.value+result.songs).distinctBy{it.key};page=p;hasMore.value=result.hasMore
    }catch(e:CancellationException){throw e}catch(e:Exception){
      if(generation==requestGeneration){hasMore.value=false;searchError.value=OnlineMusicRepository.safeMessage(e);message.value=searchError.value}
    }finally{if(generation==requestGeneration)loading.value=false}}
  }
  fun perform(block:suspend()->String){if(working.value)return;working.value=true;action=viewModelScope.launch{try{message.value=block()}catch(e:CancellationException){message.value="已取消";throw e}catch(e:Exception){message.value=OnlineMusicRepository.safeMessage(e)}finally{working.value=false;actionProgress.value=""}}}
  fun loadAccountSongs(id:String,more:Boolean=false){
    val generation=++requestGeneration;request?.cancel();val next=if(more)page+1 else 1;loading.value=true
    request=viewModelScope.launch{try{val data=repo.accountSongs(id,next);results.value=if(next==1)data.songs else (results.value+data.songs).distinctBy{it.key};page=next;hasMore.value=data.hasMore}
      catch(e:CancellationException){throw e}catch(e:Exception){message.value=OnlineMusicRepository.safeMessage(e)}finally{if(generation==requestGeneration)loading.value=false}}
  }
  fun cancelAction(){action?.cancel()}
  fun favorite(song:OnlineSong){viewModelScope.launch {try{repo.rememberSong(song);favorites.toggleFavorite(song.identity,song.title,isAudio=true)}catch(e:Exception){message.value=OnlineMusicRepository.safeMessage(e)}}}
  fun addFavorites(items:List<OnlineSong>)=perform{
    val chosen=items.distinctBy{it.key};var added=0;var existing=0;var failed=0
    withContext(Dispatchers.IO){
      repo.rememberSongs(chosen)
      val playlist=favorites.getOrCreateFavoritesPlaylist(true)
      val paths=favorites.getPlaylistItems(playlist.id).mapTo(HashSet()){it.filePath}
      val pending=chosen.filter{it.identity !in paths};existing=chosen.size-pending.size
      for(batch in pending.chunked(100)){
        ensureActive();actionProgress.value="正在加入我喜欢 ${added+existing}/${chosen.size}"
        try{favorites.addItemsToPlaylist(playlist.id,batch.map{it.identity to it.title});added+=batch.size}
        catch(e:CancellationException){throw e}catch(_:Exception){failed+=batch.size}
        yield()
      }
    }
    "已加入 $added 首，已收藏 $existing 首"+if(failed>0)"，失败 $failed 首" else ""
  }
  fun play(song:OnlineSong,list:List<OnlineSong> = results.value){
    if(song.platform=="bili"&&!song.id.contains(':')){chooseBili(song,false);return}
    playResolved(song,list)
  }
  private fun playResolved(song:OnlineSong,list:List<OnlineSong>)=perform{
    val queue=if(list.any{it.key==song.key})list else listOf(song)
    repo.stagePlaybackSongs(queue)
    // The existing gateway resolves the selected song after the player opens.
    // It shares the short-lived URL cache and deduplicates simultaneous HEAD/GET work.
    val items=queue.map{PlaybackItem.fromUri(uri=it.identity,title=it.title,artist=it.artist,mimeType="audio/*",artworkUri=it.cover.takeIf{v->v.startsWith("http")},durationSeconds=it.duration.takeIf{v->v>0})}
    val index=queue.indexOfFirst{it.key==song.key}.coerceAtLeast(0)
    val token=PreparedPlaybackLaunchStore.stage(items=items,currentIndex=index,isExplicitQueue=true)
    val app=getApplication<Application>()
    app.startActivity(Intent(Intent.ACTION_VIEW,Uri.parse(song.identity)).apply{
      setClass(app,PlayerActivity::class.java);addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
      putExtra("internal_launch",true);putExtra(PlayerActivity.EXTRA_PREPARED_PLAYBACK_QUEUE,true);putExtra(PlayerActivity.EXTRA_PREPARED_PLAYBACK_TOKEN,token)
      putExtra("playlist_index",index);putExtra("launch_source","music_library");putExtra("media_library_audio",true);putExtra("is_audio",true);putExtra("title",song.title)
    });"已交给播放器"
  }
  fun download(song:OnlineSong){if(song.platform=="bili"&&!song.id.contains(':')){chooseBili(song,true);return};perform{MusicUserActions.download(getApplication(),song)}}
}
