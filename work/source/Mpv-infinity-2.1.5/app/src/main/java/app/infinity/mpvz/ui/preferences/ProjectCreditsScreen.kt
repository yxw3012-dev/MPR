/* SPDX-License-Identifier: AGPL-3.0-or-later */
package app.infinity.mpvz.ui.preferences

import android.content.Intent
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import androidx.core.net.toUri
import app.infinity.mpvz.presentation.Screen
import app.infinity.mpvz.ui.utils.LocalBackStack
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.serialization.Serializable
import me.zhanghai.compose.preference.Preference

@Serializable
object ProjectCreditsScreen : Screen {
  @Composable override fun Content() {
    val stack = LocalBackStack.current
    OriginalSettingsPage("开源与源码") {
      item {
        PreferenceCard {
          listOf(
            "来源与修改说明" to "legal/PROJECT-NOTICE.txt",
            "应用许可 · AGPL-3.0-or-later" to "licenses/Mpv-infinity-AGPL.txt",
            "第三方版权与许可" to "legal/THIRD-PARTY-NOTICES.txt",
            "运行依赖清单" to "legal/runtime-notices.txt",
            "原生库与素材来源" to "legal/NATIVE-AND-ASSETS.txt",
          ).forEachIndexed { index, (title, asset) ->
            if (index > 0) PreferenceDivider()
            Preference(title = { Text(title) }, onClick = { stack.add(ProjectNoticeScreen(title, asset)) })
          }
          PreferenceDivider()
          Preference(title = { Text("应用源码") }, onClick = { stack.add(SourceCodeScreen) })
        }
      }
    }
  }
}

@Serializable
data class ProjectNoticeScreen(val title: String, val asset: String) : Screen {
  @Composable override fun Content() {
    val context = LocalContext.current
    val text by produceState("", asset) {
      value = withContext(Dispatchers.IO) {
        runCatching { context.assets.open(asset).bufferedReader().use { it.readText() } }
          .getOrElse { "无法读取随附声明。" }
      }
    }
    OriginalSettingsPage(title) {
      items(text.chunked(5000).size) { index ->
        Text(text.substring(index * 5000, minOf(text.length, (index + 1) * 5000)), Modifier.padding(16.dp), style = MaterialTheme.typography.bodyMedium)
      }
    }
  }
}
