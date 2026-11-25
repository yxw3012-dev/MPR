/* SPDX-License-Identifier: AGPL-3.0-or-later */
package app.infinity.mpvz.ui.preferences
import androidx.compose.runtime.Composable
import app.infinity.mpvz.presentation.Screen
import kotlinx.serialization.Serializable
@Serializable object MediaServersPreferencesScreen : Screen {
  @Composable override fun Content() { SettingsCategoryScreen(SettingsCategory.MUSIC).Content() }
}
