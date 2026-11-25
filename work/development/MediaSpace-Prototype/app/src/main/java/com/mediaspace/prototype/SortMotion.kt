package com.mediaspace.prototype

import androidx.compose.animation.core.*
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.unit.dp
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.contentDescription
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

@Composable internal fun SortAction(selected:Int,opened:Boolean,visual:androidx.compose.ui.unit.Dp=24.dp,onClick:()->Unit) {
  val stretch by animateFloatAsState(if(opened)1f else 0f,spring(0.65f,500f),label="sort arrow")
  val lengths=(0..2).map { index->
    animateFloatAsState(if(selected==index)12f else 7f,spring(0.65f,500f),label="sort line $index").value
  }
  Box(Modifier.size(48.dp).semantics{contentDescription="排序"}.quietClick(onClick),contentAlignment=Alignment.Center) {
    Canvas(Modifier.size(visual)) {
      val u=size.width/24f
      fun line(x1:Float,y1:Float,x2:Float,y2:Float)=drawLine(MusicVisual.ink,Offset(x1*u,y1*u),Offset(x2*u,y2*u),1.6f*u,StrokeCap.Round)
      val top=5f-3f*stretch
      line(5f,top,5f,19f+3f*stretch)
      line(2f,top+3f,5f,top);line(5f,top,8f,top+3f)
      lengths.forEachIndexed { index,length->line(11f,6f+index*6,11f+length,6f+index*6) }
    }
  }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable internal fun SortSheet(selected:Int,onSelect:(Int)->Unit,onDismiss:()->Unit,labels:List<String> =listOf("按默认方式排序","按歌名 A–Z 排序","按歌手名排序")) {
  val state=rememberModalBottomSheetState(skipPartiallyExpanded=true)
  val close=rememberSheetDismissMotion(state,onDismiss)
  val scope=rememberCoroutineScope()
  var closeJob by remember{mutableStateOf<Job?>(null)}
  val top by animateDpAsState(56.dp*selected,spring(0.7f,500f),label="sort check")
  ModalBottomSheet(onDismissRequest=onDismiss,sheetState=state,containerColor=Color.White,
    shape=RoundedCornerShape(topStart=24.dp,topEnd=24.dp)) {
    Column(Modifier.fillMaxWidth().padding(horizontal=24.dp).padding(bottom=24.dp)) {
      MusicLabel("排序方式",size=18,line=24)
      Spacer(Modifier.height(16.dp))
      CompositionLocalProvider(LocalMusicEntranceSeen provides remember{mutableSetOf<String>()},LocalMusicEntranceReady provides true) {
        Box(Modifier.fillMaxWidth()) {
          Column {
            labels.forEachIndexed { index,label ->
              Row(Modifier.fillMaxWidth().height(56.dp).musicEntrance(index).quietClick {
                onSelect(index)
                closeJob?.cancel()
                closeJob=scope.launch {
                  val scale=coroutineContext[androidx.compose.ui.MotionDurationScale]?.scaleFactor?:1f
                  delay((240*scale).toLong());close()
                }
              }.padding(end=32.dp),verticalAlignment=Alignment.CenterVertically) {MusicLabel(label,size=14,line=20)}
            }
          }
          Box(Modifier.align(Alignment.TopEnd).offset(y=top).width(24.dp).height(56.dp),contentAlignment=Alignment.Center) {
            MusicAsset(R.drawable.ms_check,Modifier.size(18.dp),tint=Color.Black)
          }
        }
      }
    }
  }
}
