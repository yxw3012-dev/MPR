/* SPDX-License-Identifier: AGPL-3.0-or-later */
package app.infinity.mpvz.ui.library

import android.graphics.Bitmap
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.*
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import app.infinity.mpvz.domain.media.model.Video
import app.infinity.mpvz.domain.thumbnail.ThumbnailRepository
import app.infinity.mpvz.preferences.BrowserPreferences
import app.infinity.mpvz.preferences.preference.collectAsState
import app.infinity.mpvz.ui.icons.Icon
import app.infinity.mpvz.ui.icons.Icons
import app.infinity.mpvz.ui.reader.BookCoverModel
import app.infinity.mpvz.ui.reader.BookCoverInfo
import app.infinity.mpvz.ui.reader.BookArtworkRepository
import coil3.compose.AsyncImage
import org.koin.compose.koinInject

@Composable fun CollectionSectionHeader(title: String, grid: Boolean, onGrid: (Boolean) -> Unit,
  enabled: Boolean = true, options: List<CollectionSortOption> = emptyList(), sort: CollectionSort = CollectionSort("date"),
  expanded: Boolean = false, expandDownwards: Boolean = false, onMenu: () -> Unit = {}, onDismiss: () -> Unit = {}, onSort: (CollectionSort) -> Unit = {}, onSortSpace: suspend (Int) -> Unit = {}) {
  Row(Modifier.fillMaxWidth().padding(top = 12.dp, bottom = 4.dp), verticalAlignment = Alignment.CenterVertically) {
    Text(title, Modifier.weight(1f), style = MaterialTheme.typography.titleMedium, maxLines = 1, overflow = TextOverflow.Ellipsis)
    if (enabled) {
      IconButton(onClick = { onGrid(!grid) }, modifier = Modifier.size(48.dp)) {
        Icon(if (grid) Icons.RoundedFilled.GridView else Icons.RoundedFilled.ViewList,
          "$title · 切换为${if (grid) "列表" else "网格"}", modifier = Modifier.size(20.dp))
      }
      if (options.isNotEmpty()) Box {
        IconButton(onClick = onMenu, modifier = Modifier.size(48.dp)) {
          Icon(Icons.RoundedFilled.MoreVert, "$title · 排序", modifier = Modifier.size(20.dp))
        }
        if (expanded) CollectionSortMenu(options, sort, onSort, onDismiss, expandDownwards, onSortSpace)
      }
    }
  }
}

