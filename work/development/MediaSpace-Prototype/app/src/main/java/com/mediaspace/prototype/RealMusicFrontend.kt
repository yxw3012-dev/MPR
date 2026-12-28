package com.mediaspace.prototype

import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.*
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.expandVertically
import androidx.compose.animation.shrinkVertically
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.tween
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.platform.LocalSoftwareKeyboardController
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.*
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import kotlinx.coroutines.launch

/** The original music demo remains available in the P84 target; this host never starts its timers. */
@Composable fun MediaSpaceConnectedApp(backend: LocalAudioBackend, onSettings: () -> Unit, onFullPlayer: () -> Unit,online:OnlineBackend?=null,onPlaylist:()->Unit=onFullPlayer,gallery:GalleryBackend?=null,reading:ReadingBackend?=null,entranceReady:Boolean=true, onSongInfo:((LocalAudioTrack)->Unit)?=null, songOverlay:@Composable ()->Unit={}) {
  ProvideMprDesign {
  MaterialTheme(colorScheme=lightColorScheme(primary=Color.Black,surface=Color.White)) {
    CompositionLocalProvider(LocalSongInfo provides onSongInfo, LocalReadingBackend provides reading, LocalAppEntranceReady provides entranceReady){
    ConnectedGalleryRoot(gallery) {
    if(online!=null)ConnectedOnlineRoot(online,backend){MediaStateHost { MediaSpace { RealMusicModule(backend,onSettings,onFullPlayer,online,onPlaylist) } }}
    else MediaStateHost { MediaSpace { RealMusicModule(backend,onSettings,onFullPlayer,null,onPlaylist) } }
    }
    songOverlay()
    }
  }
  }
}
private val LocalSongInfo = androidx.compose.runtime.staticCompositionLocalOf<((LocalAudioTrack)->Unit)?> { null }
private fun LocalAudioTrack.presentation(duration:Long=durationMs)=Song(title,artist,musicTime(duration/1000),R.drawable.ms_cover_empty,artworkPath,id)
private val emptySong=Song("暂无播放歌曲","", "0:00",R.drawable.ms_cover_empty)

@Composable private fun RealNowPlaying(state:LocalAudioSnapshot,backend:LocalAudioBackend,onOpen:()->Unit) {
  var direction by remember{mutableIntStateOf(1)}
  val timeline = backend.timeline.collectAsStateWithLifecycle()
  val tracksById=remember(state.tracks){state.tracks.associateBy{it.id}}
  val current=tracksById[state.currentId]
  val queue=remember(state.queue,tracksById){projectHomeQueue(state.queue,tracksById)}
  val coverIndices=remember(queue.size){queue.indices.toList()}
  val resolveCover=remember(queue){ { index:Int -> queue.getOrNull(index)?.presentation() ?: emptySong } }
  val duration by remember(timeline,current?.durationMs) {
    derivedStateOf { timeline.value.durationMs.takeIf{it>0} ?: current?.durationMs ?: 0L }
  }
  val song=current?.presentation(duration)?:emptySong
  val currentIdentity by rememberUpdatedState(current?.id)
  var savePending by remember(current?.id){mutableStateOf(false)}
  var notice by remember(current?.id){mutableStateOf<String?>(null)}
  var noticeSequence by remember(current?.id){mutableIntStateOf(0)}
  LaunchedEffect(noticeSequence){
    if(notice!=null){kotlinx.coroutines.delay(1600L);notice=null}
  }
  val openInfo = LocalSongInfo.current
  Player(song,state.playing,current?.id in state.favorites,
    0f,
    backend::seek,backend::togglePlayback,{direction=-1;backend.step(-1)},{direction=1;backend.step(1)},
    {
      current?.takeUnless{savePending}?.let{track->
        val liked=track.id !in state.favorites
        savePending=true
        backend.setFavorite(track.id,liked){success->
          if(currentIdentity==track.id){
            savePending=false
            if(success){notice=if(liked)"已加入音乐收藏" else "已取消收藏";noticeSequence++}
          }
        }
      }
    },coverIndices,direction,0,
    hasQueue=current!=null,resolveCoverSong=resolveCover,
    liveProgress={if(duration>0)timeline.value.positionMs.toFloat()/duration else 0f},onOpenCover=onOpen,
    favoriteBusy=savePending,favoriteNotice=notice,
    onSongInfo=if(current==null || openInfo==null) null else ({ openInfo(current) }))
}

