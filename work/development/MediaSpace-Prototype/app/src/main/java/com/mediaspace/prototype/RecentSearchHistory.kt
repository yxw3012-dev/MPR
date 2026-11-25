package com.mediaspace.prototype

import android.graphics.Paint
import android.graphics.Path
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.spring
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.nativeCanvas
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.launch

/** Keeps only the outgoing visual snapshot; the actual history is cleared on click. */
@OptIn(ExperimentalLayoutApi::class)
@Composable internal fun RecentSearchHistory(records:List<String>,onQuery:(String)->Unit,onClear:()->Unit,modifier:Modifier) {
  var outgoing by remember{mutableStateOf<List<String>>(emptyList())}
  var replay by remember{mutableIntStateOf(0)}
  val pinch=remember{Animatable(0f)}
  val exit=remember{Animatable(0f)}
  LaunchedEffect(replay) {
    if(replay>0)coroutineScope {
      launch {
        pinch.animateTo(1f,tween(100,easing=FastOutSlowInEasing))
        pinch.animateTo(0f,spring(dampingRatio=0.4f,stiffness=500f,visibilityThreshold=0.001f))
      }
      launch {
        exit.snapTo(0f)
        exit.animateTo(1f,tween(220,easing=FastOutSlowInEasing))
        outgoing=emptyList()
      }
    }
  }
  LaunchedEffect(records) {
    if(records.isNotEmpty()&&outgoing.isNotEmpty())outgoing=emptyList()
  }
  val leaving=records.isEmpty()&&outgoing.isNotEmpty()
  val shown=if(leaving)outgoing else records
  Column(modifier.fillMaxWidth().padding(horizontal=24.dp).padding(top=16.dp)) {
    Row(Modifier.fillMaxWidth().height(40.dp),verticalAlignment=Alignment.CenterVertically) {
      MusicLabel("最近搜索",Modifier.weight(1f),size=14,line=24,weight=700)
      Box(Modifier.size(48.dp).semantics{contentDescription="清空最近搜索记录"}
        .clickable(interactionSource=null,indication=null,enabled=records.isNotEmpty(),role=Role.Button,onClickLabel="清空最近搜索记录") {
          outgoing=records.toList();replay++;onClear()
        },contentAlignment=Alignment.Center) {
        PinchingTrashGlyph(pinch.value,Modifier.size(18.dp))
      }
    }
    if(shown.isEmpty())MusicLabel("暂无最近搜索",Modifier.padding(top=8.dp),color=MusicVisual.caption)
    else FlowRow(Modifier.fillMaxWidth().graphicsLayer {
      val amount=if(leaving)exit.value else 0f
      alpha=1f-amount
      translationY=-12.dp.toPx()*amount
    },horizontalArrangement=Arrangement.spacedBy(8.dp),verticalArrangement=Arrangement.spacedBy(8.dp)) {
      shown.forEach { label -> key(label) {
        Box(Modifier.height(32.dp).background(MusicVisual.surface,RoundedCornerShape(8.dp))
          .clickable(interactionSource=null,indication=null,enabled=!leaving){onQuery(label)}
          .padding(horizontal=14.dp),contentAlignment=Alignment.Center) {
          MusicLabel(label,size=13,line=20,color=MusicVisual.secondary)
        }
      } }
    }
  }
}

/** Native adaptation of the selected outline/pinch direction using the existing fine-line artwork. */
@Composable internal fun PinchingTrashGlyph(pinch:Float,modifier:Modifier) {
  val path=remember{Path()}
  val paint=remember{Paint(Paint.ANTI_ALIAS_FLAG).apply {
    style=Paint.Style.STROKE;color=android.graphics.Color.rgb(102,102,102)
    strokeCap=Paint.Cap.ROUND;strokeJoin=Paint.Join.ROUND;strokeWidth=1.6f
  }}
  Canvas(modifier) {
    fun x(value:Float)=12f+(value-12f)*(1f-0.18f*pinch)
    fun y(value:Float)=20f+(value-20f)*(1f+0.07f*pinch)
    path.rewind()
    path.moveTo(x(4.5f),y(7f));path.lineTo(x(19.5f),y(7f))
    path.moveTo(x(9f),y(7f));path.lineTo(x(9f),y(4.5f));path.lineTo(x(15f),y(4.5f));path.lineTo(x(15f),y(7f))
    path.moveTo(x(6.5f),y(7f));path.lineTo(x(7.4f),y(20f));path.lineTo(x(16.6f),y(20f));path.lineTo(x(17.5f),y(7f))
    path.moveTo(x(10f),y(10.5f));path.lineTo(x(10f),y(16.5f))
    path.moveTo(x(14f),y(10.5f));path.lineTo(x(14f),y(16.5f))
    val canvas=drawContext.canvas.nativeCanvas
    canvas.save()
    canvas.scale(size.width/24f,size.height/24f)
    canvas.drawPath(path,paint)
    canvas.restore()
  }
}
