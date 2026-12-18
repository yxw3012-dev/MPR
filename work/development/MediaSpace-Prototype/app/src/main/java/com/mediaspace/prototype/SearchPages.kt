package com.mediaspace.prototype

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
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

@Composable private fun ConnectedSearchResults(query:String,type:Int,platform:String,modifier:Modifier,binding:ConnectedOnlineBinding,onQuery:(String)->Unit) {
  val scope=rememberCoroutineScope()
  if(query.isBlank()){RecentSearchHistory(binding.snapshot.searchHistory,onQuery,binding.backend::clearSearchHistory,modifier);return}
  val page=binding.snapshot.pages["search"]?:OnlinePageData()
  val tracks=page.tracks.mapNotNull{binding.snapshot.tracks[it]}.filter{(it.kind=="mv")== (type==3)}
  val entities=page.entities.mapNotNull{binding.snapshot.entities[it]}.filter{it.kind==if(type==1)"artist" else "album"}
  LazyColumn(modifier.fillMaxWidth(),contentPadding=PaddingValues(start=24.dp,end=24.dp,bottom=16.dp)) {
    if(type==0||type==3)itemsIndexed(tracks,key={_,track->track.id}){index,track->
      Row(Modifier.fillMaxWidth().height(48.dp).musicEntrance(index),verticalAlignment=Alignment.CenterVertically) {
        Row(Modifier.weight(1f).quietClick{binding.handle(track.id)?.let{binding.onSearchChoose?.invoke(it)}},verticalAlignment=Alignment.CenterVertically) {
          MusicCover(R.drawable.ms_cover_empty,Modifier.size(36.dp),artwork=track.artwork);Spacer(Modifier.width(16.dp))
          Column(Modifier.weight(1f)){MusicTrackTitle(track.title);MusicTrackArtist(track.artist+" · "+platformNames[track.platform]+if(type==3)" · "+musicTime(track.durationMs/1000)else "")}
        }
        FavoriteButton(track.id in binding.snapshot.favorites,track.id,visualScale=.8f){binding.backend.favorite(track.id)}
      }
    } else itemsIndexed(entities,key={_,entity->entity.id}){index,entity->
      Row(Modifier.fillMaxWidth().height(59.dp).musicEntrance(index).quietClick{binding.onSearchEntity?.invoke(entity)},verticalAlignment=Alignment.CenterVertically){
        if(type==1)MusicAsset(R.drawable.ms_cover_empty,Modifier.size(36.dp),artwork=entity.artwork) else MusicCover(R.drawable.ms_cover_empty,Modifier.size(36.dp),artwork=entity.artwork);Spacer(Modifier.width(16.dp))
        Column(Modifier.weight(1f)){MusicTrackTitle(entity.name);MusicTrackArtist(platformNames[entity.platform])};MusicAsset(R.drawable.ms_chevron_black,Modifier.size(20.dp))
      }
    }
    if(page.loading)item{MusicLabel("加载中…",Modifier.padding(top=24.dp),color=MusicVisual.secondary)}
    else if(page.error!=null)item{QuietTextButton({scope.launch{binding.backend.search(query,platformNames.indexOf(platform),tracks.isNotEmpty(),if(type==3)"mv"else"song")}}){MusicLabel("加载失败，点击重试",size=13,line=20,color=MusicVisual.secondary)}}
    else if(((type==0||type==3)&&tracks.isEmpty())||(type in 1..2&&entities.isEmpty()))item{MusicLabel("暂无相关内容",Modifier.padding(top=24.dp),color=MusicVisual.secondary)}
    if(page.more&&!page.loading)item{Box(Modifier.fillMaxWidth().height(48.dp).quietClick{scope.launch{binding.backend.search(query,platformNames.indexOf(platform),true,if(type==3)"mv"else"song")}},contentAlignment=Alignment.Center){MusicLabel("加载更多",size=13,line=20,color=MusicVisual.secondary)}}
  }
}
