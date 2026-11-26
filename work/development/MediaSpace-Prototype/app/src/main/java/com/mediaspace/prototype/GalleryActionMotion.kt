package com.mediaspace.prototype

import android.graphics.Paint
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.expandVertically
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.shrinkVertically
import androidx.compose.animation.slideInVertically
import androidx.compose.animation.slideOutVertically
import androidx.compose.animation.core.*
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.graphics.nativeCanvas
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.launch

/** Native adaptation of lucide-animated FolderInput/SquarePen; MIT notice bundled in assets/licenses. */
@Composable internal fun GalleryFolderInputGlyph(progress:Float,modifier:Modifier){
  val folder=remember{androidx.core.graphics.PathParser.createPathFromPathData("M2 9V5a2 2 0 0 1 2-2h3.9a2 2 0 0 1 1.69.9l.81 1.2a2 2 0 0 0 1.67.9H20a2 2 0 0 1 2 2v10a2 2 0 0 1-2 2H4a2 2 0 0 1-2-2v-1")!!}
  val arrow=remember{androidx.core.graphics.PathParser.createPathFromPathData("M2 13h10 M9 16l3-3 -3-3")!!}
  val pen=remember{Paint(Paint.ANTI_ALIAS_FLAG).apply{style=Paint.Style.STROKE;color=android.graphics.Color.BLACK;strokeWidth=1.6f;strokeCap=Paint.Cap.ROUND;strokeJoin=Paint.Join.ROUND}}
  Canvas(modifier){val c=drawContext.canvas.nativeCanvas;c.save();c.scale(size.width/24f,size.height/24f);c.drawPath(folder,pen);val x=if(progress<=.4f)progress/.4f*2f else (1f-progress)/.6f*2f;c.translate(x,0f);c.drawPath(arrow,pen);c.restore()}
}
@Composable private fun GalleryRenameGlyph(progress:Float,modifier:Modifier){
  val box=remember{androidx.core.graphics.PathParser.createPathFromPathData("M12 3H5a2 2 0 0 0-2 2v14a2 2 0 0 0 2 2h14a2 2 0 0 0 2-2v-7")!!}
  val pencil=remember{androidx.core.graphics.PathParser.createPathFromPathData("M18.375 2.625a1 1 0 0 1 3 3l-9.013 9.014a2 2 0 0 1-.853.505l-2.873.84a.5.5 0 0 1-.62-.62l.84-2.873a2 2 0 0 1 .506-.852z")!!}
  val pen=remember{Paint(Paint.ANTI_ALIAS_FLAG).apply{style=Paint.Style.STROKE;color=android.graphics.Color.BLACK;strokeWidth=1.6f;strokeCap=Paint.Cap.ROUND;strokeJoin=Paint.Join.ROUND}}
  Canvas(modifier){val c=drawContext.canvas.nativeCanvas;c.save();c.scale(size.width/24f,size.height/24f);c.drawPath(box,pen);val wave=kotlin.math.sin(progress*kotlin.math.PI*2).toFloat();c.translate(-wave,1.5f*wave);c.rotate(.5f*wave,12f,12f);c.drawPath(pencil,pen);c.restore()}
}
@Composable private fun GalleryMotionAction(kind:String,label:String,enabled:Boolean,modifier:Modifier,onAction:()->Unit,caption:String?=null){
  val phase=remember{Animatable(0f)};var running by remember{mutableStateOf(false)};val scope=rememberCoroutineScope()
  BatchIconButton(label,enabled&&!running,modifier,{if(!running){running=true;scope.launch{try{phase.snapTo(0f);phase.animateTo(1f,tween(if(kind=="delete")320 else if(kind=="exit")420 else 500,easing=LinearEasing));onAction()}finally{running=false;phase.snapTo(0f)}}}}){
    Column(horizontalAlignment = Alignment.CenterHorizontally) {
      val icon = Modifier.size(if (caption == null) 24.dp else 18.dp)
      when(kind){"exit"->GalleryExitGlyph(phase.value,icon);"move"->GalleryFolderInputGlyph(phase.value,icon);"rename"->GalleryRenameGlyph(phase.value,icon);else->PinchingTrashGlyph(kotlin.math.sin(phase.value*kotlin.math.PI).toFloat(),icon)}
      if (caption != null) MusicLabel(caption, Modifier.clearAndSetSemantics {}, size = 10, line = 13, maxLines = 1)
    }
  }
}
@Composable
internal fun MediaSelectionVisibility(
  visible: Boolean,
  modifier: Modifier = Modifier,
  atBottom: Boolean = false,
  content: @Composable () -> Unit,
) {
  val enter = fadeIn(tween(220, delayMillis = 120)) +
    slideInVertically(tween(260)) { if (atBottom) it else -it }
  val exit = fadeOut(tween(240)) + slideOutVertically(tween(280)) { if (atBottom) it else -it }
  AnimatedVisibility(
    visible,
    modifier,
    enter = if (atBottom) enter + expandVertically(tween(260), expandFrom = Alignment.Bottom) else enter,
    exit = if (atBottom) exit + shrinkVertically(tween(280), shrinkTowards = Alignment.Bottom) else exit,
  ) { content() }
}

