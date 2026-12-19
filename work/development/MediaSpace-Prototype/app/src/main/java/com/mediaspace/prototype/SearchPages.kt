package com.mediaspace.prototype

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListScope
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.ui.input.pointer.PointerEventPass
import androidx.compose.ui.input.pointer.pointerInput
import kotlinx.coroutines.flow.first
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.GenericShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.PathOperation
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.launch

private val searchChoices=listOf(
  "全部平台" to R.drawable.ms_grid,
  "网易云音乐" to R.drawable.ms_wy,
  "QQ 音乐" to R.drawable.ms_qq,
  "酷狗音乐" to R.drawable.ms_kg,
  "哔哩哔哩" to R.drawable.ms_bili,
)
internal fun visibleSearchPlatform(platform:String):String =
  platform.takeIf { name -> searchChoices.any { it.first == name } } ?: searchChoices.first().first

@OptIn(ExperimentalMaterial3Api::class)
@Composable internal fun SearchPlatformSheet(selected:String,onDismiss:()->Unit,onChoose:(String)->Unit) {
  val state=rememberModalBottomSheetState(skipPartiallyExpanded=true)
  val close=rememberSheetDismissMotion(state,onDismiss)
  ModalBottomSheet(onDismissRequest=onDismiss,sheetState=state,containerColor=Color.White,shape=RoundedCornerShape(topStart=24.dp,topEnd=24.dp),
    dragHandle={Box(Modifier.fillMaxWidth().height(24.dp),contentAlignment=Alignment.Center){Box(Modifier.width(32.dp).height(4.dp).background(MusicVisual.divider,RoundedCornerShape(2.dp)))}}) {
    Column(Modifier.fillMaxWidth().padding(horizontal=24.dp)) {
      Box(Modifier.fillMaxWidth().height(56.dp),contentAlignment=Alignment.CenterStart) { MusicLabel("搜索平台",size=20,line=28,weight=700) }
      searchChoices.forEach { (label,logo) ->
        Row(Modifier.fillMaxWidth().height(48.dp).quietClick { onChoose(label);close() },verticalAlignment=Alignment.CenterVertically) {
          MusicAsset(logo,Modifier.size(24.dp));Spacer(Modifier.width(16.dp));MusicLabel(label,Modifier.weight(1f),size=16,line=24)
          Box(Modifier.size(20.dp).border(0.7.dp,MusicVisual.secondary,RoundedCornerShape(10.dp)),contentAlignment=Alignment.Center) {
            if(label==selected) Box(Modifier.size(10.dp).background(MusicVisual.ink,RoundedCornerShape(5.dp)))
          }
        }
      }
    }
  }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable internal fun SearchResultsBody(query:String,type:Int,online:Boolean,platform:String,modifier:Modifier,likedTitles:Set<String>,onLike:(String)->Unit,onQuery:(String)->Unit,
  recentSearches:List<String>,onClearRecent:()->Unit,onChoose:(String,String)->Unit) {
  val connected=LocalConnectedOnline.current
  if(online&&connected!=null){ConnectedSearchResults(query,type,platform,modifier,connected,onQuery);return}
  if(query.isBlank()) RecentSearchHistory(recentSearches,onQuery,onClearRecent,modifier) else {
    val records=searchRecords(query,type,online,platform,LocalTransfers.current.localIds.toList())
    val titles=records.map{it.title};val origins=records.map{it.origin}
    var limit by remember(query,type,online,platform){mutableIntStateOf(12)}
    val indexes=records.indices.take(limit)
    LazyColumn(modifier.fillMaxWidth(),contentPadding=PaddingValues(start=24.dp,end=24.dp,top=0.dp,bottom=16.dp)) {
      itemsIndexed(indexes, key={_,index->"$type:$index"}) { rowIndex,index ->
        Row(Modifier.fillMaxWidth().height(if(type==0)48.dp else 59.dp).musicEntrance(rowIndex),verticalAlignment=Alignment.CenterVertically) {
          Row(Modifier.weight(1f).quietClick { onChoose(titles[index],origins[index]) },verticalAlignment=Alignment.CenterVertically) {
            if(type==1)MusicAsset(R.drawable.ms_artist_photo,Modifier.size(36.dp)) else MusicCover(R.drawable.ms_cover_sea,Modifier.size(36.dp));Spacer(Modifier.width(16.dp))
            Column(Modifier.weight(1f)) {
              MusicTrackTitle(titles[index])
              MusicTrackArtist(if(!online) "周杰伦" else if(type==1) origins[index] else "周杰伦 · ${origins[index]}")
            }
          }
          if(type==0) {val id=demo.indexOfFirst{it.name==titles[index]};val state=LocalOnlineCollections.current.get(platformNames.indexOf(origins[index]));FavoriteButton(if(online)id in state.songs.value else titles[index] in likedTitles,titles[index],visualScale=.8f) {if(online)state.songs.value=if(id in state.songs.value)state.songs.value-id else state.songs.value+id else onLike(titles[index])}}
          else MusicAsset(R.drawable.ms_chevron_black,Modifier.size(20.dp))
        }

      }
      if(records.size>limit) item { Box(Modifier.fillMaxWidth().height(48.dp).quietClick { limit+=12 },contentAlignment=Alignment.Center) { MusicLabel("加载更多",size=13,line=20,color=MusicVisual.secondary) } }
      if(indexes.isEmpty()) item { MusicLabel("暂无相关内容",Modifier.padding(top=24.dp),color=MusicVisual.secondary) }
    }
  }
}

internal fun searchContentType(tab:Int)=when(tab){1->"artist";2->"album";3->"mv";else->"song"}

// Only ordinary search content has the 24 dp gutter. The OriginalCard already owns its 16 dp inset.
private val ConnectedSearchRowInset = 24.dp
private fun Modifier.connectedSearchRowWidth() = fillMaxWidth().padding(horizontal=ConnectedSearchRowInset)
private fun LazyListScope.connectedSearchInsetItem(key:Any?=null,content:@Composable ()->Unit) {
  item(key=key){Box(Modifier.connectedSearchRowWidth()){content()}}
}

// The bundled QQ artwork is opaque. Its 96px source includes a white app tile;
// follow the yellow disc and the note tip without recoloring or redrawing the logo.
private val QqOriginalBadgeShape=GenericShape { size,_ ->
  fun x(px:Float)=size.width*px/96f
  fun y(px:Float)=size.height*px/96f
  val disc=Path().apply { addOval(Rect(x(10f),y(10.7f),x(86f),y(86f))) }
  val tip=Path().apply {
    moveTo(x(57f),y(15f))
    quadraticTo(x(64.8f),y(13f),x(69.2f),y(10f))
    quadraticTo(x(69.9f),y(14.6f),x(70.3f),y(17.9f))
    lineTo(x(65.3f),y(20.1f))
    close()
  }
  addPath(Path.combine(PathOperation.Union,disc,tip))
}

@Composable private fun OriginalSourceBadge(platform:Int,modifier:Modifier) {
  val asset=when(platform){0->R.drawable.ms_wy;1->R.drawable.ms_qq;2->R.drawable.ms_kg;else->return}
  val qq=platform==1
  MusicAsset(asset,modifier.graphicsLayer {
    shape=if(qq)QqOriginalBadgeShape else CircleShape
    clip=true
    // The cropped artwork occupies about four fifths of the QQ bitmap.
    if(qq){scaleX=1.18f;scaleY=1.18f}
  })
}

@Composable private fun ConnectedSearchResults(query:String,type:Int,platform:String,modifier:Modifier,binding:ConnectedOnlineBinding,onQuery:(String)->Unit) {
  val scope=rememberCoroutineScope()
  val snapshot=binding.snapshot
  if(query.isBlank()){RecentSearchHistory(snapshot.searchHistory,onQuery,binding.backend::clearSearchHistory,modifier);return}
  val key=OnlineSearchRequest(query.trim().take(200),platformNames.indexOf(platform),searchContentType(type))
  // A changing query can recompose before the debounced backend starts. Never display the previous query.
  val current=snapshot.searchRequest==key
  val page=if(current)snapshot.pages["search"]?:OnlinePageData(loading=true) else OnlinePageData(loading=true)
  val candidate=snapshot.original?.takeIf{current && it.admittedFor(key,page)}
  val listState=rememberLazyListState()
  var pointerDown by remember{mutableStateOf(false)}
  var displayed by remember(key,candidate?.epoch){mutableStateOf(false)}
  LaunchedEffect(key,candidate?.epoch){if(candidate!=null){
    withFrameNanos{};withFrameNanos{}
    // A late original must never move a target under a finger or in the middle of a fling.
    snapshotFlow{!pointerDown&&!listState.isScrollInProgress}.first{it};displayed=true
  }}
  val card=candidate?.takeIf{displayed}
  var chosen by remember(candidate?.epoch,key){mutableStateOf<String?>(null)}
  val ids=remember(candidate){candidate?.selectableIds.orEmpty().toSet()}
  val selected=card?.selected(chosen,snapshot.tracks)
  val queue=remember(card,selected,page.tracks){if(card!=null&&selected!=null)card.playbackQueue(selected,page.tracks) else page.tracks}
  val rows=page.tracks
  val entities=if(type==1||type==2)page.entities else emptyList()
  val originalNotice=snapshot.originalNotice?.takeIf{current && candidate==null && it.appliesTo(key,page)}
  LazyColumn(modifier.fillMaxWidth().pointerInput(key){
    try{awaitPointerEventScope{while(true)pointerDown=awaitPointerEvent(PointerEventPass.Initial).changes.any{it.pressed}}}
    finally{pointerDown=false}
  },state=listState,contentPadding=PaddingValues(bottom=16.dp)) {
    if(type==0)item(key="original:header",contentType="original"){
      // A zero-height lazy item stops being the top anchor before a late card arrives.
      Box(Modifier.fillMaxWidth().heightIn(min=1.dp)){
        androidx.compose.animation.AnimatedVisibility(visible=card!=null,enter=androidx.compose.animation.expandVertically(expandFrom=Alignment.Top)+androidx.compose.animation.fadeIn(),exit=androidx.compose.animation.ExitTransition.None){
          if(card!=null)binding.backend.SearchOriginalCard(card,chosen,{id->if(id in ids)chosen=id},
            {id->if(card.canPlay(id))binding.onSearchChoose?.invoke(id,if(id==selected)queue else card.playbackQueue(id,rows))},
            binding.backend::favorite,snapshot.favorites){p,m->
            OriginalSourceBadge(p,m)
          }
        }
      }
    }
    if(type==0||type==3)itemsIndexed(rows,key={_,id->id},contentType={_,_->"track"}){_,id->
      val track=snapshot.tracks[id]?:return@itemsIndexed
      if((track.kind=="mv")!=(type==3))return@itemsIndexed
      val hidden=card?.hidesRow(id,selected)==true
      val row:@Composable ()->Unit={
        LaunchedEffect(track.id){withFrameNanos{};binding.backend.requestSearchArtwork(track.id)}
        Row(Modifier.fillMaxWidth().height(48.dp),verticalAlignment=Alignment.CenterVertically) {
          Row(Modifier.weight(1f).quietClick{if(!hidden)binding.onSearchChoose?.invoke(id,if(id in queue)queue else rows)},verticalAlignment=Alignment.CenterVertically) {
            MusicCover(R.drawable.ms_cover_empty,Modifier.size(36.dp),artwork=track.artwork);Spacer(Modifier.width(16.dp))
            Column(Modifier.weight(1f)){MusicTrackTitle(track.title);MusicTrackArtist(track.artist+" · "+platformNames[track.platform]+if(type==3)" · "+musicTime(track.durationMs/1000)else "")}
          }
          FavoriteButton(id in snapshot.favorites,id,visualScale=.8f){if(!hidden)binding.backend.favorite(id)}
        }
      }
      if(type==0)FavoriteCollapsingRow(hidden,modifier=Modifier.padding(horizontal=ConnectedSearchRowInset),showDivider=false){row()}
      else Box(Modifier.connectedSearchRowWidth()){row()}
    } else itemsIndexed(entities,key={_,id->id},contentType={_,_->"entity"}){_,id->
      val entity=snapshot.entities[id]?:return@itemsIndexed
      Row(Modifier.connectedSearchRowWidth().height(59.dp).quietClick{binding.onSearchEntity?.invoke(entity)},verticalAlignment=Alignment.CenterVertically){
        if(type==1)MusicAsset(R.drawable.ms_cover_empty,Modifier.size(36.dp),artwork=entity.artwork) else MusicCover(R.drawable.ms_cover_empty,Modifier.size(36.dp),artwork=entity.artwork);Spacer(Modifier.width(16.dp))
        Column(Modifier.weight(1f)){MusicTrackTitle(entity.name);MusicTrackArtist(platformNames[entity.platform])};MusicAsset(R.drawable.ms_chevron_black,Modifier.size(20.dp))
      }
    }
    if(page.loading)connectedSearchInsetItem{MusicLabel("加载中…",Modifier.padding(top=24.dp),color=MusicVisual.secondary)}
    else if(page.error!=null)connectedSearchInsetItem{QuietTextButton({scope.launch{binding.backend.search(query,key.platform,page.completedPages>0,key.type)}}){MusicLabel("加载失败，点击重试",size=13,line=20,color=MusicVisual.secondary)}}
    else if(page.warning!=null)connectedSearchInsetItem(key="ordinary:partial"){
      QuietTextButton({scope.launch{binding.backend.search(query,key.platform,contentType=key.type)}}){
        MusicLabel(if(rows.isEmpty()&&entities.isEmpty())"部分平台未返回结果，点击重试" else "部分平台暂不可用，点击重试",
          size=13,line=20,color=MusicVisual.secondary)
      }
    }
    else if(card==null&&((type==0||type==3)&&rows.isEmpty()||type in 1..2&&entities.isEmpty()))connectedSearchInsetItem{MusicLabel("暂无相关内容",Modifier.padding(top=24.dp),color=MusicVisual.secondary)}
    if(originalNotice!=null)connectedSearchInsetItem(key="original:status") {
      val message=when(originalNotice.reason){
        OnlineOriginalReason.NOT_VERIFIED->"这次没有确认原唱"
        OnlineOriginalReason.NO_AVAILABLE_SOURCE->"已确认原唱：${originalNotice.artist}《${originalNotice.title}》，暂无已核实的播放来源"
        OnlineOriginalReason.TIMED_OUT->"原唱核验超时，可重新搜索"
        OnlineOriginalReason.TEMPORARILY_UNAVAILABLE->"原唱信息暂未查到，可重新搜索"
        OnlineOriginalReason.SOURCE_SCOPE->"当前只搜索这个平台，未跨平台核验原唱"
      }
      MusicLabel(message,Modifier.padding(top=8.dp,bottom=8.dp),size=13,line=20,color=MusicVisual.secondary)
    }
    if(page.more&&!page.loading&&page.error==null)connectedSearchInsetItem{Box(Modifier.fillMaxWidth().height(48.dp).quietClick{scope.launch{binding.backend.search(query,key.platform,true,key.type)}},contentAlignment=Alignment.Center){MusicLabel("加载更多",size=13,line=20,color=MusicVisual.secondary)}}
  }
}
