package com.mediaspace.prototype

import androidx.compose.runtime.*
import androidx.compose.foundation.layout.*
import androidx.compose.material3.AlertDialog
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import kotlinx.coroutines.launch

private fun <T> MutableList<T>.replaceContents(values:List<T>){if(this!=values){clear();addAll(values)}}
private fun <K,V> MutableMap<K,V>.replaceContents(values:Map<K,V>){if(this!=values){clear();putAll(values)}}

/** Transient presentation handles only. Repositories persist stable strings, never these Ints. */
internal class ConnectedOnlineBinding(val backend:OnlineBackend) {
  companion object {
    private var current:ConnectedOnlineBinding?=null
    @Synchronized fun get(backend:OnlineBackend)=current?.takeIf{it.backend===backend}?:ConnectedOnlineBinding(backend).also{current=it}
  }
  var snapshot by mutableStateOf(OnlineSnapshot())
  val groups=OnlineCollections(connected=true)
  val accounts=AccountDemoState(connected=true)
  val sources=SourceDemoState(connected=true)
  val transfers=TransferState(connected=true).apply{localIds.clear()}
  private val sourceHandles=mutableMapOf<String,Int>()
  private val transferIds=mutableMapOf<Int,Long>()
  var onSearchChoose:((String,List<String>)->Unit)?=null
  var onSearchEntity:((OnlineEntityData)->Unit)?=null
  private val songs=mutableMapOf<String,Int>()
  private val identities=mutableMapOf<Int,String>()
  private val entities=mutableMapOf<String,Int>()
  private val entityIds=mutableMapOf<Int,String>()
  private var nextEntity=1000000
  fun songId(handle:Int)=identities[handle]
  fun entityId(handle:Int)=entityIds[handle]
  fun handle(id:String)=songs[id]
  fun route(entity:OnlineEntityData)=OnlineRoute(entity.platform,if(entity.owned)"userlist" else entity.kind,entities.getOrPut(entity.id){nextEntity++.also{entityIds[it]=entity.id}})
  fun entity(route:OnlineRoute)=entityIds[route.item]?.let{snapshot.entities[it]}
  fun page(route:OnlineRoute):OnlinePageData {
    val section=when(route.key){"playlist","userlist"->"playlist";"recommended"->"recommend";else->route.key}
    return snapshot.pages[onlinePageKey(route.platform,section,entity(route)?.id.orEmpty())]?:OnlinePageData()
  }
  fun trackIds(route:OnlineRoute)=page(route).tracks.mapNotNull(songs::get)
  fun daily(platform:Int)=snapshot.pages[onlinePageKey(platform,"daily")]?.tracks.orEmpty().mapNotNull(songs::get)
  fun recommendations(platform:Int)=snapshot.pages[onlinePageKey(platform,"recommend")]?.entities.orEmpty().mapNotNull{snapshot.entities[it]}
  fun play(handle:Int,queue:List<Int>){songId(handle)?.let{backend.play(it,queue.mapNotNull(::songId))}}
  fun like(handle:Int){songId(handle)?.let(backend::favorite)}
  suspend fun addSelected(handles:List<Int>):BulkFavoriteResult {
    val ids=handles.map{requireNotNull(songId(it)){"歌曲信息未就绪，请重试"}}
    return backend.addFavoritesOrdered(ids)
  }
  private fun register(track:LocalAudioTrack):Int {
    val presentation=Song(track.title,track.artist,musicTime(track.durationMs/1000),R.drawable.ms_cover_empty,track.artworkPath,track.id)
    val index=songs.getOrPut(track.id){demo.size.also{demo.add(presentation);identities[it]=track.id}}
    if(demo[index]!=presentation)demo[index]=presentation
    return index
  }
  private var registeredTracks:List<LocalAudioTrack>?=null
  fun syncAudio(audio:LocalAudioSnapshot,backendAudio:LocalAudioBackend,downloads:List<OnlineDownloadData> = snapshot.downloads) {
    if(registeredTracks !== audio.tracks){
      audio.tracks.forEach(::register)
      transfers.localIds.replaceContents(audio.tracks.filter{it.id.startsWith("local:")}.mapNotNull{songs[it.id]})
      registeredTracks=audio.tracks
    }
    val previous=transfers.tasks.associateBy{it.songId}
    val rows=audio.imports.mapNotNull{id->songs[id]?.let{handle->(previous[handle]?:DownloadTask(handle,true)).apply{projectStatus(TransferStatus.DONE);progress=1f;onStatus=null}}}.toMutableList()
    transferIds.clear()
    downloads.filter{it.status!="SUCCESS"}.forEach{download->songs[download.trackId]?.let{handle->
      transferIds[handle]=download.id
      val status=when(download.status){"RUNNING"->TransferStatus.RUNNING;"PAUSED"->TransferStatus.PAUSED;"QUEUED","RESOLVING"->TransferStatus.WAITING;else->TransferStatus.FAILED}
      val row=(previous[handle]?:DownloadTask(handle)).apply{projectStatus(status);progress=download.progress;failureReason=download.error;onStatus={old,new->backend.transfer(download.id,when(new){TransferStatus.PAUSED->"pause";TransferStatus.WAITING->if(old==TransferStatus.FAILED)"retry" else "resume";else->"cancel"})}}
      rows.add(0,row)
    }}
    transfers.tasks.replaceContents(rows.distinctBy{it.songId})
    transfers.onRemove={handles->
      backendAudio.removeImportRecords(handles.mapNotNull(::songId).toSet())
      handles.mapNotNull{transferIds[it]}.forEach{backend.transfer(it,"remove")}
    }
    transfers.onDownload={handles->backend.download(handles.mapNotNull(::songId))}
  }
  fun sync(value:OnlineSnapshot) {
    val previous=snapshot
    snapshot=value
    if(value.tracks!==previous.tracks)value.tracks.forEach{(id,track)->
      if(previous.tracks[id]===track)return@forEach
      val presentation=Song(track.title,track.artist,musicTime(track.durationMs/1000),R.drawable.ms_cover_empty,track.artwork,id)
      val index=songs.getOrPut(id){demo.size.also{demo.add(presentation);identities[it]=id}}
      if(demo[index]!=presentation)demo[index]=presentation
    }
    if(value.entities!==previous.entities)value.entities.keys.forEach{id->entities.getOrPut(id){nextEntity++.also{entityIds[it]=id}}}
    sources.backend=backend
    sources.playbackFamilies=value.playbackFamilies
    val actualSources=value.sources.map{s->SourceDemo(sourceHandles.getOrPut(s.id){sourceHandles.size+1},s.version,s.enabled,s.authorized,s.status,s.internet,s.http,s.id,s.name,s.digest,s.origin)}
    sources.sources.replaceContents(actualSources)
    sources.fixed=value.fixedSource?.let{sourceHandles[it]}
    repeat(3){p->
      val group=groups.get(p);val library=group.library
      val actual=value.entities.values.filter{it.platform==p}.map{entity->FavoriteEntity(entities.getValue(entity.id),when(entity.kind){"artist"->2;"album"->3;else->1},
        entity.name,entity.subtitle,R.drawable.ms_cover_empty,route(entity),entity.artwork)}
      library.connectedEntities.replaceContents(actual)
      library.owned.replaceContents(actual.filter{it.route.key=="userlist"})
      library.saved.replaceContents(actual.filter{entityIds[it.id] in value.savedEntities}.map{it.id})
      library.members.replaceContents(actual.associate{it.id to trackIds(it.route)})
      library.onToggle={handle->entityId(handle)?.let(backend::saveEntity)}
      library.onCreate={name,_->backend.createPlaylist(p,name)}
      library.onRemove={ids->backend.removeEntities(ids.mapNotNull(::entityId))}
      library.onAdd={route,ids->entity(route)?.let{backend.addToPlaylist(it.id,ids.mapNotNull(::songId))}}
      group.songs.value=value.favorites.filter{value.tracks[it]?.platform==p&&value.tracks[it]?.kind=="song"}.mapNotNull(songs::get).toSet()
      group.heartbeat.value=p in value.heartbeat
      group.library.localTracks={value.tracks.values.filter{it.platform==p}.mapNotNull{songs[it.id]}}
      val account=value.accounts.getOrElse(p){OnlineAccountData()}
      accounts.loggedIn[p]=account.loggedIn;accounts.names[p]=account.nickname
      accounts.verified[p]=account.verified;accounts.avatars[p]=account.avatar
    }
  }
}

