/* SPDX-License-Identifier: AGPL-3.0-or-later */
package app.infinity.mpvz.ui.browser.music

import androidx.compose.animation.core.animateDpAsState
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.tween
import androidx.compose.foundation.background
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsPressedAsState
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.*
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.compositeOver
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import app.infinity.mpvz.ui.browser.LocalNavigationBarHeight
import app.infinity.mpvz.ui.icons.AppIcon
import app.infinity.mpvz.ui.icons.Icon
import app.infinity.mpvz.ui.icons.Icons
import app.infinity.mpvz.ui.library.LibraryFile
import app.infinity.mpvz.ui.library.LibraryFolder
import app.infinity.mpvz.ui.library.LibraryHomeActions
import app.infinity.mpvz.ui.library.CollectionMosaic

/** Music-only home chrome. Browsing and file actions remain in LibraryBrowser. */
@Composable internal fun MusicHomeTabs(platform: Boolean, onSelect: (Boolean) -> Unit) {
  val offset by animateDpAsState(if (platform) 116.dp else 20.dp, tween(200), label = "music-tab")
  Box(Modifier.fillMaxWidth().padding(start = 16.dp)) {
    Row {
      listOf("歌曲", "平台").forEachIndexed { index, label ->
        val selected = platform == (index == 1)
        Tab(selected = selected, onClick = { onSelect(index == 1) }, modifier = Modifier.width(96.dp).height(48.dp),
          selectedContentColor = MaterialTheme.colorScheme.onSurface,
          unselectedContentColor = MaterialTheme.colorScheme.onSurfaceVariant,
          text = { Text(label, style = MaterialTheme.typography.titleMedium, fontWeight = if (selected) FontWeight.SemiBold else FontWeight.Medium) })
      }
    }
    Box(Modifier.align(Alignment.BottomStart).offset(x = offset).width(56.dp).height(3.dp)
      .background(MaterialTheme.colorScheme.onSurface, RoundedCornerShape(2.dp)))
  }
}

@Composable internal fun musicHomeFade(): Modifier {
  var visible by remember { mutableStateOf(false) }
  LaunchedEffect(Unit) { visible = true }
  val alpha by animateFloatAsState(if (visible) 1f else 0f, tween(180), label = "music-home-fade")
  return Modifier.alpha(alpha)
}

@Composable internal fun musicTint(accent: Color): Color = accent.copy(alpha = .065f).compositeOver(MaterialTheme.colorScheme.surfaceContainerLow)

/** Native ripple plus a restrained press response; no business state in this helper. */
@Composable internal fun musicPress(source: MutableInteractionSource): Modifier {
  val pressed by source.collectIsPressedAsState()
  val scale by animateFloatAsState(if (pressed) .98f else 1f, tween(140), label = "music-press")
  return Modifier.graphicsLayer { scaleX = scale; scaleY = scale }
}

@Composable internal fun MusicSongsHome(
  playlists: List<LibraryFolder>, filesForFolder: (String?) -> List<LibraryFile>,
  actions: LibraryHomeActions, busy: Boolean, state: LazyListState, playlistState: LazyListState,
) {
  val bottom = LocalNavigationBarHeight.current
  LazyColumn(Modifier.fillMaxSize().then(musicHomeFade()), state = state,
    contentPadding = PaddingValues(start = 16.dp, end = 16.dp, top = 16.dp, bottom = bottom + 24.dp),
    verticalArrangement = Arrangement.spacedBy(9.dp)) {
    item { MusicHomeHeading("我的音乐") }
    item { MusicCollectionRow("最近听过", filesForFolder(":recent"), Icons.RoundedFilled.History, Color(0xFFB77D35), !busy, { actions.openFolder(":recent") }) }
    item { MusicCollectionRow("我喜欢", filesForFolder(":favorite"), Icons.RoundedFilled.Favorite, Color(0xFFB45D68), !busy, { actions.openFolder(":favorite") }) }
    item { MusicCollectionRow("本地音乐", filesForFolder(":local"), Icons.RoundedFilled.Audiotrack, Color(0xFF527DA8), !busy, { actions.openFolder(":local") }, previews = false) }
    item { Row(Modifier.fillMaxWidth().padding(top = 12.dp), verticalAlignment = Alignment.CenterVertically) {
      Text("我的歌单", Modifier.weight(1f), style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.SemiBold)

    } }
    if (playlists.isEmpty()) item { app.infinity.mpvz.music.MusicEmptyState("my", "我的歌单") }
    item {
      LazyRow(state = playlistState, horizontalArrangement = Arrangement.spacedBy(10.dp), contentPadding = PaddingValues(bottom = 4.dp)) {
        item(key = "create") { MusicPlaylistCover(null, emptyList(), actions, busy) }
        items(playlists, key = { it.id }) { folder -> MusicPlaylistCover(folder, filesForFolder(folder.id), actions, busy) }
      }
    }

  }
}

