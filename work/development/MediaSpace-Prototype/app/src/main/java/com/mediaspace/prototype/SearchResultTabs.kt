package com.mediaspace.prototype

import androidx.compose.animation.core.animateDpAsState
import androidx.compose.animation.core.spring
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp

/** One underline retains its current position and velocity on rapid retargeting. */
@Composable internal fun SearchResultTabs(selectedIndex:Int,labels:List<String> =listOf("歌曲","歌手","专辑"),modifier:Modifier=Modifier.padding(start=24.dp),height:androidx.compose.ui.unit.Dp=44.dp,equalWidth:Boolean=false,onSelect:(Int)->Unit) {
  BoxWithConstraints(Modifier.fillMaxWidth().height(height).then(modifier)) {
    val width=if(equalWidth)maxWidth/labels.size else minOf(80.dp,maxWidth/labels.size)
    val left by animateDpAsState(width/2-16.dp+width*selectedIndex,
      spring(dampingRatio=.55f,stiffness=450f),label="Search result underline")
    Row(Modifier.fillMaxHeight()) {
      labels.forEachIndexed { index,label ->
        Box(Modifier.width(width).fillMaxHeight().semantics{selected=selectedIndex==index;role=Role.Tab}.quietClick{onSelect(index)},contentAlignment=Alignment.Center) {
          MusicLabel(label,size=14,line=20,color=if(selectedIndex==index)mprReadableAccent() else MusicVisual.secondary)
        }
      }
    }
    Box(Modifier.align(Alignment.BottomStart).offset(x=left).width(32.dp).height(2.dp).background(mprVisibleAccent()))
  }
}
