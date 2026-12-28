package com.mediaspace.prototype

import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.compose.BackHandler
import androidx.activity.enableEdgeToEdge
import androidx.compose.foundation.*
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.zIndex
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.unit.*
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalContext
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.repeatOnLifecycle

@OptIn(ExperimentalMaterial3Api::class)
class MainActivity : ComponentActivity() {
  override fun onCreate(savedInstanceState: Bundle?) {
    super.onCreate(savedInstanceState)
    enableEdgeToEdge()
    setContent { MaterialTheme(colorScheme = lightColorScheme(primary = Color.Black, surface = Color.White)) { PrototypeStateHost { MediaStateHost { MediaSpace() } } } }
  }
}

internal data class Song(val name: String, val artist: String, val time: String, val cover: Int, val artwork: String? = null, val identity:String=name)
internal val demo = mutableStateListOf(
  Song("Everyone Out", "DIIV", "3:42", R.drawable.ms_cover_square),
  Song("夜航", "陈屿", "4:18", R.drawable.ms_cover_sea),
  Song("慢慢天亮", "陈屿", "3:56", R.drawable.ms_cover_sea),
  Song("沿海公路", "陈屿", "4:12", R.drawable.ms_cover_sea),
  Song("雨后", "陈屿", "3:47", R.drawable.ms_cover_sea),
  Song("留白", "陈屿", "4:02", R.drawable.ms_cover_sea),
  Song("远处的灯", "陈屿", "4:35", R.drawable.ms_cover_sea),
  Song("归途", "陈屿", "4:06", R.drawable.ms_cover_sea),
  Song("海平线", "陈屿", "3:59", R.drawable.ms_cover_sea),
  Song("微光", "陈屿", "4:11", R.drawable.ms_cover_sea),
  Song("陈屿 · Live现场", "陈屿", "4:06", R.drawable.ms_cover_sea),
  Song("晴天", "周杰伦", "3:42", R.drawable.ms_cover_square),
  Song("七里香", "周杰伦", "3:42", R.drawable.ms_cover_sea),
  Song("稻香", "周杰伦", "3:42", R.drawable.ms_cover_square),
  Song("夜曲", "周杰伦", "3:42", R.drawable.ms_cover_sea),
  Song("青花瓷", "周杰伦", "3:42", R.drawable.ms_cover_square),
  Song("告白气球", "周杰伦", "3:42", R.drawable.ms_cover_sea),
  Song("简单爱", "周杰伦", "3:42", R.drawable.ms_cover_square),
  Song("搁浅", "周杰伦", "3:42", R.drawable.ms_cover_sea),
  Song("一路向北", "周杰伦", "3:42", R.drawable.ms_cover_square),
  Song("听妈妈的话", "周杰伦", "3:42", R.drawable.ms_cover_sea),
)