@Composable private fun RealMusicModule(backend:LocalAudioBackend,onSettings:()->Unit,onFullPlayer:()->Unit,online:OnlineBackend?,onPlaylist:()->Unit) {
  val connected=LocalConnectedOnline.current
  val scope=rememberCoroutineScope()
  val state by backend.state.collectAsStateWithLifecycle()
  val tracksById=remember(state.tracks){state.tracks.associateBy{it.id}}
  val musicPlaylists by backend.musicPlaylists.collectAsStateWithLifecycle()
  var selectedPlaylist by rememberSaveable{mutableIntStateOf(-1)}
  var creatingPlaylist by remember{mutableStateOf(false)}
  var playlistName by remember{mutableStateOf("")}
  var page by rememberSaveable{mutableStateOf("home")}
  var menu by remember{mutableStateOf(false)}
  var search by rememberSaveable{mutableStateOf(false)}
  var onlineSearch by rememberSaveable{mutableStateOf(false)}
  var storedSearchPlatform by rememberSaveable{mutableStateOf("全部平台")}
  val searchPlatform=visibleSearchPlatform(storedSearchPlatform)
  var searchType by rememberSaveable{mutableIntStateOf(0)}
  LaunchedEffect(searchType){if(searchType !in 0..2)searchType=0}
  var platformPicker by remember{mutableStateOf(false)}
  var sourceSheet by remember{mutableStateOf(false)}
  var onlineEntry by remember{mutableStateOf<String?>(null)}
  var query by rememberSaveable{mutableStateOf("")}
  var notice by remember{mutableStateOf<String?>(null)}
  var selected by remember{mutableStateOf(emptySet<String>())}
  var batchRemovingIds by remember{mutableStateOf(emptySet<String>())}
  var batchDeletionPending by remember{mutableStateOf(false)}
  var editing by remember{mutableStateOf(false)}
  var adding by remember{mutableStateOf(false)}
  var favoriteTab by rememberSaveable{mutableIntStateOf(0)}
  var favoriteEntityKey by rememberSaveable{mutableStateOf<String?>(null)}
  val favoriteSongScroll=rememberLazyListState()
  var favoriteQuery by rememberSaveable { mutableStateOf("") }
  val filteredScroll=rememberLazyListState()
  LaunchedEffect(favoriteQuery){if(favoriteQuery.isNotBlank())filteredScroll.scrollToItem(0)}
  val favoriteResults=remember(state.tracks,state.favorites,state.favoriteGroups,state.favoriteOrder,favoriteQuery,page) {
    if(page=="liked") state.filteredFavorites(favoriteQuery) else emptyList()
  }
  val favoriteArtistScroll=rememberLazyListState()
  val favoriteAlbumScroll=rememberLazyListState()
  val favoritePlaylistScroll=rememberLazyListState()
  val favoriteEntityScroll=rememberLazyListState()
  LaunchedEffect(favoriteTab){if(favoriteTab !in 0..3)favoriteTab=0}
  var sorting by remember{mutableStateOf(false)}
  var sort by rememberSaveable{mutableIntStateOf(0)}
  val plusRotation by animateFloatAsState(if(adding)45f else 0f,tween(240),label="connected import plus")
  val picker=rememberLauncherForActivityResult(ActivityResultContracts.OpenMultipleDocuments()){uris->backend.importDocuments(uris.map{it.toString()})}
  val importBatch=remember{BatchSession()}
  fun importMusic(){picker.launch(arrayOf("audio/*"))}
  fun clearSelection() {
    editing = false
    selected = emptySet()
    importBatch.enabled.value = false
    importBatch.selected.value = emptySet()
  }
  fun navigate(target:String){clearSelection();menu=false;page=target;search=false;query="";adding=false;if(target!="liked")favoriteQuery=""}
  fun backFromLibrary(){
    when {
      page=="liked"&&favoriteEntityKey!=null -> favoriteEntityKey=null
      page=="liked"&&favoriteTab!=0 -> favoriteTab=0
      page=="liked"&&favoriteQuery.isNotEmpty() -> favoriteQuery=""
      page=="songlist" -> navigate("liked")
      else -> navigate("home")
    }
  }
  if(connected!=null){connected.transfers.pickFiles={importMusic()};connected.transfers.pickFolder={notice="文件夹导入尚未接通，请选择音乐文件"};connected.onSearchChoose={id,queue->online!!.playFrom(id,queue,"SEARCH");search=false;query=""};connected.onSearchEntity={entity->if(entity.platform in 0..2){onlineEntry=connected.route(entity).name;navigate("online")}else notice="当前平台未提供歌手或专辑详情接口"}}
  DisposableEffect(online,query,onlineSearch,searchPlatform,search,searchType,connected?.snapshot?.accountRevision){
    val wasOnlineSearch=search&&onlineSearch
    onDispose{if(wasOnlineSearch)online?.cancelSearch()}
  }
  LaunchedEffect(online,query,onlineSearch,searchPlatform,search,searchType,connected?.snapshot?.accountRevision){
    if(online!=null&&search&&onlineSearch){if(query.isNotBlank())kotlinx.coroutines.delay(400)
      online.search(query,platformNames.indexOf(searchPlatform),contentType=searchContentType(searchType))}
  }
  val current=tracksById[state.currentId]
  val nav=LocalModuleNavigation.current
  SideEffect{nav.homes[0]=page=="home"&&!menu&&!search&&!sourceSheet&&notice==null&&state.error==null}
  val selecting = editing || (page == "import" && importBatch.enabled.value)
  BackHandler(search||selecting||menu){when{selecting->clearSelection();search->search=false;else->menu=false}}
  var removeGroups by remember { mutableStateOf<Map<String,List<String>>>(emptyMap()) }
  var confirmBatch by remember { mutableStateOf(false) }
  fun submitRemovals(groups:Map<String,List<String>>,batch:Boolean){
    if(groups.isEmpty()||batchDeletionPending)return
    if(batch){batchRemovingIds=batchRemovingIds+groups.keys;batchDeletionPending=true}
    backend.removeFavoriteRows(groups){ok->
      if(batch){batchDeletionPending=false;if(ok)selected=selected-groups.keys else batchRemovingIds=batchRemovingIds-groups.keys}
    }
  }
  fun removeRows(ids:Collection<String>){
    val choices=ids.filter{it in state.favorites}.associateWith{state.favoriteGroups[it]?:listOf(it)}
    if(batchDeletionPending)return
    if(choices.values.any{it.size>1}) {removeGroups=choices;confirmBatch=editing}
    else if(editing) submitRemovals(choices,true)
    else choices.keys.forEach(backend::removeFavoriteRow)
  }
  if(removeGroups.isNotEmpty()) AlertDialog(
    onDismissRequest={removeGroups=emptyMap()},
    title={Text("取消收藏？")},
    text={Text("所选 ${removeGroups.size} 首歌曲共对应 ${removeGroups.values.sumOf{it.size}} 条收藏记录。将从 MPR 移除这些记录，不影响平台账号中的收藏。")},
    dismissButton={TextButton(onClick={removeGroups=emptyMap()}){Text("取消")}},
    confirmButton={TextButton(onClick={
      if(removeGroups.all{(id,group)->id in state.favorites && (state.favoriteGroups[id]?:listOf(id))==group})
        submitRemovals(removeGroups,confirmBatch)
      else notice="收藏已发生变化，请重新选择"
      removeGroups=emptyMap()
    }){Text("取消收藏")}}
  )
  fun rowsFor(route:String):List<LocalAudioTrack> {
    if(route=="liked"&&favoriteTab!=0)return emptyList()
    val tracks=if(route=="liked")favoriteResults else {
      val ids=when(route){"recent"->state.history;"songlist"->musicPlaylists.firstOrNull{it.id==selectedPlaylist}?.trackIds.orEmpty();else->state.imports}
      ids.filter{!it.startsWith("online:")||connected?.snapshot?.tracks?.containsKey(it)==true}.mapNotNull(tracksById::get)
    }
    val visible=tracks.filter{query.isBlank()||it.title.contains(query,true)||it.artist.contains(query,true)}
    return when(sort){1->visible.sortedBy{it.title.lowercase()};2->visible.sortedBy{it.artist.lowercase()};else->visible}
  }
  MusicPageMotion(MusicScene(page,if(page=="songlist")"liked"else"home"),page!="home"&&!selecting&&!search,{backFromLibrary()}) { shown ->
    val rows=if(needsLibraryRows(shown.name))rowsFor(shown.name) else emptyList()
    val playbackEntry=when(shown.name) {
      "liked" -> "FAVORITES"
      "recent" -> "HISTORY"
      "songlist" -> "PLAYLIST"
      else -> "LIBRARY"
    }
    val visibleIds = rows.map { it.id }.toSet()
    if (shown.name == page) SideEffect { selected = selected.intersect(visibleIds) }
    Column(Modifier.fillMaxSize().background(Color.White).safeDrawingPadding().imePadding(),horizontalAlignment=Alignment.CenterHorizontally) {
      Box(Modifier.widthIn(max=440.dp).fillMaxWidth().weight(1f)) {
        if(shown.name=="home") {
          Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(horizontal=MprDesign.s24).padding(top=MprDesign.s24,bottom=MprDesign.s32)) {
            MediaHomeTitle("MUSIC.","YOUR SOUND, YOUR SPACE.","01 / SOUND SPACE")
            Spacer(Modifier.height(MprDesign.s32));MusicEyebrow("02 / NOW PLAYING");Spacer(Modifier.height(MprDesign.s16))
            if(current!=null)RealNowPlaying(state,backend,onFullPlayer)
            else MediaEmptyState(MprGlyph.MUSIC,"还没有播放歌曲","从在线音乐或已导入的音乐开始聆听。",
              actionLabel="导入音乐",onAction={navigate("import")})
            Spacer(Modifier.height(MprDesign.s32));MusicEyebrow("03 / YOUR LIBRARY");Spacer(Modifier.height(MprDesign.s16))
            MediaHomeEntryPair(
              first={modifier->MediaHomeEntry("音乐收藏","你喜欢的所有声音",MprGlyph.HEART,modifier){favoriteTab=0;favoriteEntityKey=null;navigate("liked")}},
              second={modifier->MediaHomeEntry("最近聆听","拾起暂停的旋律",MprGlyph.MUSIC_HISTORY,modifier){navigate("recent")}},
            )
            MediaHomeFullEntry("在线音乐",MprGlyph.CLOUD){if(online!=null){onlineEntry=null;navigate("online")}else notice="在线平台将在后续阶段接入"}
          }
          if(menu)Box(Modifier.fillMaxSize().quietClick{menu=false})
          MusicSearchMotion(search,query,{query=it},{menu=false;search=true},{search=false;query=""},{},
            menu,{menu=!menu},{menu=false},{when(it){"设置"->{menu=false;onSettings()};"导入"->navigate("import");else->{menu=false;if(connected!=null)sourceSheet=true else notice="音源将在在线音乐阶段接入"}}}) {
            Row(Modifier.fillMaxWidth().padding(horizontal=24.dp).padding(top=8.dp).height(48.dp),verticalAlignment=Alignment.CenterVertically) {
              SearchScopeSwitch(onlineSearch){onlineSearch=it};Spacer(Modifier.weight(1f))
              if(searchType!=0)MusicLabel(if(searchType==1)"歌手" else "专辑",size=13,line=18)
              MusicMoreMenu(listOf("搜索歌曲","搜索歌手","搜索专辑"),searchType){searchType=it}
              if(onlineSearch)Row(Modifier.height(48.dp).quietClick{platformPicker=true},verticalAlignment=Alignment.CenterVertically,horizontalArrangement=Arrangement.spacedBy(8.dp)){MusicLabel(searchPlatform,size=13,line=20,color=MusicVisual.secondary);MusicAsset(R.drawable.ms_down,Modifier.size(16.dp))}
            }
            MusicRule(Modifier.padding(horizontal=24.dp))
            if(onlineSearch&&connected!=null)SearchResultsBody(query,searchType,true,searchPlatform,Modifier.weight(1f),emptySet(),{},{query=it},emptyList(),{},{_,_->})
            else LocalMusicSearchResults(query,searchType.coerceAtMost(2),state,backend,Modifier.weight(1f)){track,ids->
              backend.playFrom(track.id,ids,"SEARCH");search=false;query=""
            }
          }
        } else if(shown.name=="online"&&online!=null) {
          ConnectedOnlineHost(online,backend,{navigate("home")},onFullPlayer,onlineEntry,{navigate("import")},onPlaylist)
        } else if(shown.name=="import"&&connected!=null) {
          val likes=state.favorites.mapNotNull(connected::handle).toSet()
          ImportPage({if(selecting)clearSelection() else navigate("home")},likes,{handle->connected.songId(handle)?.let(backend::toggleFavorite)},importBatch){handle->connected.songId(handle)?.let{id->backend.play(id,state.imports);navigate("home")}}
        } else {
          Column(Modifier.fillMaxSize()) {
            val pageLabel=when(shown.name){
              "liked" -> when(favoriteTab){1->"歌单";2->"歌手";3->"专辑";else->"我的收藏"}
              "recent" -> "最近播放"
              "songlist" -> musicPlaylists.firstOrNull{it.id==selectedPlaylist}?.name?:"歌单"
              else -> "导入音乐"
            }
            MusicLibraryBar(pageLabel,{if(editing)clearSelection() else backFromLibrary()}) {
              if(shown.name=="liked"&&favoriteTab==0&&!editing) {
                Row(verticalAlignment=Alignment.CenterVertically) {
                  FavoriteSearch(favoriteQuery){favoriteQuery=it}
                  FavoriteMenu{tab->favoriteTab=tab;favoriteEntityKey=null;clearSelection()}
                }
              }
              if(shown.name=="import")MusicAction(R.drawable.ms_add,if(adding)"关闭本地添加" else "本地添加",Modifier.size(48.dp).graphicsLayer{rotationZ=plusRotation},visual=20.dp){adding=!adding}
            }
            if(shown.name=="import") {
              AnimatedVisibility(adding,enter=expandVertically(tween(220)),exit=shrinkVertically(tween(220))) {
                Column(Modifier.fillMaxWidth().padding(horizontal=24.dp)) {
                  MusicRule()
                  Row(Modifier.fillMaxWidth().height(48.dp).quietClick{if(!state.importing){importMusic();adding=false}},verticalAlignment=Alignment.CenterVertically){MusicLabel(if(state.importing)"正在添加…" else "选择音乐文件",Modifier.weight(1f));MusicAsset(R.drawable.ms_chevron_black,Modifier.size(16.dp))}
                  MusicRule()
                  Row(Modifier.fillMaxWidth().height(48.dp).quietClick{notice="文件夹导入将在后续阶段接入，请先选择音乐文件"},verticalAlignment=Alignment.CenterVertically){MusicLabel("选择音乐文件夹",Modifier.weight(1f));MusicAsset(R.drawable.ms_chevron_black,Modifier.size(16.dp))}
                  MusicRule()
                }
              }
            }
            if(shown.name=="liked"&&favoriteTab==1){
              RealMusicPlaylists(musicPlaylists,{playlistName="";creatingPlaylist=true},{id->selectedPlaylist=id;navigate("songlist")},Modifier.weight(1f),favoritePlaylistScroll)
            }else if(shown.name=="liked"&&favoriteTab in 2..3){
              FavoriteTrackGroups(state,backend,favoriteTab==3,favoriteEntityKey,{favoriteEntityKey=it},if(favoriteTab==3)favoriteAlbumScroll else favoriteArtistScroll,favoriteEntityScroll,Modifier.weight(1f),onRemove={removeRows(listOf(it))}){track,ids->backend.playFrom(track.id,ids,"FAVORITES");navigate("home")}
            }else{
            if(search)MediaNameField(query,{query=it},"搜索歌曲或歌手")
            val favoriteSongs=shown.name=="liked"&&favoriteTab==0
            val controls:@Composable ()->Unit={
            Row(Modifier.fillMaxWidth().height(48.dp),verticalAlignment=Alignment.CenterVertically) {
              if(editing)MusicLabel("已选 ${selected.size} 首",Modifier.weight(1f),size=14,line=24,weight=500)
              else if(shown.name=="import")MusicLabel("最近导入",Modifier.weight(1f),size=18,line=28)
              else Row(Modifier.weight(1f).height(48.dp).quietClick{rows.firstOrNull()?.let{backend.playFrom(it.id,rows.map{track->track.id},playbackEntry);navigate("home")}},verticalAlignment=Alignment.CenterVertically) {
                Box(Modifier.size(32.dp).background(Color.Black,androidx.compose.foundation.shape.CircleShape),contentAlignment=Alignment.Center){MusicAsset(R.drawable.ms_play_all,Modifier.size(18.dp))}
                Spacer(Modifier.width(16.dp));MusicLabel("全部播放 (${rows.size})",size=14,line=24,weight=500)
              }
              if(shown.name!="import")SortAction(sort,sorting,visual=18.dp){sorting=true}
              if(rows.isNotEmpty()||editing)BatchAction(editing,visual=if(shown.name=="import")20.dp else 18.dp){editing=!editing;selected=emptySet()}
            }
            MusicRule()

            }
            if(!favoriteSongs)Column(Modifier.padding(horizontal=24.dp)){controls()}
            if(rows.isEmpty()&&!state.importing&&shown.name=="import")Column(Modifier.padding(24.dp)) {
              MediaEmptyState(MprGlyph.MUSIC,if(query.isNotBlank())"没有匹配的歌曲" else "还没有本地音乐",
                if(query.isNotBlank())"试试其他歌名或歌手，或者导入更多音乐。" else "从设备选择已有音乐文件并添加到曲库。",
                actionLabel="选择音乐文件",onAction={importMusic()})
            }
            RealTrackList(rows,state,editing,selected,{id->selected=if(id in selected)selected-id else selected+id},
              {track,ids->backend.playFrom(track.id,ids,playbackEntry);navigate("home")},{id->if(shown.name=="liked")removeRows(listOf(id)) else backend.toggleFavorite(id)},Modifier.weight(1f),
              removalOwner=if(shown.name=="liked")"liked:$favoriteTab:$favoriteQuery:$sort"else null,
               batchRemovalIds=if(shown.name=="liked")batchRemovingIds else emptySet(),onBatchConsumed={batchRemovingIds=batchRemovingIds-it},
              onStartSelection={id->if(shown.name==page){editing=true;selected=setOf(id)}},
              listState=if(!favoriteSongs)null else if(favoriteQuery.isBlank())favoriteSongScroll else filteredScroll,
              header=if(favoriteSongs)({Column{controls()
                if(rows.isEmpty())MediaEmptyState(MprGlyph.HEART,
                  if(favoriteQuery.isNotBlank())"没有匹配的收藏" else "暂无收藏歌曲",
                  if(favoriteQuery.isNotBlank())"试试其他歌名或歌手。" else "将喜欢的音乐加入收藏，即可在这里找到。",
                  Modifier.padding(vertical=MprDesign.s16))}})else null)
            }
          }
          Box(Modifier.align(Alignment.TopEnd).padding(top=48.dp,end=16.dp)){MusicMenu(menu,{menu=false},{when(it){"设置"->{menu=false;onSettings()};"导入"->navigate("import");else->{menu=false;notice="音源将在后续阶段接入"}}})}
        }
      }
      if(shown.name!="home"&&shown.name!="online")Box(Modifier.widthIn(max=440.dp).fillMaxWidth()) {
        val importMode=shown.name=="import"&&connected!=null
        val activeSelection=if(importMode)importBatch.selected.value.mapNotNull(connected!!::songId).toSet() else selected
        MusicBottomHandoff(if(importMode)importBatch.enabled.value else editing,mini={MusicMiniPlayer(current?.presentation()?:emptySong,state.playing,current?.id in state.favorites,{navigate("home")},
          {current?.let{backend.toggleFavorite(it.id)}},backend::togglePlayback,onPlaylist,current!=null,onOpenCover=onFullPlayer)}) { ready,position ->
          BatchBottomBar(ready,activeSelection.size,if(importMode)importBatch.visible.isNotEmpty()&&importBatch.selected.value.containsAll(importBatch.visible) else visibleIds.isNotEmpty()&&selected.containsAll(visibleIds),{
            when(shown.name){"liked"->removeRows(selected);"import"->if(importMode)connected!!.transfers.removeRecords(importBatch.selected.value) else backend.removeImportRecords(selected);"recent"->backend.removeHistory(selected)};if(shown.name!="liked")selected=emptySet();importBatch.selected.value=emptySet()
          },{val liked=activeSelection.all{it in state.favorites};if(shown.name=="liked"&&liked)removeRows(activeSelection) else if(liked)activeSelection.forEach(backend::toggleFavorite) else scope.launch {
            val ordered=if(importMode)importBatch.visible.mapNotNull(connected!!::songId).filter{it in activeSelection}
              else rows.map{it.id}.filter{it in activeSelection}
            try{val result=backend.addFavoritesOrdered(ordered);notice="已收藏 ${result.added} 首，跳过 ${result.skipped} 首"}catch(e:kotlinx.coroutines.CancellationException){throw e}catch(_:Exception){notice="收藏失败，请重试"}
          }},
            {if(importMode)importBatch.selected.value=if(importBatch.selected.value.containsAll(importBatch.visible))emptySet() else importBatch.visible.toSet() else selected=if(selected.containsAll(visibleIds))emptySet() else visibleIds},
            ::clearSelection,favoriteAction=true,allFavorite=activeSelection.isNotEmpty()&&activeSelection.all{it in state.favorites},visibilityOverride=position,
            deleteLabel=if(shown.name=="liked")"取消收藏" else "移除记录",showDeleteAction=shown.name!="songlist")
        }
      }
    }
  }
  if(sourceSheet&&connected!=null)SourceSheet(connected.sources){sourceSheet=false}
  if(platformPicker)SearchPlatformSheet(searchPlatform,{platformPicker=false}){storedSearchPlatform=it}
  if(sorting)SortSheet(sort,{sort=it;sorting=false},{sorting=false})
  if(creatingPlaylist)MediaDialog("新建歌单","输入歌单名称",{creatingPlaylist=false},"创建",{backend.createMusicPlaylist(playlistName.trim());creatingPlaylist=false},playlistName.isNotBlank()){MediaNameField(playlistName,{playlistName=it},"歌单名称")}
  (state.error?:notice?:if(page!="online")connected?.snapshot?.error else null)?.let{message->MediaDialog("提示",message,{backend.clearError();online?.clearError();notice=null},"知道了",{backend.clearError();online?.clearError();notice=null},showCancel=false){}}
}

