/* SPDX-License-Identifier: AGPL-3.0-or-later */
package app.infinity.mpvz.ui.securefolder

import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.platform.LocalContext
import app.infinity.mpvz.preferences.preference.collectAsState
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner

/** Authentication belongs to the home tab, not to the root navigation stack. */
@Composable
fun PrivateLibraryHome(isActive: Boolean = true, images: Boolean = false) {
  var unlocked by remember { mutableStateOf(false) }
  var generation by remember { mutableIntStateOf(0) }
  val lifecycle = LocalLifecycleOwner.current.lifecycle
  val context = LocalContext.current
  val viewModel: SecureFolderViewModel = androidx.lifecycle.viewmodel.compose.viewModel(
    factory = SecureFolderViewModel.factory(context.applicationContext as android.app.Application),
  )
  val protectionEnabled by viewModel.preferences.protectionEnabled.collectAsState()
  val imageViewModel: app.infinity.mpvz.ui.images.PrivateImageViewModel = androidx.lifecycle.viewmodel.compose.viewModel()
  val imagePicker = androidx.activity.compose.rememberLauncherForActivityResult(
    androidx.activity.result.contract.ActivityResultContracts.OpenMultipleDocuments(), imageViewModel::importDocuments)
  val imageExporter = androidx.activity.compose.rememberLauncherForActivityResult(
    app.infinity.mpvz.ui.images.ImageExportContract(), imageViewModel::exportDocument)
  val imageTreeExporter = androidx.activity.compose.rememberLauncherForActivityResult(
    androidx.activity.result.contract.ActivityResultContracts.OpenDocumentTree(), imageViewModel::exportTree)

  val albumCatalog: app.infinity.mpvz.ui.library.AlbumCatalogViewModel = androidx.lifecycle.viewmodel.compose.viewModel()
  val albumPicker = androidx.activity.compose.rememberLauncherForActivityResult(
    androidx.activity.result.contract.ActivityResultContracts.OpenMultipleDocuments(),
  ) { uris -> albumCatalog.importDocuments(uris, viewModel, imageViewModel) }

  // Keep this registered while the picker backgrounds and locks the library content.
  val documentPicker = androidx.activity.compose.rememberLauncherForActivityResult(
    contract = androidx.activity.result.contract.ActivityResultContracts.OpenMultipleDocuments(),
  ) { uris -> viewModel.importDocuments(uris) }

  DisposableEffect(lifecycle) {
    val observer = LifecycleEventObserver { _, event ->
      if (event == Lifecycle.Event.ON_STOP) {
        // A device-credential prompt can stop the already-locked host. Its successful
        // authentication must still be accepted when the host returns to STARTED.
        if (unlocked) generation++
        unlocked = false
      }
    }
    lifecycle.addObserver(observer)
    onDispose {
      lifecycle.removeObserver(observer)
    }
  }

  LaunchedEffect(isActive) {
    if (!isActive) {
      generation++
      unlocked = false
    }
  }
  LaunchedEffect(protectionEnabled) {
    // Initial composition is already locked. Do not invalidate the first biometric
    // prompt; invalidate an authenticated entry only when its protection changes.
    if (unlocked) {
      generation++
      unlocked = false
    }
  }
  if (!isActive) return

  if (!protectionEnabled || unlocked) {
    if (images) app.infinity.mpvz.ui.images.PrivateImageLibrary(imageViewModel,
      onImport = { imageViewModel.prepareImport(); imagePicker.launch(arrayOf("image/jpeg", "image/png", "image/webp")) },
      onExport = { items ->
        imageViewModel.prepareExport(items)
        if (items.size == 1) imageExporter.launch(items.single()) else imageTreeExporter.launch(null)
      }) else app.infinity.mpvz.ui.library.AlbumBrowser(
      onImport = { albumPicker.launch(arrayOf("video/*", "image/jpeg", "image/png", "image/webp")) },
    )
  } else {
    val authenticationGeneration = generation
    SecureFolderGateScreen.GateContent(onUnlocked = {
      if (authenticationGeneration == generation && lifecycle.currentState.isAtLeast(Lifecycle.State.STARTED)) {
        unlocked = true
      }
    })
  }
}
