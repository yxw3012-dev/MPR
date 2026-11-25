package com.mediaspace.prototype

import androidx.compose.animation.*
import androidx.compose.animation.core.*
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.selection.toggleable
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.MotionDurationScale
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.graphics.*
import androidx.compose.ui.layout.layout
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.delay

@Composable internal fun ImportRecordRow(task:DownloadTask,index:Int,liked:Boolean,batch:Boolean,checked:Boolean,
  onLike:()->Unit,onCheck:()->Unit,onOpen:()->Unit,onStartSelection:(()->Unit)?=null) {
  var revealed by remember{mutableStateOf(false)}
  LaunchedEffect(Unit){withFrameNanos{};revealed=true}
  LaunchedEffect(task.status) {
    if(task.status==TransferStatus.DONE&&!task.heartRevealed) {
      val scale=coroutineContext[MotionDurationScale]?.scaleFactor?:1f
      // 140ms fade-out + 180ms fade-in, then hold the fully visible completed label for 1s.
      delay((1320L*scale).toLong())
      task.heartRevealed=true
    } else if(task.status!=TransferStatus.DONE)task.heartRevealed=false
  }
  val song=demo[task.songId]
  Column(Modifier.musicEntrance(index)) {
    Row(Modifier.fillMaxWidth().height(47.dp),verticalAlignment=Alignment.CenterVertically) {
      Row(Modifier.weight(1f).fillMaxHeight().musicTrackClick(onStartSelection,onOpen),verticalAlignment=Alignment.CenterVertically) {
        MusicCover(song.cover,Modifier.size(36.dp),artwork=song.artwork);Spacer(Modifier.width(16.dp))
        Column(Modifier.weight(1f)){MusicTrackTitle(song.name);MusicTrackArtist(song.artist)}
      }
      ImportRecordControls(task,liked,batch,checked,onLike,onCheck,onOpen)
    }
    AnimatedVisibility(revealed&&task.status!=TransferStatus.DONE,
      enter=expandVertically(tween(260),expandFrom=Alignment.Top)+fadeIn(tween(200)),
      exit=shrinkVertically(tween(260),shrinkTowards=Alignment.Top)+fadeOut(tween(160))) {
      Row(Modifier.fillMaxWidth().height(28.dp).padding(start=52.dp,bottom=8.dp),verticalAlignment=Alignment.CenterVertically) {
        val progress by animateFloatAsState(task.progress,tween(120),label="import progress")
        Box(Modifier.weight(1f).height(2.dp).background(MusicVisual.divider)) {
          Box(Modifier.fillMaxWidth(progress.coerceIn(0f,1f)).fillMaxHeight().background(MusicVisual.ink))
        }
        Spacer(Modifier.width(8.dp));MusicLabel("${(progress*100).toInt()}%",size=11,line=16,color=MusicVisual.secondary,editorial=true)
      }
    }
  }
}

@Composable private fun ImportRecordControls(task:DownloadTask,liked:Boolean,batch:Boolean,checked:Boolean,
  onLike:()->Unit,onCheck:()->Unit,onOpen:()->Unit) {
  val selection=animateFloatAsState(if(batch)1f else 0f,spring(.65f,500f),label="import selection")
  val handoff=animateFloatAsState(if(task.heartRevealed)1f else 0f,tween(320,easing=FastOutSlowInEasing),label="completed to heart")
  Box(Modifier.layout { measurable,constraints ->
    val width=(72f+48f*selection.value.coerceAtLeast(0f)).dp.roundToPx().coerceIn(constraints.minWidth,constraints.maxWidth)
    val child=measurable.measure(constraints.copy(minWidth=width,maxWidth=width))
    layout(child.width,child.height){child.placeRelative(0,0)}
  }.height(48.dp).clipToBounds()) {
    Box(Modifier.width(72.dp).height(48.dp)) {
      if(handoff.value<1f)Box(Modifier.fillMaxSize()
        .graphicsLayer{translationX=-40.dp.toPx()*handoff.value;compositingStrategy=CompositingStrategy.Offscreen}
        .drawWithContent {
          drawContent()
          val edge=12.dp.toPx()
          val x=handoff.value*(size.width+edge)-edge
          drawRect(Brush.horizontalGradient(listOf(Color.Transparent,Color.Black),startX=x,endX=x+edge),blendMode=BlendMode.DstIn)
        }.quietClick(onOpen),contentAlignment=Alignment.CenterEnd) {
        AnimatedContent(task.status,transitionSpec={
          fadeIn(tween(180,delayMillis=140)) togetherWith fadeOut(tween(140))
        },label="import status") {status->
          MusicLabel(if(task.localImport&&status==TransferStatus.DONE)"已添加" else status.label,size=12,line=20,color=MusicVisual.secondary)
        }
      }
      Box(Modifier.align(Alignment.CenterEnd).offset{IntOffset((48f*(1f-handoff.value)).dp.roundToPx(),0)}.graphicsLayer{alpha=handoff.value}) {
        FavoriteButton(liked,"import:${task.songId}",enabled=task.heartRevealed,visualScale=.8f,onClick=onLike)
      }
    }
    Box(Modifier.offset{IntOffset((72f+48f*(1f-selection.value)).dp.roundToPx(),0)}.size(48.dp)
      .toggleable(checked,enabled=batch,role=Role.Checkbox,interactionSource=null,indication=null,onValueChange={onCheck()}),contentAlignment=Alignment.Center) {
      BatchCheckboxGlyph(checked,Modifier.size(26.dp))
    }
  }
}
