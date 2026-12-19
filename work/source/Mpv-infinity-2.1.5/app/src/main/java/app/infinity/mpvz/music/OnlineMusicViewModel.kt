/* SPDX-License-Identifier: AGPL-3.0-or-later */
package app.infinity.mpvz.music

import android.app.Application
import android.content.Intent
import android.net.Uri
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import app.infinity.mpvz.BuildConfig
import app.infinity.mpvz.database.repository.PlaylistRepository
import app.infinity.mpvz.ui.player.*
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.*
import org.koin.core.context.GlobalContext

class OnlineMusicViewModel(application:Application):AndroidViewModel(application){
  val repo=OnlineMusic.get(application)
  internal var originalResolver: OriginalResolver? = OriginalResolver(repo::resolveOriginal)
  internal val originalSearch = OriginalSearch(viewModelScope)
  val results=MutableStateFlow<List<OnlineSong>>(emptyList())
  val loading=MutableStateFlow(false)
  val searchPending=MutableStateFlow(false)
  val searchError=MutableStateFlow<String?>(null)
  internal val moreError=MutableStateFlow<String?>(null)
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
  private var page=0;private var currentQuery="";private var currentPlatform=""
  private var originalStamp:Pair<Long,Long>?=null
  private var searchAccount:Long?=null
  private fun originalContext() = repo.platformAccountRevision.value to repo.sourceConfiguration.value.revision
  init {
    viewModelScope.launch {
      combine(repo.platformAccountRevision,repo.sourceConfiguration){a,c->a to c.revision}.collect {
        if(searchAccount!=null && searchAccount!=repo.platformAccountRevision.value) {
          // Rows and the selected native ID belong to the old account. Clear before refetch.
          cancelSearch();results.value=emptyList();hasMore.value=false
          if(currentQuery.isNotBlank())search(currentQuery)
        }else if(originalStamp!=null && originalStamp!=originalContext()) {
          originalSearch.clear()
          originalStamp=null
        }
      }
    }
  }
  private val favorites=GlobalContext.get().get<PlaylistRepository>()
  val favoritePaths=favorites.observeAudioFavoritePaths().stateIn(viewModelScope,SharingStarted.WhileSubscribed(5000),emptyList())
  internal fun isCurrentOriginal(generation:Long):Boolean =
    originalSearch.ui.value?.generation==generation && originalStamp==originalContext() &&
      originalSearch.ui.value?.platform==platform.value
  fun cancelSearch(){searchAccount=null;originalStamp=null;originalSearch.clear();requestGeneration++;request?.cancel();loading.value=false;searchPending.value=false}
  fun search(query:String,more:Boolean=false){
    if(more && loading.value)return
    val generation=++requestGeneration;request?.cancel();val q=query.trim();searchError.value=null;moreError.value=null
    if(q.isBlank()){searchAccount=null;originalStamp=null;originalSearch.clear();results.value=emptyList();hasMore.value=false;loading.value=false;searchPending.value=false;return}
    val selectedPlatform=visibleMusicSearchPlatform(platform.value)
    val account=repo.platformAccountRevision.value
    val p=if(more&&account==searchAccount&&q==currentQuery&&selectedPlatform==currentPlatform)page+1 else 1
    searchAccount=account
    fun current()=generation==requestGeneration && account==repo.platformAccountRevision.value && platform.value==selectedPlatform
    currentQuery=q;currentPlatform=selectedPlatform
    if(selectedPlatform!=platform.value)platform.value=selectedPlatform
    if(p==1){
      page=0;results.value=emptyList();hasMore.value=false
      originalStamp=originalContext()
      originalSearch.start(q,selectedPlatform,originalResolver)
    }
    loading.value=true;searchPending.value=false
    request=viewModelScope.launch {try{
      val result=repo.searchPage(q,selectedPlatform,p,false,null) { snapshot ->
        viewModelScope.launch(Dispatchers.Main.immediate) {
          if(current() && loading.value &&
             snapshot.size>results.value.size) results.value=snapshot
        }
      }
      if(!current())return@launch
      val previous=results.value
      val merged=if(p==1) result.songs else withContext(Dispatchers.Default) {
        (previous+result.songs).distinctBy{it.key}
      }
      if(!current())return@launch
      results.value=merged;page=p;hasMore.value=result.hasMore
    }catch(e:CancellationException){throw e}catch(e:Exception){
      if(current()){
        val reason=OnlineMusicRepository.safeMessage(e)
        if(p>1){moreError.value=reason;hasMore.value=true}
        else {hasMore.value=false;searchError.value=reason;message.value=reason}
      }
    }finally{if(generation==requestGeneration)loading.value=false}}
  }
  fun perform(block:suspend()->String){if(working.value)return;working.value=true;action=viewModelScope.launch{try{message.value=block()}catch(e:CancellationException){message.value="已取消";throw e}catch(e:Exception){message.value=OnlineMusicRepository.safeMessage(e)}finally{working.value=false;actionProgress.value=""}}}
  fun loadAccountSongs(id:String,more:Boolean=false){
    searchAccount=null;originalStamp=null;originalSearch.clear()
    val generation=++requestGeneration;request?.cancel();val next=if(more)page+1 else 1;loading.value=true
    request=viewModelScope.launch{try{val data=repo.accountSongs(id,next);results.value=if(next==1)data.songs else (results.value+data.songs).distinctBy{it.key};page=next;hasMore.value=data.hasMore}
      catch(e:CancellationException){throw e}catch(e:Exception){message.value=OnlineMusicRepository.safeMessage(e)}finally{if(generation==requestGeneration)loading.value=false}}
  }
  fun cancelAction(){action?.cancel()}
  internal fun favoriteKey(song:OnlineSong,uid:String?=repo.accounts.value[song.platform]?.uid):String =
    if(BuildConfig.MEDIA_SPACE_INTEGRATION) MusicTrackScope.trackId(song.platform,uid,song.kind,song.id) else song.identity

