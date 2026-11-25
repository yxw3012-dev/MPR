package com.mediaspace.prototype

import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.CubicBezierEasing
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.tween
import androidx.compose.foundation.layout.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.graphics.drawscope.clipRect
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.pointer.PointerEventPass
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.unit.dp
import kotlin.math.abs
import kotlin.math.roundToInt

/** One reversible timeline: player 160ms down, then actions 240ms up; reverse on exit. */
@Composable internal fun MusicBottomHandoff(active:Boolean,mini:@Composable ()->Unit,actions:@Composable (Boolean,Float)->Unit) {
  val timeline=remember{Animatable(if(active)1f else 0f)}
  val rise=remember{CubicBezierEasing(.22f,1.15f,.55f,1f)}
  LaunchedEffect(active) {
    val target=if(active)1f else 0f
    timeline.animateTo(target,tween((400f*abs(target-timeline.value)).roundToInt().coerceAtLeast(1),easing=LinearEasing))
  }
  val playerOut=FastOutSlowInEasing.transform((timeline.value/.4f).coerceIn(0f,1f))
  val actionPosition=rise.transform(((timeline.value-.4f)/.6f).coerceIn(0f,1f))
  val playerInteractive=!active&&timeline.value==0f
  Box(Modifier.widthIn(max=440.dp).fillMaxWidth().height(60.dp).drawWithContent {
    // Preserve the normal cover overhang above the rule; clip outgoing artwork below the footer.
    clipRect(left=0f,top=-8.dp.toPx(),right=size.width,bottom=size.height){this@drawWithContent.drawContent()}
  }) {
    Box(Modifier.fillMaxSize().graphicsLayer{translationY=68.dp.toPx()*playerOut;alpha=if(playerOut>=1f)0f else 1f}
      .then(if(!playerInteractive)Modifier.clearAndSetSemantics{} else Modifier)
      .pointerInput(playerInteractive){if(!playerInteractive)awaitPointerEventScope{while(true){awaitPointerEvent(PointerEventPass.Initial).changes.forEach{it.consume()}}}}) {mini()}
    // Always mounted, including the concealed phase, to preserve first-entry preparation.
    actions(active&&timeline.value>=1f,actionPosition)
  }
}
