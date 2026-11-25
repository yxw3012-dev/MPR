package com.mediaspace.prototype

import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp

@Composable internal fun MusicMiniPlayer(song:Song,playing:Boolean,liked:Boolean,onOpen:()->Unit,onLike:()->Unit,onToggle:()->Unit,onQueue:()->Unit,hasQueue:Boolean=true,onOpenCover:()->Unit=onOpen) {
  Box(Modifier.fillMaxWidth().height(60.dp).background(androidx.compose.ui.graphics.Color.White)) {
    MusicRule()
    Row(Modifier.fillMaxSize().padding(start=16.dp,end=8.dp),verticalAlignment=Alignment.CenterVertically) {
      // Separate visual offset: keeps the bottom-bar height while letting artwork cross its rule.
      Box(Modifier.width(76.dp).height(60.dp).clickable(interactionSource=null,indication=null,role=Role.Button,enabled=hasQueue,onClickLabel="打开完整播放器",onClick=onOpenCover)) {
        if(hasQueue)MusicCover(song.cover,Modifier.size(56.dp).align(Alignment.CenterStart).offset(x=8.dp,y=(-8).dp),artwork=song.artwork)
      }
      Column(Modifier.weight(1f).quietClick(onOpen)){MusicTrackTitle(song.name,size=14,line=20);MusicTrackArtist(song.artist)}
      FavoriteButton(liked,"mini:${song.name}",enabled=hasQueue,onClick=onLike)
      val feedback=rememberButtonPressFeedback()
      val phase by animateFloatAsState(if(playing)1f else 0f,tween(267),label="mini play pause")
      Box(Modifier.size(48.dp).semantics{contentDescription=if(playing)"暂停" else "播放"}
        .clickable(interactionSource=feedback.interactions,indication=null,role=Role.Button,enabled=hasQueue,onClick=onToggle),contentAlignment=Alignment.Center) {
        Canvas(Modifier.size(24.dp).graphicsLayer{scaleX=feedback.scale;scaleY=feedback.scale}) {
          val u=size.width/24f
          val play=listOf(listOf(5f to 3f,12f to 7.5f,12f to 16.5f,5f to 21f),listOf(12f to 7.5f,21f to 12f,21f to 12f,12f to 16.5f))
          val pause=listOf(listOf(5f to 3f,10f to 3f,10f to 21f,5f to 21f),listOf(14f to 3f,19f to 3f,19f to 21f,14f to 21f))
          repeat(2){n->val path=Path();repeat(4){i->val a=play[n][i];val b=pause[n][i];val x=(a.first+(b.first-a.first)*phase)*u;val y=(a.second+(b.second-a.second)*phase)*u;if(i==0)path.moveTo(x,y) else path.lineTo(x,y)};path.close();drawPath(path,MusicVisual.ink)}
        }
      }
      Box(Modifier.size(48.dp).semantics{contentDescription="当前播放列表"}.clickable(interactionSource=null,indication=null,enabled=hasQueue,onClick=onQueue),contentAlignment=Alignment.Center) {QueueListGlyph(Modifier.size(24.dp))}
    }
  }
}

@Composable internal fun QueueListGlyph(modifier:Modifier) {
  Canvas(modifier){val u=size.width/24f;repeat(3){i->drawLine(MusicVisual.ink,Offset(3*u,(5+i*7)*u),Offset((if(i==2)13f else 21f)*u,(5+i*7)*u),1.5f*u)}
    val p=Path();p.moveTo(17*u,15*u);p.lineTo(22*u,19*u);p.lineTo(17*u,23*u);p.close();drawPath(p,MusicVisual.ink)}
}

