package app.infinity.mpvz.integration

import android.content.Intent
import android.os.Bundle
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.result.contract.ActivityResultContracts
import androidx.appcompat.app.AppCompatActivity
import androidx.lifecycle.lifecycleScope
import kotlinx.coroutines.launch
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
  private var activeGallery:ManagedGalleryRepository?=null
  private var activeOnline:ConnectedOnlineRepository?=null
  private var homepageEntranceReady by mutableStateOf(false)
  private var onlineBinding:DeferredOnlineBackend?=null
  private var appContent: (@Composable () -> Unit)? by mutableStateOf(null)
  private var loginResult:((Boolean)->Unit)?=null
  private val login=registerForActivityResult(ActivityResultContracts.StartActivityForResult()){result->loginResult?.invoke(result.resultCode==RESULT_OK);loginResult=null}
  override fun onCreate(savedInstanceState: Bundle?) {
    
    super.onCreate(savedInstanceState)
    

    if(android.os.Build.VERSION.SDK_INT>=31) splashScreen.setOnExitAnimationListener { it.remove() }
    enableEdgeToEdge()
    onlineBinding=DeferredOnlineBackend(lifecycleScope)
    lifecycleScope.launch {
      kotlinx.coroutines.delay(32)
      try { val value=ConnectedOnlineRepository.prepare(applicationContext); activeOnline=value
        value.loginLauncher={platform,web,onResult->loginResult=onResult;login.launch(Intent(this@MediaSpaceActivity,PlatformWebLoginActivity::class.java).putExtra("platform",platform).putExtra("web",web).putExtra("directWeb",web))}
        onlineBinding?.bind(value);
      } catch(e:CancellationException){throw e} catch(_:Exception){onlineBinding?.failed()}
    }
    setContent {
      var shown by rememberSaveable { mutableStateOf(savedInstanceState==null && intent.action==Intent.ACTION_MAIN) }
      var ready by remember { mutableStateOf(false) }
      LaunchedEffect(appContent) { if(appContent!=null) { withFrameNanos{};withFrameNanos{};ready=true; } }
      Box(Modifier.fillMaxSize()) {
        appContent?.invoke()
        val question by app.infinity.mpvz.music.MusicFeedback.pending.collectAsState()
        if (foreground && !shown) question?.let { prompt ->
          DisposableEffect(prompt) {
            val dialog = androidx.appcompat.app.AlertDialog.Builder(this@MediaSpaceActivity)
              .setTitle("这是你要听的版本吗？")
              .setMessage(prompt.evidence.title.take(96) + "\nB 站 · " + prompt.evidence.candidate.take(160))
              .setPositiveButton("记住此音源") { _, _ ->
                app.infinity.mpvz.ui.player.PlaybackSession.answerMusicVersion(prompt, true)
              }
              .setNegativeButton("不对，换一个") { _, _ ->
                app.infinity.mpvz.ui.player.PlaybackSession.answerMusicVersion(prompt, false)
              }
              .setNeutralButton("暂不判断") { _, _ -> app.infinity.mpvz.music.MusicFeedback.clear(prompt.ticket) }
              .setOnCancelListener { app.infinity.mpvz.music.MusicFeedback.clear(prompt.ticket) }
              .show()
            onDispose { dialog.dismiss() }
          }
        }
        if(shown) MprLaunchAnimation(ready=ready,onOpened={window.decorView.post { if(!isFinishing && !isDestroyed) initializeContent() }},onFinished={shown=false})
      }
      LaunchedEffect(Unit) { if(!shown) initializeContent() }
      LaunchedEffect(shown) { if(!shown){withFrameNanos{};withFrameNanos{};homepageEntranceReady=true} }
    }
  }
  private fun initializeContent() {
    
    if(appContent!=null)return
    val backend=run{LocalAudioRepository.get(applicationContext)}.also{audioBackend=it}
    val reading=run{ConnectedReadingRepository(this)}.also{readingBackend=it}
    val gallery=run{ManagedGalleryRepository.get(applicationContext)}.also{activeGallery=it}
    gallery.videoLauncher={media->if(!playerLaunchPending&&lifecycle.currentState.isAtLeast(Lifecycle.State.RESUMED)){
      playerLaunchPending=true
      try{app.infinity.mpvz.utils.media.MediaUtils.playFile(media.uri,this,launchSource="mediaspace_gallery",title=media.name)}
      catch(_:RuntimeException){playerLaunchPending=false;android.widget.Toast.makeText(this,"视频打开失败，请检查文件访问权限",android.widget.Toast.LENGTH_SHORT).show()}
    }}
    gallery.privateLauncher={startActivity(Intent(this,GalleryPrivateActivity::class.java))}
    gallery.settingsLauncher={startActivity(Intent(this,app.infinity.mpvz.MainActivity::class.java).putExtra("mediaspace_settings",true).putExtra(MPR_SETTINGS_ORIGIN_EXTRA,MprModule.PHOTOS.name))}
    val online=checkNotNull(onlineBinding)
    if(lifecycle.currentState.isAtLeast(Lifecycle.State.RESUMED))backend.onFrontendResumed()
    
    appContent = {
      var playlistShown by rememberSaveable { mutableStateOf(false) }
      Box(Modifier.fillMaxSize()) {
      MediaSpaceConnectedApp(backend,gallery=gallery,reading=reading,entranceReady=homepageEntranceReady,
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
  override fun onDestroy(){activeGallery?.apply{videoLauncher=null;privateLauncher=null;settingsLauncher=null};activeOnline?.loginLauncher=null;loginResult=null;super.onDestroy()}
}