private data class LocalMusicSearchGroup(
  val name:String,
  val artist:String,
  val tracks:List<LocalAudioTrack>,
)

@Composable private fun LocalMusicSearchResults(
  query:String,type:Int,state:LocalAudioSnapshot,backend:LocalAudioBackend,modifier:Modifier,
  onPlay:(LocalAudioTrack,List<String>)->Unit,
){
  val keyword=query.trim()
  val target=when(type){1->"歌手";2->"专辑";else->"歌曲"}
  if(keyword.isEmpty()){
    LocalMusicSearchMessage(if(type==0)"输入歌名、歌手或专辑名" else "输入${target}名称",modifier)
    return
  }
  val tracks=remember(state.tracks){state.tracks.filter{it.id.startsWith("local:")}}
  if(type==0){
    val matches=remember(tracks,keyword){
      tracks.filter{it.title.contains(keyword,true)||it.artist.contains(keyword,true)||it.album.orEmpty().contains(keyword,true)}
    }
    if(matches.isEmpty())LocalMusicSearchMessage("没有匹配的歌曲，试试其他关键词",modifier)
    else RealTrackList(matches,state,false,emptySet(),{},onPlay,backend::toggleFavorite,modifier)
    return
  }

  val albumSearch=type==2
  val hasUnreadAlbums=remember(tracks,albumSearch){albumSearch&&tracks.any{it.album==null}}
  var indexRequested by remember(backend,albumSearch){mutableStateOf(false)}
  LaunchedEffect(backend,albumSearch){
    if(albumSearch){
      backend.indexLocalAlbums()
      indexRequested=true
    }
  }
  val albumStatus=when{
    !hasUnreadAlbums->null
    state.indexingAlbums||!indexRequested->"正在读取本地专辑…"
    else->"部分本地文件的专辑信息暂时无法读取"
  }
  val groups=remember(tracks,keyword,albumSearch){
    tracks.filter{track->
      val name=if(albumSearch)track.album.orEmpty() else track.artist
      name.isNotBlank()&&name.contains(keyword,true)
    }.groupBy{track->
      val name=if(albumSearch)track.album.orEmpty() else track.artist
      val artist=if(albumSearch)track.albumArtist.ifBlank{track.artist} else ""
      name.trim().lowercase() to artist.trim().lowercase()
    }.mapValues{(_,members)->
      val first=members.first()
      if(albumSearch)LocalMusicSearchGroup(first.album.orEmpty().trim(),first.albumArtist.ifBlank{first.artist}.trim(),members)
      else LocalMusicSearchGroup(first.artist.trim(),"",members)
    }
  }
  var selectedKey by remember(keyword,type){mutableStateOf<Pair<String,String>?>(null)}
  val selectedGroup=groups[selectedKey]
  BackHandler(selectedGroup!=null){selectedKey=null}
  if(selectedGroup!=null){
    Column(modifier.fillMaxWidth()){
      Row(Modifier.fillMaxWidth().padding(horizontal=16.dp).heightIn(min=48.dp),verticalAlignment=Alignment.CenterVertically){
        MusicAction(R.drawable.ms_back,"返回搜索结果",visual=20.dp){selectedKey=null}
        Column(Modifier.weight(1f)){
          MusicTrackTitle(selectedGroup.name)
          MusicTrackArtist("${selectedGroup.tracks.size} 首歌曲")
        }
      }
      MusicRule(Modifier.padding(horizontal=24.dp))
      RealTrackList(selectedGroup.tracks,state,false,emptySet(),{},onPlay,backend::toggleFavorite,Modifier.weight(1f))
    }
  }else if(groups.isEmpty()){
    LocalMusicSearchMessage(albumStatus ?: "没有匹配的$target，试试其他关键词",modifier)
  }else{
    val focus=LocalFocusManager.current
    val keyboard=LocalSoftwareKeyboardController.current
    LazyColumn(modifier.fillMaxWidth(),contentPadding=PaddingValues(horizontal=24.dp,vertical=8.dp)){
      itemsIndexed(groups.entries.toList(),key={_,entry->entry.key}){index,(key,group)->
        Row(Modifier.fillMaxWidth().heightIn(min=59.dp).musicEntrance(index).quietClick{
          focus.clearFocus();keyboard?.hide();selectedKey=key
        },verticalAlignment=Alignment.CenterVertically){
          if(albumSearch)MusicCover(R.drawable.ms_cover_empty,Modifier.size(36.dp),artwork=group.tracks.firstNotNullOfOrNull{it.artworkPath})
          else MusicAsset(R.drawable.ms_cover_empty,Modifier.size(36.dp))
          Spacer(Modifier.width(16.dp))
          Column(Modifier.weight(1f)){
            MusicTrackTitle(group.name)
            val count="${group.tracks.size} 首歌曲"
            MusicTrackArtist(if(group.artist.isBlank())count else "${group.artist} · $count")
          }
          MusicAsset(R.drawable.ms_chevron_black,Modifier.size(20.dp))
        }
      }
      if(albumStatus!=null)item{LocalMusicSearchMessage(albumStatus,Modifier)}
    }
  }
}

