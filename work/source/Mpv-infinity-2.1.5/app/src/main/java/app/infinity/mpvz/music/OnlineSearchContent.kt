/* SPDX-License-Identifier: AGPL-3.0-or-later */
package app.infinity.mpvz.music

import android.content.Intent
import android.net.Uri
import androidx.compose.foundation.clickable
import androidx.compose.foundation.selection.selectable
import androidx.compose.animation.core.animateDpAsState
import androidx.compose.animation.core.tween
import androidx.compose.foundation.background
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.ui.draw.clip
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.unit.sp
import app.infinity.mpvz.ui.components.SearchEmptyState
import app.infinity.mpvz.ui.components.MusicSearchResultRow
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.ui.input.pointer.PointerEventPass
import androidx.compose.ui.input.pointer.pointerInput
import kotlinx.coroutines.flow.first
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.Alignment
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import app.infinity.mpvz.ui.icons.Icon
import app.infinity.mpvz.ui.icons.Icons
import app.infinity.mpvz.ui.browser.LocalNavigationBarHeight
import app.infinity.mpvz.ui.player.*
import app.infinity.mpvz.presentation.Screen
import app.infinity.mpvz.domain.download.AppDownloadManager
import app.infinity.mpvz.ui.utils.LocalBackStack
import app.infinity.mpvz.ui.utils.popSafely
import kotlinx.serialization.Serializable
import org.koin.core.context.GlobalContext

