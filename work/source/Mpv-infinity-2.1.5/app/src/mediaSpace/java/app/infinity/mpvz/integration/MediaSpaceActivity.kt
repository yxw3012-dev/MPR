package app.infinity.mpvz.integration

import android.content.Intent
import app.infinity.mpvz.music.*
import app.infinity.mpvz.ui.player.PlaybackSession
import com.mediaspace.prototype.LocalAudioTrack
import com.mediaspace.prototype.SongVersionSheet
import com.mediaspace.prototype.VersionAction
import com.mediaspace.prototype.VersionChoice
import android.os.Bundle
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.result.contract.ActivityResultContracts
import androidx.appcompat.app.AppCompatActivity
import androidx.lifecycle.lifecycleScope
import kotlinx.coroutines.launch
import kotlinx.coroutines.async
import kotlinx.coroutines.CancellationException
import androidx.lifecycle.Lifecycle
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Modifier
import app.infinity.mpvz.ui.theme.MpvInfinityTheme
import app.infinity.mpvz.ui.player.MediaPlaybackService
import app.infinity.mpvz.ui.player.PlayerActivity
import com.mediaspace.prototype.MediaSpaceConnectedApp
import com.mediaspace.prototype.MPR_SETTINGS_ORIGIN_EXTRA
import com.mediaspace.prototype.MprModule