@Composable private fun LocalMusicSearchMessage(message:String,modifier:Modifier){
  Box(modifier.fillMaxWidth().padding(24.dp)){
    MusicLabel(message,Modifier.semantics{liveRegion=LiveRegionMode.Polite},size=14,line=20,color=MusicVisual.secondary,maxLines=3)
  }
}

/** Artists and albums are derived from actual saved-song metadata; no fabricated entity IDs. */
@Composable private fun FavoriteTrackGroups(
  state:LocalAudioSnapshot,backend:LocalAudioBackend,albums:Boolean,selectedKey:String?,select:(String?)->Unit,
  scroll:LazyListState,detailScroll:LazyListState,modifier:Modifier=Modifier,onRemove:(String)->Unit,onPlay:(LocalAudioTrack,List<String>)->Unit
) {
  LaunchedEffect(albums){if(albums)backend.indexLocalAlbums()}
  val songs=state.favoriteTracks()
  val groups=remember(songs,albums){
    songs.filter{if(albums)!it.album.isNullOrBlank() else it.artist.isNotBlank()}
      .groupBy{track->
        if(albums)track.album.orEmpty().trim().lowercase()+"\u001f"+track.albumArtist.ifBlank{track.artist}.trim().lowercase()
        else track.artist.trim().lowercase()
      }
  }
  val selected=groups[selectedKey]
  if(selected!=null){
    Column(modifier.fillMaxWidth()){
      val first=selected.first()
      MusicLabel(if(albums)first.album.orEmpty() else first.artist,Modifier.padding(horizontal=24.dp,vertical=8.dp),size=18,line=28,weight=500)
      RealTrackList(selected,state,false,emptySet(),{},onPlay,onRemove,Modifier.weight(1f),listState=detailScroll)
    }
  }else{
    LazyColumn(modifier.fillMaxWidth(),state=scroll,contentPadding=PaddingValues(horizontal=24.dp,vertical=8.dp)){
      if(groups.isEmpty())item{MusicLabel(if(albums&&state.indexingAlbums)"正在读取本地专辑…" else if(albums)"暂无可识别的收藏专辑" else "暂无可识别的收藏歌手",color=MusicVisual.secondary)}
      itemsIndexed(groups.entries.toList(),key={_,entry->entry.key}){_,entry->
        val first=entry.value.first()
        Row(Modifier.fillMaxWidth().heightIn(min=59.dp).quietClick{select(entry.key)},verticalAlignment=Alignment.CenterVertically){
          MusicCover(R.drawable.ms_cover_empty,Modifier.size(36.dp),artwork=first.artworkPath)
          Spacer(Modifier.width(16.dp))
          Column(Modifier.weight(1f)){MusicTrackTitle(if(albums)first.album.orEmpty() else first.artist);MusicTrackArtist("${entry.value.size} 首歌曲")}
          MusicAsset(R.drawable.ms_chevron_black,Modifier.size(20.dp))
        }
        MusicRule()
      }
    }
  }
}