/** All state is local UI demonstration state. No services, repositories, files or network access. */
@OptIn(ExperimentalMaterial3Api::class)
@Composable internal fun MusicPrototype() {
  val playback=LocalPlayback.current
  val transfers=LocalTransfers.current
  val library=LocalFavoriteLibrary.current
  val onlineCollections=LocalOnlineCollections.current
  var onlineHomeContext by rememberSaveable{mutableStateOf(false)}
  val playerLikes=if(playback.source.intValue<0)playback.likes else onlineCollections.get(playback.source.intValue).songs
  val localTrackIds=transfers.localIds.toList()
  var page by rememberSaveable { mutableStateOf("home") }
  var onlineStack by rememberSaveable { mutableStateOf(emptyList<String>()) }
  var returnToSearch by remember { mutableStateOf(false) }
  var queue by playback.queue
  var coverDirection by remember{mutableIntStateOf(1)}
  var coverSession by remember{mutableIntStateOf(0)}
  var showQueue by remember { mutableStateOf(false) }
  var playMode by playback.mode
  var playing by playback.playing
  var current by playback.current
  var likes by playback.likes
  var animateFavoriteRemoval by remember{mutableStateOf(true)}
  var menu by remember { mutableStateOf(false) }
  var showAccounts by remember { mutableStateOf(false) }
  var showSources by remember { mutableStateOf(false) }
  val sourceState = LocalSourceState.current
  var search by remember { mutableStateOf(false) }
  var query by remember { mutableStateOf("") }
  var recentSearches by playback.searches
  var online by remember { mutableStateOf(false) }
  var searchPlatform by remember { mutableStateOf("全部平台") }
  var platformMenu by remember { mutableStateOf(false) }
  var platform by rememberSaveable { mutableIntStateOf(0) }
  var resultType by remember { mutableIntStateOf(0) }
  var returnTo by remember { mutableStateOf("home") }
  var sort by remember { mutableIntStateOf(0) }
  var sheet by remember { mutableStateOf(false) }
  var dialog by remember { mutableStateOf<String?>(null) }
  val batchSession=remember{BatchSession()}
  val batchDeleteScope=rememberCoroutineScope()
  var batch by batchSession.enabled
  var selected by batchSession.selected
  var progress by playback.progress
  var rewinding by remember{mutableStateOf(false)}
  var rewindToken by remember{mutableIntStateOf(0)}
  LaunchedEffect(rewindToken,rewinding) {
    if(rewinding) {
      val scale=coroutineContext[androidx.compose.ui.MotionDurationScale]?.scaleFactor?:1f
      kotlinx.coroutines.delay((260*scale).toLong())
      rewinding=false
    }
  }
  fun seekProgress(value:Float){if(queue.isEmpty())return;rewinding=false;progress=value.coerceIn(0f,1f)}
  val lifecycle=(LocalContext.current as ComponentActivity).lifecycle
  LaunchedEffect(playing,current,lifecycle,rewinding,playMode,queue) {
    if(playing&&!rewinding)lifecycle.repeatOnLifecycle(Lifecycle.State.STARTED) {
      playback.heard(current)
      val duration=demo[current].time.split(':').fold(0L){total,part->total*60+(part.toLongOrNull()?:0L)}.coerceAtLeast(1L)
      var previous=android.os.SystemClock.elapsedRealtime()
      while(true) {
        kotlinx.coroutines.delay(100)
        val now=android.os.SystemClock.elapsedRealtime()
        progress=(progress+(now-previous)/1000f/duration).coerceIn(0f,1f)
        previous=now
        if(progress>=1f){
          val next=playback.next(1,automatic=true)
          if(next==null||queue.isEmpty())playing=false else {current=next;progress=0f;rewinding=true;rewindToken++}
          break
        }
      }
    }
  }
  fun togglePlayback(){if(queue.isEmpty())return;if(!playing&&progress>=1f)progress=0f;playing=!playing}
  fun toggleLike(index: Int) { animateFavoriteRemoval=true;likes = if (index in likes) likes - index else likes + index }
  fun togglePlayerLike(){if(queue.isNotEmpty())playerLikes.value=if(current in playerLikes.value)playerLikes.value-current else playerLikes.value+current}
  fun recordSearch(text:String) {
    val term=text.trim()
    if(term.isNotEmpty())recentSearches=(listOf(term)+recentSearches.filterNot{it.equals(term,ignoreCase=true)}).take(20)
  }
  fun navigateBack() {
    batch=false
    if(page.startsWith("o:")&&onlineStack.isNotEmpty()) {
      page=onlineStack.last();onlineStack=onlineStack.dropLast(1)
      if(page=="home"&&returnToSearch){search=true;returnToSearch=false}
    } else {page=if(page=="liked"||page=="daily")returnTo else "home";onlineStack=emptyList()}
  }
  fun openOnline(route:OnlineRoute) {
    if(!page.startsWith("o:"))onlineHomeContext=page=="liked"||route.platform<0
    onlineStack=if(page.startsWith("o:"))onlineStack+page else if(page=="online")listOf("home","online") else if(page=="liked")listOf("home","liked") else listOf("home")
    batch=false;page=route.name
  }
  fun play(index:Int,ids:List<Int>,origin:Int=-1,origins:Map<Int,Int> = emptyMap()){playback.start(index,ids,origin,origins);coverSession++;rewinding=true;rewindToken++}
  fun stepSong(delta:Int){val before=current;val next=playback.next(delta)?:return;if(next==before&&queue.size>1)return;coverDirection=if(delta<0)-1 else 1;progress=0f;rewinding=true;rewindToken++}
  BackHandler(search || batch) { if(search) search=false else batch=false }
  LaunchedEffect(search,returnToSearch) { if(!search&&!returnToSearch) { kotlinx.coroutines.delay(200);query="" } }
  LaunchedEffect(lifecycle) { lifecycle.repeatOnLifecycle(Lifecycle.State.STARTED) { while(true){kotlinx.coroutines.delay(100);transfers.tick()} } }
  SideEffect{transfers.openTasks={batch=false;page="import"}}
  LaunchedEffect(playMode,queue){playback.prepare()}
  val song = if(queue.isEmpty())demo[current].copy(name="暂无播放歌曲",artist="") else demo[current]
  val moduleNavigation=LocalModuleNavigation.current
  SideEffect{moduleNavigation.homes[0]=page=="home"&&!search&&!menu&&!showAccounts&&!showSources&&!platformMenu&&!sheet&&!showQueue&&dialog==null}
  val scene=MusicScene(page,if(page=="liked"||page=="daily")returnTo else "home",if(page.startsWith("o:"))onlineStack else emptyList())
  MusicPageMotion(scene,canBack=page!="home"&&!search&&!batch&&!menu&&!showAccounts&&!showSources&&!platformMenu&&!sheet&&!showQueue&&dialog==null,onBack={navigateBack()}) { visibleScene ->
    val shownPage=visibleScene.name
  Column(Modifier.fillMaxSize().background(Color.White).safeDrawingPadding().imePadding(), horizontalAlignment = Alignment.CenterHorizontally) {
    Box(Modifier.widthIn(max = 440.dp).fillMaxWidth().weight(1f)) {
      if (shownPage == "home") {
        HomeColumn(Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(horizontal = 24.dp).padding(top = 24.dp, bottom = 32.dp)) {
          MusicEyebrow("01 / SOUND SPACE"); Spacer(Modifier.height(16.dp))
          Box(Modifier.fillMaxWidth().height(80.dp).musicEntrance(0,startDelay=100,fromLeft=true,stiffness=320f)) {
            MusicLabel("MUSIC.", size = 80, line = 80, weight = 850, color = MusicVisual.heading, spacing = (-0.095).em,opticalStart=true)
          }
          Spacer(Modifier.height(8.dp)); Box(Modifier.musicEntrance(1,startDelay=100,fromLeft=true,stiffness=320f)){MusicHomeTagline()}
          Spacer(Modifier.height(32.dp)); MusicEyebrow("02 / NOW PLAYING"); Spacer(Modifier.height(16.dp))
          Player(song, playing, current in playerLikes.value, progress,
            { seekProgress(it) }, { togglePlayback() }, { stepSong(-1) }, { stepSong(1) }, { togglePlayerLike() },playback.preview(),coverDirection,coverSession,rewinding,hasQueue=queue.isNotEmpty())
          Spacer(Modifier.height(32.dp)); MusicEyebrow("03 / YOUR LIBRARY"); Spacer(Modifier.height(16.dp))
          Row(horizontalArrangement = Arrangement.spacedBy(24.dp)) {
            Entry("音乐收藏", "你喜欢的所有声音", R.drawable.ms_library_heart, Modifier.weight(1f)) { returnTo="home";page = "liked" }
            Entry("最近聆听", "拾起暂停的旋律", R.drawable.ms_history, Modifier.weight(1f)) { page = "recent" }
          }
          MusicRule(color = MusicVisual.entryDivider)
          Row(Modifier.fillMaxWidth().height(64.dp).quietClick { page = "online" }.padding(horizontal = 12.dp), verticalAlignment = Alignment.CenterVertically) {
            MusicAsset(R.drawable.ms_online, Modifier.size(20.dp)); Spacer(Modifier.width(12.dp))
            MusicLabel("在线音乐", Modifier.weight(1f), size = 13, line = 20, weight = 700, color = MusicVisual.heading)

          }; MusicRule(color = MusicVisual.entryDivider)
        }
        if(menu)Box(Modifier.fillMaxSize().quietClick {menu=false})
        MusicSearchMotion(search||returnToSearch,query,{query=it},onOpen={menu=false;search=true},onClose={search=false;returnToSearch=false},onConfirm={recordSearch(query)},
          menu=menu,onMenuToggle={menu=!menu},onMenuDismiss={menu=false},onMenuChoose={when(it){"导入"->{batch=false;page="import"};"音源"->showSources=true;"设置"->dialog="设置"}}) {
          Row(Modifier.fillMaxWidth().padding(horizontal=24.dp).padding(top=8.dp).height(48.dp),verticalAlignment=Alignment.CenterVertically) {
            SearchScopeSwitch(online){online=it}
            Spacer(Modifier.weight(1f))
            if(online) Box {
              Row(Modifier.height(48.dp).quietClick { platformMenu=true },verticalAlignment=Alignment.CenterVertically,horizontalArrangement=Arrangement.spacedBy(8.dp)) { MusicLabel(searchPlatform,size=13,line=20,color=MusicVisual.secondary);MusicAsset(R.drawable.ms_down,Modifier.size(16.dp)) }
            }
          }
          SearchResultTabs(resultType){resultType=it}
          MusicRule(Modifier.padding(horizontal=24.dp))
          SearchResults(query,resultType,online,searchPlatform,Modifier.weight(1f),likes.map{demo[it].name}.toSet(),{title->demo.indexOfFirst{it.name==title}.takeIf{it>=0}?.let{toggleLike(it)}},{query=it;recordSearch(it)},
            recentSearches=recentSearches,onClearRecent={recentSearches=emptyList()}) { title,origin ->
          recordSearch(query)
          val index=demo.indexOfFirst { it.name==title }
          if(resultType==0 && index>=0) { play(index,if(online)onlineTrackIds else localTrackIds,if(online)platformNames.indexOf(origin) else -1);page="home";search=false }
          else {returnToSearch=true;search=false;openOnline(OnlineRoute(if(origin=="本地")-1 else platformNames.indexOf(origin).coerceAtLeast(0),if(resultType==1)"artist" else "album"))}
        }
        }
      } else if(shownPage=="liked") FavoriteLibraryPage(likes,animateFavoriteRemoval,batchSession,{navigateBack()},{toggleLike(it)},{id,ids->play(id,ids);page="home"},{openOnline(it)}) else if(shownPage=="import") ImportPage({navigateBack()},likes,{toggleLike(it)},batchSession){id->play(id,transfers.localIds.toList());page="home"} else if (shownPage == "online" && !search) OnlinePlatformPage(platform,{platform=it},{page="home"},likes=onlineCollections.get(platform).songs.value,onPlay={id,ids->play(id,ids,platform)},onLike={id->val state=onlineCollections.get(platform).songs;state.value=if(id in state.value)state.value-id else state.value+id},onOpen={openOnline(it)}) {
        onlineFeatures(platform).firstOrNull{feature->feature.label==it}?.let{feature->openOnline(OnlineRoute(platform,feature.key))}
      } else if(OnlineRoute.parse(shownPage)!=null) {
        val route=OnlineRoute.parse(shownPage)!!
        val group=onlineCollections.get(route.platform)
        val homeContext=onlineHomeContext||route.platform<0
        val scopedLibrary=if(homeContext)library else group.library
        val scopedLikes=if(homeContext)playback.likes else group.songs
        CompositionLocalProvider(LocalFavoriteLibrary provides scopedLibrary) {
          if(route.key=="liked")FavoriteLibraryPage(scopedLikes.value,true,batchSession,{navigateBack()},{id->scopedLikes.value=if(id in scopedLikes.value)scopedLikes.value-id else scopedLikes.value+id},{id,ids->play(id,ids,if(homeContext)-1 else route.platform)},{openOnline(it)},scopeKey=route.name,onlinePlatform=route.platform)
          else OnlineContent(route,current,playing,scopedLikes.value,progress,{seekProgress(it)},
            {index,ids->play(index,ids,if(homeContext)-1 else route.platform)},{togglePlayback()},{stepSong(-1)},{stepSong(1)},{id->scopedLikes.value=if(id in scopedLikes.value)scopedLikes.value-id else scopedLikes.value+id},
            {openOnline(it)},{navigateBack()},playback.preview(),coverDirection,coverSession,batchSession,rewinding)
        }
      } else Column(Modifier.fillMaxSize()) {

          MusicLibraryBar(when(shownPage){"liked"->"我的收藏";"daily"->"每日推荐";else->"最近播放"},{navigateBack()})
          Row(Modifier.fillMaxWidth().height(48.dp).padding(horizontal = 24.dp), verticalAlignment = Alignment.CenterVertically) {
            Row(Modifier.weight(1f).fillMaxHeight().quietClick { val ids=(if(shownPage=="recent")playback.history.toList() else localTrackIds).let{when(sort){1->it.sortedBy{id->demo[id].name};2->it.sortedBy{id->demo[id].artist};else->it}};if(!batch&&ids.isNotEmpty())play(ids.first(),ids,origins=if(shownPage=="recent")ids.associateWith{playback.historySource(it)} else emptyMap()) }, verticalAlignment = Alignment.CenterVertically) {
              Box(Modifier.size(32.dp).background(MusicVisual.ink, RoundedCornerShape(16.dp)), contentAlignment = Alignment.Center) { MusicAsset(R.drawable.ms_play_all, Modifier.size(18.dp)) }
              Spacer(Modifier.width(16.dp)); MusicLabel(if(batch) "已选 ${selected.size} 首" else "全部播放 (${if(shownPage == "liked") likes.count{it in localTrackIds} else if(shownPage=="recent")playback.history.size else localTrackIds.size})", size = 14, line = 24, weight = 500)
            }
            SortAction(sort,sheet,visual=18.dp) { sheet=true }
            BatchAction(batch,visual=18.dp) { batch = !batch; selected = emptySet() }
          }
        MusicRule(Modifier.padding(horizontal = 24.dp))
        val rowPresentation=rememberFavoriteRows((if(shownPage=="recent")playback.history.toList() else localTrackIds).filter { (shownPage != "liked" || it in likes) },shownPage,animateFavoriteRemoval&&!batch)
        val rows = rowPresentation.ids.filter{it !in (batchSession.removed[shownPage]?:emptySet())}.let { values -> when(sort) { 1 -> values.sortedBy { demo[it].name }; 2 -> values.sortedBy { demo[it].artist }; else -> if(shownPage=="recent")(playback.history+values).distinct() else values } }
        SideEffect{batchSession.visible=rows.filter{it !in (batchSession.collapsing[shownPage]?:emptySet())}}
        LazyColumn(Modifier.weight(1f).fillMaxWidth(), contentPadding = PaddingValues(horizontal = 24.dp)) {
          itemsIndexed(rows, key = { _,index -> index }) { rowIndex,index ->
            val s = demo[index]
            FavoriteCollapsingRow(index in rowPresentation.collapsing||index in (batchSession.collapsing[shownPage]?:emptySet()),showDivider=false,
              modifier=Modifier.animateItem(fadeInSpec=null,fadeOutSpec=null,
                placementSpec=if(batch||rowPresentation.collapsing.isNotEmpty()||!batchSession.collapsing[shownPage].isNullOrEmpty())null else androidx.compose.animation.core.tween(260))) {
            Row(Modifier.fillMaxWidth().height(47.dp).musicEntrance(rowIndex), verticalAlignment = Alignment.CenterVertically) {
              Row(Modifier.weight(1f).quietClick { if(batch) selected = if(index in selected) selected-index else selected+index else { play(index,rows,origins=if(shownPage=="recent")rows.associateWith{playback.historySource(it)} else emptyMap());page = "home";search = false } }, verticalAlignment = Alignment.CenterVertically) {
                MusicCover(s.cover, Modifier.size(36.dp)); Spacer(Modifier.width(16.dp)); Column(Modifier.weight(1f)) { MusicTrackTitle(s.name); MusicTrackArtist(s.artist) }
              }
              BatchRowControls(batch,index in selected,index in likes,s.name,{toggleLike(index)},{selected=if(index in selected)selected-index else selected+index})
            }
            }
          }
        }

      }
    }
    if(shownPage != "home" && !search && OnlineRoute.parse(shownPage)?.showMini!=false) {
      val route=OnlineRoute.parse(shownPage)
      val isolated=(shownPage=="online")||(route!=null&&!onlineHomeContext&&route.platform>=0)
      val group=onlineCollections.get(route?.platform?:platform)
      val scopedLibrary=if(isolated)group.library else library
      val scopedLikes=if(isolated)group.songs else playback.likes
      val favoritesPage=shownPage=="liked"||route?.key=="liked"
      MusicBottomHandoff(batch,mini={
        MusicMiniPlayer(song,playing,current in playerLikes.value,{page="home"},{togglePlayerLike()},{togglePlayback()},{showQueue=true},hasQueue=queue.isNotEmpty())
      }) { actionsReady,actionPosition ->
        BatchBottomBar(actionsReady,selected.size,batchSession.visible.isNotEmpty()&&selected.containsAll(batchSession.visible),{
          val deletingCategory=scopedLibrary.tab
          batchSession.delete(batchDeleteScope,shownPage){ids->
            if(favoritesPage){if(deletingCategory==0)scopedLikes.value=scopedLikes.value-ids else scopedLibrary.remove(ids);batchSession.removed[shownPage]=emptySet()}
            else if(shownPage=="import"){transfers.removeRecords(ids);batchSession.removed[shownPage]=emptySet()}
            else if(shownPage=="recent"){playback.history.removeAll(ids);batchSession.removed[shownPage]=emptySet()}
            else if(route?.key in listOf("playlist","userlist")){scopedLibrary.members[scopedLibrary.idFor(route!!)!!]=scopedLibrary.tracks(route).filterNot{it in ids};batchSession.removed[shownPage]=emptySet()}
            else {group.hidden.value=group.hidden.value+ids;batchSession.removed[shownPage]=emptySet()}
          }
        },{
          if(shownPage=="import")scopedLikes.value=if(selected.isNotEmpty()&&selected.all{it in scopedLikes.value})scopedLikes.value-selected else scopedLikes.value+selected
          else {transfers.enqueue(selected);selected=emptySet();batch=false;page="import"}
        },{selected=if(selected.containsAll(batchSession.visible))emptySet() else batchSession.visible.toSet()},{batch=false;selected=emptySet()},
          favoriteAction=shownPage=="import",allFavorite=selected.isNotEmpty()&&selected.all{it in scopedLikes.value},showTransferAction=!favoritesPage||scopedLibrary.tab==0,deleteLabel=if(favoritesPage)"移除所选项目" else if(route?.key=="daily")"隐藏所选推荐" else "删除所选歌曲",visibilityOverride=actionPosition,showDeleteAction=route?.kind!="detail")
      }
    }
  }
  }
  if(showQueue) QueueSheet(queue,current,playing,playMode,{playMode=it},{showQueue=false},{id->play(id,queue,playback.source.intValue,playback.queueSources.toMap())},{queue=it},{ids->
    val remaining=queue.filterNot{it in ids};queue=remaining
    if(current in ids){if(remaining.isNotEmpty()){playback.select(remaining.first());progress=0f;rewinding=true;rewindToken++}else{playing=false;progress=0f}}
  },{ids->transfers.enqueue(ids)},playerLikes.value,{ids->playerLikes.value=if(ids.isNotEmpty()&&ids.all{it in playerLikes.value})playerLikes.value-ids else playerLikes.value+ids})
  if(showAccounts) AccountSheet(platform,{showAccounts=false}) { platform=it }
  if(showSources) SourceSheet(sourceState) { showSources=false }
  if(platformMenu) SearchPlatformSheet(searchPlatform,{platformMenu=false}) { searchPlatform=it }
  if(sheet)SortSheet(sort,{sort=it},{sheet=false})
  dialog?.let { label -> MediaDialog(label,"",{dialog=null},"确认",{dialog=null},showCancel=false){if(label=="导入")Column{QuietTextButton({dialog="本地添加"}){MusicLabel("本地添加")};QuietTextButton({dialog="下载"}){MusicLabel("下载")}}else MusicLabel("此处仅作界面预览。",maxLines=2)}}
}