class MediaSpaceActivity : AppCompatActivity() {
  private var foreground by mutableStateOf(false)
  private var readingBackend:ConnectedReadingRepository?=null
  private var playerLaunchPending=false
  private var audioBackend:LocalAudioRepository?=null
  private var detachGallery: (() -> Unit)? = null
  private var detachLogin: (() -> Unit)? = null
  private var activeGallery:ManagedGalleryRepository?=null
  private var homepageEntranceReady by mutableStateOf(false)
  private var onlineBinding:DeferredOnlineBackend?=null
  private var appContent: (@Composable () -> Unit)? by mutableStateOf(null)
  private var loginResult:((Boolean)->Unit)?=null
  private val login=registerForActivityResult(ActivityResultContracts.StartActivityForResult()){result->loginResult?.invoke(result.resultCode==RESULT_OK);loginResult=null}
  override fun onCreate(savedInstanceState: Bundle?) {
    
    super.onCreate(savedInstanceState)
    

    if(android.os.Build.VERSION.SDK_INT>=31) splashScreen.setOnExitAnimationListener { it.remove() }
    enableEdgeToEdge()
    // Restore the app-scoped catalog off Main before either frontend requests it.
    val catalog = lifecycleScope.async(kotlinx.coroutines.Dispatchers.IO) {
      LocalAudioRepository.get(applicationContext)
    }
    onlineBinding=DeferredOnlineBackend(lifecycleScope)
    lifecycleScope.launch {
      kotlinx.coroutines.delay(32)
      catalog.await()
      try { val value=ConnectedOnlineRepository.prepare(applicationContext)
        value.loginLauncher={platform,web,onResult->loginResult=onResult;login.launch(Intent(this@MediaSpaceActivity,PlatformWebLoginActivity::class.java).putExtra("platform",platform).putExtra("web",web).putExtra("directWeb",web))}
        val registered = value.loginLauncher
        detachLogin = { if(value.loginLauncher === registered) value.loginLauncher=null }
        onlineBinding?.bind(value);
      } catch(e:CancellationException){throw e} catch(_:Exception){onlineBinding?.failed()}
    }
    setContent {
      var shown by rememberSaveable { mutableStateOf(savedInstanceState==null && intent.action==Intent.ACTION_MAIN) }
      var ready by remember { mutableStateOf(false) }
      LaunchedEffect(appContent) { if(appContent!=null) { withFrameNanos{};withFrameNanos{};ready=true; } }
      Box(Modifier.fillMaxSize()) {
        appContent?.invoke()
        if(shown) MprLaunchAnimation(ready=ready,onOpened={window.decorView.post { if(!isFinishing && !isDestroyed) lifecycleScope.launch { initializeContent(catalog.await()) } }},onFinished={shown=false})
      }
      LaunchedEffect(Unit) { if(!shown) initializeContent(catalog.await()) }
      LaunchedEffect(shown) { if(!shown){withFrameNanos{};withFrameNanos{};homepageEntranceReady=true} }
    }
  }
  private fun initializeContent(restored: LocalAudioRepository) {
    
    if(appContent!=null || isFinishing || isDestroyed)return
    val backend=restored.also{audioBackend=it}
    val reading=run{ConnectedReadingRepository(this)}.also{readingBackend=it}
    val gallery=run{ManagedGalleryRepository.get(applicationContext)}.also{activeGallery=it}
    gallery.videoLauncher={media->if(!playerLaunchPending&&lifecycle.currentState.isAtLeast(Lifecycle.State.RESUMED)){
      playerLaunchPending=true
      try{app.infinity.mpvz.utils.media.MediaUtils.playFile(media.uri,this,launchSource="mediaspace_gallery",title=media.name)}
      catch(_:RuntimeException){playerLaunchPending=false;android.widget.Toast.makeText(this,"视频打开失败，请检查文件访问权限",android.widget.Toast.LENGTH_SHORT).show()}
    }}
    gallery.privateLauncher={startActivity(Intent(this,GalleryPrivateActivity::class.java))}
    gallery.settingsLauncher={startActivity(Intent(this,app.infinity.mpvz.MainActivity::class.java).putExtra("mediaspace_settings",true).putExtra(MPR_SETTINGS_ORIGIN_EXTRA,MprModule.PHOTOS.name))}
    val video=gallery.videoLauncher
    val privateAlbum=gallery.privateLauncher
    val settings=gallery.settingsLauncher
    detachGallery = {
      if(gallery.videoLauncher === video) gallery.videoLauncher=null
      if(gallery.privateLauncher === privateAlbum) gallery.privateLauncher=null
      if(gallery.settingsLauncher === settings) gallery.settingsLauncher=null
    }
    val online=checkNotNull(onlineBinding)
    if(lifecycle.currentState.isAtLeast(Lifecycle.State.RESUMED))backend.onFrontendResumed()
    
    appContent = {
      var playlistShown by rememberSaveable { mutableStateOf(false) }
      var panelId by remember { mutableStateOf<String?>(null) }
      Box(Modifier.fillMaxSize()) {
      MediaSpaceConnectedApp(backend,onSongInfo={panelId=it.id},songOverlay={
        val state by backend.state.collectAsState()
        val question by MusicFeedback.pending.collectAsState()
        val track = state.tracks.firstOrNull { it.id == state.currentId }
        LaunchedEffect(state.currentId) { if (panelId != state.currentId) panelId=null }
        if (foreground && homepageEntranceReady && !playlistShown && track != null &&
            (panelId == track.id || question != null && track.uri.startsWith("lxmusic://"))) {
          key(track.id) { TrackOptions(track,panelId == track.id,question) { panelId=null } }
        }
      },gallery=gallery,reading=reading,entranceReady=homepageEntranceReady,
        onSettings={startActivity(Intent(this@MediaSpaceActivity,app.infinity.mpvz.MainActivity::class.java).putExtra("mediaspace_settings",true).putExtra(MPR_SETTINGS_ORIGIN_EXTRA,MprModule.MUSIC.name))},
        onFullPlayer={backend.prepareFullPlayer{track->
          if(playerLaunchPending||!lifecycle.currentState.isAtLeast(Lifecycle.State.RESUMED))return@prepareFullPlayer
          playerLaunchPending=true
          try {
          startActivity(Intent(this@MediaSpaceActivity,PlayerActivity::class.java).apply {
            action=MediaPlaybackService.ACTION_OPEN_PLAYER
            putExtra("uri",track.uri);putExtra("title",track.title);putExtra("media_identifier",track.id)
            putExtra("is_audio",true);putExtra("media_library_audio",true);putExtra("internal_launch",true)
            putExtra("launch_source","mediaspace_cover")
            addFlags(Intent.FLAG_ACTIVITY_SINGLE_TOP or Intent.FLAG_ACTIVITY_CLEAR_TOP)
          })
          }catch(e:RuntimeException){playerLaunchPending=false;throw e}
        }},online=online,onPlaylist={if(backend.state.value.queue.isNotEmpty())playlistShown=true})
        if(playlistShown)MpvInfinityTheme(showCustomThemeBackdrop=false) {
          MediaSpacePlaylist(backend){playlistShown=false}
        }

      }
    }
  }
  override fun onPause() {
    foreground = false
    super.onPause()
  }
  override fun onResume() {
    super.onResume()
    foreground = true
    playerLaunchPending=false
    readingBackend?.refresh()
    activeGallery?.refresh()
    audioBackend?.onFrontendResumed()
  }
  override fun onStop() {
    audioBackend?.onFrontendStopped(isChangingConfigurations)
    
    super.onStop()
  }
  override fun onDestroy(){detachGallery?.invoke();detachLogin?.invoke();loginResult=null;super.onDestroy()}
}





