package com.mediaspace.prototype

import androidx.compose.foundation.*
import androidx.compose.animation.*
import androidx.compose.animation.ExperimentalSharedTransitionApi
import androidx.compose.animation.core.tween
import androidx.compose.animation.core.snap
import androidx.compose.ui.layout.LookaheadScope
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.rememberTextMeasurer
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.em
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import kotlinx.coroutines.launch

/** All pages share the global UI playback state; there is no second player/service. */
@OptIn(ExperimentalMaterial3Api::class,ExperimentalSharedTransitionApi::class)
@Composable internal fun OnlineContent(
  route:OnlineRoute,current:Int,playing:Boolean,likes:Set<Int>,progress:Float,onSeek:(Float)->Unit,
  onPlay:(Int,List<Int>)->Unit,onToggle:()->Unit,onPrevious:()->Unit,onNext:()->Unit,onLike:(Int)->Unit,
  onOpen:(OnlineRoute)->Unit,onBack:()->Unit,
  coverQueue:List<Int>,coverDirection:Int,coverSession:Int,batchSession:BatchSession,rewinding:Boolean,
) {
  val library=LocalFavoriteLibrary.current
  val connected=LocalConnectedOnline.current
  val requestScope=rememberCoroutineScope()
  val context=androidx.compose.ui.platform.LocalContext.current
  val p=route.platform
  var artistTab by rememberSaveable{mutableIntStateOf(0)}
  var artistTabEntry by remember{mutableIntStateOf(0)}
  var sort by rememberSaveable{mutableIntStateOf(0)}
  var batch by batchSession.enabled
  var selected by batchSession.selected
  var sorting by remember{mutableStateOf(false)}
  var playlistIds by remember{mutableStateOf(setOf<Int>())}
  var batchAction by remember{mutableStateOf<String?>(null)}
  var pickingSongs by remember{mutableStateOf(false)}
  androidx.activity.compose.BackHandler(batch){batch=false;selected=emptySet()}
  val word=when(route.key){"playlist","userlist"->"PLAYLIST";"artist"->"ARTIST";"album"->"ALBUM";else->route.feature?.word?:"TRACKS"}
  val trackIds=connected?.trackIds(route)?:if(route.key in listOf("playlist","userlist"))library.tracks(route) else if(p<0)LocalTransfers.current.localIds.toList() else onlineTrackIds
  val onlineGroup=LocalOnlineCollections.current.get(p)
  val hidden=if(route.key=="daily")onlineGroup.hidden.value else emptySet()
  val activeIds=(if(route.key=="liked")trackIds.filter{it in likes} else trackIds).filter{it !in hidden&&it !in (batchSession.removed[route.name]?:emptySet())}
  val rowPresentation=rememberFavoriteRows(activeIds,route.name,retainRemovals=!batch)
  val rows=rowPresentation.ids.filter{it !in (batchSession.removed[route.name]?:emptySet())}.let{ids->when(sort){1->ids.sortedBy{demo[it].name};2->ids.sortedBy{demo[it].artist};else->ids}}
  val playableRows=rows.filter{it in activeIds}
  SideEffect{batchSession.visible=playableRows.filter{it !in (batchSession.collapsing[route.name]?:emptySet())};selected=selected.intersect(batchSession.visible.toSet())}
  val subtitle=if(connected!=null)connected.entity(route)?.name?:"${activeIds.size} TRACKS" else when(route.key){
    "playlist","userlist"->library.entities.firstOrNull{it.id==library.idFor(route)}?.name?:"歌单"
    "artist"->if(artistTab==0)"${trackIds.size} TRACKS" else "${if(trackIds.isEmpty())0 else 1} ALBUM"
    "album"->"${trackIds.size} TRACKS";"artists"->"${if(library.contains(OnlineRoute(p,"artist")))1 else 0} ARTISTS";"albums"->"${if(library.contains(OnlineRoute(p,"album")))1 else 0} ALBUMS";"releases"->"1 ALBUM"
    "saved"->"${library.saved.count{favoriteEntities.any{entity->entity.id==it&&entity.tab==1&&entity.route.platform==p}}} PLAYLISTS";"lists","recommended","explore"->"6 PLAYLISTS"
    "fm"->"PERSONAL FM";"heartbeat"->"HEARTBEAT MIX";else->"${activeIds.size} TRACKS"
  }
  Column(Modifier.fillMaxSize()) {
    Row(Modifier.fillMaxWidth().padding(top=8.dp,start=16.dp,end=16.dp).height(40.dp),verticalAlignment=Alignment.CenterVertically){
      MusicAction(R.drawable.ms_back,"返回",Modifier.height(40.dp),visual=20.dp){if(batch){batch=false;selected=emptySet()}else onBack()};Spacer(Modifier.weight(1f))
      if(route.kind!="radio")MusicAction(R.drawable.ms_add,if(route.key in listOf("playlist","userlist"))"向当前歌单添加歌曲" else "选择歌曲加入歌单",Modifier.height(40.dp),visual=18.dp,enabled=(!batch||selected.isNotEmpty())&&(route.key!="artist"||artistTab==0)){if(batch){playlistIds=selected;batchAction="add"}else{playlistIds=emptySet();pickingSongs=true}}
      library.idFor(route)?.let{id->FavoriteButton(id in library.saved,"collection:$id",Modifier.height(40.dp)){library.toggle(id)}}
    }
    Column(Modifier.weight(1f).fillMaxWidth().verticalScroll(rememberScrollState())) {
      OnlineHeading(word,subtitle)
      when(route.kind) {
        "collection"->Column(Modifier.padding(horizontal=24.dp)) {
          MusicRule()
          if(connected!=null)connected.page(route).entities.mapNotNull{connected.snapshot.entities[it]}.forEachIndexed{index,item->EntityRow(item.name,item.subtitle,R.drawable.ms_cover_empty,entranceIndex=index,smallCaption=true,artwork=item.artwork){onOpen(connected.route(item))}}
          else if(route.key=="artists"){if(library.contains(OnlineRoute(p,"artist")))EntityRow("周杰伦","10 首歌曲",R.drawable.ms_artist_photo){onOpen(OnlineRoute(p,"artist"))}}
          else if(route.key in listOf("albums","releases")){if(route.key=="releases"||library.contains(OnlineRoute(p,"album")))EntityRow("周杰伦精选","周杰伦 / 10 首歌曲",R.drawable.ms_cover_sea){onOpen(OnlineRoute(p,"album"))}}
          else playlistDemos.forEachIndexed{index,item->
            if(route.key!="saved"||library.contains(OnlineRoute(p,"playlist",index)))
            EntityRow(item.name,"${library.tracks(OnlineRoute(p,"playlist",index)).size} 首 ${if(route.key=="explore")"/" else "·"} ${if(route.key in listOf("recommended","explore"))"编辑精选" else if(p==1)"午后" else "林间"}",item.cover,entranceIndex=index,smallCaption=true){onOpen(OnlineRoute(p,"playlist",index))}
          }
        }
        "detail"->Column(Modifier.padding(horizontal=24.dp),verticalArrangement=Arrangement.spacedBy(16.dp)) {
          DetailHero(route,subtitle,artistTab){onOpen(OnlineRoute(p,"artist"))}
          if(route.key=="artist") {
            SearchResultTabs(artistTab,labels=listOf("歌曲","专辑"),modifier=Modifier,height=44.dp){if(artistTab!=it){batch=false;selected=emptySet();sorting=false;artistTabEntry++;artistTab=it}}
          } else MusicLabel("曲目",size=16,line=24)
          if(route.key!="artist"||artistTab==0)Row(Modifier.fillMaxWidth().height(48.dp),verticalAlignment=Alignment.CenterVertically) {
            Row(Modifier.weight(1f).fillMaxHeight().quietClick{if(!batch&&playableRows.isNotEmpty())onPlay(playableRows.first(),playableRows)},verticalAlignment=Alignment.CenterVertically) {
              Box(Modifier.size(32.dp).background(MusicVisual.ink,RoundedCornerShape(16.dp)),contentAlignment=Alignment.Center){MusicAsset(R.drawable.ms_play_all,Modifier.size(18.dp))}
              Spacer(Modifier.width(16.dp));MusicLabel(if(batch)"已选 "+selected.size+" 首" else "全部播放 ("+playableRows.size+")",size=14,line=24,weight=500)
            }
            if(route.key=="daily"&&hidden.isNotEmpty())MusicAction(R.drawable.ms_account_refresh,"恢复隐藏的推荐",visual=18.dp,enabled=!batch){onlineGroup.hidden.value=emptySet()}
            SortAction(sort,sorting,visual=18.dp){sorting=true};BatchAction(batch,visual=18.dp){batch=!batch;selected=emptySet()}
          }
          AnimatedContent(targetState=(if(route.key=="artist")artistTab else 0) to artistTabEntry,modifier=Modifier.fillMaxWidth(),
            transitionSpec={
              val direction=if(targetState.first>initialState.first)AnimatedContentTransitionScope.SlideDirection.Left else AnimatedContentTransitionScope.SlideDirection.Right
              (slideIntoContainer(direction,tween(200))+fadeIn(tween(160)) togetherWith
                slideOutOfContainer(direction,tween(200))+fadeOut(tween(160)))
                .using(SizeTransform(clip=true){_,_->tween(200)})
            },label="artist songs albums") { shownScene ->
            val shownTab=shownScene.first
            CompositionLocalProvider(LocalMusicEntranceSeen provides remember{mutableSetOf<String>()}) {
            Column { MusicRule()
            if(route.key=="artist"&&shownTab==1){if(connected!=null)connected.snapshot.entities.values.filter{it.platform==p&&it.kind=="album"&&connected.entity(route)?.name?.let{artist->artist.isNotBlank()&&it.subtitle.contains(artist)}==true}.forEach{entity->EntityRow(entity.name,entity.subtitle,R.drawable.ms_cover_empty,artwork=entity.artwork){onOpen(connected.route(entity))}} else if(trackIds.isNotEmpty())EntityRow("周杰伦精选","周杰伦",R.drawable.ms_cover_sea){if(shownTab==artistTab)onOpen(OnlineRoute(p,"album"))}}
            else Column(Modifier.then(if(rows.isNotEmpty())Modifier.musicListEntrance()else Modifier)){
              rows.forEachIndexed{index,id->key(id){
                val active = route.key != "artist" || shownTab == artistTab
                OnlineSongRow(demo[id],id in likes,animateEntry=false,entranceIndex=index,number=if(route.key=="album")index+1 else null,
                  batch=batch,checked=id in selected,onCheck={if(active)selected=if(id in selected)selected-id else selected+id},
                  onStartSelection=if(active&&!batch&&id in playableRows){{batch=true;selected=setOf(id)}} else null,
                  onPlay={if(active&&id in playableRows)onPlay(id,playableRows)},onLike={if(active)onLike(id)})
              }}
            }
            }
            }
          }
        }

        "radio"->Column(Modifier.padding(horizontal=24.dp)) {
          Spacer(Modifier.height(8.dp));MusicEyebrow("02 / NOW PLAYING");Spacer(Modifier.height(16.dp))
          Player(demo[current],playing,current in likes,progress,onSeek,onToggle,onPrevious,onNext,{onLike(current)},coverQueue,coverDirection,coverSession,rewinding)
          Spacer(Modifier.height(24.dp));MusicEyebrow("03 / UP NEXT");Spacer(Modifier.height(12.dp))
          MusicRule()
          onlineTrackIds.filter{it!=current}.take(2).forEach{id->OnlineSongRow(demo[id],id in likes,onPlay={onPlay(id,onlineTrackIds)},onLike={onLike(id)})}
        }
        else->Column(Modifier.padding(horizontal=24.dp)) {
          Row(Modifier.fillMaxWidth().height(48.dp),verticalAlignment=Alignment.CenterVertically) {
            Row(Modifier.weight(1f).height(48.dp).quietClick{if(!batch&&playableRows.isNotEmpty())onPlay(playableRows.first(),playableRows)},verticalAlignment=Alignment.CenterVertically){
              Box(Modifier.size(32.dp).background(MusicVisual.ink,RoundedCornerShape(16.dp)),contentAlignment=Alignment.Center){MusicAsset(R.drawable.ms_play_all,Modifier.size(18.dp))}
              Spacer(Modifier.width(16.dp));MusicLabel(if(batch)"已选 ${selected.size} 首" else "全部播放 (${activeIds.size})",size=14,line=24,weight=500)
            }
            if(route.key=="daily"&&hidden.isNotEmpty())MusicAction(R.drawable.ms_account_refresh,"恢复隐藏的推荐",visual=18.dp,enabled=!batch){onlineGroup.hidden.value=emptySet()}
            SortAction(sort,sorting,visual=18.dp){sorting=true};BatchAction(batch,visual=18.dp){batch=!batch;selected=emptySet()}
          }
          MusicRule()
          if(rows.isEmpty())Box(Modifier.fillMaxWidth().height(96.dp),contentAlignment=Alignment.Center){MusicLabel("暂无歌曲",color=MusicVisual.secondary)}
          LookaheadScope {
            val reorderScope=this
            val collapsing=batch||rowPresentation.collapsing.isNotEmpty()||!batchSession.collapsing[route.name].isNullOrEmpty()
            Column(Modifier.then(if(rows.isNotEmpty())Modifier.musicListEntrance()else Modifier)) {
          rows.forEachIndexed{rowIndex,id->key(id) {
            FavoriteCollapsingRow(id in rowPresentation.collapsing||id in (batchSession.collapsing[route.name]?:emptySet()),showDivider=false,
              modifier=Modifier.animateBounds(reorderScope,boundsTransform={_,_->if(collapsing)snap() else tween(260)})) {
              OnlineSongRow(demo[id],id in likes,showDivider=false,animateEntry=false,entranceIndex=rowIndex,batch=batch,checked=id in selected,
                onCheck={selected=if(id in selected)selected-id else selected+id},
                onStartSelection=if(!batch&&id in playableRows){{batch=true;selected=setOf(id)}} else null,
                onPlay={if(id in playableRows)onPlay(id,playableRows)},onLike={onLike(id)})
            }
          }}
            }
          }
        }
      }
      if(connected!=null){val state=connected.page(route)
        if(state.loading)MusicLabel("加载中…",Modifier.padding(horizontal=24.dp),color=MusicVisual.secondary)
        else if(state.error!=null)QuietTextButton({requestScope.launch{connected.backend.load(p,if(route.key=="recommended")"recommend" else if(route.key=="userlist")"playlist" else route.key,connected.entity(route)?.id.orEmpty())}}){MusicLabel("加载失败，点击重试",size=13,line=20,color=MusicVisual.secondary)}
        else if(state.more)QuietTextButton({requestScope.launch{connected.backend.load(p,if(route.key=="recommended")"recommend" else if(route.key=="userlist")"playlist" else route.key,connected.entity(route)?.id.orEmpty(),true)}}){MusicLabel("加载更多",size=13,line=20,color=MusicVisual.secondary)}
      }
      Spacer(Modifier.height(if(route.kind=="detail")24.dp else 32.dp))
    }
  }
  if(sorting)SortSheet(sort,{sort=it},{sorting=false})
  if(pickingSongs)ModalBottomSheet(onDismissRequest={pickingSongs=false},sheetState=rememberModalBottomSheetState(skipPartiallyExpanded=true),containerColor=Color.White) {
    val addingHere=route.key in listOf("playlist","userlist")
    val choices=if(connected!=null)library.localTracks() else if(addingHere)(if(p<0)LocalTransfers.current.localIds.toList() else onlineTrackIds) else trackIds
    Column(Modifier.fillMaxWidth().padding(horizontal=24.dp)) {
      MusicLabel("选择歌曲",size=18,line=28)
      Column(Modifier.fillMaxWidth().heightIn(max=350.dp).verticalScroll(rememberScrollState())) {
        choices.forEach{id->Row(Modifier.fillMaxWidth().height(48.dp).quietClick{playlistIds=if(id in playlistIds)playlistIds-id else playlistIds+id},verticalAlignment=Alignment.CenterVertically){
          Column(Modifier.weight(1f)){MusicTrackTitle(demo[id].name);MusicTrackArtist(demo[id].artist)}
          BatchCheckboxGlyph(id in playlistIds,Modifier.size(22.dp))
        }}
      }
      Row(Modifier.fillMaxWidth().height(64.dp),verticalAlignment=Alignment.CenterVertically) {
        QuietTextButton({pickingSongs=false}){MusicLabel("取消")}
        Spacer(Modifier.weight(1f))
        SheetActionButton(if(addingHere)"添加到当前歌单" else "选择歌单",Modifier.width(168.dp),enabled=playlistIds.isNotEmpty()) {
          if(addingHere){val count=playlistIds.count{it !in library.tracks(route)};library.addToPlaylist(route,playlistIds);android.widget.Toast.makeText(context,if(count>0)"已添加 "+count+" 首" else "所选歌曲已在歌单中",android.widget.Toast.LENGTH_SHORT).show()}
          else batchAction="add"
          pickingSongs=false
        }
      }
    }
  }
  if(batchAction!=null)ModalBottomSheet(onDismissRequest={batchAction=null},sheetState=rememberModalBottomSheetState(skipPartiallyExpanded=true),containerColor=Color.White){
    Column(Modifier.heightIn(max=480.dp).verticalScroll(rememberScrollState()).padding(start=24.dp,end=24.dp,bottom=24.dp)) {
      MusicLabel(if(playlistIds.size==1)"添加《"+demo[playlistIds.first()].name+"》" else "添加到歌单",size=18,line=28)
      (favoriteEntities.filter{it.tab==1&&it.route.platform==p}+library.owned.filter{it.route.platform==p}).forEach{target->
        EntityRow(target.name,library.tracks(target.route).size.toString()+" 首歌曲",target.cover,smallCaption=true){
          val count=playlistIds.count{it !in library.tracks(target.route)}
          library.addToPlaylist(target.route,playlistIds)
          if(connected==null)android.widget.Toast.makeText(context,if(count>0)"已添加 "+count+" 首" else "所选歌曲已在歌单中",android.widget.Toast.LENGTH_SHORT).show()
          batchAction=null;batch=false;selected=emptySet()
        }
      }
    }
  }
}