@Composable private fun MusicHomeHeading(title: String) {
  Text(title, Modifier.padding(bottom = 3.dp), style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.SemiBold)
}

@Composable private fun MusicCollectionRow(title: String, files: List<LibraryFile>, icon: AppIcon, accent: Color,
  enabled: Boolean, onClick: () -> Unit, previews: Boolean = true, plain: Boolean = false) {
  val source = remember { MutableInteractionSource() }
  Surface(onClick = onClick, enabled = enabled, interactionSource = source,
    modifier = Modifier.fillMaxWidth().then(musicPress(source)), shape = RoundedCornerShape(18.dp),
    color = if (plain) MaterialTheme.colorScheme.surface else musicTint(accent)) {
    BoxWithConstraints {
      val previewLimit = if (maxWidth < 340.dp) 2 else 3
      Row(Modifier.fillMaxWidth().heightIn(min = 74.dp).padding(horizontal = 12.dp, vertical = 10.dp), verticalAlignment = Alignment.CenterVertically) {
        Box(Modifier.size(40.dp).background(accent.copy(alpha = .09f), RoundedCornerShape(12.dp)), contentAlignment = Alignment.Center) {
          Icon(icon, null, Modifier.size(24.dp), tint = accent)
        }
        Spacer(Modifier.width(12.dp))
        Column(Modifier.weight(1f)) {
          Text(title, style = MaterialTheme.typography.titleSmall, maxLines = 1, overflow = TextOverflow.Ellipsis)
          Text("${files.size} 首", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
        if (previews) Row(horizontalArrangement = Arrangement.spacedBy(2.dp)) {
          files.mapNotNull { it.artwork as? android.net.Uri }.distinct().take(previewLimit).forEach { uri ->
            LocalAlbumArtImage(uri, null, Modifier.size(30.dp).clip(RoundedCornerShape(8.dp)))
          }
        }
        Spacer(Modifier.width(6.dp))
        Icon(Icons.RoundedFilled.ChevronRight, null, Modifier.size(18.dp), tint = MaterialTheme.colorScheme.onSurfaceVariant)
      }
    }
  }
}

@OptIn(androidx.compose.foundation.ExperimentalFoundationApi::class)
@Composable private fun MusicPlaylistCover(folder: LibraryFolder?, files: List<LibraryFile>, actions: LibraryHomeActions, busy: Boolean) {
  var menu by remember { mutableStateOf(false) }
  Column(Modifier.width(96.dp).combinedClickable(enabled = !busy,
    onClick = { if (folder == null) actions.createFolder() else actions.openFolder(folder.id) },
    onLongClick = { if (folder != null) menu = true })) {
    Box(Modifier.fillMaxWidth().aspectRatio(1f).clip(RoundedCornerShape(14.dp))
      .background(MaterialTheme.colorScheme.surfaceContainerLow), contentAlignment = Alignment.Center) {
      if (folder != null) CollectionMosaic(files.take(4), Modifier.fillMaxSize()) { file, modifier ->
        LocalAlbumArtImage(file.artwork as? android.net.Uri, null, modifier)
      }
      else Icon(Icons.RoundedFilled.Add, "新建歌单", Modifier.size(28.dp), tint = MaterialTheme.colorScheme.onSurfaceVariant)
    }
    Text(folder?.let { "${it.name}（${files.size}）" } ?: "新建歌单", Modifier.fillMaxWidth().padding(top = 7.dp), style = MaterialTheme.typography.bodySmall,
      maxLines = 2, overflow = TextOverflow.Ellipsis)
    if (folder != null) DropdownMenu(expanded = menu, onDismissRequest = { menu = false }) {
      DropdownMenuItem(text = { Text("重命名") }, onClick = { menu = false; actions.renameFolder(folder.id) })
      DropdownMenuItem(text = { Text("删除") }, onClick = { menu = false; actions.deleteFolder(folder.id) })
    }
  }
}
