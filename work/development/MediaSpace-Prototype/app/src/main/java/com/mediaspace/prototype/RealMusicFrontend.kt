package com.mediaspace.prototype

import kotlinx.coroutines.launch
import kotlinx.coroutines.CancellationException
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

/** The original music demo remains available in the P84 target; this host never starts its timers. */
@Composable fun MediaSpaceConnectedApp(backend: LocalAudioBackend, onSettings: () -> Unit, onFullPlayer: () -> Unit,online:OnlineBackend?=null,onPlaylist:()->Unit=onFullPlayer,gallery:GalleryBackend?=null,reading:ReadingBackend?=null,entranceReady:Boolean=true) {
  MaterialTheme(colorScheme=lightColorScheme(primary=Color.Black,surface=Color.White)) {
    CompositionLocalProvider(LocalReadingBackend provides reading, LocalAppEntranceReady provides entranceReady){
    ConnectedGalleryRoot(gallery) {
    if(online!=null)ConnectedOnlineRoot(online,backend){MediaStateHost { MediaSpace { RealMusicModule(backend,onSettings,onFullPlayer,online,onPlaylist) } }}
    else MediaStateHost { MediaSpace { RealMusicModule(backend,onSettings,onFullPlayer,null,onPlaylist) } }
    }
    }
  }
}
private fun LocalAudioTrack.presentation(duration:Long=durationMs)=Song(title,artist,musicTime(duration/1000),R.drawable.ms_cover_empty,artworkPath,id)
private val emptySong=Song("暂无播放歌曲","", "0:00",R.drawable.ms_cover_empty)

@Composable private fun RealNowPlaying(state:LocalAudioSnapshot,backend:LocalAudioBackend,onOpen:()->Unit) {
  var direction by remember{mutableIntStateOf(1)}
  val timeline by backend.timeline.collectAsStateWithLifecycle()
  val tracksById=remember(state.tracks){state.tracks.associateBy{it.id}}
  val current=tracksById[state.currentId]
  val queue=state.queue.mapNotNull(tracksById::get)
  val duration=timeline.durationMs.takeIf{it>0}?:current?.durationMs?:0
  val song=current?.presentation(duration)?:emptySong
  Player(song,state.playing,current?.id in state.favorites,
    if(duration>0)timeline.positionMs.toFloat()/duration else 0f,
    backend::seek,backend::togglePlayback,{direction=-1;backend.step(-1)},{direction=1;backend.step(1)},
    {current?.let{backend.toggleFavorite(it.id)}},queue.indices.toList(),direction,0,
    hasQueue=current!=null,resolveCoverSong={queue[it].presentation()},onOpenCover=onOpen)
}

