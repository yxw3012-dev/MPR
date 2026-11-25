package com.mediaspace.prototype

import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.CubicBezierEasing
import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.PathMeasure
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.clipPath
import androidx.compose.ui.graphics.drawscope.clipRect
import androidx.compose.ui.graphics.drawscope.scale
import androidx.compose.ui.graphics.vector.PathParser
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.launch
import kotlin.math.abs

// Native adaptation of pqoqubbw/icons HeartPulse (MIT); see assets/licenses/lucide-animated.txt.
private class HeartPulseArtwork {
  val heart = PathParser().parsePathString(
    "M2 9.5a5.5 5.5 0 0 1 9.591-3.676.56.56 0 0 0 .818 0A5.49 5.49 0 0 1 22 9.5c0 2.29-1.5 4-3 5.5l-5.492 5.313a2 2 0 0 1-3 .019L5 15c-1.5-1.5-3-3.2-3-5.5"
  ).toPath()
  val wave = PathParser().parsePathString("M3.22 13H9.5l.5-1 2 4.5 2-7 1.5 3.5h5.27").toPath()
  val closedHeart = Path().apply { addPath(heart); close() }
  val heartMeasure = PathMeasure().apply { setPath(heart, false) }
  val waveMeasure = PathMeasure().apply { setPath(wave, false) }
  val heartSegment = Path()
  val waveSegment = Path()
  val stroke = Stroke(2f, cap = StrokeCap.Round, join = StrokeJoin.Round)
}

/** Fast draw, then fill; the enabled heart keeps beating until cancelled. */
@Composable internal fun HeartbeatModeButton(checked: Boolean, onChange: (Boolean) -> Unit) {
  val heartReveal = remember { Animatable(1f) }
  val heartOpacity = remember { Animatable(1f) }
  val waveStart = remember { Animatable(0f) }
  val waveOpacity = remember { Animatable(1f) }
  val heartScale = remember { Animatable(1f) }
  val fill = remember { Animatable(if (checked) 1f else 0f) }
  val artwork = remember { HeartPulseArtwork() }
  val easeOut = remember { CubicBezierEasing(0f, 0f, .58f, 1f) }
  val easeInOut = remember { CubicBezierEasing(.42f, 0f, .58f, 1f) }
  var initialAppearance by remember { mutableStateOf(true) }
  var settledOff by remember { mutableStateOf(!checked) }

  LaunchedEffect(checked) {
    // Restoring a saved mode or revisiting the page must not replay an unsolicited animation.
    if (initialAppearance) {
      initialAppearance = false
      if (!checked) return@LaunchedEffect
      while (true) {
        heartScale.animateTo(1.08f, tween(750, easing = easeInOut))
        heartScale.animateTo(1f, tween(750, easing = easeInOut))
      }
    }
    if (checked) {
      if (settledOff) {
        // Match the original: hide the heart, then reveal the ECG from its tail.
        heartReveal.snapTo(0f)
        heartOpacity.snapTo(0f)
        waveStart.snapTo(1f)
        waveOpacity.snapTo(0f)
      }
      settledOff = false
      // Cancellation on a second tap keeps the current pose, including partially filled states.
      coroutineScope {
        launch { waveStart.animateTo(0f, tween((300 * waveStart.value).toInt().coerceAtLeast(1), easing = LinearEasing)) }
        launch { waveOpacity.animateTo(1f, tween(100, easing = LinearEasing)) }
        launch { fill.animateTo(0f, tween((300 * fill.value).toInt().coerceAtLeast(1), easing = easeInOut)) }
        launch { heartScale.animateTo(1f, tween(100, easing = easeInOut)) }
      }
      coroutineScope {
        launch { heartReveal.animateTo(1f, tween((250 * (1f - heartReveal.value)).toInt().coerceAtLeast(1), easing = easeOut)) }
        launch { heartOpacity.animateTo(1f, tween(100, easing = LinearEasing)) }
      }
      fill.animateTo(1f, tween(350, easing = easeInOut))
      while (true) {
        heartScale.animateTo(1.08f, tween(750, easing = easeInOut))
        heartScale.animateTo(1f, tween(750, easing = easeInOut))
      }

    } else {
      coroutineScope {
        launch { fill.animateTo(0f, tween((300 * fill.value).toInt().coerceAtLeast(1), easing = easeInOut)) }
        launch { heartReveal.animateTo(1f, tween(300, easing = easeOut)) }
        launch { heartOpacity.animateTo(1f, tween(300, easing = LinearEasing)) }
        launch { waveStart.animateTo(0f, tween(300, easing = easeOut)) }
        launch { waveOpacity.animateTo(1f, tween(300, easing = LinearEasing)) }
        launch { heartScale.animateTo(1f, tween((300 * abs(heartScale.value - 1f) / .08f).toInt().coerceIn(1, 300), easing = easeInOut)) }
      }
      settledOff = true
    }
  }

  Row(Modifier.height(48.dp)
    .semantics { contentDescription = "心动模式"; stateDescription = if (checked) "已开启" else "已关闭" }
    .toggleable(checked, role = Role.Switch, interactionSource = null, indication = null, onValueChange = onChange),
    verticalAlignment = Alignment.CenterVertically) {
    Row(Modifier.height(34.dp).background(MusicVisual.surface, RoundedCornerShape(17.dp)).padding(horizontal = 10.dp),
      verticalAlignment = Alignment.CenterVertically) {
      Canvas(Modifier.size(18.dp)) {
        val unit = size.width / 24f
        scale(unit, unit, pivot = Offset.Zero) {
          val fillTop = 24f * (1f - fill.value)
          artwork.heartSegment.reset()
          artwork.heartMeasure.getSegment(0f, artwork.heartMeasure.length * heartReveal.value, artwork.heartSegment)
          artwork.waveSegment.reset()
          artwork.waveMeasure.getSegment(artwork.waveMeasure.length * waveStart.value, artwork.waveMeasure.length, artwork.waveSegment)
          // The source pulses the outline only; its ECG stays fixed during the two beats.
          scale(heartScale.value, heartScale.value, pivot = Offset(12f, 12f)) {
            if (fill.value > 0f) clipPath(artwork.closedHeart) {
              clipRect(left = 0f, top = fillTop, right = 24f, bottom = 24f) {
                drawRect(MusicVisual.ink, topLeft = Offset.Zero, size = Size(24f, 24f))
              }
            }
            drawPath(artwork.heartSegment, MusicVisual.ink, alpha = heartOpacity.value, style = artwork.stroke)
          }
          drawPath(artwork.waveSegment, MusicVisual.ink, alpha = waveOpacity.value, style = artwork.stroke)
          if (fill.value > 0f) clipPath(artwork.closedHeart) {
            clipRect(left = 0f, top = fillTop, right = 24f, bottom = 24f) {
              drawPath(artwork.waveSegment, Color.White, alpha = waveOpacity.value, style = artwork.stroke)
            }
          }
        }
      }
      Spacer(Modifier.width(6.dp))
      MusicLabel("心动模式", size = 11, line = 16)
    }
  }
}