@Composable fun MusicSearchOptions(vm:OnlineMusicViewModel,onChange:()->Unit){
  val online by vm.online.collectAsState();val platform by vm.platform.collectAsState()
  var menu by remember{mutableStateOf(false)}
  LaunchedEffect(online){if(!online)menu=false}
  Row(Modifier.fillMaxWidth().padding(horizontal=16.dp,vertical=4.dp),horizontalArrangement=Arrangement.spacedBy(12.dp),verticalAlignment=Alignment.CenterVertically){
    BoxWithConstraints(Modifier.weight(1f).height(48.dp).clip(RoundedCornerShape(14.dp)).background(MaterialTheme.colorScheme.surfaceContainerLow)){
      val half=maxWidth/2
      val offset by animateDpAsState(if(online)half else 0.dp,tween(180),label="music_search_scope")
      Box(Modifier.align(Alignment.CenterStart).offset(x=offset+4.dp).width(half-8.dp).height(40.dp)
        .clip(RoundedCornerShape(11.dp)).background(MaterialTheme.colorScheme.surfaceContainerHighest))
      Row(Modifier.fillMaxSize()){
        listOf(false to "本地",true to "在线").forEach{(value,label)->
          Box(Modifier.weight(1f).fillMaxHeight().selectable(selected=online==value,role=Role.Tab,onClick={
            if(online!=value){vm.online.value=value;if(!value)vm.cancelSearch();onChange()}
          }),contentAlignment=Alignment.Center){Text(label,fontSize=14.sp,color=MaterialTheme.colorScheme.onSurface)}
        }
      }
    }
    Box(Modifier.weight(1f)){
      TextButton(enabled=online,onClick={menu=true},modifier=Modifier.fillMaxWidth().heightIn(min=48.dp),
        colors=ButtonDefaults.textButtonColors(contentColor=MaterialTheme.colorScheme.onSurface)){
        Text(musicSearchPlatforms[platform]?:musicSearchPlatforms.getValue("all"),Modifier.weight(1f),maxLines=1,overflow=TextOverflow.Ellipsis,fontSize=14.sp)
        Icon(Icons.RoundedFilled.KeyboardArrowDown,"选择音乐平台",Modifier.size(20.dp))
      }
      DropdownMenu(expanded=online&&menu,onDismissRequest={menu=false}){
        musicSearchPlatforms.forEach{(id,name)->DropdownMenuItem(text={Text(name)},trailingIcon={if(platform==id)Icon(Icons.RoundedFilled.Check,null,Modifier.size(18.dp))},onClick={menu=false;if(vm.platform.value!=id){vm.platform.value=id;onChange()}})}
      }
    }
  }
}
@Composable fun OnlineSearchContent(vm:OnlineMusicViewModel,query:String,onHistory:(String)->Unit){
  DisposableEffect(vm) { onDispose { vm.cancelSearch() } }
  val listState=rememberLazyListState()
  var pointerDown by remember { mutableStateOf(false) }
  val moreError by vm.moreError.collectAsState()
  val songs by vm.results.collectAsState();val loading by vm.loading.collectAsState();val busy by vm.working.collectAsState()
  val more by vm.hasMore.collectAsState();val favorites by vm.favoritePaths.collectAsState();val status by vm.repo.status.collectAsState();val history by vm.repo.history.collectAsState()
  val favoriteAccounts by vm.repo.accounts.collectAsState()
  val actionProgress by vm.actionProgress.collectAsState()
  val pending by vm.searchPending.collectAsState();val error by vm.searchError.collectAsState();val platform by vm.platform.collectAsState()
  val isLoading=loading||pending
  val favoriteSet=remember(favorites){ favorites.toHashSet() }
  val visibleSongs=remember(songs,platform,pending,error,isLoading){
    when {
      pending || (error!=null && !isLoading) -> emptyList()
      platform=="all" -> songs
      else -> songs.filter{it.platform==platform}
    }
  }
  val candidate by vm.originalSearch.ui.collectAsState()
  val active=candidate?.takeIf {
    !pending && error==null && query.trim()==it.query && platform==it.platform &&
      (visibleSongs.isNotEmpty() || !isLoading)
  }
  var ready by remember(query,platform,active?.generation){mutableStateOf(false)}
  LaunchedEffect(active?.generation){
    // Commit the regular rows before promoting an already cached result.
    if(active!=null){
      withFrameNanos { }; withFrameNanos { }
      // Never move a user's target under their finger or during a drag/fling.
      snapshotFlow { !pointerDown && !listState.isScrollInProgress }.first { it }
      ready=true
    }
  }
  val card=remember(active,ready,visibleSongs){active?.takeIf{ready}?.withNativeRows(visibleSongs)}
  val queue=remember(card,visibleSongs){card?.queue(visibleSongs) ?: visibleSongs}
  val bottom=LocalNavigationBarHeight.current
  val parts by vm.biliParts.collectAsState()
  parts?.let{list->AlertDialog(onDismissRequest={vm.biliParts.value=null},title={Text("选择视频分集")},text={LazyColumn{items(list,key={it.key}){part->ListItem(headlineContent={Text(part.title,maxLines=2)},modifier=Modifier.clickable{vm.chooseBiliPart(part)})}}},confirmButton={TextButton(onClick={vm.biliParts.value=null}){Text("取消")}})}
  Column(Modifier.fillMaxSize()){
    Box(Modifier.fillMaxWidth().height(3.dp)){if(isLoading)LinearProgressIndicator(Modifier.fillMaxWidth())}
    if(busy)Row(Modifier.fillMaxWidth().padding(horizontal=16.dp),verticalAlignment=Alignment.CenterVertically){CircularProgressIndicator(Modifier.size(20.dp),strokeWidth=2.dp);Text(actionProgress.ifBlank { "正在处理…" },Modifier.weight(1f).padding(start=12.dp));TextButton(onClick=vm::cancelAction){Text("取消")}}
    if(status.isNotBlank())Text(status,Modifier.fillMaxWidth().padding(horizontal=16.dp,vertical=6.dp),style=MaterialTheme.typography.bodySmall,color=MaterialTheme.colorScheme.onSurfaceVariant,maxLines=3,overflow=TextOverflow.Ellipsis)
    LazyColumn(Modifier.weight(1f).pointerInput(Unit) {
      try { awaitPointerEventScope {
        while(true) pointerDown=awaitPointerEvent(PointerEventPass.Initial).changes.any{it.pressed}
      } } finally { pointerDown=false }
    },state=listState,contentPadding=PaddingValues(bottom=bottom+24.dp)){
      if(query.isBlank()){
        item{Text("搜索在线歌曲",Modifier.padding(16.dp),style=MaterialTheme.typography.titleMedium)}
        if(history.isEmpty())item{Text("输入歌名或歌手，可先搜索，再选择播放、收藏或下载。音源需在音乐设置中导入。",Modifier.padding(16.dp),color=MaterialTheme.colorScheme.onSurfaceVariant)}
        items(history){text->ListItem(headlineContent={Text(text)},modifier=Modifier.clickable{onHistory(text)})}
      }else{
        // Stable zero-height slot keeps the scroll anchor when a late result arrives.
        item(key="mpr-original-header",contentType="original"){
          OriginalEntrance(card!=null){
            if(card!=null) {
              val song=card.current
              OriginalCard(card,vm.favoriteKey(song,favoriteAccounts[song.platform]?.uid) in favoriteSet,!busy&&!pending,
                onPlay={if(card.canPlayCurrent && vm.isCurrentOriginal(card.generation))vm.play(song,queue)},
                onFavorite={if(vm.isCurrentOriginal(card.generation))vm.favorite(song)},
                onChoose={if(vm.isCurrentOriginal(card.generation))vm.originalSearch.choose(card.generation,it)})
            }
          }
        }
        if(!isLoading&&error!=null)item(key="search-error"){Column(Modifier.fillMaxWidth().padding(24.dp)){
          Text("搜索失败",style=MaterialTheme.typography.titleSmall)
          Text(error.orEmpty(),Modifier.padding(top=6.dp),color=MaterialTheme.colorScheme.error,style=MaterialTheme.typography.bodySmall)
          TextButton(onClick={vm.search(query)}){Text("重试")}
        }}
        else if(!isLoading&&visibleSongs.isEmpty()&&active==null)item(key="search-empty"){SearchEmptyState(true)}
        items(visibleSongs,key={it.key},contentType={"song"}){song->
          val hidden=card?.keys?.contains(song.key)==true
          PromotableSong(hidden) {
            OnlineSongRow(song,vm.favoriteKey(song,favoriteAccounts[song.platform]?.uid) in favoriteSet,!busy&&!pending&&!hidden,
              {vm.play(song,if(queue.any{it.key==song.key})queue else visibleSongs)},{vm.favorite(song)},{vm.download(song)},searchStyle=true)
          }
        }
        if(moreError!=null)item(key="search-more-error"){Text("下一页暂时加载失败："+moreError.orEmpty(),
          Modifier.fillMaxWidth().padding(horizontal=16.dp),color=MaterialTheme.colorScheme.error)}
        if(more&&error==null)item{TextButton(enabled=!isLoading,onClick={vm.search(query,true)},modifier=Modifier.fillMaxWidth()){Text(if(isLoading)"加载中…" else if(moreError!=null)"重试下一页" else "加载更多")}}
      }
    }
  }
}
@Composable fun OnlineSongRow(song:OnlineSong,favorite:Boolean,enabled:Boolean,onPlay:()->Unit,onFavorite:()->Unit,onDownload:()->Unit,
  onLongClick:(()->Unit)?=null,isSelected:Boolean=false,selectionMode:Boolean=false,searchStyle:Boolean=false){
  var menu by remember{mutableStateOf(false)}
  @Composable fun SongMenu(){
    Box{IconButton(enabled=enabled,onClick={menu=true},modifier=if(searchStyle)Modifier.size(48.dp)else Modifier){Icon(Icons.RoundedFilled.MoreVert,"歌曲操作",modifier=if(searchStyle)Modifier.size(20.dp)else Modifier)};DropdownMenu(expanded=menu,onDismissRequest={menu=false}){DropdownMenuItem(text={Text("播放")},enabled=enabled,onClick={menu=false;onPlay()});DropdownMenuItem(text={Text("下载")},enabled=enabled,onClick={menu=false;onDownload()})}}
  }
  if(searchStyle){
    // Render text and a fixed-size placeholder before resolving the artwork.
    var showCover by remember(song.key){ mutableStateOf(false) }
    LaunchedEffect(song.key){ withFrameNanos { }; showCover=true }
    Column { Box {
    MusicSearchResultRow(song.title,listOf(song.artist,musicPlatforms[song.platform].orEmpty()).filter{it.isNotBlank()}.joinToString(" · "),
      favorite,onFavorite=if(selectionMode)null else onFavorite,onClick=onPlay,onLongClick=onLongClick?:{menu=true},onMore={menu=true},
      artwork={if(showCover) MusicCover(song.cover,Modifier.fillMaxSize(),song.title)},enabled=enabled,selected=isSelected,showMore=false)
    if(menu) DropdownMenu(expanded=true,onDismissRequest={menu=false}) {
      DropdownMenuItem(text={Text("播放")},enabled=enabled,onClick={menu=false;onPlay()})
      DropdownMenuItem(text={Text("下载")},enabled=enabled,onClick={menu=false;onDownload()})
      DropdownMenuItem(text={Text(if(favorite)"取消收藏" else "收藏")},enabled=enabled,onClick={menu=false;onFavorite()})
    }
    }
    app.infinity.mpvz.ui.components.QuietListDivider()
    }
  }else if(onLongClick!=null){
    app.infinity.mpvz.ui.browser.music.SharedMusicTrackListItem(
      title=song.title,subtitle=listOf(song.artist,musicPlatforms[song.platform].orEmpty(),song.album).filter{it.isNotBlank()}.joinToString(" · "),
      durationSeconds=song.duration.toLong(),isSelected=isSelected,isFavorite=favorite,
      onFavoriteClick=if(enabled&&!selectionMode)onFavorite else null,
      trailingContent=if(!selectionMode){{SongMenu()}}else null,
      onClick={if(enabled)onPlay()},onLongClick={if(enabled)onLongClick()},
      artworkContent={MusicCover(song.cover,Modifier.fillMaxSize(),song.title)},
    )
  }else{
    ListItem(headlineContent={Text(song.title,maxLines=2,overflow=TextOverflow.Ellipsis)},supportingContent={Text(listOf(song.artist,musicPlatforms[song.platform].orEmpty(),song.album).filter{it.isNotBlank()}.joinToString(" · "),maxLines=2,overflow=TextOverflow.Ellipsis)},
      leadingContent={if(song.cover.startsWith("http"))MusicCover(song.cover,Modifier.size(48.dp))else Surface(shape=MaterialTheme.shapes.small,color=MaterialTheme.colorScheme.secondaryContainer){Box(Modifier.size(48.dp),contentAlignment=Alignment.Center){Icon(Icons.RoundedFilled.Audiotrack,null)}}},
      trailingContent={Row(verticalAlignment=Alignment.CenterVertically){IconButton(enabled=enabled,onClick=onFavorite){Icon(if(favorite)Icons.RoundedFilled.Favorite else Icons.RoundedFilled.FavoriteBorder,if(favorite)"取消收藏" else "收藏",tint=if(favorite)MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.onSurfaceVariant)};SongMenu()}},modifier=Modifier.clickable(enabled=enabled,onClick=onPlay))
  }
}

