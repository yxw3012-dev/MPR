package com.mediaspace.prototype

import androidx.compose.animation.*
import androidx.compose.animation.core.tween
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.input.pointer.PointerEventPass
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.flow.collect

/** A single favorites page: independent membership and saved list positions for all four tabs. */
@Composable internal fun FavoriteLibraryPage(likes:Set<Int>,animateRemoval:Boolean,batchSession:BatchSession,
  onBack:()->Unit,onLike:(Int)->Unit,onPlay:(Int,List<Int>)->Unit,onOpen:(OnlineRoute)->Unit,scopeKey:String="liked",onlinePlatform:Int?=null,songIds:List<Int>?=null,scrollStates:List<androidx.compose.foundation.lazy.LazyListState>?=null,batchRemovalIds:Set<Int> = emptySet(),onBatchConsumed:(Set<Int>)->Unit = {}) {
  val library=LocalFavoriteLibrary.current
  val local=LocalTransfers.current
  var batch by batchSession.enabled
  var selected by batchSession.selected
  androidx.activity.compose.BackHandler(batch) { batch = false; selected = emptySet() }
  var tabEntry by remember{mutableIntStateOf(0)}
  var sortSongs by rememberSaveable{mutableIntStateOf(0)}
  var sortPlaylists by rememberSaveable{mutableIntStateOf(0)}
  var sortArtists by rememberSaveable{mutableIntStateOf(0)}
  var sortAlbums by rememberSaveable{mutableIntStateOf(0)}
  var creating by remember{mutableStateOf(false)}
  var listName by remember{mutableStateOf("")}
  val plusRotation by animateFloatAsState(if(creating)45f else 0f,tween(240),label="create playlist plus")
  var sorting by remember{mutableStateOf(false)}
  val tabScope=rememberCoroutineScope()
  var tabJob by remember{mutableStateOf<Job?>(null)}
  val sorts=listOf(sortSongs,sortPlaylists,sortArtists,sortAlbums)
  val ownScrolls=listOf(rememberLazyListState(),rememberLazyListState(),rememberLazyListState(),rememberLazyListState())
  val scrolls=scrollStates?:ownScrolls
  val connected=LocalConnectedOnline.current
  val remotePage=onlinePlatform?.let{connected?.snapshot?.pages?.get(onlinePageKey(it,"liked"))}
  LaunchedEffect(onlinePlatform,library.tab,remotePage,scopeKey){
    if(onlinePlatform!=null&&library.tab==0&&remotePage?.more==true&&!remotePage.loading&&remotePage.error==null){
      snapshotFlow{scrolls[0].layoutInfo.let{info->info.totalItemsCount==0||(info.visibleItemsInfo.lastOrNull()?.index?:-1)>=info.totalItemsCount-5}}
        .collect{nearEnd->if(nearEnd)connected?.backend?.load(onlinePlatform,"liked",more=true)}
    }
  }
  val catalog=if(library.connected)library.localTracks().toSet() else (onlineTrackIds+local.localIds).toSet()
  val labels=listOf("歌曲","歌单","歌手","专辑")
  fun leaveCategory(){batch=false;selected=emptySet();sorting=false;tabEntry++;library.tab=0}
  androidx.activity.compose.BackHandler(library.tab!=0&&!batch){leaveCategory()}
  Column(Modifier.fillMaxSize()) {
    MusicLibraryBar(if(library.tab==0)onlinePlatform?.let{platformNames.getOrNull(it)}?.let{"$it · 我的"}?:"我的收藏" else labels[library.tab],{
      if(batch){batch=false;selected=emptySet()} else if(library.tab!=0)leaveCategory() else onBack()
    })
    key(library.tab,tabEntry) {
      val shown=library.tab to tabEntry
      val category=shown.first
      val active=shown.first==library.tab&&shown.second==tabEntry
      val activeIds=if(category==0)(songIds?:likes.sorted()).filter{it in catalog} else (library.saved+library.owned.map{it.id}).distinct().filter{id->library.entities.any{it.id==id&&it.tab==category}}
      val pending=batchSession.collapsing[scopeKey]?:emptySet()
      val presentation=rememberFavoriteRows(activeIds,"liked:$category:${shown.second}",retainRemovals=(category!=0||animateRemoval),
        batchIds=if(category==0)batchRemovalIds else emptySet(),visibleIds={scrolls[category].layoutInfo.visibleItemsInfo.mapNotNull{it.key as? Int}.toSet()},onBatchConsumed=onBatchConsumed)
      val rows=when(sorts[category]) {
        1->presentation.ids.sortedBy{id->if(category==0)demo[id].name else library.entities.first{it.id==id}.name}
        2->if(category==0)presentation.ids.sortedBy{demo[it].artist} else presentation.ids.reversed()
        else->presentation.ids
      }
      val playable=rows.filter{it in activeIds&&it !in pending}
      SideEffect{if(active){batchSession.visible=playable;selected=selected.intersect(playable.toSet())}}
      CompositionLocalProvider(LocalMusicEntranceSeen provides remember{mutableSetOf<String>()}) {
        Column(Modifier.fillMaxSize().pointerInput(active){if(!active)awaitPointerEventScope{while(true){awaitPointerEvent(PointerEventPass.Initial).changes.forEach{it.consume()}}}}) {
          LazyColumn(Modifier.weight(1f).fillMaxWidth().then(if(rows.isNotEmpty())Modifier.musicListEntrance()else Modifier),state=scrolls[category],contentPadding=PaddingValues(start=24.dp,end=24.dp,bottom=16.dp)) {
            item(key="collection-header"){
              Column {
                if(category==0&&!batch) {
                  FavoriteCollectionShortcuts { tab ->
                    tabJob?.cancel();selected=emptySet();sorting=false;tabEntry++;library.tab=tab
                  }
                  MusicRule()
                }
          Row(Modifier.fillMaxWidth().height(48.dp),verticalAlignment=Alignment.CenterVertically) {
            if(category==0)Row(Modifier.weight(1f).fillMaxHeight().quietClick{if(active&&!batch&&playable.isNotEmpty())onPlay(playable.first(),playable)},verticalAlignment=Alignment.CenterVertically) {
              Box(Modifier.size(32.dp).background(MusicVisual.ink,RoundedCornerShape(16.dp)),contentAlignment=Alignment.Center){MusicAsset(R.drawable.ms_play_all,Modifier.size(18.dp))}
              Spacer(Modifier.width(16.dp));MusicLabel(if(batch)"已选 ${selected.size} 首" else "全部播放 (${activeIds.size})",size=14,line=24,weight=500)
            } else MusicLabel(if(batch)"已选 ${selected.size} 项" else "${activeIds.size} ${when(category){1->"个歌单";2->"位歌手";else->"张专辑"}}",Modifier.weight(1f),size=13,line=20,color=MusicVisual.secondary)

            if(category==1&&!batch)MusicAction(R.drawable.ms_add,"新建歌单",Modifier.graphicsLayer{rotationZ=plusRotation},visual=18.dp){if(active){listName="";creating=true}}
            if(category==0 && onlinePlatform!=null && !batch) BulkFavoriteAction(OnlineRoute(onlinePlatform,"liked"),sorts[category])
            SortAction(sorts[category],sorting&&active,visual=18.dp){if(active)sorting=true}
            BatchAction(batch,visual=18.dp){if(active){batch=!batch;selected=emptySet()}}
          }
          MusicRule()
              }
            }
            if(rows.isEmpty()) item(key="collection-empty"){Box(Modifier.fillMaxWidth().height(96.dp),contentAlignment=Alignment.Center){MusicLabel(if(category==0)"暂无收藏歌曲" else "暂无"+labels[category],color=MusicVisual.secondary)}}
            itemsIndexed(rows,key={_,id->id}) { index,id ->
              val entity=if(category==0)null else library.entities.first{it.id==id}
              val name=entity?.name?:demo[id].name
              val caption=if(library.connected&&entity!=null)if(entity.tab==1)(if(entity.route.key=="userlist")"自建" else "收藏")+(if(entity.caption.isNotBlank())" · "+entity.caption else "") else entity.caption else if(entity?.tab==1)(if(entity.route.key=="userlist")"自建 · " else "收藏 · ")+"${library.tracks(entity.route).size} 首" else entity?.caption?:demo[id].artist
              val cover=entity?.cover?:demo[id].cover
              val checked=if(category==0)id in likes else id in library.saved
              FavoriteCollapsingRow(id in presentation.collapsing||id in pending,showDivider=category!=0,
                modifier=Modifier.animateItem(fadeInSpec=null,fadeOutSpec=null,placementSpec=if(batch||pending.isNotEmpty()||presentation.collapsing.isNotEmpty())null else tween(260))) {
                Row(Modifier.fillMaxWidth().height(if(category==0)47.dp else 59.dp),verticalAlignment=Alignment.CenterVertically) {
                  Row(Modifier.weight(1f).fillMaxHeight().musicTrackClick(
                    if(active&&category==0&&!batch&&id in playable){{batch=true;selected=setOf(id)}} else null,
                  ){
                    if(active) {
                      if(batch)selected=if(id in selected)selected-id else selected+id
                      else if(entity==null)onPlay(id,playable) else onOpen(entity.route)
                    }
                  },verticalAlignment=Alignment.CenterVertically) {
                    MusicCover(cover,Modifier.size(36.dp).then(if(category==2)Modifier.clip(CircleShape) else Modifier),artwork=entity?.artwork?:if(entity==null)demo[id].artwork else null)
                    Spacer(Modifier.width(16.dp));Column(Modifier.weight(1f)){MusicTrackTitle(name);if(category==1)MusicLabel(caption,size=11,line=16,color=MusicVisual.secondary) else MusicTrackArtist(caption)}
                  }
                  BatchRowControls(batch,id in selected,checked,"favorite:$category:$id",
                    onLike={if(active){if(category==0)onLike(id) else library.toggle(id)}},
                    onCheck={if(active)selected=if(id in selected)selected-id else selected+id})
                }
              }
            }
          }
        }
      }
    }
  }
  if(creating)MediaDialog("新建歌单","输入歌单名称",{creating=false},"创建",{val name=listName.trim();if(name.isNotEmpty()){library.createPlaylist(name,onlinePlatform?:-1);creating=false}},listName.isNotBlank()){MediaNameField(listName,{listName=it},"歌单名称")}
  if(sorting)SortSheet(sorts[library.tab],{value->when(library.tab){0->sortSongs=value;1->sortPlaylists=value;2->sortArtists=value;else->sortAlbums=value}}, {sorting=false},
    labels=if(library.tab==0)listOf("按默认方式排序","按歌名 A–Z 排序","按歌手名排序") else listOf("按收藏时间（最新优先）","按名称 A–Z 排序","按收藏时间（最早优先）"))
}