@Composable private fun RealMusicModule(backend:LocalAudioBackend,onSettings:()->Unit,onFullPlayer:()->Unit,online:OnlineBackend?,onPlaylist:()->Unit) {
  val context = androidx.compose.ui.platform.LocalContext.current
  val connected=LocalConnectedOnline.current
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
  var searchPlatform by rememberSaveable{mutableStateOf("全部平台")}
  var searchType by rememberSaveable{mutableIntStateOf(0)}
  var platformPicker by remember{mutableStateOf(false)}
  var sourceSheet by remember{mutableStateOf(false)}
  var favoriteEntryId by rememberSaveable { mutableStateOf<String?>(null) }
  var onlineEntry by rememberSaveable{mutableStateOf<String?>(null)}
  var query by rememberSaveable{mutableStateOf("")}
  var notice by remember{mutableStateOf<String?>(null)}
  var selected by remember{mutableStateOf(emptySet<String>())}
  var editing by remember{mutableStateOf(false)}
  var playlistTracks by remember { mutableStateOf<List<String>?>(null) }
  var removal by remember { mutableStateOf<PlaylistRemoval?>(null) }
  var pickerQuery by rememberSaveable { mutableStateOf("") }
  var pickingSongs by rememberSaveable { mutableStateOf(false) }
  val draftPrefs = remember(context) { context.getSharedPreferences("music_picker_draft",0) }
  var pickedSongs by remember(selectedPlaylist) {
    mutableStateOf(if (pickingSongs && draftPrefs.getInt("playlist",-1) == selectedPlaylist)
      draftPrefs.getStringSet("tracks",emptySet()).orEmpty().toSet() else emptySet())
  }
  fun updatePickedSongs(ids: Set<String>) {
    pickedSongs = ids
    draftPrefs.edit().putInt("playlist",selectedPlaylist).putStringSet("tracks",ids).apply()
  }
  fun closeSongPicker() {
    pickingSongs = false
    pickedSongs = emptySet()
    pickerQuery = ""
    draftPrefs.edit().clear().apply()
  }
  var savingSongs by remember { mutableStateOf(false) }
  val scope = rememberCoroutineScope()
  var adding by remember{mutableStateOf(false)}
  var favoriteTab by rememberSaveable{mutableIntStateOf(0)}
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
  fun saveSongs(ids: List<String>, target: Int?, name: String = "") {
    if (savingSongs) return
    savingSongs = true
    scope.launch {
      try {
        val count = backend.addSongsToPlaylist(ids, target, name)
        playlistTracks = null
        closeSongPicker()
        clearSelection()
        android.widget.Toast.makeText(context,if (count == 0) "所选歌曲都已在歌单中" else "已加入 $count 首歌曲",android.widget.Toast.LENGTH_SHORT).show()
      } catch (e: CancellationException) {
        throw e
      } catch (e: Exception) {
        notice = (e as? IllegalArgumentException)?.message ?: "加入歌单失败，请重试"
      } finally {
        savingSongs = false
      }
    }
  }
  fun changePlaylist(action: suspend () -> Unit) {
    if (savingSongs) return
    savingSongs = true
    scope.launch {
      try { action() }
      catch (e: CancellationException) { throw e }
      catch (e: Exception) { notice = (e as? IllegalArgumentException)?.message ?: "歌单更新失败，请重试" }
      finally { savingSongs = false }
    }
  }
  fun navigate(target:String){clearSelection();menu=false;page=target;search=false;query="";adding=false}
  val libraryParent = if (page == "songlist" || (page == "online" && favoriteEntryId != null)) "liked" else "home"
  fun backFromLibrary() { navigate(libraryParent) }
  if(connected!=null){connected.transfers.pickFiles={importMusic()};connected.transfers.pickFolder={notice="文件夹导入尚未接通，请选择音乐文件"};connected.onSearchChoose={handle->connected.songId(handle)?.let{id->online!!.play(id,connected.snapshot.pages["search"]?.tracks.orEmpty());search=false;query="";if(id.contains(":mv:"))onFullPlayer()}};connected.onSearchEntity={entity->if(entity.platform in 0..2){favoriteEntryId=null;onlineEntry=connected.route(entity).name;navigate("online")}else notice="当前平台未提供歌手或专辑详情接口"}}
  val searchContentType = if (searchType == 3) "mv" else "song"
  LaunchedEffect(query,onlineSearch,searchPlatform,search,searchContentType,connected?.snapshot?.accountRevision){if(online!=null&&search&&onlineSearch){kotlinx.coroutines.delay(400);online.search(query,platformNames.indexOf(searchPlatform),contentType=searchContentType)}}
  fun playFromList(track: LocalAudioTrack, ids: List<String>, source: String) {
    backend.play(track.id, ids)
    if (track.id.contains(":mv:")) onFullPlayer() else if (source == "import") navigate("home")
  }
  val current=tracksById[state.currentId]
  val nav=LocalModuleNavigation.current
  SideEffect{nav.homes[0]=page=="home"&&!menu&&!search&&!sourceSheet&&notice==null&&state.error==null}
  val selecting = editing || (page == "import" && importBatch.enabled.value)
  BackHandler(search||selecting||menu){when{selecting->clearSelection();search->search=false;else->menu=false}}
  fun rowsFor(route:String):List<LocalAudioTrack> {
    val ids=when(route){"liked"->state.tracks.filter{it.id in state.favorites}.map{it.id};"recent"->state.history;"songlist"->musicPlaylists.firstOrNull{it.id==selectedPlaylist}?.trackIds.orEmpty();else->state.imports}
    if(route=="liked"&&favoriteTab !in listOf(0,4))return emptyList()
    val tracks=ids.filter{!it.startsWith("online:")||connected?.snapshot?.tracks?.containsKey(it)==true}.mapNotNull(tracksById::get).filter{query.isBlank()||it.title.contains(query,true)||it.artist.contains(query,true)}
    val visible=if(route=="liked")tracks.filter{it.id.contains(":mv:")==(favoriteTab==4)}else tracks
    return when(sort){1->visible.sortedBy{it.title.lowercase()};2->visible.sortedBy{it.artist.lowercase()};else->visible}
  }
  MusicPageMotion(MusicScene(page,libraryParent),page!="home"&&!selecting&&!search,{backFromLibrary()}) { shown ->
    val rows=rowsFor(shown.name)
    val visibleIds = rows.map { it.id }.toSet()
    if (shown.name == page) SideEffect { selected = selected.intersect(visibleIds) }
    Column(Modifier.fillMaxSize().background(Color.White).safeDrawingPadding().imePadding(),horizontalAlignment=Alignment.CenterHorizontally) {
      Box(Modifier.widthIn(max=440.dp).fillMaxWidth().weight(1f)) {
        if(shown.name=="home") {
          Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(horizontal=24.dp).padding(top=24.dp,bottom=32.dp)) {
            MusicEyebrow("01 / SOUND SPACE");Spacer(Modifier.height(16.dp))
            Box(Modifier.fillMaxWidth().height(80.dp).musicEntrance(0,startDelay=100,fromLeft=true,stiffness=320f)) {
              MusicLabel("MUSIC.",size=80,line=80,weight=850,color=MusicVisual.heading,spacing=(-.095).em,opticalStart=true)
            }
            Spacer(Modifier.height(8.dp));Box(Modifier.musicEntrance(1,startDelay=100,fromLeft=true,stiffness=320f)){MusicHomeTagline()}
            Spacer(Modifier.height(32.dp));MusicEyebrow("02 / NOW PLAYING");Spacer(Modifier.height(16.dp))
            RealNowPlaying(state,backend){if(current!=null)onFullPlayer()}
            Spacer(Modifier.height(32.dp));MusicEyebrow("03 / YOUR LIBRARY");Spacer(Modifier.height(16.dp))
            Row(horizontalArrangement=Arrangement.spacedBy(24.dp)) {
              Entry("音乐收藏","你喜欢的所有声音",R.drawable.ms_library_heart,Modifier.weight(1f)){navigate("liked")}
              Entry("最近聆听","拾起暂停的旋律",R.drawable.ms_history,Modifier.weight(1f)){navigate("recent")}
            }
            MusicRule(color=MusicVisual.entryDivider)
            Row(Modifier.fillMaxWidth().height(64.dp).quietClick{if(online!=null){favoriteEntryId=null;onlineEntry=null;navigate("online")}else notice="在线平台将在后续阶段接入"}.padding(horizontal=12.dp),verticalAlignment=Alignment.CenterVertically) {
              MusicAsset(R.drawable.ms_online,Modifier.size(20.dp));Spacer(Modifier.width(12.dp));MusicLabel("在线音乐",size=13,line=20,weight=700,color=MusicVisual.heading)
            };MusicRule(color=MusicVisual.entryDivider)
          }
          if(menu)Box(Modifier.fillMaxSize().quietClick{menu=false})
          MusicSearchMotion(search,query,{query=it},{menu=false;search=true},{search=false;query=""},{},
            menu,{menu=!menu},{menu=false},{when(it){"设置"->{menu=false;onSettings()};"导入"->navigate("import");else->{menu=false;if(connected!=null)sourceSheet=true else notice="音源将在在线音乐阶段接入"}}}) {
            Row(Modifier.fillMaxWidth().padding(horizontal=24.dp).padding(top=8.dp).height(48.dp),verticalAlignment=Alignment.CenterVertically) {
              SearchScopeSwitch(onlineSearch){onlineSearch=it;if(!it&&searchType==3)searchType=0};Spacer(Modifier.weight(1f))
              if(onlineSearch)Row(Modifier.height(48.dp).quietClick{platformPicker=true},verticalAlignment=Alignment.CenterVertically,horizontalArrangement=Arrangement.spacedBy(8.dp)){MusicLabel(searchPlatform,size=13,line=20,color=MusicVisual.secondary);MusicAsset(R.drawable.ms_down,Modifier.size(16.dp))}
            }
            SearchResultTabs(searchType,labels=if(onlineSearch)listOf("歌曲","歌手","专辑","MV")else listOf("歌曲","歌手","专辑")){searchType=it};MusicRule(Modifier.padding(horizontal=24.dp))
            if(onlineSearch&&connected!=null)SearchResultsBody(query,searchType,true,searchPlatform,Modifier.weight(1f),emptySet(),{},{query=it},emptyList(),{},{_,_->})
            else LocalMusicSearchResults(query,searchType.coerceAtMost(2),state,backend,Modifier.weight(1f)){track,ids->
              backend.play(track.id,ids);search=false;query=""
            }
          }
        } else if(shown.name=="online"&&online!=null) {
          key(favoriteEntryId,onlineEntry) {
            ConnectedOnlineHost(online,backend,{navigate(if(favoriteEntryId!=null)"liked" else "home")},onFullPlayer,onlineEntry,{navigate("import")},onPlaylist,favoriteEntryId)
          }
        } else if(shown.name=="import"&&connected!=null) {
          val likes=state.favorites.mapNotNull(connected::handle).toSet()
          ImportPage({if(selecting)clearSelection() else navigate("home")},likes,{handle->connected.songId(handle)?.let(backend::toggleFavorite)},importBatch){handle->connected.songId(handle)?.let{id->backend.play(id,state.imports);navigate("home")}}
        } else {
          Column(Modifier.fillMaxSize()) {
            Row(Modifier.fillMaxWidth().padding(start=16.dp,end=16.dp,top=8.dp).height(40.dp),verticalAlignment=Alignment.CenterVertically) {
              MusicAction(R.drawable.ms_back,"返回",Modifier.height(40.dp),visual=20.dp){if(editing)clearSelection() else backFromLibrary()}
              Spacer(Modifier.weight(1f))
              if(shown.name=="import")MusicAction(R.drawable.ms_add,if(adding)"关闭本地添加" else "本地添加",Modifier.height(40.dp).graphicsLayer{rotationZ=plusRotation},visual=20.dp){adding=!adding}
            }
            MusicPageHeading(if(shown.name=="liked")"LIKED" else if(shown.name=="recent")"RECENT" else if(shown.name=="songlist")"PLAYLIST"else "IMPORT",
              if(shown.name=="liked")"YOUR FAVORITES" else if(shown.name=="recent")"PICK UP YOUR SOUND." else if(shown.name=="songlist")musicPlaylists.firstOrNull{it.id==selectedPlaylist}?.name.orEmpty()else "BRING YOUR SOUND.",homeEyebrow=shown.name=="import")
            if(shown.name=="liked")SearchResultTabs(favoriteTab,listOf("歌曲","歌单","歌手","专辑","MV"),modifier=Modifier.padding(horizontal=24.dp),equalWidth=true){favoriteTab=it;editing=false;selected=emptySet()}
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
              Spacer(Modifier.height(16.dp));Box(Modifier.padding(horizontal=24.dp)){MusicEyebrow("02 / RECENT")};Spacer(Modifier.height(12.dp))
            }
            if(shown.name=="liked"&&favoriteTab==1){
              RealMusicPlaylists(musicPlaylists,{playlistName="";creatingPlaylist=true},{id->selectedPlaylist=id;navigate("songlist")},Modifier.weight(1f))
            } else if (shown.name == "liked" && favoriteTab in 2..3) {
              val label = if (favoriteTab == 2) "歌手" else "专辑"
              val kind = if (favoriteTab == 2) "artist" else "album"
              val snapshot = connected?.snapshot
              val entities = snapshot?.savedEntities.orEmpty().mapNotNull { snapshot?.entities?.get(it) }
                .filter { it.kind == kind && it.platform in 0..2 }.sortedBy { it.name }
              LazyColumn(Modifier.weight(1f).padding(horizontal=24.dp)) {
                if (entities.isEmpty()) item { MusicLabel("当前账号暂无已收藏的$label", Modifier.padding(vertical=16.dp)) }
                itemsIndexed(entities, key={_,entity->entity.id}) { _, entity ->
                  Row(Modifier.fillMaxWidth().quietClick { connected?.let { binding ->
                    favoriteEntryId = entity.id
                    onlineEntry = binding.route(entity).name
                    navigate("online")
                  } }
                    .padding(vertical=12.dp), verticalAlignment=Alignment.CenterVertically) {
                    MusicCover(R.drawable.ms_cover_empty,Modifier.size(36.dp),artwork=entity.artwork)
                    Column(Modifier.padding(start=12.dp)) {
                      MusicTrackTitle(entity.name)
                      MusicTrackArtist(platformNames[entity.platform])
                    }
                  }
                }
              }
            }else{
            if(search)MediaNameField(query,{query=it},"搜索歌曲或歌手")
            Row(Modifier.fillMaxWidth().padding(horizontal=24.dp).height(48.dp),verticalAlignment=Alignment.CenterVertically) {
              if(editing)MusicLabel("已选 ${selected.size} 首",Modifier.weight(1f),size=14,line=24,weight=500)
              else if(shown.name=="import")MusicLabel("最近导入",Modifier.weight(1f),size=18,line=28)
              else Row(Modifier.weight(1f).height(48.dp).quietClick{rows.firstOrNull()?.let{playFromList(it,rows.map{track->track.id},shown.name)}},verticalAlignment=Alignment.CenterVertically) {
                Box(Modifier.size(32.dp).background(Color.Black,androidx.compose.foundation.shape.CircleShape),contentAlignment=Alignment.Center){MusicAsset(R.drawable.ms_play_all,Modifier.size(18.dp))}
                Spacer(Modifier.width(16.dp));MusicLabel("全部播放 (${rows.size})",size=14,line=24,weight=500)
              }
              if (editing && selected.isNotEmpty() && shown.name != "import") QuietTextButton({
                playlistTracks = rows.filter { it.id in selected }.map { it.id }
                playlistName = ""
              }) { MusicLabel("加入歌单") }
              if(shown.name!="import")SortAction(sort,sorting,visual=18.dp){sorting=true}
              if(rows.isNotEmpty()||editing)BatchAction(editing,visual=if(shown.name=="import")20.dp else 18.dp){editing=!editing;selected=emptySet()}
            }
            MusicRule(Modifier.padding(horizontal=24.dp))
            if(rows.isEmpty()&&!state.importing&&shown.name=="import")Column(Modifier.padding(24.dp)) {
              MusicLabel(if(query.isNotBlank())"没有匹配的歌曲" else "选择设备上的音乐文件",maxLines=3,line=20,color=MusicVisual.secondary)
              QuietTextButton(onClick={importMusic()}){MusicLabel("选择音乐文件")}
            }
            if (shown.name == "songlist" && !editing && musicPlaylists.any { it.id == selectedPlaylist && it.editable }) {
              QuietTextButton({ updatePickedSongs(emptySet()); pickerQuery = ""; pickingSongs = true }) { MusicLabel("选择歌曲") }
            }
            RealTrackList(rows,state,editing,selected,{id->selected=if(id in selected)selected-id else selected+id},
              {track,ids->playFromList(track,ids,shown.name)},backend::toggleFavorite,Modifier.weight(1f),
              markCurrent=shown.name!="import",
              removalOwner=if(shown.name=="liked")"liked:$favoriteTab:$query:$sort"else null,
              onStartSelection={id->if(shown.name==page){editing=true;selected=setOf(id)}})
            }
          }
          Box(Modifier.align(Alignment.TopEnd).padding(top=48.dp,end=16.dp)){MusicMenu(menu,{menu=false},{when(it){"设置"->{menu=false;onSettings()};"导入"->navigate("import");else->{menu=false;if (connected!=null) sourceSheet=true else notice="当前音源不可用"}}})}
        }
      }
      if(shown.name!="home"&&shown.name!="online")Box(Modifier.widthIn(max=440.dp).fillMaxWidth()) {
        val importMode=shown.name=="import"&&connected!=null
        val activeSelection=if(importMode)importBatch.selected.value.mapNotNull(connected!!::songId).toSet() else selected
        MusicBottomHandoff(if(importMode)importBatch.enabled.value else editing,mini={MusicMiniPlayer(current?.presentation()?:emptySong,state.playing,current?.id in state.favorites,{if(shown.name=="import")navigate("home") else if(current!=null)onFullPlayer()},
          {current?.let{backend.toggleFavorite(it.id)}},backend::togglePlayback,onPlaylist,current!=null,onOpenCover=onFullPlayer)}) { ready,position ->
          BatchBottomBar(ready,activeSelection.size,if(importMode)importBatch.visible.isNotEmpty()&&importBatch.selected.value.containsAll(importBatch.visible) else visibleIds.isNotEmpty()&&selected.containsAll(visibleIds),{
            when(shown.name){"songlist"->{
              val ids = selected.toSet()
              val target = selectedPlaylist
              changePlaylist {
                val result = backend.removePlaylistSongs(target, ids)
                if (result.count > 0) removal = result
                clearSelection()
              }
            };"liked"->selected.filter{it in state.favorites}.forEach(backend::toggleFavorite);"import"->if(importMode)connected!!.transfers.removeRecords(importBatch.selected.value) else backend.removeImportRecords(selected);"recent"->backend.removeHistory(selected)};selected=emptySet();importBatch.selected.value=emptySet()
          },{val liked=activeSelection.all{it in state.favorites};activeSelection.filter{(it in state.favorites)==liked}.forEach(backend::toggleFavorite)},
            {if(importMode)importBatch.selected.value=if(importBatch.selected.value.containsAll(importBatch.visible))emptySet() else importBatch.visible.toSet() else selected=if(selected.containsAll(visibleIds))emptySet() else visibleIds},
            ::clearSelection,favoriteAction=true,allFavorite=activeSelection.isNotEmpty()&&activeSelection.all{it in state.favorites},visibilityOverride=position,
            deleteLabel=if(shown.name=="songlist")"从歌单移出" else if(shown.name=="liked")"取消收藏" else "移除记录",showDeleteAction=shown.name!="songlist" || musicPlaylists.any { it.id == selectedPlaylist && it.editable })
        }
      }
    }
  }
  playlistTracks?.let { ids ->
    MediaDialog("加入歌单","已选 ${ids.size} 首",{ if (!savingSongs) playlistTracks=null },
      "新建并加入",{ saveSongs(ids,null,playlistName) },enabled=!savingSongs && playlistName.isNotBlank()) {
      musicPlaylists.filter { it.editable }.forEach { list ->
        QuietTextButton({ saveSongs(ids,list.id) }) { MusicLabel(list.name) }
      }
      MediaNameField(playlistName,{playlistName=it},"新歌单名称")
    }
  }
  removal?.let { result ->
    MediaDialog("已从歌单移出 ${result.count} 首","歌曲文件和收藏仍保留。",
      { if (!savingSongs) removal = null }, "完成", { removal = null }, enabled = !savingSongs,
      secondary = "撤销", onSecondary = { changePlaylist { result.undo(); removal = null } }, showCancel = false) {}
  }
  if (pickingSongs) {
    val target = musicPlaylists.firstOrNull { it.id == selectedPlaylist && it.editable }
    val members = target?.trackIds.orEmpty().toSet()
    val choices = state.tracks.filter { it.id.startsWith("local:") && it.id !in members }
    LaunchedEffect(target, choices) {
      if (target != null) {
        val valid = pickedSongs.intersect(choices.mapTo(mutableSetOf()) { it.id })
        if (valid != pickedSongs) updatePickedSongs(valid)
      }
    }
    MediaDialog("选择歌曲","已选 ${pickedSongs.size} 首",{ if (!savingSongs) closeSongPicker() },
      "加入歌单",{saveSongs(choices.filter { it.id in pickedSongs }.map { it.id },selectedPlaylist)},
      enabled=!savingSongs && target != null && choices.any { it.id in pickedSongs }) {
      MediaNameField(pickerQuery, { pickerQuery = it }, "搜索歌名或歌手")
      val term = pickerQuery.trim()
      val matches = choices.filter { it.title.contains(term,true) || it.artist.contains(term,true) }
      if (matches.isEmpty()) MusicLabel(if (choices.isEmpty()) "暂无可加入的本地歌曲" else "没有匹配的歌曲")
      LazyColumn(Modifier.heightIn(max=320.dp)) {
        itemsIndexed(matches,key={_,track->track.id}) { _, track ->
          MediaPickerRow(track.title,track.artist,R.drawable.ms_cover_empty,track.id in pickedSongs) {
            updatePickedSongs(if (track.id in pickedSongs) pickedSongs-track.id else pickedSongs+track.id)
          }
        }
      }
    }
  }
  if(sourceSheet&&connected!=null)SourceSheet(connected.sources){sourceSheet=false}
  if(platformPicker)SearchPlatformSheet(searchPlatform,{platformPicker=false}){searchPlatform=it}
  if(sorting)SortSheet(sort,{sort=it;sorting=false},{sorting=false})
  if(creatingPlaylist)MediaDialog("新建歌单","输入歌单名称",{creatingPlaylist=false},"创建",{backend.createMusicPlaylist(playlistName.trim());creatingPlaylist=false},playlistName.isNotBlank()){MediaNameField(playlistName,{playlistName=it},"歌单名称")}
  (state.error ?: notice ?: if(page!="online") connected?.snapshot?.error else null)?.let { message ->
    val retry = state.playbackRetry?.takeIf { state.error != null && it.id in tracksById }
    fun dismiss() {
      if (state.error != null) backend.clearError() else if (notice != null) notice = null else online?.clearError()
    }
    MediaDialog("提示",message,::dismiss,if(retry==null)"知道了" else "重试这首",
      { if(retry!=null) backend.play(retry.id,retry.queue) else dismiss() },showCancel=retry!=null){}
  }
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
    LocalMusicSearchMessage(if(type==0)"输入歌名或歌手名" else "输入${target}名称",modifier)
    return
  }
  val tracks=remember(state.tracks){state.tracks.filter{it.id.startsWith("local:")}}
  if(type==0){
    val matches=remember(tracks,keyword){
      tracks.filter{it.title.contains(keyword,true)||it.artist.contains(keyword,true)}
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

@Composable private fun RealMusicPlaylists(playlists:List<MusicPlaylistData>,onCreate:()->Unit,onOpen:(Int)->Unit,modifier:Modifier=Modifier){
  LazyColumn(modifier.fillMaxWidth(),contentPadding=PaddingValues(horizontal=24.dp,vertical=8.dp)){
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
  removalOwner:String?=null,onStartSelection:((String)->Unit)?=null,markCurrent:Boolean=false) {
  val activeIds=tracks.map{it.id}
  val retained=remember(removalOwner){mutableMapOf<String,LocalAudioTrack>()}
  retained.putAll(tracks.associateBy{it.id})
  val presentation=rememberFavoriteRows(activeIds,removalOwner?:"tracks",retainRemovals=removalOwner!=null&&!editing)
  val displayed=presentation.ids.mapNotNull(retained::get)
  SideEffect{retained.keys.retainAll(presentation.ids.toSet())}
  LazyColumn(modifier.fillMaxWidth().then(if(displayed.isNotEmpty())Modifier.musicListEntrance()else Modifier),contentPadding=PaddingValues(horizontal=24.dp,vertical=8.dp)) {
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
          val caption = buildList {
            if (markCurrent && track.id == state.currentId) add(if (state.playing) "正在播放" else "已暂停")
            if (track.artist.isNotBlank()) add(track.artist)
            if (track.id.contains(":mv:")) add(musicTime(track.durationMs / 1000))
          }.joinToString(" · ")
          Column(Modifier.weight(1f)) { MusicTrackTitle(track.title); MusicTrackArtist(caption) }
        }
        BatchRowControls(editing,track.id in selected,track.id in state.favorites,track.id,{onLike(track.id)},{onSelect(track.id)})
      }
      }
    }
  }
}