  fun favorite(song:OnlineSong){
    val key=favoriteKey(song)
    viewModelScope.launch{
      try{
        repo.rememberSong(song)
        check(key==favoriteKey(song)){"账号已变化，请重新打开列表"}
        val added=withContext(Dispatchers.IO){if(BuildConfig.MEDIA_SPACE_INTEGRATION)favorites.changeMusicFavorite(key,song.title)else favorites.toggleFavorite(key,song.title,isAudio=true)}
        message.value=if(added)"已加入我喜欢" else "已取消喜欢"
      }catch(e:CancellationException){throw e}
      catch(e:Exception){message.value=OnlineMusicRepository.safeMessage(e)}
    }
  }
  fun addFavorites(items:List<OnlineSong>){
    val captured=repo.accounts.value
    val chosen=items.distinctBy{it.key}.map{song->song to favoriteKey(song,captured[song.platform]?.uid)}
    perform{
      var added=0;var existing=0;var failed=0
      withContext(Dispatchers.IO){
        repo.rememberSongs(chosen.map{it.first})
        check(chosen.all{(song,key)->favoriteKey(song)==key}){"账号已变化，请重新打开列表"}
        val playlist=favorites.getOrCreateFavoritesPlaylist(true)
        val paths=favorites.getPlaylistItems(playlist.id).mapTo(HashSet()){it.filePath}
        val pending=chosen.filter{it.second !in paths};existing=chosen.size-pending.size
        for(batch in pending.chunked(100)){
          ensureActive()
          check(batch.all{(song,key)->favoriteKey(song)==key}){"账号已变化，请重新打开列表"}
          actionProgress.value="正在加入我喜欢 ${added+existing}/${chosen.size}"
          try{
            if(BuildConfig.MEDIA_SPACE_INTEGRATION)batch.forEach{(song,key)->favorites.changeMusicFavorite(key,song.title,true)}
            else favorites.addItemsToPlaylist(playlist.id,batch.map{(song,key)->key to song.title})
            added+=batch.size
          }
          catch(e:CancellationException){throw e}catch(_:Exception){failed+=batch.size}
          yield()
        }
      }
      "已加入 $added 首，已收藏 $existing 首"+if(failed>0)"，失败 $failed 首" else ""
    }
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
    val captured=repo.accounts.value
    val items=queue.map{PlaybackItem.fromUri(uri=it.identity,stableId=if(BuildConfig.MEDIA_SPACE_INTEGRATION)favoriteKey(it,captured[it.platform]?.uid)else null,title=it.title,artist=it.artist,mimeType="audio/*",artworkUri=it.cover.takeIf{v->v.startsWith("http")},durationSeconds=it.duration.takeIf{v->v>0})}
    val index=queue.indexOfFirst{it.key==song.key}.coerceAtLeast(0)
    val token=PreparedPlaybackLaunchStore.stage(items=items,currentIndex=index,isExplicitQueue=true)
    val app=getApplication<Application>()
    app.startActivity(Intent(Intent.ACTION_VIEW,Uri.parse(song.identity)).apply{
      setClass(app,PlayerActivity::class.java);addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
      putExtra("internal_launch",true);putExtra(PlayerActivity.EXTRA_PREPARED_PLAYBACK_QUEUE,true);putExtra(PlayerActivity.EXTRA_PREPARED_PLAYBACK_TOKEN,token)
      putExtra("playlist_index",index);putExtra("launch_source","music_library");putExtra("media_library_audio",true);putExtra("is_audio",true);putExtra("title",song.title)
    });"已交给播放器"
  }
  fun download(song: OnlineSong) {
    if (song.platform == "bili" && !song.id.contains(':')) {
      chooseBili(song, true)
      return
    }
    val trackId = MusicTrackScope.trackId(song.platform, repo.accounts.value[song.platform]?.uid, song.kind, song.id)
    perform {
      actionProgress.value = "正在准备下载…"
      MusicUserActions.download(getApplication(), song, expectedTrackId = trackId)
    }
  }
}
