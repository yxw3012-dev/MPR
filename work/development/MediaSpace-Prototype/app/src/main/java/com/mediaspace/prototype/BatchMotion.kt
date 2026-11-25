package com.mediaspace.prototype

import android.graphics.Path
import android.graphics.Paint
import android.graphics.PathMeasure
import androidx.compose.animation.core.*
import androidx.compose.foundation.*
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.selection.toggleable
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.layout.layout
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.nativeCanvas
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.*
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.launch
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.delay
import org.json.JSONObject

internal class BatchSession {
  var visible:List<Int> =emptyList()
  val removed=mutableStateMapOf<String,Set<Int>>()
  val collapsing=mutableStateMapOf<String,Set<Int>>()
  val enabled=mutableStateOf(false)
  val selected=mutableStateOf(setOf<Int>())
  fun delete(scope:CoroutineScope,page:String,onCommit:(Set<Int>)->Unit) {
    val ids=selected.value.intersect(visible.toSet())-(collapsing[page]?:emptySet())
    if(ids.isEmpty())return
    collapsing[page]=(collapsing[page]?:emptySet())+ids
    selected.value=emptySet()
    scope.launch {
      val scale=coroutineContext[androidx.compose.ui.MotionDurationScale]?.scaleFactor?:1f
      delay((FavoriteRowCollapseMillis*scale).toLong()+32L)
      androidx.compose.runtime.snapshots.Snapshot.withMutableSnapshot {
        removed[page]=(removed[page]?:emptySet())+ids
        onCommit(ids)
        collapsing[page]=(collapsing[page]?:emptySet())-ids
      }
    }
  }
}

@Composable internal fun BatchAction(active:Boolean,visual:androidx.compose.ui.unit.Dp=24.dp,onClick:()->Unit) {
  val progress by animateFloatAsState(if(active)1f else 0f,tween(360),label="batch entry")
  Box(Modifier.size(48.dp).semantics{contentDescription="多选"}.quietClick(onClick),contentAlignment=Alignment.Center) {
    Canvas(Modifier.size(visual)) {
      val u=size.width/24f
      fun line(a:Offset,b:Offset)=drawLine(MusicVisual.ink,a*u,b*u,1.5f*u,StrokeCap.Round)
      repeat(3){i->val y=5f+i*7f
        line(Offset(10f,y),Offset(22f,y))
        val t=(progress*3-i).coerceIn(0f,1f)
        if(t==0f)line(Offset(3f,y),Offset(5f,y)) else {
          line(Offset(2f,y),Offset(2f+2f*(t*3).coerceAtMost(1f),y+2f*(t*3).coerceAtMost(1f)))
          if(t>1f/3f)line(Offset(4f,y+2f),Offset(4f+3f*((t-1f/3f)*1.5f),y+2f-5f*((t-1f/3f)*1.5f)))
        }
      }
    }
  }
}

@Composable internal fun BatchRowControls(batch:Boolean,checked:Boolean,liked:Boolean,identity:String,onLike:()->Unit,onCheck:()->Unit) {
  val slide=animateFloatAsState(if(batch)1f else 0f,spring(0.65f,500f),label="batch controls")
  Box(Modifier.layout { measurable,constraints ->
    val width=(48f+48f*slide.value.coerceAtLeast(0f)).dp.roundToPx().coerceIn(constraints.minWidth,constraints.maxWidth)
    val child=measurable.measure(constraints.copy(minWidth=width,maxWidth=width))
    layout(child.width,child.height){child.placeRelative(0,0)}
  }.height(48.dp).clipToBounds()) {
    FavoriteButton(liked,identity,Modifier.align(Alignment.CenterStart),visualScale=.8f,onClick=onLike)
    Box(Modifier.offset{androidx.compose.ui.unit.IntOffset((48f+48f*(1f-slide.value)).dp.roundToPx(),0)}.size(48.dp)
      .toggleable(checked,enabled=batch,role=Role.Checkbox,interactionSource=null,indication=null,onValueChange={onCheck()}),contentAlignment=Alignment.Center) {
      BatchCheckboxGlyph(checked,Modifier.size(26.dp))
    }
  }
}

