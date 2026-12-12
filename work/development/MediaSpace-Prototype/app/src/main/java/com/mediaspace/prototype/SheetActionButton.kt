package com.mediaspace.prototype

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp

@Composable internal fun SheetActionButton(text:String,modifier:Modifier,primary:Boolean=false,enabled:Boolean=true,onClick:()->Unit) {
  val accent=LocalMprAccent.current
  val foreground=mprAccentForeground()
  val feedback=rememberButtonPressFeedback(pressedScale=0.96f,damping=0.55f)
  Box(modifier.height(48.dp).clickable(interactionSource=feedback.interactions,indication=null,enabled=enabled,role=Role.Button,onClick=onClick),contentAlignment=Alignment.Center) {
    Box(Modifier.fillMaxSize().graphicsLayer{scaleX=feedback.scale;scaleY=feedback.scale}
      .background(if(!enabled)Color(0xFFCED4CF) else if(primary)accent else MusicVisual.surface),contentAlignment=Alignment.Center) {
      androidx.compose.material3.Text(text,Modifier.padding(horizontal=8.dp),fontSize=14.sp,lineHeight=18.sp,fontFamily=MusicVisual.body,fontWeight=androidx.compose.ui.text.font.FontWeight.Medium,textAlign=androidx.compose.ui.text.style.TextAlign.Center,maxLines=2,overflow=androidx.compose.ui.text.style.TextOverflow.Ellipsis,color=if(!enabled)Color(0xFFA1A9A3)else if(primary)foreground else MusicVisual.ink)
    }
  }
}
