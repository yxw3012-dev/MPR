package app.infinity.mpvz.integration

import android.app.Application
import android.os.Bundle
import androidx.activity.compose.setContent
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.enableEdgeToEdge
import androidx.activity.result.contract.ActivityResultContracts
import androidx.appcompat.app.AppCompatActivity
import androidx.compose.runtime.*
import androidx.lifecycle.viewmodel.compose.viewModel
import androidx.navigation3.runtime.rememberNavBackStack
import app.infinity.mpvz.ui.images.PrivateImageViewModel
import app.infinity.mpvz.ui.library.AlbumBrowser
import app.infinity.mpvz.ui.library.AlbumCatalogViewModel
import app.infinity.mpvz.ui.securefolder.SecureFolderGateScreen
import app.infinity.mpvz.ui.securefolder.SecureFolderViewModel
import app.infinity.mpvz.ui.theme.MpvInfinityTheme
import app.infinity.mpvz.ui.utils.LocalBackStack
import app.infinity.mpvz.presentation.Screen
import app.infinity.mpvz.preferences.preference.collectAsState
import kotlinx.serialization.Serializable

/** Existing protected storage remains authoritative; public photo grants never expose it. */
class GalleryPrivateActivity:AppCompatActivity(){
  private var unlocked by mutableStateOf(false)
  override fun onCreate(savedInstanceState:Bundle?){
    super.onCreate(savedInstanceState);enableEdgeToEdge()
    setContent{MpvInfinityTheme{ app.infinity.mpvz.ui.theme.MprSettingsTheme {
      val preferences=org.koin.compose.koinInject<app.infinity.mpvz.preferences.SecureFolderPreferences>()
      val screenshotBlocked by preferences.screenshotProtection.collectAsState()
      DisposableEffect(screenshotBlocked){
        if(screenshotBlocked)window.addFlags(android.view.WindowManager.LayoutParams.FLAG_SECURE)
        else window.clearFlags(android.view.WindowManager.LayoutParams.FLAG_SECURE)
        onDispose{window.clearFlags(android.view.WindowManager.LayoutParams.FLAG_SECURE)}
      }
      @Suppress("UNCHECKED_CAST")
      val stack=rememberNavBackStack(PrivateAlbumScreen) as androidx.navigation3.runtime.NavBackStack<Screen>
      CompositionLocalProvider(LocalBackStack provides stack){
        androidx.activity.compose.BackHandler{if(!unlocked||stack.size<=1)finish()else stack.removeAt(stack.lastIndex)}
        val backend=remember{ManagedGalleryRepository.get(applicationContext,true)}
        DisposableEffect(backend){
          backend.videoLauncher={media->app.infinity.mpvz.utils.media.MediaUtils.playFile(media.uri,this@GalleryPrivateActivity,launchSource="secure_folder",title=media.name)}
          backend.settingsLauncher={startActivity(android.content.Intent(this@GalleryPrivateActivity,app.infinity.mpvz.MainActivity::class.java).putExtra("mediaspace_settings",true).putExtra("mediaspace_private_settings",true))}
          onDispose{backend.videoLauncher=null;backend.settingsLauncher=null}
        }
        com.mediaspace.prototype.PrivateGalleryHost(backend,unlocked,
          locked={SecureFolderGateScreen.GateContent(onUnlocked={unlocked=true})},onBack={finish()})
      }
    }}}
  }
  override fun onStop(){super.onStop();unlocked=false}
}
@Serializable private data object PrivateAlbumScreen:Screen{
  @Composable override fun Content(){}
}
