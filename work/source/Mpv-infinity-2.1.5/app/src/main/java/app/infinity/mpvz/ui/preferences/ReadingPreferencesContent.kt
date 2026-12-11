/* SPDX-License-Identifier: AGPL-3.0-or-later */
package app.infinity.mpvz.ui.preferences

import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.ui.text.AnnotatedString
import androidx.lifecycle.viewmodel.compose.viewModel
import app.infinity.mpvz.ui.preferences.components.SwitchPreference
import app.infinity.mpvz.ui.reader.BookLibraryViewModel
import me.zhanghai.compose.preference.ListPreference

@Composable
internal fun ReadingPreferencesContent() {
  val vm: BookLibraryViewModel = viewModel(key = "reader-settings")
  val size by vm.fontSize.collectAsState()
  val dark by vm.dark.collectAsState()
  OriginalSettingsPage("阅读") {
    item { PreferenceSectionHeader("文字阅读", index = 1,englishTitle="TEXT & READING") }
    item {
      PreferenceCard {
        ListPreference(value = size, onValueChange = vm::setFont,
          values = (14..34).toList(), valueToText = { AnnotatedString("$it sp") },
          title = { Text("文字大小") }, summary = { Text("$size sp", color = MaterialTheme.colorScheme.outline) })
        PreferenceDivider()
        SwitchPreference(value = dark, onValueChange = { if (it != dark) vm.toggleDark() },
          title = { Text("夜间阅读") }, summary = { Text("沿用阅读器现有的日间／夜间模式") })
      }
    }
  }
}
