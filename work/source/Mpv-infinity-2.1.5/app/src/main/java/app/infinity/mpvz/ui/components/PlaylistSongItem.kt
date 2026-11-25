/* SPDX-License-Identifier: AGPL-3.0-or-later */
package app.infinity.mpvz.ui.components

import androidx.compose.foundation.background
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.*
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import app.infinity.mpvz.ui.icons.Icon
import app.infinity.mpvz.ui.icons.Icons
import java.util.Locale

fun playlistDuration(seconds: Long): String = when {
  seconds <= 0 -> ""
  seconds >= 3600 -> String.format(Locale.ROOT, "%d:%02d:%02d", seconds / 3600, seconds / 60 % 60, seconds % 60)
  else -> String.format(Locale.ROOT, "%02d:%02d", seconds / 60, seconds % 60)
}

/** Shared presentation only; the caller owns playback, selection, favorites and artwork caching. */
@OptIn(androidx.compose.foundation.ExperimentalFoundationApi::class)
@Composable fun PlaylistSongItem(title: String, artist: String, durationSeconds: Long, grid: Boolean,
  favorite: Boolean, selected: Boolean, enabled: Boolean, onClick: () -> Unit, onLongClick: () -> Unit,
  onFavorite: (() -> Unit)?, interactive: Boolean = true, artwork: @Composable () -> Unit) {
  val interaction = if (interactive) Modifier.combinedClickable(enabled = enabled, onClick = onClick, onLongClick = onLongClick) else Modifier
  val selectedColor = MaterialTheme.colorScheme.onSurface.copy(alpha = .065f)
  val duration = playlistDuration(durationSeconds)
  @Composable fun heart(overlay: Boolean) {
    if (onFavorite != null) IconButton(enabled = enabled, onClick = onFavorite, modifier = Modifier.size(48.dp)) {
      Box(Modifier.then(if (overlay) Modifier.size(27.dp).background(MaterialTheme.colorScheme.surface.copy(alpha = .88f), CircleShape) else Modifier), contentAlignment = Alignment.Center) {
        Icon(if (favorite) Icons.RoundedFilled.Favorite else Icons.RoundedFilled.FavoriteBorder,
          if (favorite) "取消收藏" else "收藏", Modifier.size(if (overlay) 18.dp else 20.dp),
          tint = if (favorite) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.onSurfaceVariant)
      }
    }
  }
  @Composable fun cover(modifier: Modifier) {
    Box(modifier.clip(RoundedCornerShape(if (grid) 14.dp else 11.dp)).background(MaterialTheme.colorScheme.surfaceContainerLow)) {
      artwork()
      if (selected) Box(Modifier.align(Alignment.TopStart).padding(5.dp).size(25.dp)
        .background(MaterialTheme.colorScheme.surface.copy(alpha = .9f), CircleShape), contentAlignment = Alignment.Center) {
        Icon(Icons.RoundedFilled.CheckCircle, "已选中", Modifier.size(20.dp))
      }
      if (grid) Box(Modifier.align(Alignment.TopEnd)) { heart(true) }
    }
  }
  val base = Modifier.fillMaxWidth().semantics { this.selected = selected }.then(interaction)
  if (grid) Column(base.clip(RoundedCornerShape(14.dp)).then(if (selected) Modifier.background(selectedColor) else Modifier)) {
    cover(Modifier.fillMaxWidth().aspectRatio(1f))
    Text(title, Modifier.padding(top = 6.dp, start = 2.dp, end = 2.dp), style = MaterialTheme.typography.bodyMedium, maxLines = 1, overflow = TextOverflow.Ellipsis)
    Row(Modifier.fillMaxWidth().padding(start = 2.dp, end = 2.dp, top = 2.dp, bottom = 4.dp), verticalAlignment = Alignment.CenterVertically) {
      Text(artist, Modifier.weight(1f), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant, maxLines = 1, overflow = TextOverflow.Ellipsis)
      if (duration.isNotBlank()) Text(duration, Modifier.padding(start = 6.dp), style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
    }
  } else Column { Row(base.then(if (selected) Modifier.background(selectedColor) else Modifier).heightIn(min = 74.dp)
    .padding(start = 16.dp, end = 4.dp, top = 9.dp, bottom = 9.dp), verticalAlignment = Alignment.CenterVertically) {
    cover(Modifier.size(54.dp))
    Spacer(Modifier.width(12.dp))
    Column(Modifier.weight(1f)) {
      Text(title, style = MaterialTheme.typography.bodyLarge, maxLines = 1, overflow = TextOverflow.Ellipsis)
      if (artist.isNotBlank()) Text(artist, style = MaterialTheme.typography.bodySmall.copy(fontSize = 13.sp), color = MaterialTheme.colorScheme.onSurfaceVariant, maxLines = 1, overflow = TextOverflow.Ellipsis)
    }
    if (duration.isNotBlank()) Text(duration, Modifier.padding(start = 8.dp), style = MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
    heart(false)
    if (onFavorite == null) Spacer(Modifier.width(12.dp))
  }
    QuietListDivider()
  }
}

@Composable fun PlaylistSongInformation(title: String, artist: String, album: String, durationSeconds: Long, identity: String, onDismiss: () -> Unit) {
  AlertDialog(onDismissRequest = onDismiss, title = { Text("歌曲信息") }, text = {
    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
      Text(title)
      if (artist.isNotBlank()) Text("歌手：$artist")
      if (album.isNotBlank()) Text("专辑：$album")
      playlistDuration(durationSeconds).takeIf { it.isNotBlank() }?.let { Text("时长：$it") }
      Text("歌曲标识：$identity", style = MaterialTheme.typography.bodySmall)
    }
  }, confirmButton = { TextButton(onClick = onDismiss) { Text("关闭") } })
}
