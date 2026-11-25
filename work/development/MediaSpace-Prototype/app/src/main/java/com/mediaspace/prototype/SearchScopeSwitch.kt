package com.mediaspace.prototype

import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.spring
import androidx.compose.foundation.background
import androidx.compose.foundation.gestures.detectHorizontalDragGestures
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.lerp
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import kotlin.math.sqrt

/** A single 64x32 pill follows the finger and retains its position on interruption. */
@Composable internal fun SearchScopeSwitch(online:Boolean,onSelected:(Boolean)->Unit) {
  val position=remember{Animatable(if(online)1f else 0f)}
  var dragging by remember{mutableStateOf(false)}
  var dragPosition by remember{mutableFloatStateOf(position.value)}
  var releasedPosition by remember{mutableStateOf<Float?>(null)}
  val select by rememberUpdatedState(onSelected)
  val distance=with(LocalDensity.current){64.dp.toPx()}
  LaunchedEffect(online,dragging) {
    if(!dragging) {
      releasedPosition?.let{position.snapTo(it);releasedPosition=null}
      // Figma: mass=1, stiffness=500, damping=29; Compose uses damping ratio.
      position.animateTo(if(online)1f else 0f,spring(dampingRatio=29f/(2f*sqrt(500f)),stiffness=500f,visibilityThreshold=0.001f))
    }
  }
  val shown=if(dragging)dragPosition else position.value
  Box(Modifier.width(128.dp).height(48.dp).pointerInput(distance){
    detectHorizontalDragGestures(
      onDragStart={dragPosition=position.value.coerceIn(0f,1f);dragging=true},
      onHorizontalDrag={change,amount->change.consume();dragPosition=(dragPosition+amount/distance).coerceIn(0f,1f)},
      onDragEnd={releasedPosition=dragPosition;dragging=false;select(dragPosition>=0.5f)},
      onDragCancel={releasedPosition=dragPosition;dragging=false},
    )
  }) {
    Box(Modifier.offset(y=8.dp).width(64.dp).height(32.dp).graphicsLayer{translationX=shown*distance}.background(Color(0xFF181818),RoundedCornerShape(16.dp)))
    Row {
      listOf(false to "本地",true to "在线").forEach{(value,label)->
        Box(Modifier.width(64.dp).height(48.dp).semantics{selected=online==value;role=Role.Tab}.quietClick{select(value)},contentAlignment=Alignment.Center){
          val selectedAmount=(if(value)shown else 1f-shown).coerceIn(0f,1f)
          MusicLabel(label,size=14,line=20,color=lerp(MusicVisual.secondary,Color.White,selectedAmount))
        }
      }
    }
  }
}
