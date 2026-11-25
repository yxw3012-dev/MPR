/* SPDX-License-Identifier: AGPL-3.0-or-later */
package app.infinity.mpvz.ui.components

import androidx.activity.compose.BackHandler
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.tween
import androidx.compose.foundation.background
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.platform.LocalSoftwareKeyboardController
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import app.infinity.mpvz.ui.icons.Icon
import app.infinity.mpvz.ui.icons.Icons

/** One input and keyboard contract for album, reading and music search. */
@Composable fun SearchHeader(query: String, onQueryChange: (String) -> Unit,
  onBack: () -> Unit, placeholder: String, onSearch: (String) -> Unit = {}) {
  val focus = remember { FocusRequester() }
  val keyboard = LocalSoftwareKeyboardController.current
  val focusManager = LocalFocusManager.current
  val imeVisible = WindowInsets.ime.getBottom(LocalDensity.current) > 0
  fun leave() { keyboard?.hide(); focusManager.clearFocus(); onBack() }
  BackHandler { if (imeVisible) keyboard?.hide() else leave() }
  var entered by remember { mutableStateOf(false) }
  LaunchedEffect(Unit) { entered = true; withFrameNanos { }; focus.requestFocus(); keyboard?.show() }
  val opacity by animateFloatAsState(if (entered) 1f else 0f, tween(180), label = "search_header")
  Row(Modifier.fillMaxWidth().windowInsetsPadding(WindowInsets.statusBars.only(WindowInsetsSides.Top))
    .padding(horizontal = 16.dp, vertical = 8.dp).graphicsLayer { alpha = opacity },
    verticalAlignment = Alignment.CenterVertically) {
    IconButton(onClick = ::leave, modifier = Modifier.size(48.dp)) {
      Icon(Icons.RoundedFilled.ArrowBack, "退出搜索", Modifier.size(24.dp))
    }
    Spacer(Modifier.width(4.dp))
    Surface(Modifier.weight(1f), shape = RoundedCornerShape(18.dp), color = MaterialTheme.colorScheme.surfaceContainerHigh) {
      Row(Modifier.heightIn(min = 52.dp).padding(start = 14.dp, end = 2.dp), verticalAlignment = Alignment.CenterVertically) {
        BasicTextField(query, onQueryChange, modifier = Modifier.weight(1f).focusRequester(focus), singleLine = true,
          textStyle = MaterialTheme.typography.bodyLarge.copy(fontSize = 16.sp, color = MaterialTheme.colorScheme.onSurface),
          cursorBrush = SolidColor(MaterialTheme.colorScheme.onSurface),
          keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Text, imeAction = ImeAction.Search),
          keyboardActions = KeyboardActions(onSearch = { onSearch(query); keyboard?.hide() }),
          decorationBox = { input -> Box(Modifier.fillMaxWidth(), contentAlignment = Alignment.CenterStart) {
            if (query.isEmpty()) Text(placeholder, style = MaterialTheme.typography.bodyLarge.copy(fontSize = 16.sp),
              color = MaterialTheme.colorScheme.onSurfaceVariant, maxLines = 1, overflow = TextOverflow.Ellipsis)
            input()
          } })
        if (query.isNotEmpty()) IconButton(onClick = { onQueryChange(""); focus.requestFocus(); keyboard?.show() }, modifier = Modifier.size(48.dp)) {
          Icon(Icons.RoundedFilled.Close, "清空搜索", Modifier.size(20.dp))
        } else Spacer(Modifier.width(12.dp))
      }
    }
  }
}

@Composable fun SearchEmptyState(hasQuery: Boolean) {
  Column(Modifier.fillMaxWidth().padding(horizontal = 24.dp, vertical = 40.dp),
    horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.spacedBy(8.dp)) {
    Icon(Icons.RoundedFilled.Search, null, Modifier.size(32.dp), tint = MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = .6f))
    Text(if (hasQuery) "没有找到相关内容" else "输入关键词开始搜索", style = MaterialTheme.typography.titleSmall)
    if (hasQuery) Text("尝试更换关键词。", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
  }
}

/** Only search rows use this layout; homepage and platform rows keep their own presentation. */
@OptIn(androidx.compose.foundation.ExperimentalFoundationApi::class)
@Composable fun MusicSearchResultRow(title: String, subtitle: String, favorite: Boolean, onFavorite: (() -> Unit)?,
  onClick: () -> Unit, onLongClick: () -> Unit, onMore: () -> Unit, artwork: @Composable () -> Unit,
  modifier: Modifier = Modifier, enabled: Boolean = true, selected: Boolean = false, interactive: Boolean = true,
  showMore: Boolean = true, moreContent: (@Composable () -> Unit)? = null) {
  Row(modifier.fillMaxWidth().then(if (selected) Modifier.background(MaterialTheme.colorScheme.surfaceContainerHighest) else Modifier)
    .then(if (interactive) Modifier.combinedClickable(enabled = enabled, onClick = onClick, onLongClick = onLongClick) else Modifier)
    .padding(horizontal = 16.dp, vertical = 8.dp).semantics { this.selected = selected }, verticalAlignment = Alignment.CenterVertically) {
    Box(Modifier.size(52.dp).clip(RoundedCornerShape(11.dp)).background(MaterialTheme.colorScheme.surfaceContainerHigh), contentAlignment = Alignment.Center) {
      artwork()
      if (selected) Icon(Icons.RoundedFilled.CheckCircle, "已选中", Modifier.size(22.dp).align(Alignment.TopEnd))
    }
    Column(Modifier.weight(1f).padding(start = 12.dp, end = 4.dp)) {
      Text(title, style = MaterialTheme.typography.bodyLarge, maxLines = 1, overflow = TextOverflow.Ellipsis)
      if (subtitle.isNotBlank()) Text(subtitle, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant,
        maxLines = 1, overflow = TextOverflow.Ellipsis)
    }
    if (onFavorite != null) IconButton(enabled = enabled, onClick = onFavorite, modifier = Modifier.size(48.dp)) {
      Icon(if (favorite) Icons.RoundedFilled.Favorite else Icons.RoundedFilled.FavoriteBorder,
        if (favorite) "取消收藏" else "收藏", Modifier.size(20.dp), tint = if (favorite) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.onSurfaceVariant)
    }
    if (showMore && moreContent != null) moreContent()
    else if (showMore) IconButton(enabled = enabled, onClick = onMore, modifier = Modifier.size(48.dp)) {
      Icon(Icons.RoundedFilled.MoreVert, "歌曲操作", Modifier.size(20.dp))
    }
  }
}