@Composable private fun EntityRow(name:String,caption:String,cover:Int,entranceIndex:Int=0,smallCaption:Boolean=false,artwork:String?=null,onClick:()->Unit) {
  Column(Modifier.musicEntrance(entranceIndex)){Row(Modifier.fillMaxWidth().height(59.dp).quietClick(onClick),verticalAlignment=Alignment.CenterVertically){
    MusicCover(cover,Modifier.size(36.dp),artwork=artwork);Spacer(Modifier.width(16.dp));Column(Modifier.weight(1f)){MusicTrackTitle(name);if(smallCaption)MusicLabel(caption,size=11,line=16,color=MusicVisual.secondary) else MusicTrackArtist(caption)}
    Spacer(Modifier.width(16.dp));MusicAsset(R.drawable.ms_chevron_black,Modifier.size(20.dp))
  };MusicRule()}
}
@Composable private fun OnlineSongRow(song:Song,liked:Boolean,number:Int?=null,showDivider:Boolean=true,entranceIndex:Int=0,animateEntry:Boolean=true,batch:Boolean=false,checked:Boolean=false,onCheck:()->Unit={},onStartSelection:(()->Unit)?=null,onPlay:()->Unit,onLike:()->Unit) {
  Column(if(animateEntry)Modifier.musicEntrance(entranceIndex)else Modifier){Row(Modifier.fillMaxWidth().height(47.dp),verticalAlignment=Alignment.CenterVertically){
    Row(Modifier.weight(1f).fillMaxHeight().musicTrackClick(onStartSelection){if(batch)onCheck() else onPlay()},verticalAlignment=Alignment.CenterVertically){
      if(number!=null)Box(Modifier.width(24.dp),contentAlignment=Alignment.CenterStart){MusicLabel(number.toString().padStart(2,'0'),color=MusicVisual.secondary,editorial=true)}
      else MusicCover(song.cover,Modifier.size(36.dp),artwork=song.artwork)
      Spacer(Modifier.width(16.dp));Column(Modifier.weight(1f)){MusicTrackTitle(song.name);MusicTrackArtist(song.artist)}
    }
    BatchRowControls(batch,checked,liked,song.name,onLike,onCheck)
  };if(showDivider)Spacer(Modifier.height(1.dp))}
}
@Composable private fun DetailHero(route:OnlineRoute,subtitle:String,tab:Int,onArtist:()->Unit) {
  val connected=LocalConnectedOnline.current
  val actual=connected?.entity(route)
  BoxWithConstraints(Modifier.fillMaxWidth()) {
    val artist=route.key=="artist"
    val cover=(if(artist)144.dp else 176.dp).coerceAtMost((maxWidth-24.dp)*0.5f)
    Row(horizontalArrangement=Arrangement.spacedBy(24.dp),verticalAlignment=Alignment.Top){
      MusicAsset(if(connected!=null)R.drawable.ms_cover_empty else if(artist)R.drawable.ms_artist_hero else R.drawable.ms_album_hero,Modifier.size(cover),artwork=actual?.artwork)
      Column(Modifier.weight(1f),verticalArrangement=Arrangement.spacedBy(8.dp)) {
        MusicLabel(actual?.name?:if(connected!=null)"" else if(artist)"周杰伦" else "周杰伦精选",size=18,line=28,maxLines=2)
        if(!artist)MusicTrackArtist(if(connected!=null)actual?.subtitle.orEmpty() else "周杰伦",Modifier.quietClick(onArtist))
        MusicLabel(subtitle,size=9,line=16,color=MusicVisual.subtitle,spacing=1.sp,editorial=true)
        MusicLabel(if(route.platform<0)"本地" else platformNames[route.platform],size=12,line=16,color=MusicVisual.secondary)
      }
    }
  }
}

@Composable private fun OnlineHeading(word:String,subtitle:String) {
  val measurer=rememberTextMeasurer()
  val density=LocalDensity.current
  val measured=measurer.measure(word,TextStyle(fontFamily=MusicVisual.latin,fontWeight=FontWeight(850),fontSize=64.sp,letterSpacing=(-0.06).em),softWrap=false).size.width
  BoxWithConstraints(Modifier.fillMaxWidth()) {
    val available=with(density){(maxWidth-64.dp).toPx()}
    MusicPageHeading(word,subtitle,(64f*(available/measured.coerceAtLeast(1)).coerceAtMost(1f)).toInt().coerceAtLeast(36))
  }
}








