package app.infinity.mpvz.integration

import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.runtime.*
import kotlinx.coroutines.flow.first
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.nativeCanvas
import androidx.compose.ui.graphics.drawscope.drawIntoCanvas
import androidx.compose.ui.unit.dp
import androidx.core.graphics.PathParser

/** A single cold-entry animation; playback/settings returns never replay it. */
@Composable internal fun MprLaunchAnimation(ready:Boolean,onOpened:()->Unit,onFinished:()->Unit) {
  val fade=remember { Animatable(1f) }
  val isReady by rememberUpdatedState(ready)
  val openedCallback by rememberUpdatedState(onOpened)
  val progress=remember { Animatable(0f) }
  val callback by rememberUpdatedState(onFinished)
  val paths=remember {
    listOf(
      "M32,42 L46,49 Q50,51 50,56 L50,79 Q50,82 48,81 L28,71 Q25,70 25,67 L25,46 Z",
      "M55,51 L77,40 Q81,38 81,42 L81,69 Q81,72 78,73 L54,82 Q52,83 52,79 L52,57 Q52,53 55,51 Z M57,56 L57,73 Q57,74 58,73.5 L75,67 Q76,66.5 76,65 L76,48 Q76,47 75,47.5 L58,55 Q57,55.5 57,56 Z",
      "M25,46 C25,37 30,29 40,26 C51,22 66,26 69,40 C57,21 32,24 32,43 Z",
    ).map { PathParser.createPathFromPathData(it)!!.apply { fillType=android.graphics.Path.FillType.EVEN_ODD } }
  }
  val arc=remember { android.graphics.Path().apply { moveTo(28.5f,44f);cubicTo(28f,23f,58f,22f,69f,40f) } }
  val paint=remember { android.graphics.Paint(android.graphics.Paint.ANTI_ALIAS_FLAG).apply { color=android.graphics.Color.rgb(21,21,21) } }
  val measure=remember { android.graphics.PathMeasure(arc,false) }
  val segment=remember { android.graphics.Path() }
  val maskPaint=remember { android.graphics.Paint(android.graphics.Paint.ANTI_ALIAS_FLAG).apply {
    style=android.graphics.Paint.Style.STROKE;strokeWidth=20f;strokeCap=android.graphics.Paint.Cap.ROUND

  } }
  val maskBlend=remember { android.graphics.Paint().apply { xfermode=android.graphics.PorterDuffXfermode(android.graphics.PorterDuff.Mode.DST_IN) } }
  LaunchedEffect(Unit) {
    
    progress.animateTo(1f,tween(720,easing=androidx.compose.animation.core.LinearEasing))
    openedCallback()
    snapshotFlow { isReady }.first { it }
    
    // No artificial hold: readiness already waits for the homepage frames.
    
    fade.animateTo(0f,tween(180))
    
    callback()
  }
  Box(Modifier.fillMaxSize().graphicsLayer { alpha=fade.value }.background(Color.White).pointerInput(Unit){awaitPointerEventScope { while(true)awaitPointerEvent().changes.forEach{it.consume()} }},contentAlignment=androidx.compose.ui.Alignment.Center) {
    Canvas(Modifier.size(216.dp)) {
      val t=progress.value
      val opened=FastOutSlowInEasing.transform((t/.56f).coerceIn(0f,1f))
      val sweep=((t-.56f)/.38f).coerceIn(0f,1f)
      drawIntoCanvas { c ->
        val n=c.nativeCanvas
        n.save();n.scale(size.width/108f,size.height/108f)
        paint.alpha=255
        n.save();n.scale(.035f+.965f*opened,1f,51f,54f)
        n.drawPath(paths[0],paint);n.drawPath(paths[1],paint);n.restore()
        if(sweep>0f) {
          segment.reset();measure.getSegment(0f,measure.length*sweep,segment,true)
          val layer=n.saveLayer(0f,0f,108f,108f,null)
          n.drawPath(paths[2],paint)
          val maskLayer=n.saveLayer(0f,0f,108f,108f,maskBlend)
          n.drawPath(segment,maskPaint)
          n.restoreToCount(maskLayer)
          n.restoreToCount(layer)
        }
        n.restore()
      }
    }
  }
}

