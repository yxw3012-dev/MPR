/* SPDX-License-Identifier: AGPL-3.0-or-later */
package app.infinity.mpvz.ui.preferences

import android.content.Context
import android.opengl.GLSurfaceView
import android.view.MotionEvent
import android.view.View
import android.widget.FrameLayout
import androidx.compose.foundation.layout.*
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.layout.boundsInWindow
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import app.infinity.mpvz.preferences.AudioVisualizerStyle
import app.infinity.mpvz.ui.player.visualizer.*
import app.infinity.mpvz.ui.theme.LocalMotionPolicy
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlin.math.sin

/** Renderer-only demonstration: never starts an analyzer, plays audio or requests permissions. */
@Composable
internal fun AudioVisualizerPreview(style: AudioVisualizerStyle) {
  val colors = MaterialTheme.colorScheme
  val palette = VisualizerPalette(colors.surfaceContainerHigh.toArgb(), colors.primary.toArgb(),
    colors.secondary.toArgb(), colors.tertiary.toArgb())
  val lifecycle = LocalLifecycleOwner.current.lifecycle
  var started by remember(lifecycle) { mutableStateOf(lifecycle.currentState.isAtLeast(Lifecycle.State.STARTED)) }
  var visible by remember { mutableStateOf(false) }
  val reducedMotion = LocalMotionPolicy.current.reduceMotion
  val animate = started && visible && !reducedMotion
  val features = remember { previewFeatures() }
  val label = "可视化样式预览 · ${stringResource(style.title)}"

  DisposableEffect(lifecycle) {
    val observer = LifecycleEventObserver { _, _ -> started = lifecycle.currentState.isAtLeast(Lifecycle.State.STARTED) }
    lifecycle.addObserver(observer)
    onDispose { lifecycle.removeObserver(observer) }
  }
  LaunchedEffect(animate) {
    if (!animate) return@LaunchedEffect
    val start = System.nanoTime()
    while (isActive) {
      val time = (System.nanoTime() - start) / 1_000_000_000f
      val pulse = (sin(time * 2.4f) + 1f) * .5f
      features.energy = .2f + pulse * .28f
      features.bass = .24f + pulse * .35f
      features.subBass = .15f + pulse * .22f
      features.beat = pulse * .35f
      features.markCaptureReceived()
      delay(50)
    }
  }

  Column(Modifier.fillMaxWidth().padding(start = 16.dp, end = 16.dp, bottom = 16.dp)) {
    Text("样式预览", style = MaterialTheme.typography.bodySmall, color = colors.outline)
    Spacer(Modifier.height(8.dp))
    Surface(
      modifier = Modifier.fillMaxWidth().height(132.dp)
        .onGloballyPositioned { visible = it.isAttached && it.boundsInWindow().let { rect -> rect.height > 0f && rect.width > 0f } }
        .semantics { contentDescription = label },
      shape = MaterialTheme.shapes.large, color = colors.surfaceContainerHigh,
    ) {
      key(style, reducedMotion) {
        if (style == AudioVisualizerStyle.Cuboid) {
          CuboidOverlay(modifier = Modifier.fillMaxSize(), palette = palette, features = features,
            isPlaying = true, isSheetOpen = !animate, interactive = false)
        } else {
          AndroidView(
            modifier = Modifier.fillMaxSize(),
            factory = { context ->
              val renderer = when (style) {
                AudioVisualizerStyle.Blob -> BlobVisualizerView(context, features, palette, reducedMotion)
                AudioVisualizerStyle.Galaxy -> GalaxyVisualizerView(context, features, palette, reducedMotion)
                AudioVisualizerStyle.Particle -> ParticleVisualizerView(context, features, palette, reducedMotion)
                AudioVisualizerStyle.Cuboid -> error("Cuboid uses the existing Compose renderer")
              }
              VisualizerPreviewHost(context, renderer)
            },
            onReset = null,
            onRelease = { it.renderer.renderMode = GLSurfaceView.RENDERMODE_WHEN_DIRTY },
            update = { host ->
              (host.renderer as PaletteConsumer).updatePalette(palette)
              host.renderer.renderMode = if (animate) GLSurfaceView.RENDERMODE_CONTINUOUSLY else GLSurfaceView.RENDERMODE_WHEN_DIRTY
            },
          )
        }
      }
    }
  }
}

/** Keep the settings list scrollable instead of activating the player's renderer gestures. */
private class VisualizerPreviewHost(context: Context, val renderer: VisualizerTextureView) : FrameLayout(context) {
  init {
    importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO_HIDE_DESCENDANTS
    addView(renderer, LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.MATCH_PARENT))
  }
  override fun onInterceptTouchEvent(event: MotionEvent): Boolean = true
  override fun onTouchEvent(event: MotionEvent): Boolean = false
}

private fun previewFeatures() = AudioFeatures().apply {
  energy = .35f; bass = .42f; subBass = .2f; lowMid = .3f; mid = .25f; highMid = .18f; treble = .12f
  spectrum = FloatArray(512) { index -> (.1f + (sin(index * .14f) + 1f) * .15f) / (1f + index / 160f) }
  logSpectrum = FloatArray(64) { index -> .12f + (sin(index * .35f) + 1f) * .16f }
  markCaptureReceived()
}
