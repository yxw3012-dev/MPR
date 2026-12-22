package com.mediaspace.prototype

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.layout.*
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp

/** Navigation, not a segmented control: the songs screen owns the scroll position. */
@Composable internal fun FavoriteCollectionShortcuts(onOpen:(Int)->Unit) {
  Row(Modifier.fillMaxWidth().height(44.dp),verticalAlignment=Alignment.CenterVertically) {
    listOf("歌单","歌手","专辑").forEachIndexed { index,label ->
      Row(Modifier.weight(1f).fillMaxHeight().semantics{role=Role.Button}.quietClick{onOpen(index+1)},
        horizontalArrangement=Arrangement.Center,verticalAlignment=Alignment.CenterVertically) {
        val color=MusicVisual.ink
        Canvas(Modifier.size(20.dp)) {
          val scale=size.width/24f
          val w=1.6f*scale
          fun line(x1:Float,y1:Float,x2:Float,y2:Float)=drawLine(color,Offset(x1*scale,y1*scale),Offset(x2*scale,y2*scale),w,StrokeCap.Round)
          when(index) {
            0 -> {line(4f,6f,20f,6f);line(4f,12f,20f,12f);line(4f,18f,15f,18f)}
            1 -> {drawCircle(color,4f*scale,Offset(12f*scale,7f*scale),style=Stroke(w));drawArc(color,180f,180f,false,Offset(4f*scale,13f*scale),Size(16f*scale,14f*scale),style=Stroke(w,cap=StrokeCap.Round))}
            else -> {drawCircle(color,9f*scale,Offset(12f*scale,12f*scale),style=Stroke(w));drawCircle(color,2f*scale,Offset(12f*scale,12f*scale),style=Stroke(w))}
          }
        }
        Spacer(Modifier.width(8.dp))
        MusicLabel(label,size=13,line=20,weight=500)
      }
    }
  }
}
