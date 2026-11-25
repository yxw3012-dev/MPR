package com.mediaspace.prototype

import androidx.activity.compose.BackHandler
import androidx.compose.animation.*
import androidx.compose.animation.core.*
import androidx.compose.foundation.*
import androidx.compose.foundation.gestures.detectDragGesturesAfterLongPress
import androidx.compose.foundation.gestures.scrollBy
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.*
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.withStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.zIndex
import kotlinx.coroutines.launch
import kotlin.math.abs

internal enum class QueuePlayMode(val label:String) { SEQUENCE("顺序播放"), SINGLE("单曲循环"), SHUFFLE("随机播放") }

@OptIn(ExperimentalMaterial3Api::class)
@Composable internal fun QueueSheet(queue:List<Int>,current:Int,playing:Boolean,mode:QueuePlayMode,
  onMode:(QueuePlayMode)->Unit,onDismiss:()->Unit,onPlay:(Int)->Unit,onReorder:(List<Int>)->Unit,
  onRemove:(Set<Int>)->Unit,onDownload:(Set<Int>)->Unit,likedIds:Set<Int>,onFavorite:(Set<Int>)->Unit) {
  val state=rememberModalBottomSheetState(skipPartiallyExpanded=true)
  val close=rememberSheetDismissMotion(state,onDismiss)
  val list=rememberLazyListState()
  val scope=rememberCoroutineScope()
  val density=LocalDensity.current
  var batch by remember{mutableStateOf(false)}
  var selected by remember{mutableStateOf(setOf<Int>())}
  var dragged by remember{mutableStateOf<Int?>(null)}
  var dragTop by remember{mutableFloatStateOf(0f)}
  var landing by remember{mutableStateOf<Pair<Int,Animatable<Float,AnimationVector1D>>?>(null)}
  val dot=animateFloatAsState(queue.indexOf(current).coerceAtLeast(0).toFloat(),tween(620,easing=FastOutSlowInEasing),label="queue green marker")
  val latestQueue by rememberUpdatedState(queue)
  val reorder by rememberUpdatedState(onReorder)
  val edge=with(density){48.dp.toPx()}
  fun reorderAtFinger() {
    val id=dragged?:return
    val infos=list.layoutInfo.visibleItemsInfo
    val own=infos.firstOrNull{it.key==id}?:return
    val center=dragTop+own.size/2f
    val target=infos.minByOrNull{abs(it.offset+it.size/2f-center)}?:return
    val from=latestQueue.indexOf(id);val to=latestQueue.indexOf((target.key as? Int)?:return)
    if(from>=0&&to>=0&&from!=to)reorder(latestQueue.toMutableList().apply{add(to,removeAt(from))})
  }
  fun finishDrag() {
    val id=dragged?:return
    val offset=dragTop-(list.layoutInfo.visibleItemsInfo.firstOrNull{it.key==id}?.offset?:dragTop.toInt())
    val animation=Animatable(offset)
    landing=id to animation;dragged=null
    scope.launch{animation.animateTo(0f,spring(.75f,650f));if(landing?.second===animation)landing=null}
  }
  BackHandler(batch){batch=false;selected=emptySet()}
  LaunchedEffect(queue){selected=selected.intersect(queue.toSet());if(dragged!=null&&dragged !in queue)dragged=null}
  LaunchedEffect(dragged) {
    if(dragged!=null) {
      var before=withFrameNanos{it}
      while(dragged!=null) {
        val now=withFrameNanos{it};val dt=((now-before)/1_000_000_000f).coerceAtMost(.05f);before=now
        val viewport=list.layoutInfo
        val height=viewport.visibleItemsInfo.firstOrNull{it.key==dragged}?.size?:0
        val center=dragTop+height/2f
        val velocity=when {
          center<viewport.viewportStartOffset+edge->-((viewport.viewportStartOffset+edge-center)/edge).coerceIn(0f,1f)*650f
          center>viewport.viewportEndOffset-edge->((center-viewport.viewportEndOffset+edge)/edge).coerceIn(0f,1f)*650f
          else->0f
        }
        if(velocity!=0f){list.scrollBy(velocity*dt);reorderAtFinger()}
      }
    }
  }
  ModalBottomSheet(onDismissRequest=onDismiss,sheetState=state,sheetGesturesEnabled=dragged==null,
    containerColor=androidx.compose.ui.graphics.Color.White,shape=RoundedCornerShape(topStart=24.dp,topEnd=24.dp),
    dragHandle={Box(Modifier.fillMaxWidth().height(24.dp),contentAlignment=Alignment.Center){Box(Modifier.width(40.dp).height(4.dp).background(MusicVisual.divider,RoundedCornerShape(2.dp)))}}) {
    Column(Modifier.fillMaxWidth().height((LocalConfiguration.current.screenHeightDp*.64f).dp)) {
      Row(Modifier.fillMaxWidth().padding(horizontal=24.dp).height(36.dp),verticalAlignment=Alignment.CenterVertically) {
        MusicLabel("正在播放",size=17,line=24)
        Spacer(Modifier.width(8.dp));MusicLabel(queue.size.toString(),size=11,line=16,color=MusicVisual.secondary,editorial=true)
      }
      Row(Modifier.fillMaxWidth().padding(start=24.dp,end=16.dp).height(48.dp),verticalAlignment=Alignment.CenterVertically) {
        Row(Modifier.weight(1f).height(48.dp).semantics{contentDescription="播放模式：${mode.label}，点击切换"}.quietClick{onMode(QueuePlayMode.entries[(mode.ordinal+1)%3])},verticalAlignment=Alignment.CenterVertically) {
          QueueModeGlyph(mode,Modifier.size(20.dp));Spacer(Modifier.width(8.dp))
          AnimatedContent(mode,transitionSpec={(fadeIn(tween(160))+slideInVertically(tween(200)){it/3}) togetherWith (fadeOut(tween(120))+slideOutVertically(tween(180)){-it/3})},label="queue mode label") {MusicLabel(it.label,size=12,line=18,color=MusicVisual.secondary)}
        }
        BatchAction(batch,visual=20.dp){batch=!batch;selected=emptySet()}
      }
      MusicRule(Modifier.padding(horizontal=24.dp))
      Box(Modifier.weight(1f).fillMaxWidth().clipToBounds()) {
      LazyColumn(Modifier.fillMaxSize(),state=list,contentPadding=PaddingValues(start=24.dp,end=24.dp,bottom=16.dp)) {
        items(queue,key={it}) { id ->
          val markerIndex=queue.indexOf(id)
          val floating=dragged==id
          val settling=landing?.first==id
          val selection by animateFloatAsState(if(batch)1f else 0f,spring(.65f,500f),label="queue checkbox")
          Row(Modifier.fillMaxWidth().height(48.dp)
            .animateItem(fadeInSpec=null,fadeOutSpec=null,placementSpec=if(floating||settling)null else spring(.85f,650f))
            .zIndex(if(floating||settling)1f else 0f)
            .graphicsLayer{translationY=if(floating)dragTop-(list.layoutInfo.visibleItemsInfo.firstOrNull{it.key==id}?.offset?:dragTop.toInt()) else if(settling)landing?.second?.value?:0f else 0f}
            .background(androidx.compose.ui.graphics.Color.White),verticalAlignment=Alignment.CenterVertically) {
            val song=demo[id]
            Row(Modifier.weight(1f).fillMaxHeight().quietClick{if(batch)selected=if(id in selected)selected-id else selected+id else onPlay(id)},verticalAlignment=Alignment.CenterVertically) {
              Text(buildAnnotatedString {
                withStyle(SpanStyle(color=MusicVisual.ink,fontSize=14.sp,fontWeight=FontWeight.Normal)){append(song.name)}
                withStyle(SpanStyle(color=MusicVisual.secondary,fontSize=11.sp,fontWeight=FontWeight.Normal)){append(" - ");append(song.artist)}
              },maxLines=1,overflow=TextOverflow.Ellipsis,fontFamily=MusicVisual.body,lineHeight=20.sp,
                modifier=Modifier.graphicsLayer{
                  val distance=abs(markerIndex-dot.value)
                  val wave=if(distance<1f)(.5f+.5f*kotlin.math.cos(distance*kotlin.math.PI).toFloat()) else 0f
                  translationX=if(dragged==null)12.dp.toPx()*wave else if(id==current)12.dp.toPx() else 0f
                }.semantics{if(id==current)stateDescription=if(playing)"正在播放" else "已暂停"})
            }
            // Only the handle starts a drag; tapping/scrolling the song text keeps its normal behavior.
            Box(Modifier.size(48.dp).semantics{
              contentDescription="拖动调整${song.name}顺序"
              customActions=listOf(
                CustomAccessibilityAction("上移"){val i=latestQueue.indexOf(id);if(i>0){reorder(latestQueue.toMutableList().apply{add(i-1,removeAt(i))});true}else false},
                CustomAccessibilityAction("下移"){val i=latestQueue.indexOf(id);if(i>=0&&i<latestQueue.lastIndex){reorder(latestQueue.toMutableList().apply{add(i+1,removeAt(i))});true}else false})
            }.pointerInput(id,batch) {
              if(!batch)detectDragGesturesAfterLongPress(
                onDragStart={list.layoutInfo.visibleItemsInfo.firstOrNull{it.key==id}?.let{landing=null;dragTop=it.offset.toFloat();dragged=id}},
                onDragEnd={finishDrag()},onDragCancel={finishDrag()},
                onDrag={change,amount->change.consume();dragTop+=amount.y;reorderAtFinger()})
            },contentAlignment=Alignment.Center) {
              Canvas(Modifier.size(16.dp)){val u=size.width/16f;repeat(3){y->repeat(2){x->drawCircle(MusicVisual.secondary,1.05f*u,Offset((5f+x*6)*u,(3f+y*5)*u))}}}
            }
            Box(Modifier.width((48f*selection.coerceAtLeast(0f)).dp).height(48.dp).graphicsLayer{alpha=selection.coerceIn(0f,1f)}
              .toggleable(id in selected,enabled=batch,role=Role.Checkbox,interactionSource=null,indication=null,onValueChange={selected=if(id in selected)selected-id else selected+id}),contentAlignment=Alignment.Center) {
              BatchCheckboxGlyph(id in selected,Modifier.size(22.dp))
            }
          }
        }
      }
      if(queue.isNotEmpty()&&dragged==null)Canvas(Modifier.fillMaxSize()) {
        val row=48.dp.toPx();val y=(dot.value-list.firstVisibleItemIndex)*row-list.firstVisibleItemScrollOffset+row/2
        drawCircle(androidx.compose.ui.graphics.Color(0xFF18B978),2.dp.toPx(),Offset(26.dp.toPx(),y))
      }
      }
      Box(Modifier.fillMaxWidth().height(if(batch)60.dp else 0.dp)) {
        BatchBottomBar(batch,selected.size,queue.isNotEmpty()&&selected.containsAll(queue),
          {onRemove(selected);selected=emptySet()},
          {onDownload(selected);selected=emptySet()},
          {selected=if(selected.containsAll(queue))emptySet() else queue.toSet()},
          {batch=false;selected=emptySet()},extraFavorite=true,extraFavoriteChecked=selected.isNotEmpty()&&selected.all{it in likedIds},onExtraFavorite={onFavorite(selected)})
      }
    }
  }
}

/** Clean fixed icons crossfade rather than distorting the arrow paths between modes. */
@Composable private fun QueueModeGlyph(mode:QueuePlayMode,modifier:Modifier) {
  AnimatedContent(mode,modifier=modifier,transitionSpec={
    (fadeIn(tween(180))+scaleIn(tween(220),initialScale=.9f)) togetherWith fadeOut(tween(120))
  },label="queue mode icon") { shown ->
    Box(Modifier.fillMaxSize(),contentAlignment=Alignment.Center) {
      MusicAsset(if(shown==QueuePlayMode.SHUFFLE)R.drawable.ms_queue_shuffle else R.drawable.ms_queue_repeat,Modifier.fillMaxSize())
      if(shown==QueuePlayMode.SINGLE)MusicLabel("1",size=8,line=10,editorial=true)
    }
  }
}