private object CheckboxData {
  @Volatile private var cached:JSONObject?=null
  fun get(resources:android.content.res.Resources):JSONObject=cached?:synchronized(this) {
    cached?:resources.openRawResource(R.raw.batch_checkbox).bufferedReader().use{JSONObject(it.readText())}.also{cached=it}
  }
}
private class CheckboxGroup(items:org.json.JSONArray) {
  private val parts=(0 until items.length()).map{items.getJSONObject(it)}
  private val shape=parts.first{it.getString("ty")=="sh"}.getJSONObject("ks").getJSONObject("k")
  private val trim=parts.first{it.getString("ty")=="tm"}
  private val transform=parts.first{it.getString("ty")=="tr"}
  val start=DeleteTrack(trim.getJSONObject("s"));val end=DeleteTrack(trim.getJSONObject("e"))
  val position=DeleteTrack(transform.getJSONObject("p"));val scale=DeleteTrack(transform.getJSONObject("s"))
  val visible=Path()
  val measure:PathMeasure
  val length:Float
  init {
    val v=shape.getJSONArray("v");val ins=shape.getJSONArray("i");val outs=shape.getJSONArray("o")
    fun x(a:org.json.JSONArray,i:Int,j:Int)=a.getJSONArray(i).getDouble(j).toFloat()
    val path=Path();path.moveTo(x(v,0,0),x(v,0,1));val closed=shape.getBoolean("c")
    repeat(if(closed)v.length() else v.length()-1){i->val n=(i+1)%v.length();path.cubicTo(x(v,i,0)+x(outs,i,0),x(v,i,1)+x(outs,i,1),x(v,n,0)+x(ins,n,0),x(v,n,1)+x(ins,n,1),x(v,n,0),x(v,n,1))};if(closed)path.close()
    measure=PathMeasure(path,closed);length=measure.length
  }
}
@Composable internal fun BatchCheckboxGlyph(checked:Boolean,modifier:Modifier) {
  val resources=LocalContext.current.resources
  val groups=remember(resources){
    val a=CheckboxData.get(resources).getJSONArray("layers").getJSONObject(0).getJSONArray("shapes")
    List(a.length()){CheckboxGroup(a.getJSONObject(it).getJSONArray("it"))}
  }
  val frame=remember{Animatable(if(checked)30f else 0f)}
  LaunchedEffect(checked){val target=if(checked)30f else 0f;if(frame.value!=target)frame.animateTo(target,tween((kotlin.math.abs(target-frame.value)*1000/30).toInt().coerceAtLeast(1),easing=LinearEasing))}
  val paint=remember{Paint(Paint.ANTI_ALIAS_FLAG).apply{style=Paint.Style.STROKE;color=android.graphics.Color.BLACK;strokeWidth=1.4f;strokeCap=Paint.Cap.ROUND;strokeJoin=Paint.Join.ROUND}}
  Canvas(modifier) {
    val c=drawContext.canvas.nativeCanvas;c.save();c.scale(size.width/32f,size.height/32f);c.translate(4f,4f)
    groups.forEach { group ->
      val start=group.start.at(frame.value)[0]/100f;val end=group.end.at(frame.value)[0]/100f
      group.visible.rewind();group.measure.getSegment(group.length*start,group.length*end,group.visible,true)
      val position=group.position.at(frame.value);val scale=group.scale.at(frame.value)
      c.save();c.translate(position[0],position[1]);c.scale(scale[0]/100f,scale[1]/100f);c.drawPath(group.visible,paint);c.restore()
    };c.restore()
  }
}