@Composable fun CollectionEmptyState(title: String, description: String, book: Boolean = false, folder: Boolean = false, recent: Boolean = false) {
  Column(Modifier.fillMaxWidth().heightIn(min = 144.dp).padding(horizontal = 24.dp, vertical = 20.dp),
    horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.Center) {
    CollectionEmptyIcon(when { recent -> CollectionEmptyKind.Recent; book -> CollectionEmptyKind.Books; folder -> CollectionEmptyKind.Categories; else -> CollectionEmptyKind.Media })
    Text(title, Modifier.padding(top = 12.dp, bottom = 4.dp), style = MaterialTheme.typography.titleSmall)
    Text(description, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
  }
}

/** Only composed thumbnails are requested. Video uses the existing disk/memory cache; Coil handles photos. */
@Composable fun CollectionArtwork(file: LibraryFile, modifier: Modifier = Modifier) {
  Box(modifier.clip(RoundedCornerShape(8.dp)).background(MaterialTheme.colorScheme.surfaceContainerHigh), contentAlignment = Alignment.Center) {
    Icon(when(file.kind) { "book" -> Icons.RoundedFilled.MenuBook; "video" -> Icons.RoundedFilled.Movie; "image" -> Icons.RoundedFilled.Palette; else -> Icons.RoundedFilled.Folder },
      null, tint = MaterialTheme.colorScheme.onSurfaceVariant, modifier = Modifier.size(22.dp))
    when (val art = file.artwork) {
      is Video -> {
        val repository = koinInject<ThumbnailRepository>()
        val preferences = koinInject<BrowserPreferences>(); val show by preferences.showVideoThumbnails.collectAsState()
        val pixels = with(LocalDensity.current) { 180.dp.roundToPx() }
        val bitmap by produceState<Bitmap?>(null, art.path, art.size, art.dateModified, show, pixels) {
          if (show) try { value = repository.getThumbnailFromMemory(art, pixels, pixels * 9 / 16)
            ?: repository.getThumbnail(art, pixels, pixels * 9 / 16) }
          catch (e: kotlinx.coroutines.CancellationException) { throw e }
          catch (_: Exception) { value = null }
        }
        bitmap?.let { Image(it.asImageBitmap(), null, Modifier.fillMaxSize(), contentScale = ContentScale.Crop) }
      }
      is BookCoverModel -> {
        val context = LocalContext.current
        val info by produceState<app.infinity.mpvz.ui.reader.BookCoverInfo?>(null, art) { value = BookArtworkRepository.get(context).load(art) }
        info?.cover?.let { AsyncImage(it, null, Modifier.fillMaxSize(), contentScale = ContentScale.Crop) }
      }
      null -> Unit
      else -> AsyncImage(art, null, Modifier.fillMaxSize(), contentScale = ContentScale.Crop)
    }
  }
}

@Composable fun CollectionFileCard(file: LibraryFile, grid: Boolean, selected: Boolean, onMore: () -> Unit) {
  val book = file.kind == "book"
  val context = LocalContext.current
  val bookInfo by produceState<BookCoverInfo?>(null, file.artwork) {
    val model = file.artwork as? BookCoverModel
    if (model != null) value = BookArtworkRepository.get(context).load(model)
  }
  val background = if (selected) MaterialTheme.colorScheme.secondaryContainer else MaterialTheme.colorScheme.surface
  @Composable fun thumbnail(modifier: Modifier) {
    Box(modifier) {
      CollectionArtwork(file, Modifier.fillMaxSize())
      if (file.kind == "video") Surface(color = MaterialTheme.colorScheme.scrim.copy(alpha = .7f),
        shape = RoundedCornerShape(4.dp), modifier = Modifier.align(Alignment.BottomEnd).padding(4.dp)) {
        Text("▶ ${file.duration.ifBlank { "视频" }}", Modifier.padding(horizontal = 4.dp, vertical = 2.dp),
          color = androidx.compose.ui.graphics.Color.White, style = MaterialTheme.typography.labelSmall)
      }
      if (selected) Surface(shape = MaterialTheme.shapes.small, color = MaterialTheme.colorScheme.primary,
        modifier = Modifier.align(Alignment.TopEnd).padding(4.dp)) { Icon(Icons.RoundedFilled.CheckCircle, "已选中", Modifier.size(22.dp)) }
    }
  }
  @Composable fun labels(modifier: Modifier) {
    Column(modifier) {
      Text(file.name, style = if (grid) MaterialTheme.typography.labelLarge else MaterialTheme.typography.bodyLarge,
        maxLines = if (grid) 2 else 1, overflow = TextOverflow.Ellipsis)
      val subtitle = file.author.takeIf { it.isNotBlank() } ?: bookInfo?.author?.takeIf { it.isNotBlank() } ?: file.subtitle
      if (subtitle.isNotBlank()) Text(subtitle, style = MaterialTheme.typography.bodySmall,
        color = MaterialTheme.colorScheme.onSurfaceVariant, maxLines = 1, overflow = TextOverflow.Ellipsis)
      if (book && file.progress != null) {
        LinearProgressIndicator(progress = { file.progress.coerceIn(0f, 1f) }, Modifier.fillMaxWidth().padding(top = 6.dp).height(3.dp))
        Text("已读 ${(file.progress * 100).toInt()}%", style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
      }
    }
  }
  if (grid) Column(Modifier.fillMaxWidth().background(background, RoundedCornerShape(8.dp)).padding(if (selected) 3.dp else 0.dp)) {
    thumbnail(Modifier.fillMaxWidth().aspectRatio(if (book) .68f else 1f))
    // Photo grids prioritize the image; names remain available in list and selection modes.
    if (book || selected) labels(Modifier.fillMaxWidth().padding(top = 6.dp, bottom = 8.dp))
  } else Column { Row(Modifier.fillMaxWidth().background(background, RoundedCornerShape(8.dp)).padding(vertical = 8.dp), verticalAlignment = Alignment.CenterVertically) {
    thumbnail(if (book) Modifier.width(48.dp).height(70.dp) else Modifier.width(if (file.kind == "video") 100.dp else 68.dp).height(68.dp))
    labels(Modifier.weight(1f).padding(horizontal = 12.dp))
    IconButton(onClick = onMore, modifier = Modifier.size(48.dp)) { Icon(Icons.RoundedFilled.MoreVert, "${file.name} · 操作", Modifier.size(20.dp)) }
  }
  app.infinity.mpvz.ui.components.QuietListDivider()
  }
}

@OptIn(androidx.compose.foundation.ExperimentalFoundationApi::class)
@Composable fun CollectionFolderCard(folder: LibraryFolder, files: List<LibraryFile>, grid: Boolean, busy: Boolean,
  onClick: () -> Unit, onRename: () -> Unit, onDelete: () -> Unit, onEarlier: (() -> Unit)?, onLater: (() -> Unit)?) {
  var menu by remember { mutableStateOf(false) }
  val photos = files.count { it.kind == "image" }; val videos = files.count { it.kind == "video" }
  val stats = if (photos + videos > 0 || folder.kind == "album") "${files.size} 项 · 照片 $photos · 视频 $videos" else "${files.size} 本"
  @Composable fun cover() {
    if (files.firstOrNull()?.kind == "book") CollectionArtwork(files.first(), Modifier.width(50.dp).height(74.dp))
    else CollectionMosaic(files, if (grid) Modifier.fillMaxWidth().aspectRatio(1f) else Modifier.size(74.dp))

  }
  @Composable fun more(showButton: Boolean) { Box {
    if (showButton) IconButton(enabled = !busy, onClick = { menu = true }, modifier = Modifier.size(48.dp)) {
      Icon(Icons.RoundedFilled.MoreVert, "${folder.name} · 分类操作", Modifier.size(20.dp))
    }
    DropdownMenu(menu, { menu = false }) {
      DropdownMenuItem(text = { Text("重命名") }, onClick = { menu = false; onRename() })
      onEarlier?.let { DropdownMenuItem(text = { Text("向前移动") }, onClick = { menu = false; it() }) }
      onLater?.let { DropdownMenuItem(text = { Text("向后移动") }, onClick = { menu = false; it() }) }
      DropdownMenuItem(text = { Text("删除") }, onClick = { menu = false; onDelete() })
    }
  } }
  Column(Modifier.fillMaxWidth().combinedClickable(enabled = !busy, onClick = onClick, onLongClick = { menu = true })
    .semantics { customActions = listOf(CustomAccessibilityAction("分类操作") { menu = true; true }) }) {
    if (grid) {
      // Same square 2x2 collage; fit the grid cell so adjacent previews keep the grid's 8dp gap.
      Text(folder.name, style = MaterialTheme.typography.titleSmall, maxLines = 1, overflow = TextOverflow.Ellipsis)
      Text("${files.size}", Modifier.padding(top = 2.dp, bottom = 6.dp), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
      Box { cover(); more(false) }
    } else {
      Row(Modifier.fillMaxWidth().padding(vertical = 10.dp), verticalAlignment = Alignment.CenterVertically) {
        cover()
        Column(Modifier.weight(1f).padding(horizontal = 12.dp)) {
          Text(folder.name, style = MaterialTheme.typography.titleSmall, maxLines = 1, overflow = TextOverflow.Ellipsis)
          Text(stats, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant, maxLines = 2)
        }
        more(true)
      }
      app.infinity.mpvz.ui.components.QuietListDivider()
    }
  }
}

/** Shared 2 x 2 geometry; each caller keeps its original thumbnail loader/cache. */
@Composable fun CollectionMosaic(files: List<LibraryFile>, modifier: Modifier = Modifier,
  artwork: @Composable (LibraryFile, Modifier) -> Unit = { file, cell -> CollectionArtwork(file, cell) }) {
  Column(modifier.clip(RoundedCornerShape(8.dp)), verticalArrangement = Arrangement.spacedBy(2.dp)) {
    repeat(2) { row -> Row(Modifier.weight(1f), horizontalArrangement = Arrangement.spacedBy(2.dp)) {
      repeat(2) { column ->
        Box(Modifier.weight(1f).fillMaxHeight().background(MaterialTheme.colorScheme.surfaceContainerHigh), contentAlignment = Alignment.Center) {
          files.getOrNull(row * 2 + column)?.let { artwork(it, Modifier.fillMaxSize()) }
          if (files.isEmpty() && row == 0 && column == 0) Icon(Icons.RoundedFilled.Folder, null, Modifier.size(18.dp), tint = MaterialTheme.colorScheme.onSurfaceVariant)
        }
      }
    } }
  }
}
