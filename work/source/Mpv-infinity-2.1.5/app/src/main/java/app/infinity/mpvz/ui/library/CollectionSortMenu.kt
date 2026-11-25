/* SPDX-License-Identifier: AGPL-3.0-or-later */
package app.infinity.mpvz.ui.library

import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.tween
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.setValue
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.withFrameNanos
import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.rememberTextMeasurer
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.*
import androidx.compose.ui.window.Popup
import androidx.compose.ui.window.PopupPositionProvider
import androidx.compose.ui.window.PopupProperties
import app.infinity.mpvz.ui.browser.LocalNavigationBarHeight

/** The transparent popup owns no surface: each of the four children is its own capsule. */
@Composable fun CollectionSortMenu(options: List<CollectionSortOption>, sort: CollectionSort, onChange: (CollectionSort) -> Unit, onDismiss: () -> Unit, expandDownwards: Boolean = false, onRequestSpace: suspend (Int) -> Unit = {}) {
  require(options.size == 3)
  val density = LocalDensity.current
  val top = WindowInsets.statusBars.getTop(density)
  val bottom = with(density) { LocalNavigationBarHeight.current.roundToPx() } + WindowInsets.navigationBars.getBottom(density)
  val margin = with(density) { 8.dp.roundToPx() }
  val configuration = LocalConfiguration.current
  // The provider's anchor and window size share a coordinate system. Do not mix
  // boundsInWindow/rootView.height with Popup's visible-window coordinates.
  var availableHeight by remember(expandDownwards, top, bottom, margin) { mutableStateOf<Int?>(null) }
  val maxHeight = with(density) { availableHeight?.toDp() } ?: configuration.screenHeightDp.dp
  val maxWidth = (configuration.screenWidthDp.dp - 16.dp).coerceAtLeast(64.dp)
  val style = MaterialTheme.typography.labelLarge.copy(fontSize = 14.sp)
  val measurer = rememberTextMeasurer()
  val labels = listOf("↑ 升序", "↓ 降序") + options.map { it.label }
  val width = with(density) { labels.maxOf { measurer.measure(it, style).size.width }.toDp() + 36.dp }.coerceAtLeast(104.dp).coerceAtMost(maxWidth)
  val capsuleHeight = with(density) {
    (labels.maxOf { measurer.measure(it, style).size.height }.toDp() + 16.dp).coerceAtLeast(36.dp)
  }
  val requiredHeight = with(density) { (capsuleHeight * 4 + 8.dp * 3 + 4.dp).roundToPx() }
  val requestSpace by rememberUpdatedState(onRequestSpace)
  var ready by remember { mutableStateOf(false) }
  LaunchedEffect(availableHeight, requiredHeight, expandDownwards) {
    val available = availableHeight ?: return@LaunchedEffect
    if (expandDownwards && available < requiredHeight) requestSpace(requiredHeight - available)
    // Wait for the scrolled header and popup to be laid out before showing the capsules.
    withFrameNanos { }
    ready = true
  }
  val position = remember(top, bottom, margin, expandDownwards) { object : PopupPositionProvider {
    override fun calculatePosition(anchorBounds: IntRect, windowSize: IntSize, layoutDirection: LayoutDirection, popupContentSize: IntSize): IntOffset {
      availableHeight = collectionPopupMaxHeight(windowSize.height, top, bottom, margin,
        anchorBounds.bottom.takeIf { expandDownwards })
      val p = collectionPopupPoint(anchorBounds.left, anchorBounds.top, anchorBounds.right, anchorBounds.bottom,
        popupContentSize.width, popupContentSize.height, windowSize.width, windowSize.height, top, bottom, margin, layoutDirection == LayoutDirection.Rtl, expandDownwards)
      return IntOffset(p.x, p.y)
    }
  } }
  Popup(popupPositionProvider = position, onDismissRequest = onDismiss,
    properties = PopupProperties(focusable = true, dismissOnBackPress = true, dismissOnClickOutside = true, clippingEnabled = false)) {
    val opacity by animateFloatAsState(if (ready) 1f else 0f, tween(200), label = "sort_capsules")
    Column(Modifier.width(width).graphicsLayer { alpha = opacity }.clickable(interactionSource = remember { MutableInteractionSource() }, indication = null, onClick = onDismiss).heightIn(max = maxHeight).verticalScroll(rememberScrollState()).padding(vertical = 2.dp),
      verticalArrangement = Arrangement.spacedBy(8.dp)) {
      @Composable fun capsule(label: String, checked: Boolean = false, onClick: () -> Unit) {
        Surface(shape = CircleShape, color = if (checked) Color(0xFF555555) else Color(0xFFE5E5E5),
          contentColor = if (checked) Color.White else Color(0xFF252525), shadowElevation = 1.dp,
          modifier = Modifier.fillMaxWidth().heightIn(min = capsuleHeight).clip(CircleShape).clickable(role = Role.Button, onClick = onClick).semantics { selected = checked }) {
          Box(Modifier.padding(horizontal = 16.dp, vertical = 8.dp), contentAlignment = Alignment.Center) {
            Text(label, style = style, maxLines = 1, overflow = TextOverflow.Ellipsis)
          }
        }
      }
      capsule(if (sort.descending) "↓ 降序" else "↑ 升序") { onChange(sort.copy(descending = !sort.descending)) }
      options.forEach { option -> capsule(option.label, option.key == sort.basis) {
        onChange(sort.copy(basis = option.key)); onDismiss()
      } }
    }
  }
}
