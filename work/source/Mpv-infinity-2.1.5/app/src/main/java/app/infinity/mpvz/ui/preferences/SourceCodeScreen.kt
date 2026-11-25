/* SPDX-License-Identifier: AGPL-3.0-or-later */
package app.infinity.mpvz.ui.preferences

import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.ui.platform.LocalContext
import app.infinity.mpvz.presentation.Screen
import app.infinity.mpvz.ui.utils.LocalBackStack
import kotlinx.coroutines.*
import kotlinx.serialization.Serializable
import me.zhanghai.compose.preference.Preference

@Serializable
object SourceCodeScreen : Screen {
  @Composable override fun Content() {
    val context = LocalContext.current
    val stack = LocalBackStack.current
    val scope = rememberCoroutineScope()
    var saving by remember { mutableStateOf(false) }
    var result by remember { mutableStateOf("") }
    val export = rememberLauncherForActivityResult(ActivityResultContracts.CreateDocument("application/zip")) { uri ->
      if (uri != null) scope.launch {
        saving = true
        result = try {
          withContext(Dispatchers.IO) {
            context.assets.open("legal/MPR-source.zip").use { source ->
              checkNotNull(context.contentResolver.openOutputStream(uri, "w")).use { source.copyTo(it) }
            }
          }
          "应用源码已保存"
        } catch (e: CancellationException) {
          throw e
        } catch (_: Exception) {
          "保存失败，请重新选择位置"
        } finally {
          saving = false
        }
      }
    }
    OriginalSettingsPage("应用源码") {
      item {
        PreferenceCard {
          Preference(title = { Text(if (saving) "正在保存…" else "导出 P125 应用源码") },
            enabled = !saving, onClick = { export.launch("MPR-P125-source.zip") })
          PreferenceDivider()
          Preference(title = { Text("源码范围与构建说明") },
            onClick = { stack.add(ProjectNoticeScreen("源码与构建", "legal/SOURCE-NOTICE.txt")) })
          if (result.isNotEmpty()) Text(result)
        }
      }
    }
  }
}