@Composable internal fun Player(song: Song, playing: Boolean, favorite: Boolean, progress: Float,
  seek: (Float) -> Unit, toggle: () -> Unit, previous: () -> Unit, next: () -> Unit, like: () -> Unit,
  coverQueue:List<Int>,coverDirection:Int,coverSession:Int,rewinding:Boolean=false,hasQueue:Boolean=true,
  resolveCoverSong:(Int)->Song={demo[it]},onOpenCover:(()->Unit)?=null,
  favoriteBusy:Boolean=false,favoriteNotice:String?=null,onSongInfo:(()->Unit)?=null,
  liveProgress:(()->Float)?=null) {
  // Text metrics vary with fallback fonts (emoji, CJK, missing artists). Give the three
  // one-line metadata fields explicit typographic slots, independent of the animated cover.
  val density=androidx.compose.ui.platform.LocalDensity.current
  val geometry=with(density){mprPlayerGeometry(24.sp.toDp(),16.sp.toDp(),16.sp.toDp())}
  BoxWithConstraints(Modifier.fillMaxWidth().height(geometry.height)) {
    val cover = (if(maxWidth <= 342.dp) 144.dp+(maxWidth-312.dp)*(7f/30f) else 151.dp+(maxWidth-342.dp)*(33f/50f)).coerceIn(144.dp,184.dp)
    val info = (if(maxWidth <= 342.dp) 128.dp+(maxWidth-312.dp)*(23f/30f) else 151.dp+(maxWidth-342.dp)*(17f/50f)).coerceIn(128.dp,168.dp)
    Column(Modifier.width(info)) {
      Column(if (onSongInfo == null) Modifier else Modifier.fillMaxWidth()
        .clickable(onClickLabel = "查看和更换播放音源", onClick = onSongInfo)) {
      Box(Modifier.fillMaxWidth().height(geometry.title),contentAlignment=Alignment.CenterStart){MusicTrackTitle(song.name)}
      Spacer(Modifier.height(MprDesign.s8))
      Box(Modifier.fillMaxWidth().height(geometry.artist),contentAlignment=Alignment.CenterStart){MusicTrackArtist(song.artist)}
      }
      Spacer(Modifier.height(MprDesign.s32))
      PlayerTimeline(song.time,seek,rewinding,progress,liveProgress,geometry.time)
    }
    // The whole band scales to 80%; its centre follows the progress bar at every width.
    // Transparent touch targets remain at least 48dp high.
    Box(Modifier.align(Alignment.BottomStart).width(info).height(56.dp),contentAlignment=Alignment.Center) {
      val controlWidth=168.dp*0.8f
      Box(Modifier.width(controlWidth).height(56.dp)) {
        TrackStepButton(R.drawable.ms_previous,"上一首",Modifier.align(Alignment.CenterStart).offset(x=(-4.8).dp),visual=20.dp,onClick=previous)
        PlaybackButton(playing,Modifier.align(Alignment.Center),size=44.8.dp,enabled=hasQueue,onClick=toggle)
        TrackStepButton(R.drawable.ms_next,"下一首",Modifier.align(Alignment.CenterEnd).offset(x=4.8.dp),visual=20.dp,onClick=next)
      }
    }
    if(hasQueue) {
      val coverHitWidth=cover+24.dp+(maxWidth-cover-24.dp-info).coerceIn(0.dp,16.dp)
      CoverFlow(song,coverQueue,coverDirection,coverSession,cover,
        Modifier.align(Alignment.TopEnd).width(coverHitWidth).height(216.dp),previous,next,resolveCoverSong,onOpenCover)
      val heartX=maxWidth-cover-24.dp
      val heartY=cover*(164.56f/184f)
      Box(Modifier.offset(x=heartX,y=heartY).zIndex(2f)){
        FavoriteButton(favorite,song.identity.ifBlank{song.name},enabled=!favoriteBusy,onClick=like)
        favoriteNotice?.let{HomeFavoriteNotice(it)}
      }
    }
  }
}