@Serializable object DownloadedMusicScreen:Screen{
  @OptIn(ExperimentalMaterial3Api::class)
  @Composable override fun Content(){
    val context=LocalContext.current;val stack=LocalBackStack.current;val manager=remember{GlobalContext.get().get<AppDownloadManager>()}
    val rows by manager.downloads.collectAsState();val files=rows.filter{it.isPlayable&&it.entity.isAudio}
    Scaffold(topBar={TopAppBar(title={Text("已下载音乐")},navigationIcon={IconButton(onClick={stack.popSafely()}){Icon(Icons.RoundedFilled.ArrowBack,"返回")}},actions={TextButton(onClick={stack.add(app.infinity.mpvz.ui.downloads.DownloadsScreen)}){Text("下载管理")}})}){padding->
      LazyColumn(Modifier.fillMaxSize().padding(padding),contentPadding=PaddingValues(bottom=96.dp)){
        if(files.isEmpty())item{MusicEmptyState("downloads","已下载歌曲",Modifier.fillParentMaxHeight())}
        items(files,key={it.id}){download->ListItem(headlineContent={Text(download.displayTitle,maxLines=2)},supportingContent={Text(download.file.parentFile?.name.orEmpty())},leadingContent={Icon(Icons.RoundedFilled.Audiotrack,null)},modifier=Modifier.clickable{
          val items=files.map{PlaybackItem.fromUri(Uri.fromFile(it.file).toString(),title=it.displayTitle,mimeType="audio/*",artworkUri=it.entity.posterUrl)}
          val index=files.indexOf(download);val token=PreparedPlaybackLaunchStore.stage(items=items,currentIndex=index,isExplicitQueue=true)
          context.startActivity(Intent(Intent.ACTION_VIEW,Uri.fromFile(download.file)).apply{setClass(context,PlayerActivity::class.java);putExtra("internal_launch",true);putExtra(PlayerActivity.EXTRA_PREPARED_PLAYBACK_QUEUE,true);putExtra(PlayerActivity.EXTRA_PREPARED_PLAYBACK_TOKEN,token);putExtra("media_library_audio",true);putExtra("is_audio",true);putExtra("playlist_index",index)})
        })}
      }
    }
  }
}

@Serializable data class MusicAccountSongsScreen(val playlistId:String,val title:String):Screen{
  @Composable override fun Content() {
    PlatformPlaylistContent("wy", if (playlistId == "daily") "daily" else "playlist", title, if (playlistId == "daily") "" else playlistId)
  }
}