@Composable
internal fun MediaSelectionBar(
  count: Int,
  all: Boolean,
  enabled: Boolean,
  onAll: () -> Unit,
  onMove: () -> Unit,
  onDelete: () -> Unit,
  onCancel: () -> Unit,
  onRename: (() -> Unit)? = null,
  onRemove: (() -> Unit)? = null,
  countLabel: String = "已选 $count 项",
  moveLabel: String = "移动到相册",
  deleteLabel: String = "删除所选项目",
  moveCaption: String? = null,
) {
  val progress by animateFloatAsState(if(all)1f else 0f,tween(420),label="gallery select all")
  Row(Modifier.fillMaxWidth().height(48.dp).background(androidx.compose.ui.graphics.Color.White).padding(horizontal=12.dp),verticalAlignment=androidx.compose.ui.Alignment.CenterVertically){
    MusicLabel(countLabel,Modifier.weight(1f).semantics { liveRegion = LiveRegionMode.Polite },size=11,line=16)
    if(onRename != null)Box(Modifier.width(44.dp)){androidx.compose.animation.AnimatedVisibility(count==1,enter=androidx.compose.animation.fadeIn(tween(500)),exit=androidx.compose.animation.fadeOut(tween(440))){GalleryMotionAction("rename","重命名相册",enabled&&count==1,Modifier.width(44.dp),onRename)}}
    val actionWidth = if (moveCaption == null) 44.dp else 48.dp
    BatchIconButton(if (all) "取消全选" else "全选",enabled,Modifier.width(actionWidth),onAll){RangeSelectGlyph(progress,Modifier.size(24.dp))}
    GalleryMotionAction("move",moveLabel,enabled&&count>0,Modifier.width(actionWidth),onMove,moveCaption)
    if (onRemove != null) {
      BatchIconButton("移出分类", enabled && count > 0, Modifier.width(actionWidth), onRemove) {
        MusicLabel("移出分类", Modifier.clearAndSetSemantics {}, size = 10, line = 13, maxLines = 1)
      }
    }
    GalleryMotionAction("delete",deleteLabel,enabled&&count>0,Modifier.width(actionWidth),onDelete)
    GalleryMotionAction("exit","退出多选",enabled,Modifier.width(actionWidth),onCancel)
  }
}

/** X outline redraw, adapted from the same lucide-animated icon set. */
@Composable private fun GalleryExitGlyph(progress:Float,modifier:Modifier){
  Canvas(modifier){
    val unit=size.width/24f
    fun line(x:Float,y:Float,a:Float,b:Float,p:Float){if(p<=0f)return;drawLine(androidx.compose.ui.graphics.Color.Black.copy(alpha=p),androidx.compose.ui.geometry.Offset(x*unit,y*unit),androidx.compose.ui.geometry.Offset((x+(a-x)*p)*unit,(y+(b-y)*p)*unit),1.6f*unit,androidx.compose.ui.graphics.StrokeCap.Round)}
    val p=if(progress<=0f)1f else (progress*1.8f).coerceIn(0f,1f)
    val q=if(progress<=0f)1f else ((progress-.32f)/.68f).coerceIn(0f,1f)
    line(18f,6f,6f,18f,p);line(6f,6f,18f,18f,q)
  }
}
