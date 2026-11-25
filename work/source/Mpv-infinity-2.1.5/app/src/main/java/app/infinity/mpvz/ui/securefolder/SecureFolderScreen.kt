/* SPDX-License-Identifier: AGPL-3.0-or-later */
package app.infinity.mpvz.ui.securefolder
import androidx.compose.runtime.Composable
import app.infinity.mpvz.presentation.Screen
import kotlinx.serialization.Serializable
@Serializable data object SecureFolderScreen : Screen {
  @Composable override fun Content() = LibraryContent()
  @Composable fun LibraryContent(isHome: Boolean = false, onAddDocuments: (() -> Unit)? = null) {
    app.infinity.mpvz.ui.library.PrivateVideoBrowser(onAddDocuments)
  }
}