@Composable internal fun BatchBottomBar(active:Boolean,count:Int,allSelected:Boolean,onDelete:()->Unit,onDownload:()->Unit,onAll:()->Unit,onDone:()->Unit,favoriteAction:Boolean=false,allFavorite:Boolean=false,extraFavorite:Boolean=false,extraFavoriteChecked:Boolean=false,onExtraFavorite:()->Unit={},showTransferAction:Boolean=true,deleteLabel:String="删除所选歌曲",visibilityOverride:Float?=null,showDeleteAction:Boolean=true) {
  val shown=visibilityOverride?:animateFloatAsState(if(active)1f else 0f,spring(0.8f,500f),label="batch bottom").value
  val scope=rememberCoroutineScope()
  val pinch=remember{Animatable(0f)}
  val selection by animateFloatAsState(if(allSelected)1f else 0f,tween(420,easing=FastOutSlowInEasing),label="select all paths")
  var downloadReplay by remember{mutableIntStateOf(0)}
  val concealed=!active&&shown<=0.001f
  Column(Modifier.fillMaxWidth().height(60.dp).graphicsLayer{translationY=60.dp.toPx()*(1f-shown);alpha=if(concealed)0f else 1f}
    .then(if(concealed)Modifier.clearAndSetSemantics{} else Modifier).background(Color.White)) {
    MusicRule()
    Row(Modifier.fillMaxSize(),verticalAlignment=Alignment.CenterVertically) {
      BatchIconButton("全选或取消全选",active,Modifier.weight(1f),{
        onAll()
      }){RangeSelectGlyph(selection,Modifier.size(24.dp))}
      if(showDeleteAction)BatchIconButton(deleteLabel,active&&count>0,Modifier.weight(1f),{
        scope.launch{pinch.animateTo(1f,tween(100));pinch.animateTo(0f,spring(0.4f,500f))};onDelete()
      }){PinchingTrashGlyph(pinch.value,Modifier.size(24.dp))}
      if(extraFavorite)Box(Modifier.weight(1f).height(48.dp),contentAlignment=Alignment.Center){
        FavoriteButton(extraFavoriteChecked,"batch-queue-favorite",Modifier.graphicsLayer{alpha=if(active&&count>0)1f else .35f},enabled=active&&count>0,onClick=onExtraFavorite)
      }
      if(showTransferAction) {
      if(favoriteAction)Box(Modifier.weight(1f).height(48.dp),contentAlignment=Alignment.Center){
        FavoriteButton(allFavorite,"batch-import-favorite",Modifier.graphicsLayer{alpha=if(active&&count>0)1f else .35f},enabled=active&&count>0,onClick=onDownload)
      } else BatchIconButton("下载所选歌曲",active&&count>0,Modifier.weight(1f),{downloadReplay++;onDownload()}){
        BatchDownloadGlyph(downloadReplay,Modifier.size(28.dp))
      }
      }
      BatchIconButton("完成多选",active,Modifier.weight(1f),onDone){
        MusicAsset(R.drawable.ms_check,Modifier.size(24.dp),tint=Color.Black)
      }
    }
  }
}

@Composable internal fun BatchIconButton(label:String,enabled:Boolean,modifier:Modifier,onClick:()->Unit,content:@Composable ()->Unit) {
  Box(modifier.height(48.dp).semantics(mergeDescendants=true){contentDescription=label}
    .clickable(interactionSource=null,indication=null,enabled=enabled,role=Role.Button,onClick=onClick),contentAlignment=Alignment.Center) {
    Box(Modifier.graphicsLayer{alpha=if(enabled)1f else 0.35f}){content()}
  }
}

/** Fixed-size range icon: corner paths join and four regions fill in sequence. */
@Composable internal fun RangeSelectGlyph(progress:Float,modifier:Modifier) {
  Canvas(modifier) {
    val unit=size.width/24f
    val p=progress.coerceIn(0f,1f)
    fun point(x:Float,y:Float)=Offset(x*unit,y*unit)
    fun line(x:Float,y:Float,a:Float,b:Float,alpha:Float=1f)=drawLine(MusicVisual.ink.copy(alpha=alpha),point(x,y),point(a,b),1.4f*unit,StrokeCap.Round)
    val end=8f+4f*p;val start=16f-4f*p
    line(3f,end,3f,3f);line(3f,3f,end,3f)
    line(start,3f,21f,3f);line(21f,3f,21f,end)
    line(21f,start,21f,21f);line(21f,21f,start,21f)
    line(end,21f,3f,21f);line(3f,21f,3f,start)
    line(11f,3f,13f,3f,1f-p);line(11f,21f,13f,21f,1f-p)
    line(3f,11f,3f,13f,1f-p);line(21f,11f,21f,13f,1f-p)
    line(8f,8f,16f,8f,1f-p);line(16f,8f,16f,16f,1f-p)
    line(16f,16f,8f,16f,1f-p);line(8f,16f,8f,8f,1f-p)
    repeat(4){index->
      val fill=(p*1.6f-index*0.2f).coerceIn(0f,1f)
      val side=3f*fill
      val cx=9.5f+(index%2)*5f;val cy=9.5f+(index/2)*5f
      drawRect(MusicVisual.ink.copy(alpha=fill),point(cx-side/2f,cy-side/2f),androidx.compose.ui.geometry.Size(side*unit,side*unit))
    }
  }
}