@Composable private fun RealMusicPlaylists(playlists:List<MusicPlaylistData>,onCreate:()->Unit,onOpen:(Int)->Unit,modifier:Modifier=Modifier,scroll:LazyListState=rememberLazyListState()){
  LazyColumn(modifier.fillMaxWidth(),state=scroll,contentPadding=PaddingValues(horizontal=24.dp,vertical=8.dp)){
    item{Row(Modifier.fillMaxWidth().height(48.dp).quietClick(onCreate),verticalAlignment=Alignment.CenterVertically){MusicLabel("新建歌单",Modifier.weight(1f));MusicAsset(R.drawable.ms_add,Modifier.size(20.dp))};MusicRule()}
    itemsIndexed(playlists,key={_,list->list.id}){_,list->
      Row(Modifier.fillMaxWidth().height(59.dp).quietClick{onOpen(list.id)},verticalAlignment=Alignment.CenterVertically){
        MusicCover(R.drawable.ms_cover_empty,Modifier.size(36.dp));Spacer(Modifier.width(16.dp))
        Column(Modifier.weight(1f)){MusicTrackTitle(list.name);MusicTrackArtist("${list.count} 首")};MusicAsset(R.drawable.ms_chevron_black,Modifier.size(20.dp))
      };MusicRule()
    }
  }
}

