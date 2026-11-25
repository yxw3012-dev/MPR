/* SPDX-License-Identifier: AGPL-3.0-or-later */
package app.infinity.mpvz.ui.library

import android.net.Uri
import android.widget.Toast
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import androidx.documentfile.provider.DocumentFile
import app.infinity.mpvz.ui.icons.Icon
import app.infinity.mpvz.ui.icons.Icons
import app.infinity.mpvz.presentation.Screen
import app.infinity.mpvz.ui.utils.LocalBackStack
import app.infinity.mpvz.ui.utils.popSafely
import kotlinx.coroutines.*
import kotlinx.serialization.Serializable

data class LibraryExport(val uri: Uri, val originalName: String, val mime: String)

/** Copies original bytes to a user-selected destination; never restores or removes the source. */
@Composable fun rememberLibraryExporter(): (List<LibraryExport>) -> Unit {
  val context = LocalContext.current
  val scope = rememberCoroutineScope()
  var pending by remember { mutableStateOf(emptyList<LibraryExport>()) }
  var copying by remember { mutableStateOf(false) }
  fun copy(uri: Uri, tree: Boolean) {
    val files = pending; pending = emptyList(); copying = true
    scope.launch {
      val result = withContext(Dispatchers.IO) {
        var success = 0
        for (file in files) {
          ensureActive()
          runCatching {
            val destination = if (tree) DocumentFile.fromTreeUri(context, uri)?.createFile(file.mime, file.originalName)?.uri else uri
            requireNotNull(destination)
            context.contentResolver.openInputStream(file.uri)?.use { input ->
              requireNotNull(context.contentResolver.openOutputStream(destination, "w")).use { output -> input.copyTo(output, 256 * 1024) }
            } ?: error("无法读取文件")
          }.onSuccess { success++ }
        }
        "已导出 $success 个文件" + if (success < files.size) "，${files.size - success} 个失败" else ""
      }
      copying = false; Toast.makeText(context, result, Toast.LENGTH_LONG).show()
    }
  }
  val single = rememberLauncherForActivityResult(ActivityResultContracts.CreateDocument("application/octet-stream")) { uri ->
    if (uri != null) copy(uri, false) else pending = emptyList()
  }
  val multiple = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocumentTree()) { uri ->
    if (uri != null) copy(uri, true) else pending = emptyList()
  }
  return { files ->
    if (!copying && pending.isEmpty() && files.isNotEmpty()) {
      pending = files.toList()
      if (files.size == 1) single.launch(files.single().originalName) else multiple.launch(null)
    }
  }
}

@Composable fun LibraryNameDialog(title: String, initial: String = "", onDismiss: () -> Unit, onSave: (String) -> Unit) {
  var name by remember(initial) { mutableStateOf(initial) }
  AlertDialog(onDismissRequest = onDismiss, title = { Text(title) }, text = {
    OutlinedTextField(value = name, onValueChange = { name = it.take(120) }, label = { Text("名称") }, singleLine = true)
  }, confirmButton = { TextButton(enabled = name.isNotBlank(), onClick = { onSave(name.trim()) }) { Text("保存") } },
    dismissButton = { TextButton(onClick = onDismiss) { Text("取消") } })
}

@Serializable data class LibraryDisplaySettings(val module: String = "all") : Screen {
  @Composable override fun Content() {
    val context = LocalContext.current
    val store = remember { LibraryMetadata.get(context) }
    val revision by store.revision.collectAsState()
    val grid = remember(revision) { store.unifiedGrid() }
    app.infinity.mpvz.ui.preferences.OriginalSettingsPage("显示布局") {
      item { app.infinity.mpvz.ui.preferences.PreferenceSectionHeader("显示布局") }
      item {
        app.infinity.mpvz.ui.preferences.PreferenceCard {
          me.zhanghai.compose.preference.ListPreference(
            value = grid, onValueChange = store::setUnifiedGrid, values = listOf(true, false),
            valueToText = { androidx.compose.ui.text.AnnotatedString(if (it) "网格" else "列表") },
            title = { Text("显示方式") }, summary = { Text(if (grid) "网格" else "列表", color = MaterialTheme.colorScheme.outline) })
        }
      }
    }
  }
}
