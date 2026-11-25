/* SPDX-License-Identifier: AGPL-3.0-or-later */
package app.infinity.mpvz.ui.browser

import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.input.pointer.*
import kotlin.math.abs

internal enum class MusicSwipeTarget { MUSIC_TABS, MAIN_MODULES }
internal fun musicSwipeTarget(startY: Float, height: Float) =
  if (startY < height * .52f) MusicSwipeTarget.MUSIC_TABS else MusicSwipeTarget.MAIN_MODULES

class MusicSwipeRouter {
  var changeTab: ((forward: Boolean) -> Unit)? = null
}
val LocalMusicSwipeRouter = staticCompositionLocalOf<MusicSwipeRouter?> { null }

/** Only music opts into this router. Other modules keep the original full-screen pager gestures. */
@Composable internal fun Modifier.musicPageSwipe(enabled: Boolean,
  onSwipe: (MusicSwipeTarget, Boolean) -> Unit): Modifier {
  val latest by rememberUpdatedState(onSwipe)
  return pointerInput(enabled) {
    if (!enabled) return@pointerInput
    awaitEachGesture {
      val down = awaitFirstDown(requireUnconsumed = false, pass = PointerEventPass.Initial)
      val target = musicSwipeTarget(down.position.y, size.height.toFloat())
      var dx = 0f; var dy = 0f; var claimed = false; var cancelled = false
      while (true) {
        // Children see each event first: horizontal cover rows, vertical scrolling and long-press
        // selection can claim it before navigation. Never steal a gesture already consumed.
        val event = awaitPointerEvent(PointerEventPass.Final)
        val change = event.changes.firstOrNull { it.id == down.id } ?: break
        if (event.changes.count { it.pressed } > 1) { cancelled = true; break }
        // A normal clickable consumes its DOWN, which is not yet a scroll claim.
        if (!change.previousPressed && change.pressed) continue
        if (change.isConsumed) { cancelled = true; break }
        val delta = change.position - change.previousPosition
        dx += delta.x; dy += delta.y
        if (!claimed) {
          if (abs(dy) > viewConfiguration.touchSlop && abs(dy) >= abs(dx)) { cancelled = true; break }
          claimed = abs(dx) > viewConfiguration.touchSlop && abs(dx) > abs(dy) * 1.3f
        }
        if (claimed) change.consume()
        if (!change.pressed) break
      }
      if (!cancelled && claimed && abs(dx) >= maxOf(viewConfiguration.touchSlop * 3f, size.width * .14f)) latest(target, dx < 0)
    }
  }
}