@Composable internal fun ConnectedOnlineRoot(backend:OnlineBackend,audio:LocalAudioBackend,content:@Composable ()->Unit) {
  val value by backend.state.collectAsStateWithLifecycle()
  val playback by audio.state.collectAsStateWithLifecycle()
  val binding=remember(backend){ConnectedOnlineBinding.get(backend)}
  LaunchedEffect(value){binding.sync(value)}
  LaunchedEffect(playback.tracks,playback.imports,value.downloads){binding.syncAudio(playback,audio,value.downloads)}
  binding.accounts.requestLogin={p,web,callback->backend.login(p,web,callback)}
  binding.accounts.refresh={backend.refreshAccount(it)};binding.accounts.logout={backend.logout(it)}
  CompositionLocalProvider(LocalArtworkRecovery provides audio::recoverArtwork,LocalConnectedOnline provides binding,LocalTransfers provides binding.transfers,
    LocalAccountDemo provides binding.accounts,LocalOnlineCollections provides binding.groups,LocalSourceState provides binding.sources){content()}
}

@Composable internal fun ConnectedOnlineHost(backend:OnlineBackend,audio:LocalAudioBackend,onBack:()->Unit,onFullPlayer:()->Unit,initialRoute:String?=null,onImport:()->Unit={},onPlaylist:()->Unit=onFullPlayer) {
  val value by backend.state.collectAsStateWithLifecycle()
  val playback by audio.state.collectAsStateWithLifecycle()
  val binding=LocalConnectedOnline.current?:remember(backend){ConnectedOnlineBinding.get(backend)}
  val scope=rememberCoroutineScope()
  val bindingContext=androidx.compose.ui.platform.LocalContext.current
  var platform by androidx.compose.runtime.saveable.rememberSaveable{mutableIntStateOf(0)}
  var page by androidx.compose.runtime.saveable.rememberSaveable{mutableStateOf(initialRoute?:"online")}
  var stack by androidx.compose.runtime.saveable.rememberSaveable{mutableStateOf(emptyList<String>())}
  var pageEntity by androidx.compose.runtime.saveable.rememberSaveable{mutableStateOf<String?>(null)}
  var stackEntities by androidx.compose.runtime.saveable.rememberSaveable{mutableStateOf(emptyList<String>())}
  var showSources by remember{mutableStateOf(false)}
  var addingFavoriteBatch by remember{mutableStateOf(false)}
  val batch=remember{BatchSession()}
  var batchRemovingIds by remember{mutableStateOf(emptySet<Int>())}
  var batchDeletePending by remember{mutableStateOf(false)}
  val route=pageEntity?.let{value.entities[it]}?.let(binding::route)?:OnlineRoute.parse(page)
  val shownPage=route?.name?:page
  LaunchedEffect(initialRoute){if(initialRoute!=null){page=initialRoute;stack=listOf("online");stackEntities=listOf("");OnlineRoute.parse(initialRoute)?.let{platform=it.platform;pageEntity=binding.entity(it)?.id}}}
  val group=binding.groups.get(platform)
  val favoriteScrolls=key(platform,value.accountRevision){List(4){androidx.compose.foundation.lazy.rememberLazyListState()}}
  fun removeVisibleFavorites(handles:Set<Int>){
    if(batchDeletePending)return
    val targets=handles.filter{it in group.songs.value}.toSet()
    val ids=targets.mapNotNull(binding::songId)
    if(ids.isEmpty()||ids.size!=targets.size)return
    val platformAtRequest=platform
    batchDeletePending=true;batchRemovingIds=batchRemovingIds+targets
    backend.removeFavorites(ids){ok->
      batchDeletePending=false
      if(ok){
        batch.selected.value=batch.selected.value-targets
        // Platform membership is distinct from MPR favorites: retained platform rows stay visible.
        val platformRows=binding.trackIds(OnlineRoute(platformAtRequest,"liked")).toSet()
        batchRemovingIds=batchRemovingIds-(targets intersect platformRows)
      } else batchRemovingIds=batchRemovingIds-targets
    }
  }
  fun back(){batch.enabled.value=false;batch.selected.value=emptySet();if(stack.isEmpty())onBack() else{page=stack.last();stack=stack.dropLast(1);pageEntity=stackEntities.lastOrNull()?.takeIf{it.isNotBlank()};stackEntities=stackEntities.dropLast(1)}}
  fun open(target:OnlineRoute){if(target.key=="liked")binding.groups.get(target.platform).library.tab=0;batch.enabled.value=false;batch.selected.value=emptySet();stack=stack+shownPage;stackEntities=stackEntities+pageEntity.orEmpty();platform=target.platform;page=target.name;pageEntity=binding.entity(target)?.id}
  LaunchedEffect(platform,page,value.accountRevision){
    if(page=="online") {
      launch{backend.load(platform,"daily")}
      if(platform==1)launch{backend.load(platform,"recommend")}
    }else if(route!=null){
      if(route.key in listOf("playlist","userlist","artist","album")&&((pageEntity!=null&&pageEntity !in value.entities)||(pageEntity==null&&binding.entity(route)==null))){page="online";pageEntity=null;stack=emptyList();stackEntities=emptyList();return@LaunchedEffect}
      if(route.key=="liked")listOf("liked","my","sub").forEach{section->launch{backend.load(platform,section)}}
      else backend.load(platform,if(route.key=="recommended")"recommend" else if(route.key=="userlist")"playlist" else route.key,pageEntity?:binding.entity(route)?.id.orEmpty())
    }
  }
  LaunchedEffect(page,platform,group.library.tab){if(route?.key=="liked")when(group.library.tab){2->backend.load(platform,"artists");3->backend.load(platform,"albums")}}
  binding.accounts.requestLogin={p,web,callback->backend.login(p,web,callback)}
  binding.accounts.refresh={backend.refreshAccount(it)}
  binding.accounts.logout={backend.logout(it)}
  CompositionLocalProvider(LocalConnectedOnline provides binding,LocalOnlineCollections provides binding.groups,
    LocalAccountDemo provides binding.accounts,LocalSourceState provides binding.sources,LocalTransfers provides binding.transfers,
    LocalFavoriteLibrary provides group.library) {
    Column(Modifier.fillMaxSize()) {
      Box(Modifier.weight(1f)) {
        MusicPageMotion(MusicScene(shownPage,if(page=="online")"home" else "online",stack),!batch.enabled.value,{back()}){shown->
          val shownRoute=OnlineRoute.parse(shown.name)
          when {
            shown.name=="online"->OnlinePlatformPage(platform,{platform=it},{back()},group.songs.value,binding::play,binding::like,::open){feature->
              if(feature=="我的")open(OnlineRoute(platform,"liked"))
              else onlineFeatures(platform).firstOrNull{it.label==feature}?.let{open(OnlineRoute(platform,it.key))}
            }
            shownRoute?.key=="liked"->FavoriteLibraryPage(group.songs.value,true,batch,{back()},binding::like,binding::play,::open,scopeKey="platform:$platform:${value.accountRevision}",onlinePlatform=platform,songIds=binding.trackIds(OnlineRoute(platform,"liked")),scrollStates=favoriteScrolls,batchRemovalIds=batchRemovingIds,onBatchConsumed={batchRemovingIds=batchRemovingIds-it})
            shownRoute!=null->OnlineContent(shownRoute,binding.handle(playback.currentId.orEmpty())?:0,playback.playing,group.songs.value,0f,audio::seek,binding::play,
              audio::togglePlayback,{audio.step(-1)},{audio.step(1)},binding::like,::open,{back()},emptyList(),1,0,batch,false)
          }
        }
      }
      val track=playback.tracks.firstOrNull{it.id==playback.currentId}
      MusicBottomHandoff(batch.enabled.value,mini={MusicMiniPlayer(track?.let{Song(it.title,it.artist,musicTime(it.durationMs/1000),R.drawable.ms_cover_empty,it.artworkPath,it.id)}?:Song("暂无播放歌曲","","0:00",R.drawable.ms_cover_empty),
        playback.playing,track?.id in playback.favorites,onBack,{track?.let{audio.toggleFavorite(it.id)}},audio::togglePlayback,onPlaylist,track!=null,onOpenCover=onFullPlayer)}){ready,position->
        BatchBottomBar(ready,batch.selected.value.size,batch.visible.isNotEmpty()&&batch.selected.value.containsAll(batch.visible),{
          val ids=batch.selected.value
          if(route?.key=="liked")removeVisibleFavorites(ids)
          else {group.hidden.value=group.hidden.value+ids;batch.selected.value=emptySet()}
        },{backend.download(batch.selected.value.mapNotNull(binding::songId));batch.selected.value=emptySet();batch.enabled.value=false;onImport()},
          {batch.selected.value=if(batch.selected.value.containsAll(batch.visible))emptySet() else batch.visible.toSet()},
          {batch.enabled.value=false;batch.selected.value=emptySet()},extraFavorite=true,extraFavoriteChecked=batch.selected.value.isNotEmpty()&&batch.selected.value.all{it in group.songs.value},
          onExtraFavorite={
            val ordered=batch.visible.filter{it in batch.selected.value}
            if(ordered.isNotEmpty()&&!addingFavoriteBatch){addingFavoriteBatch=true;scope.launch {
              try {
                if(ordered.all{it in group.songs.value})removeVisibleFavorites(ordered.toSet())
                else {
                  val result=binding.addSelected(ordered)
                  android.widget.Toast.makeText(bindingContext,"已收藏 ${result.added} 首，跳过 ${result.skipped} 首",android.widget.Toast.LENGTH_SHORT).show()
                }
              }catch(e:kotlinx.coroutines.CancellationException){throw e}catch(_:Exception){
                android.widget.Toast.makeText(bindingContext,"收藏失败，请重试",android.widget.Toast.LENGTH_SHORT).show()
              }finally{addingFavoriteBatch=false}
            }}
          },visibilityOverride=position,
          deleteLabel=if(route?.key=="liked")"取消收藏" else "隐藏所选推荐",
          showDeleteAction=route?.key=="liked"||route?.key=="daily")
      }
    }
    value.error?.let{message->MediaDialog("提示",message,backend::clearError,"知道了",backend::clearError,showCancel=false){}}
  }
}