@Composable private fun TrackOptions(track:LocalAudioTrack, opened:Boolean, pending:MusicQuestion?, close:()->Unit) {
  val context=androidx.compose.ui.platform.LocalContext.current
  if(!track.uri.startsWith("lxmusic://")) {
    if(opened) SongVersionSheet(track,"本地音乐",track.album.orEmpty(),false,close,
      primary=VersionAction("完成",close))
  } else {
    val repo=remember { OnlineMusic.get(context) }
    val selected by repo.playbackRequests.selection.collectAsState()
    val ticket=selected?.takeIf { it.identity==track.uri }
    if(ticket==null) {
      if(opened) SongVersionSheet(track,"当前没有在线播放任务","请重新点播这首歌",false,close,
        primary=VersionAction("完成",close))
    } else {
      key(ticket.id) {
        val source by ticket.visibleSource.collectAsState()
        val stable by ticket.stableSource.collectAsState()
        val failed by ticket.failureSignal.collectAsState()
        val settings by repo.options.collectAsState()
        val prompt=pending?.takeIf { it.ticket==ticket.id && it.evidence===source?.memory }
        if(opened || prompt!=null) {
          fun dismiss() { MusicFeedback.clear(ticket.id); close() }
          val resolved=source?.resolved
          val evidence=source?.memory
          val song=repo.find(ticket.identity)
          val revision=source?.revision
          val snapshot=repo.resolutionSnapshot()
          val memoryKey=song?.let { original -> snapshot.audioCacheScope?.let { MusicPlaybackMemory.key(it.accountEpoch,original) } }
          val ready=memoryKey!=null && revision==snapshot.revision && song?.platform!="bili" &&
            (evidence==null || evidence.key==memoryKey)
          val bili=settings.playbackFamilies.bili
          val part=evidence?.part
          val history=if(ready) repo.routeMemory.get(requireNotNull(memoryKey)) else SongRoutes()
          val audition=ticket.run.audition!=null
          val confirmed=part!=null && history.preferred==part
          val bound=part!=null && history.bound==part
          val canChoose=ready && bili && part!=null && source===stable && !failed
          val auto=!opened
          if(!auto || canChoose) {
            fun notifyUser(message:String) {
              android.widget.Toast.makeText(context,message,android.widget.Toast.LENGTH_SHORT).show()
            }
            fun change(message:String,replay:Boolean=false,transform:(SongRoutes)->SongRoutes) {
              val current=source
              if(!ready || memoryKey==null || current==null ||
                  !repo.updateChoice(ticket,memoryKey,current,transform)) {
                notifyUser("歌曲或音源已变化，请重新打开")
              } else if(replay) {
                if(!PlaybackSession.selectVersion(ticket,null)) notifyUser("请重新点播")
              } else notifyUser(message)
              dismiss()
            }
            val sourceName=when {
              failed -> "播放失败"
              source==null -> "正在解析音源…"
              source?.local!=null -> if(source?.cacheKey!=null)"本地缓存" else "已下载音乐"
              resolved?.source=="bilibili" -> when {
                bound -> "B 站 · 已绑定"
                confirmed -> "B 站 · 已记住"
                audition -> "B 站 · 试听中"
                else -> "B 站"
              }
              resolved?.source?.startsWith("account.")==true -> "官方直连"
              else -> "第三方音源"
            }
            val detail=listOfNotNull(resolved?.song?.title,
              if(audition && !bound && !canChoose && !failed)"稳定播放 10 秒后可确认绑定" else null,
              if(!bili && ready)"B 站已关闭，可在音源管理中开启" else null,
              if(history.bound!=null && !bound && !audition)"本次临时换源，原绑定已保留" else null
            ).joinToString("\n")
            val actions=mutableListOf<VersionAction>()
            if(history.bound!=null) actions+=VersionAction("解除绑定"){change("已解除绑定"){it.copy(bound=null)}}
            if(history.preferred!=null) actions+=VersionAction("取消版本记忆"){change("已取消记忆"){it.copy(preferred=null)}}
            if(history.denied.isNotEmpty()) actions+=VersionAction("允许重新匹配已排除版本"){change("已恢复候选"){it.copy(denied=emptySet())}}
            if(history.bound!=null || history.preferred!=null || history.recent.isNotEmpty())
              actions+=VersionAction("恢复自动选择"){change("已恢复自动选择"){it.resetChoices()}}
            if(audition && !bound) actions+=VersionAction("结束试听，恢复播放"){PlaybackSession.selectVersion(ticket,null);dismiss()}
            if(failed) actions+=VersionAction("重新尝试"){PlaybackSession.selectVersion(ticket,null);dismiss()}
            val main=when {
              !canChoose || part==null || bound -> null
              audition || confirmed -> VersionAction("确认绑定"){change("已绑定此版本"){it.bind(part)}}
              else -> VersionAction("记住此版本"){change("已记住此版本"){it.feedback(part,true)}}
            }
            val other=if(canChoose && part!=null && !bound && !audition) VersionAction("换一个"){
              change("",true){it.feedback(part,false)}
            } else null
            val videos=remember { mutableListOf<OnlineSong>() }
            val parts=remember { mutableListOf<OnlineSong>() }
            val lookup:(suspend (String,Int?)->List<VersionChoice>)?=if(!ready || !bili) null else { query,index ->
              repo.playbackRequests.using(ticket) {
                repo.usingResolution(snapshot) {
                  val rows=if(index==null) {
                    val bv=pastedBvid(query)
                    require(bv!=null || ("://" !in query && !query.startsWith("BV")))
                    val result=if(bv!=null) listOf(OnlineSong("bili",bv,bv,"")) else repo.bilibili.search(query,1).songs
                    videos.apply { clear();addAll(result) }
                  } else {
                    val result=repo.bilibili.selectableParts(videos[index])
                    parts.apply { clear();addAll(result) }
                  }
                  rows.mapIndexed { i,row ->
                    val seconds=row.duration.toInt()
                    val length=if(seconds>0)"%d:%02d".format(seconds/60,seconds%60) else ""
                    VersionChoice(row.title,listOf(row.artist,length).filter{it.isNotBlank()}.joinToString(" · "),i)
                  }
                }
              }
            }
            key(ready,bili) {
              SongVersionSheet(track,sourceName,detail,auto,::dismiss,main,other,actions,lookup,
                platformName=if(failed || source?.local!=null) null else playbackPlatformName(resolved)) { index ->
                val candidate=parts.getOrNull(index)
                if(candidate==null || !PlaybackSession.selectVersion(ticket,candidate)) notifyUser("无法开始试听，请重试")
              }
            }
          }
        }
      }
    }
  }
}
