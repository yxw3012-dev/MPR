package com.mediaspace.prototype

import androidx.activity.compose.BackHandler
import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import kotlinx.coroutines.launch
import androidx.compose.foundation.gestures.animateZoomBy
import androidx.compose.foundation.gestures.rememberTransformableState
import androidx.compose.foundation.gestures.transformable
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.painter.BitmapPainter
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.unit.IntSize
import androidx.compose.animation.core.tween
import androidx.compose.foundation.*
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.pager.*
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.platform.LocalSoftwareKeyboardController
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import kotlinx.coroutines.delay
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.repeatOnLifecycle

private data class GalleryViewer(val ids:List<Int>,val initial:Int)
private data class GalleryMove(val media:Set<Int>,val albums:Set<Int>,val origin:String)
@OptIn(ExperimentalFoundationApi::class)
@Composable internal fun GalleryModule(privateMode:Boolean=false,onRootBack:()->Unit={}) {
  val connection=LocalGalleryConnection.current
  val snapshot=connection?.backend?.state?.collectAsState()?.value
  val active=LocalModuleActive.current
  val state=LocalGallery.current;val catalog=state.catalog;val nav=LocalModuleNavigation.current
  var screen by rememberSaveable{mutableStateOf(if(privateMode)"albums"else"home")}
  var trail by rememberSaveable{mutableStateOf(emptyList<String>())}
  var search by remember{mutableStateOf(false)};var menu by remember{mutableStateOf(false)};var query by remember{mutableStateOf("")};var tab by remember{mutableIntStateOf(0)}
  var searchWholeLibrary by remember(search,screen) { mutableStateOf(false) }
  var dialog by remember{mutableStateOf<String?>(null)};var name by remember{mutableStateOf("")};var error by remember{mutableStateOf("")}
  var selecting by remember{mutableStateOf(false)};var selectingAlbums by remember{mutableStateOf(false)};var selected by remember{mutableStateOf(emptySet<Int>())}
  var selectionScope by remember { mutableStateOf(emptySet<Int>()) }
  var moving by remember{mutableStateOf<GalleryMove?>(null)}
  var mergeTarget by remember { mutableStateOf<Int?>(null) }
  var viewer by remember{mutableStateOf<GalleryViewer?>(null)}
  val focus = LocalFocusManager.current
  val keyboard = LocalSoftwareKeyboardController.current
  fun clearSelection(){selected=emptySet();selectionScope=emptySet();selecting=false;selectingAlbums=false}
  fun open(page:String){clearSelection();trail=trail+screen;screen=page;menu=false;search=false}
  fun back(){clearSelection();menu=false;search=false;val request=moving;if(request!=null){screen=request.origin;moving=null;return};if(trail.isNotEmpty()){screen=trail.last();trail=trail.dropLast(1)}else if(privateMode)onRootBack()else screen="home"}
  fun showDialog(kind:String){name="";error="";dialog=kind;menu=false}
  fun select(id: Int, ids: List<Int>, albums: Boolean) {
    if (moving != null || (albums && !GalleryAlbumRules.selectable(id))) return
    if (!selecting) {
      selectionScope = ids.filter { !albums || GalleryAlbumRules.selectable(it) }.toSet()
      selectingAlbums = albums
      selecting = true
      menu = false
      focus.clearFocus()
      keyboard?.hide()
    }
    if (selectingAlbums == albums && id in selectionScope) selected = selected + id
  }
  fun toggleSelection(id: Int) {
    if (id in selectionScope) selected = if (id in selected) selected - id else selected + id
  }
  fun preview(id:Int,ids:List<Int>){if(selecting){if(!selectingAlbums)toggleSelection(id);return};val item=catalog.getOrNull(id)?:return;if(connection!=null&&item.video){connection.backend.openVideo(id);return};val photos=if(connection==null)ids else ids.filterNot{catalog[it].video};if(id in photos)viewer=GalleryViewer(photos,photos.indexOf(id))}
  val album=state.albums.firstOrNull{it.id==screen.substringAfter(':',"").toIntOrNull()}
  val parents=state.albums.filter{it.id>=0}.associate{it.id to it.parentId}
  fun albumTitle(id:Int):String{var current=state.albums.firstOrNull{it.id==id};val parts=mutableListOf<String>();val seen=mutableSetOf<Int>();while(current!=null&&seen.add(current.id)){parts.add(0,current.name);val p=current.parentId;current=state.albums.firstOrNull{it.id==p}};return parts.joinToString(" / ")}
  fun chooseAlbum(id:Int){
    val request=moving
    if (request != null) {
      if (id < 0 || snapshot?.loading == true) return
      if (request.albums.isNotEmpty()) {
        if (!GalleryAlbumRules.canMove(request.albums, id, parents)) return
        if (connection?.backend?.managesLibrary == true) {
          mergeTarget = id
          return
        }
        state.moveAlbumGroups(request.albums, id)
      } else {
        state.addToAlbum(id, request.media)
      }
      screen = request.origin
      moving = null
      clearSelection()
      return
    }
    if(selecting){if(selectingAlbums)toggleSelection(id);return}
    if(id==GalleryAlbumRules.PRIVATE)connection?.backend?.openPrivate()else open("album:$id")
  }
  fun beginMove(){if(selected.isEmpty())return;moving=GalleryMove(if(selectingAlbums)emptySet()else selected,if(selectingAlbums)selected else emptySet(),screen);clearSelection();search=false;menu=false;screen="move"}
  fun albumsAt(page:String):List<MediaCollection>{
    if(page=="move"){val request=moving?:return emptyList();val choices=state.albums.filter{it.id>=0&&(request.albums.isEmpty()||GalleryAlbumRules.canMove(request.albums,it.id,parents))};return choices}
    val parent=page.substringAfter(':',"").toIntOrNull().takeIf{page.startsWith("album:")}
    val entries=if(parent==null)state.albums.toList()else emptyList()
    return if(parent==null&&!privateMode)entries+MediaCollection(GalleryAlbumRules.PRIVATE,"私密相册",emptyList())else entries
  }
  LaunchedEffect(active){if(active)connection?.backend?.refresh()}
  LaunchedEffect(screen,active){clearSelection();if(!active){moving?.let{screen=it.origin};moving=null;mergeTarget=null;menu=false;search=false;dialog=null}}
  LaunchedEffect(album?.id,state.albums.toList()){if(screen=="album:-2"&&album==null&&moving==null)back()}
  SideEffect{nav.homes[1]=screen=="home"&&!search&&!menu&&dialog==null&&viewer==null&&!selecting&&moving==null}
  BackHandler(search||menu){if(search)search=false else menu=false}
  BackHandler(selecting){clearSelection()}
  LaunchedEffect(search){if(!search){delay(200);query=""}}
  val searchingAlbums=screen=="albums"
  val merging = moving?.albums?.isNotEmpty() == true && connection?.backend?.managesLibrary == true
  val kind=if(screen=="photos")1 else if(screen=="clips")2 else 0
  val menuItems=listOf("新建相册" to R.drawable.ms_ui_add,"添加" to R.drawable.ms_import,"设置" to R.drawable.ms_settings)
  Column(Modifier.fillMaxSize().background(Color.White).safeDrawingPadding().imePadding(),horizontalAlignment=Alignment.CenterHorizontally){
    Box(Modifier.widthIn(max=440.dp).fillMaxWidth().weight(1f)){
      MusicPageMotion(MusicScene(screen,trail=trail),canBack=screen!="home"&&!search&&!menu&&dialog==null&&viewer==null&&!selecting,onBack={back()}){shown->
        if(shown.name=="home")Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(horizontal=24.dp).padding(top=24.dp,bottom=32.dp)){
          MediaHomeTitle("FRAMES.","YOUR MOMENTS, YOUR SPACE.","01 / VISUAL SPACE");Spacer(Modifier.height(16.dp));MusicEyebrow("02 / RECENT PHOTOS");Spacer(Modifier.height(16.dp))
          val photos=datedPhotos(state.items.filter{!catalog[it].video},catalog).map{it.id}
          val mosaicPhotos = photos.take(60)
          RecentPhotoMosaic(mosaicPhotos,active&&!search&&!menu&&dialog==null&&viewer==null&&!selecting,onLongPress={select(it,mosaicPhotos,false)},catalog=catalog,selectionMode=selecting&&!selectingAlbums,selectedIds=selected){preview(it,photos)}
          Spacer(Modifier.height(32.dp));MusicEyebrow("03 / PHOTO LIBRARY");Spacer(Modifier.height(8.dp))
          Row(horizontalArrangement=Arrangement.spacedBy(24.dp)){MediaHomeEntry("所有照片","整理那些值得留下的片段",Modifier.weight(1f)){open("photos")};MediaHomeEntry("视频片段","让画面继续流动",Modifier.weight(1f)){open("clips")}}
          MusicRule();Row(Modifier.fillMaxWidth().height(56.dp).quietClick{open("albums")},verticalAlignment=Alignment.CenterVertically){MusicLabel("浏览完整相册",size=13,line=24)};MusicRule()
        }else{
          val shownAlbum=state.albums.firstOrNull{it.id==shown.name.substringAfter(':',"").toIntOrNull()}
          val inAlbum=shown.name.startsWith("album:")
          val shownKind=if(shown.name=="photos")1 else if(shown.name=="clips")2 else 0
          val byImportDate = shownAlbum?.id == GalleryAlbumRules.RECENT
          val ids=state.find("",shownKind,if(inAlbum)shownAlbum?.members.orEmpty()else state.items.toList())
          val entries=albumsAt(shown.name)
          Column(Modifier.fillMaxSize()){
            Box(Modifier.fillMaxWidth().height(48.dp)){androidx.compose.animation.AnimatedVisibility(!selecting,enter=fadeIn(tween(220,delayMillis=280)),exit=fadeOut(tween(120))){Row(Modifier.fillMaxWidth().padding(top=8.dp,start=16.dp).height(40.dp)){MusicAction(R.drawable.ms_back,"返回相册",Modifier.height(40.dp),visual=20.dp){back()}}}}
            MediaHeading(when(shown.name){"photos"->"PHOTOS";"clips"->"CLIPS";"albums","move"->if(privateMode)"PRIVATE"else"ALBUMS";else->"ALBUM"},when(shown.name){"photos"->"所有照片";"clips"->"视频片段";"move"->if(merging)"选择要合并到的相册"else"选择目标相册";"albums"->if(privateMode)"私密相册"else"我的相册";else->shownAlbum?.name?:"相册"},false)
            if(shown.name=="albums"||shown.name=="move")Column(Modifier.weight(1f).fillMaxWidth().verticalScroll(rememberScrollState()).padding(horizontal=24.dp).padding(top=8.dp,bottom=24.dp)){
              MusicEyebrow(if(shown.name=="move")"02 / DESTINATION ALBUM"else"02 / ALBUMS");Spacer(Modifier.height(8.dp))
              GalleryAlbumGrid(entries,catalog,selecting&&selectingAlbums,selected,{select(it,entries.map{entry->entry.id},true)},::chooseAlbum)
              if(shown.name=="move"&&entries.isEmpty())MusicLabel(if(merging)"暂无可合并到的相册"else"暂无可移动到的相册",Modifier.padding(vertical=16.dp),size=12,line=20,color=MusicVisual.secondary)
            }else{
              PhotoTimeline(ids,Modifier.weight(1f),videos=shownKind==2,album=inAlbum,selected=if(selectingAlbums)emptySet()else selected,onLongPress={select(it,ids,false)},catalog=catalog,selectionMode=selecting&&!selectingAlbums,selectedIds=if(selectingAlbums)emptySet()else selected,byImportDate=byImportDate){id,orderedIds->preview(id,orderedIds)}
            }
          }
        }
      }
      if(menu)Box(Modifier.fillMaxSize().quietClick{menu=false})
      androidx.compose.animation.AnimatedVisibility((!selecting||search)&&moving==null,enter=fadeIn(tween(220,delayMillis=280)),exit=fadeOut(tween(120))){MusicSearchMotion(search,query,{if(!selecting)query=it},{menu=false;search=true},{search=false},{state.rememberSearch(query)},menu,{menu=!menu},{menu=false},{choice->when(choice){"新建相册"->showDialog("new");"添加"->showDialog("add");"设置"->connection?.backend?.openSettings()}},placeholder="搜索本地照片、视频",menuItems=menuItems,showControls=!selecting){
        Row(Modifier.fillMaxWidth().padding(horizontal=24.dp).height(48.dp),verticalAlignment=Alignment.CenterVertically){MusicLabel(if(searchingAlbums)"我的相册"else"照片与视频",size=14,line=20)}
        if(kind==0&&!searchingAlbums)SearchResultTabs(tab,listOf("全部","照片","视频")){if(!selecting)tab=it};MusicRule(Modifier.padding(horizontal=24.dp))
        if(query.isBlank())RecentSearchHistory(state.searches,{query=it;state.rememberSearch(it)},{state.searches=emptyList()},Modifier.weight(1f))
        else if(searchingAlbums)Column(Modifier.weight(1f).fillMaxWidth().verticalScroll(rememberScrollState()).padding(24.dp)){
          val results = state.findAlbums(query) + if (!privateMode && "私密相册".contains(query))
            listOf(MediaCollection(GalleryAlbumRules.PRIVATE,"私密相册",emptyList())) else emptyList()
          if (results.isEmpty()) MusicLabel("没有找到名为「$query」的相册")
          GalleryAlbumGrid(results,catalog,selecting&&selectingAlbums,selected,{select(it,results.map{entry->entry.id},true)},::chooseAlbum)
        } else {
          val scoped = screen.startsWith("album:") && !searchWholeLibrary
          val byImportDate = scoped && album?.id == GalleryAlbumRules.RECENT
          val results by remember(query, kind, tab, scoped, album, byImportDate, state) {
            derivedStateOf {
              val scope = if (scoped) album?.members.orEmpty() else state.items.toList()
              val matches = state.find(query, if (kind > 0) kind else tab, scope, byImportDate)
              datedPhotos(matches, catalog, byImportDate).map { it.id }
            }
          }
          LazyColumn(Modifier.weight(1f).fillMaxWidth().padding(horizontal=24.dp)){
            if (results.isEmpty()) item {
              MusicLabel((if (scoped) "本相册" else "当前范围") + "没有找到「$query」",Modifier.padding(vertical=16.dp))
              if (scoped) QuietTextButton({searchWholeLibrary=true;tab=0}) { MusicLabel("搜索全部照片和视频") }
            }
            items(results,key={it}){id->val item=catalog[id];Row(Modifier.fillMaxWidth().height(88.dp).combinedClickable(onLongClick={select(id,results,false)},onClick={preview(id,results)}),verticalAlignment=Alignment.CenterVertically){MediaImage(item.image,Modifier.size(64.dp).clip(RoundedCornerShape(4.dp)));Spacer(Modifier.width(16.dp));Column(Modifier.weight(1f)){MusicLabel(item.name,size=14,line=20);MusicLabel(if(byImportDate)item.importDate else item.date,size=11,line=16,color=MusicVisual.secondary)}};MusicRule()}}
        }
      }}
      androidx.compose.animation.AnimatedVisibility(selecting,enter=fadeIn(tween(220,delayMillis=120))+androidx.compose.animation.slideInVertically(tween(260)){ -it },exit=fadeOut(tween(240))+androidx.compose.animation.slideOutVertically(tween(280)){ -it },modifier=Modifier.align(Alignment.TopCenter)){
        val available = if (selectingAlbums) state.albums.map { it.id } else state.items
        val scopeIds = selectionScope.intersect(available)
        SideEffect { if (!scopeIds.containsAll(selected)) selected = selected.intersect(scopeIds) }
        GallerySelectionBar(selected.size,scopeIds.size,scopeIds.isNotEmpty()&&scopeIds.all{it in selected},snapshot?.loading!=true,selectingAlbums,
          mergeAlbums=connection?.backend?.managesLibrary==true,
          onAll={selected=if(scopeIds.all{it in selected})emptySet()else scopeIds},onMove=::beginMove,onDelete={if(selected.isNotEmpty())dialog=if(selectingAlbums)"deleteAlbums"else"delete"},onRename={if(selected.size==1){name=state.albums.firstOrNull{it.id in selected}?.name.orEmpty();error="";dialog="rename"}},onCancel=::clearSelection)
      }
    }
  }
  dialog?.let{choice->when(choice){
    "new","rename"->MediaDialog(if(choice=="rename")"重命名相册"else"新建相册","输入相册名称",{dialog=null},if(choice=="rename")"保存"else"创建",{
      if(choice=="rename"){val id=selected.singleOrNull();if(id!=null&&state.renameAlbum(id,name)){dialog=null;clearSelection()}else error="名称不可用"}
      else{val id=state.createAlbum(name,null);if(id==null)error="名称不可用"else{dialog=null;if(moving==null)open("album:$id")}}
    },name.isNotBlank()){MediaNameField(name,{name=it;error=""},"相册名称");if(error.isNotEmpty())MusicLabel(error,size=11,line=16,color=Color(0xFFD92D20))}
    "deleteAlbums" -> {
      val files = state.albums.filter { it.id in selected }.flatMap { it.members }.distinct().size
      val children = state.albums.count { it.id !in selected && it.parentId in selected }
      val details = buildString {
        append("将删除 ${selected.size} 个相册，保留照片和视频。")
        if (files > 0) append("${files} 项内容将移出原相册。")
        if (children > 0) append("${children} 个子相册将上移到最近保留的层级。")
      }
      MediaDialog("删除相册",details,{dialog=null},"删除",{state.deleteAlbumGroups(selected);dialog=null;clearSelection()}){}
    }
    "delete"->MediaDialog("删除项目","是否恢复到原位置？",{dialog=null},"恢复",{connection?.backend?.deleteItems(selected,true);dialog=null;clearSelection()},secondary="删除",onSecondary={connection?.backend?.deleteItems(selected,false);dialog=null;clearSelection()}){}
    "add"->MediaDialog("导入照片与视频","选择设备中的文件",{dialog=null},"选择文件",{dialog=null;connection?.pick()}){}
  }}
  val request = moving
  val targetId = mergeTarget
  if (request != null && targetId != null) {
    val sources = GalleryAlbumRules.descendants(request.albums, parents)
    val itemCount = state.albums.filter { it.id in sources }.flatMap { it.members }.distinct().size
    val target = state.albums.firstOrNull { it.id == targetId }
    MediaDialog(
      "合并相册",
      "将 ${itemCount} 项移入「${target?.name.orEmpty()}」，并移除 ${sources.size} 个源相册。照片和视频会保留在目标相册。",
      { mergeTarget = null }, "确认合并", {
        state.moveAlbumGroups(request.albums, targetId)
        mergeTarget = null
        moving = null
        screen = request.origin
      },
      enabled = target != null && snapshot?.loading != true && GalleryAlbumRules.canMove(request.albums, targetId, parents),
    ) {}
  }
  snapshot?.error?.let{message->MediaDialog("相册",message,{connection?.backend?.clearError()},"确定",{connection?.backend?.clearError()}){}}
  viewer?.let{GalleryPreview(it,catalog){viewer=null}}
}
@Composable private fun GalleryPhotos(ids:List<Int>,catalog:List<GalleryItem> = galleryCatalog,onOpen:(Int)->Unit) {
  val columns=4
  ids.groupBy{catalog[it].date}.entries.forEachIndexed { group,entry ->
    if(group>0)Spacer(Modifier.height(16.dp))
    MusicLabel(entry.key,size=11,line=16,color=MusicVisual.caption)
    Spacer(Modifier.height(6.dp))
    entry.value.chunked(columns).forEachIndexed { index,row ->
      if(index>0)Spacer(Modifier.height(6.dp))
      Row(horizontalArrangement=Arrangement.spacedBy(6.dp)) {
        row.forEach { id ->
          Box(Modifier.weight(1f).aspectRatio(1f).musicEntrance(group*columns+index).quietClick{onOpen(id)}){
            val item=catalog[id];MediaImage(item.image,Modifier.fillMaxSize(),item.name)
            if(item.video)MusicLabel(videoBadge(item.seconds),Modifier.align(Alignment.BottomStart).padding(4.dp).background(Color.Black.copy(alpha=.45f),RoundedCornerShape(2.dp)).padding(horizontal=3.dp),size=9,line=13,color=Color.White,editorial=true)
          }
        }
        repeat(columns-row.size){Spacer(Modifier.weight(1f))}
      }
    }
  }
}
@Composable private fun GalleryVideos(ids:List<Int>,catalog:List<GalleryItem> = galleryCatalog,onOpen:(Int)->Unit) { GalleryPhotos(ids,catalog,onOpen) }
@OptIn(ExperimentalFoundationApi::class)
@Composable private fun GalleryAlbumGrid(albums:List<MediaCollection>,catalog:List<GalleryItem>,selecting:Boolean,selected:Set<Int>,onHold:(Int)->Unit,onOpen:(Int)->Unit){
  val all=LocalGallery.current.albums
  val members=all.associate{it.id to it.members};val parents=all.associate{it.id to it.parentId};val visible=catalog.filter{it.present}.map{it.id}.toSet()
  val covers=albums.associate{it.id to GalleryAlbumRules.coverMember(it.id,members,parents,visible)?.let{member->catalog[member].image}}
  val privateGrid=LocalGalleryConnection.current?.backend?.privateMode==true
  var ready by remember{mutableStateOf(false)}
  val config=androidx.compose.ui.platform.LocalConfiguration.current
  val cardWidth=((minOf(config.screenWidthDp,440)-80)/3).coerceAtLeast(1)
  val firstCards=3*(config.screenHeightDp/(cardWidth+24)+2)
  val firstCovers=covers.values.take(firstCards).filterNotNull().distinct()
  val images=if(privateGrid)galleryImages(covers.values.filterNotNull().distinct(),firstScreen=firstCovers){
    if(albums.isNotEmpty())ready=true
  } else emptyMap()
  Column(if(privateGrid)Modifier.fillMaxWidth().musicListEntrance(ready) else Modifier.fillMaxWidth()){
  albums.chunked(3).forEachIndexed{rowIndex,row->
    if(rowIndex>0)Spacer(Modifier.height(24.dp))
    Row(horizontalArrangement=Arrangement.spacedBy(16.dp)){
      row.forEach{album->val cover=covers[album.id]
        val privateAlbum=album.id==GalleryAlbumRules.PRIVATE;val checked=album.id in selected
        val entrance=if(privateGrid)Modifier else Modifier.musicEntrance(rowIndex)
        Column(Modifier.weight(1f).then(entrance).combinedClickable(onLongClick=if(GalleryAlbumRules.selectable(album.id))({onHold(album.id)})else null,interactionSource=null,indication=null,onClick={onOpen(album.id)})){
          Box(Modifier.fillMaxWidth().aspectRatio(1f).clip(RoundedCornerShape(12.dp)).background(if(privateAlbum)Color(0xFF929292)else MusicVisual.surface),contentAlignment=Alignment.Center){
            if(privateAlbum)MusicAsset(R.drawable.ms_shield,Modifier.size(32.dp),tint=Color.White)
            else if(cover!=null){if(privateGrid)images[cover]?.let{Image(it,null,Modifier.fillMaxSize(),contentScale=androidx.compose.ui.layout.ContentScale.Crop)} else MediaImage(cover,Modifier.fillMaxSize())}
            else MusicAsset(R.drawable.ms_ui_add,Modifier.size(20.dp))
            if(checked)Box(Modifier.fillMaxSize().background(Color.Black.copy(alpha=.28f)))
            if(selecting&&GalleryAlbumRules.selectable(album.id))BatchCheckboxGlyph(checked,Modifier.align(Alignment.BottomEnd).padding(5.dp).size(24.dp).background(Color.White.copy(alpha=.9f),RoundedCornerShape(3.dp)))
          }
          Spacer(Modifier.height(8.dp));MusicLabel(album.name,size=13,line=18,maxLines=2)
        }
      }
      repeat(3-row.size){Spacer(Modifier.weight(1f))}
    }
  }
  }
}
private fun galleryAlbumCover(album:MediaCollection,catalog:List<GalleryItem>)=if(album.members.firstOrNull()?.let{catalog[it].image<0}==true)catalog[album.members.first()].image else when(album.id){-1->R.drawable.ms_photo_1;0->R.drawable.ms_photo_0;1->R.drawable.ms_photo_3;2->R.drawable.ms_photo_4;else->catalog[album.members.firstOrNull()?:0].image}
internal fun mediaDuration(seconds:Int)="%02d:%02d".format(seconds/60,seconds%60)
internal fun videoBadge(seconds:Int) = if (seconds > 0) "▶ " + mediaDuration(seconds) else "▶"
@Composable private fun GalleryPreview(viewer:GalleryViewer,catalog:List<GalleryItem>,onClose:()->Unit) {
  val pager=rememberPagerState(initialPage=viewer.initial,pageCount={viewer.ids.size});val id=viewer.ids[pager.currentPage];val item=catalog[id]
  val connection=LocalGalleryConnection.current
  var playing by remember(id){mutableStateOf(false)};var progress by remember(id){mutableFloatStateOf(0f)}
  val lifecycle=LocalLifecycleOwner.current.lifecycle
  LaunchedEffect(playing,id,lifecycle){if(playing&&item.video)lifecycle.repeatOnLifecycle(Lifecycle.State.STARTED){while(playing){delay(100);progress=(progress+.1f/item.seconds.coerceAtLeast(1)).coerceAtMost(1f);if(progress>=1f)playing=false}}}
  Dialog(onDismissRequest=onClose,properties=DialogProperties(usePlatformDefaultWidth=false)) {
    Column(Modifier.fillMaxSize().background(Color.Black).safeDrawingPadding()) {
      Row(Modifier.fillMaxWidth().height(56.dp),verticalAlignment=Alignment.CenterVertically){MusicAction(R.drawable.ms_back,"关闭预览",visual=20.dp,tint=Color.White,onClick=onClose);MusicLabel(item.name,Modifier.weight(1f),size=14,line=20,color=Color.White);MusicLabel("${pager.currentPage+1}/${viewer.ids.size}",Modifier.padding(end=16.dp),size=11,line=16,color=Color.White)}
      var zoomedId by remember { mutableStateOf<Int?>(null) }
      HorizontalPager(pager, Modifier.weight(1f).fillMaxWidth(), userScrollEnabled = zoomedId != id) { page ->
        val shown = catalog[viewer.ids[page]]
        Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
          ZoomableGalleryPhoto(shown) { zoomed ->
            if (zoomed) zoomedId = shown.id else if (zoomedId == shown.id) zoomedId = null
          }
          if (shown.video && connection != null) QuietTextButton({ onClose(); connection.backend.openVideo(shown.id) }) {
            MusicLabel("播放视频", color = Color.White)
          }
        }
      }
      if(item.video&&LocalGalleryConnection.current==null)Column(Modifier.fillMaxWidth().background(Color.White).padding(24.dp)) {Row(verticalAlignment=Alignment.CenterVertically){QuietTextButton({if(progress>=1f)progress=0f;playing=!playing}){MusicLabel(if(playing)"暂停" else "播放")};MusicLabel(mediaDuration((progress*item.seconds).toInt())+" / "+mediaDuration(item.seconds),size=11,line=16)};MusicSeekBar(progress,{progress=it})}
    }
  }
}