@Composable private fun HomeFavoriteNotice(message:String){
  val offset=with(androidx.compose.ui.platform.LocalDensity.current){IntOffset(0,-30.dp.roundToPx())}
  androidx.compose.ui.window.Popup(
    alignment=Alignment.TopCenter,offset=offset,
    properties=androidx.compose.ui.window.PopupProperties(focusable=false,dismissOnBackPress=false,dismissOnClickOutside=false),
  ){
    Surface(shape=androidx.compose.foundation.shape.RoundedCornerShape(10.dp),color=Color.Black,contentColor=Color.White){
      Text(message,Modifier.padding(horizontal=10.dp,vertical=6.dp),fontSize=12.sp)
    }
  }
}

@Composable internal fun Entry(title:String,caption:String,icon:Int,modifier:Modifier,onClick:()->Unit) {
  Column(modifier) { MusicRule(color=MusicVisual.entryDivider)
    BoxWithConstraints(Modifier.fillMaxWidth().height(71.dp).quietClick(onClick=onClick)) {
      Row(Modifier.fillMaxWidth().offset(y=16.dp).height(20.dp).padding(horizontal=12.dp),verticalAlignment=Alignment.CenterVertically) {
        MusicAsset(icon,Modifier.size(20.dp));Spacer(Modifier.width(12.dp))
        MusicLabel(title,Modifier.weight(1f),size=13,line=20,weight=700,color=MusicVisual.heading)

      }
      MusicLabel(caption,Modifier.offset(x=44.dp,y=40.dp).width((maxWidth-44.dp).coerceAtLeast(80.dp)),size=10,maxLines=1,color=MusicVisual.caption)
    }
  }
}

@Composable private fun PlayerTimeline(
  time:String, seek:(Float)->Unit, rewinding:Boolean, progress:Float, liveProgress:(()->Float)?, timeHeight:Dp,
) {
  val shownProgress by androidx.compose.animation.core.animateFloatAsState(
    targetValue=if(rewinding)0f else (liveProgress?.invoke() ?: progress),
    animationSpec=if(rewinding)androidx.compose.animation.core.tween(260) else androidx.compose.animation.core.snap(),label="track rewind")
  val seconds=remember(time){time.split(':').fold(0L){total,part->total*60+(part.toLongOrNull()?:0L)}}
  MusicSeekBar(shownProgress,seek)
  Row(Modifier.fillMaxWidth().height(timeHeight),horizontalArrangement=Arrangement.SpaceBetween,verticalAlignment=Alignment.CenterVertically) {
    MusicLabel(musicTime((shownProgress*seconds).toLong()),size=11,color=MusicVisual.secondary,editorial=true)
    MusicLabel(time,size=11,color=MusicVisual.secondary,editorial=true)
  }
}