@Composable private fun RealTrackList(tracks:List<LocalAudioTrack>,state:LocalAudioSnapshot,editing:Boolean,selected:Set<String>,
  onSelect:(String)->Unit,onPlay:(LocalAudioTrack,List<String>)->Unit,onLike:(String)->Unit,modifier:Modifier=Modifier,
  removalOwner:String?=null,onStartSelection:((String)->Unit)?=null,listState:LazyListState?=null,header:(@Composable ()->Unit)?=null,batchRemovalIds:Set<String> = emptySet(),onBatchConsumed:(Set<String>)->Unit = {}) {
  val activeIds=tracks.map{it.id}
  val retained=remember(removalOwner){mutableMapOf<String,LocalAudioTrack>()}
  retained.putAll(tracks.associateBy{it.id})
  val ownState=rememberLazyListState()
  val effectiveListState=listState?:ownState
  val presentation=rememberFavoriteRows(activeIds,removalOwner?:"tracks",retainRemovals=removalOwner!=null,
    batchIds=batchRemovalIds,visibleIds={effectiveListState.layoutInfo.visibleItemsInfo.mapNotNull{it.key as? String}.toSet()},onBatchConsumed=onBatchConsumed)
  val displayed=presentation.ids.mapNotNull(retained::get)
  SideEffect{retained.keys.retainAll(presentation.ids.toSet())}
  LazyColumn(modifier.fillMaxWidth().then(if(displayed.isNotEmpty())Modifier.musicListEntrance()else Modifier),state=effectiveListState,contentPadding=PaddingValues(horizontal=24.dp,vertical=8.dp)) {
    if(header!=null)item(key="favorites-shortcuts"){header()}
    itemsIndexed(displayed,key={_,track->track.id}){index,track->
      FavoriteCollapsingRow(track.id in presentation.collapsing,showDivider=false){
      Row(Modifier.fillMaxWidth().height(48.dp),verticalAlignment=Alignment.CenterVertically) {
        val startSelection = onStartSelection?.takeIf { !editing && track.id in activeIds }
        Row(Modifier.weight(1f).fillMaxHeight().musicTrackClick(startSelection?.let { start -> { start(track.id) } }) {
          if(track.id in activeIds) {
            if(editing)onSelect(track.id) else onPlay(track,activeIds)
          }
        },verticalAlignment=Alignment.CenterVertically) {
          MusicCover(R.drawable.ms_cover_empty,Modifier.size(36.dp),artwork=track.artworkPath);Spacer(Modifier.width(16.dp))
          Column(Modifier.weight(1f)){MusicTrackTitle(track.title);MusicTrackArtist(track.artist)}
        }
        BatchRowControls(editing,track.id in selected,track.id in state.favorites,track.id,{onLike(track.id)},{onSelect(track.id)})
      }
      }
    }
  }
}