@Composable private fun ZoomableGalleryPhoto(item: GalleryItem, onZoom: (Boolean) -> Unit) {
  val painter = if (item.image >= 0) painterResource(item.image) else {
    val bitmap = galleryImages(listOf(item.image), 2048)[item.image] ?: return
    remember(bitmap) { BitmapPainter(bitmap) }
  }
  val scope = rememberCoroutineScope()
  var viewport by remember { mutableStateOf(IntSize.Zero) }
  var scale by remember(item.id) { mutableFloatStateOf(1f) }
  var offset by remember(item.id) { mutableStateOf(Offset.Zero) }
  fun transform(center: Offset, factor: Float, pan: Offset) {
    if (viewport.width == 0 || viewport.height == 0) return
    val image = painter.intrinsicSize
    if (image.width <= 0f || image.height <= 0f) return
    val next = (scale * factor).coerceIn(1f, 5f).let { if (it < 1.0001f) 1f else it }
    val fit = minOf(viewport.width / image.width, viewport.height / image.height)
    val limitX = ((image.width * fit * next - viewport.width) / 2).coerceAtLeast(0f)
    val limitY = ((image.height * fit * next - viewport.height) / 2).coerceAtLeast(0f)
    val focus = center - Offset(viewport.width / 2f, viewport.height / 2f)
    val moved = (offset - focus) * (next / scale) + focus + pan
    offset = Offset(moved.x.coerceIn(-limitX, limitX), moved.y.coerceIn(-limitY, limitY))
    scale = next
    onZoom(next > 1f)
  }
  val gestures = rememberTransformableState { center, zoom, pan, _ -> transform(center, zoom, pan) }
  Box(Modifier.fillMaxSize().clip(androidx.compose.ui.graphics.RectangleShape)
    .onSizeChanged { viewport = it }
    .transformable(state = gestures, canPan = { scale > 1f })
    .pointerInput(item.id, painter, viewport) {
      detectTapGestures(onDoubleTap = { point ->
        scope.launch { gestures.animateZoomBy(if (scale > 1f) 1f / scale else 2f, tween(200), point) }
      })
    }) {
    Image(painter, item.name, Modifier.fillMaxSize().graphicsLayer {
      scaleX = scale
      scaleY = scale
      translationX = offset.x
      translationY = offset.y
    }, contentScale = ContentScale.Fit)
  }
}
