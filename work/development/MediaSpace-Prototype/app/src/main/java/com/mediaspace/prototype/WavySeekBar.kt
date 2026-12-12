package com.mediaspace.prototype

import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.gestures.detectHorizontalDragGestures
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.*
import androidx.compose.ui.unit.dp

/** Black/grey straight seek bar; no continuously running animation. */
@Composable internal fun MusicSeekBar(value:Float,onValueChange:(Float)->Unit,modifier:Modifier=Modifier) {
  val accent=mprVisibleAccent()
  val update by rememberUpdatedState(onValueChange)
  var dragging by remember{mutableStateOf(false)}
  var pressed by remember{mutableStateOf(false)}
  val emphasis by animateFloatAsState(if(dragging||pressed)1f else 0f,tween(100),label="seek thumb")
  val inset=with(LocalDensity.current){4.dp.toPx()}
  fun fraction(x:Float,width:Int)=((x-inset)/(width-2f*inset).coerceAtLeast(1f)).coerceIn(0f,1f)
  Canvas(modifier.fillMaxWidth().height(48.dp).semantics {
    contentDescription="播放进度"
    progressBarRangeInfo=ProgressBarRangeInfo(value.coerceIn(0f,1f),0f..1f)
    setProgress { update(it.coerceIn(0f,1f));true }
  }.pointerInput(inset) {
    detectHorizontalDragGestures(
      onDragStart={dragging=true;update(fraction(it.x,size.width))},
      onHorizontalDrag={change,_->change.consume();update(fraction(change.position.x,size.width))},
      onDragEnd={dragging=false},onDragCancel={dragging=false})
  }.pointerInput(inset) {
    detectTapGestures(onPress={pressed=true;try{tryAwaitRelease()}finally{pressed=false}},onTap={update(fraction(it.x,size.width))})
  }) {
    val start=4.dp.toPx();val end=size.width-start;val center=size.height/2f
    val thumb=start+(end-start)*value.coerceIn(0f,1f)
    val gap=10.dp.toPx();val stroke=8.dp.toPx()
    val activeEnd=(thumb-gap).coerceAtLeast(start)
    val inactiveStart=(thumb+gap).coerceAtMost(end)
    if(inactiveStart<end) {
      drawLine(Color(0xFFD6D6D6),Offset(inactiveStart,center),Offset(end,center),stroke,StrokeCap.Round)
      drawCircle(Color(0xFF777777),1.dp.toPx(),Offset(end,center))
    }
    if(activeEnd>start) {
      drawLine(accent,Offset(start,center),Offset(activeEnd,center),stroke,StrokeCap.Round)
    }
    drawLine(accent,Offset(thumb,center-10.dp.toPx()),Offset(thumb,center+10.dp.toPx()),(4f+emphasis).dp.toPx(),StrokeCap.Round)
  }
}
