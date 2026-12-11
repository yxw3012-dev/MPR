/* SPDX-License-Identifier: AGPL-3.0-or-later */
package app.infinity.mpvz.ui.securefolder

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.clickable
import androidx.compose.foundation.verticalScroll
import androidx.compose.foundation.rememberScrollState
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import app.infinity.mpvz.R
import app.infinity.mpvz.preferences.SecureFolderPreferences
import app.infinity.mpvz.preferences.preference.collectAsState
import app.infinity.mpvz.presentation.Screen
import app.infinity.mpvz.ui.utils.LocalBackStack
import kotlinx.serialization.Serializable
import org.koin.compose.koinInject

@Serializable
data object PrivateLibrarySettingsScreen : Screen {
  @OptIn(ExperimentalMaterial3Api::class)
  @Composable
  override fun Content() {
    val preferences = koinInject<SecureFolderPreferences>()
    val enabled by preferences.protectionEnabled.collectAsState()
    val backstack = LocalBackStack.current
    var openAlbum by remember { mutableStateOf(false) }
    var setup by rememberSaveable { mutableStateOf(false) }
    var disable by remember { mutableStateOf(false) }
    var changePin by remember { mutableStateOf(false) }
    var changeQuestion by remember { mutableStateOf(false) }
    if (setup) {
      SecureFolderGateScreen.GateContent(onUnlocked = { setup = false }, forceSetup = true)
      BackHandler { setup = false }
      return
    }
    app.infinity.mpvz.ui.preferences.OriginalSettingsPage(stringResource(R.string.private_library_protection)) {
      item { app.infinity.mpvz.ui.preferences.PreferenceSectionHeader(stringResource(R.string.private_library_protection), englishTitle = "PRIVATE ALBUM") }
      item {
        app.infinity.mpvz.ui.preferences.PreferenceCard {
          me.zhanghai.compose.preference.Preference(title={Text("打开私密相册")},summary={Text("密码保护应用于这里的所有私密照片与视频")},onClick={openAlbum=true})
          app.infinity.mpvz.ui.preferences.PreferenceDivider()
          val protectedScreenshots by preferences.screenshotProtection.collectAsState()
          app.infinity.mpvz.ui.preferences.components.SwitchPreference(
            value=protectedScreenshots, onValueChange=preferences.screenshotProtection::set,
            title={Text(stringResource(R.string.image_screenshot_protection))},
            summary={Text(stringResource(R.string.image_screenshot_summary))})
          app.infinity.mpvz.ui.preferences.PreferenceDivider()
          app.infinity.mpvz.ui.preferences.components.SwitchPreference(
            value=enabled,onValueChange={if(it)setup=true else disable=true},
            title={Text(stringResource(R.string.private_library_protection))},
            summary={Text(stringResource(if(enabled)R.string.private_library_protection_on else R.string.private_library_protection_off))})
          if(enabled){
            app.infinity.mpvz.ui.preferences.PreferenceDivider()
            me.zhanghai.compose.preference.Preference(title={Text(stringResource(R.string.secure_folder_change_pin))},onClick={changePin=true})
            app.infinity.mpvz.ui.preferences.PreferenceDivider()
            me.zhanghai.compose.preference.Preference(title={Text(stringResource(R.string.secure_folder_change_security_question))},onClick={changeQuestion=true})
          }
        }
      }
    }
    if(openAlbum) {
      val context=androidx.compose.ui.platform.LocalContext.current
      LaunchedEffect(Unit){context.startActivity(android.content.Intent().setClassName(context,"app.infinity.mpvz.integration.GalleryPrivateActivity"));openAlbum=false}
    }
    ChangePinDialog(isOpen = changePin, preferences = preferences, onDismiss = { changePin = false }, onChanged = {})
    ChangeSecurityQuestionDialog(isOpen = changeQuestion, preferences = preferences, onDismiss = { changeQuestion = false }, onChanged = {})
    if (disable) {
      var pin by remember { mutableStateOf("") }
      var error by remember { mutableStateOf(false) }
      var showPin by remember { mutableStateOf(false) }
      AlertDialog(onDismissRequest = { disable = false },
        title = { Text(stringResource(R.string.private_library_disable_protection)) },
        text = { Column {
          Text(stringResource(R.string.private_library_disable_protection_message))
          PinField(value = pin, onValueChange = { pin = it.filter(Char::isDigit).take(4); error = false },
            showPin = showPin, onToggleShowPin = { showPin = !showPin }, label = stringResource(R.string.secure_folder_current_pin))
          if (error) Text(stringResource(R.string.secure_folder_error_incorrect_pin), color = MaterialTheme.colorScheme.error)
        } },
        confirmButton = { TextButton(onClick = {
          if (preferences.disableProtection(pin)) disable = false else error = true
        }) { Text(stringResource(R.string.secure_folder_save)) } },
        dismissButton = { TextButton(onClick = { disable = false }) { Text(stringResource(R.string.generic_cancel)) } },
      )
    }
  }
}
