package com.mediaspace.prototype

import android.graphics.BitmapFactory
import android.graphics.Paint
import android.os.SystemClock
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.tween
import androidx.compose.foundation.background
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.gestures.*
import androidx.compose.foundation.layout.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.drawscope.drawIntoCanvas
import androidx.compose.ui.graphics.nativeCanvas
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.input.pointer.*
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.*
import androidx.compose.ui.unit.*
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlin.math.*

@Composable internal fun PhotoTimeline(ids:List<Int>,modifier:Modifier=Modifier,videos:Boolean=false,album:Boolean=false,selected:Set<Int> = emptySet(),onLongPress:(Int)->Unit = {},catalog:List<GalleryItem> = galleryCatalog,selectionMode:Boolean=false,selectedIds:Set<Int> = emptySet(),byImportDate:Boolean=false,onOpen:(Int,List<Int>)->Unit) {
  val data=remember(ids,catalog.toList(),byImportDate){datedPhotos(ids,catalog,byImportDate)};val resources=LocalContext.current.resources
  val drawables=remember(ids){ids.map{catalog[it].image}.distinct()}

  val density=LocalDensity.current;val unit=density.density;val fontScale=density.fontScale
  var level by rememberSaveable{mutableFloatStateOf(0f)};var scroll by rememberSaveable{mutableFloatStateOf(0f)}
  var shiftX by remember{mutableFloatStateOf(0f)};var pinching by remember{mutableStateOf(false)}
  var suppressUntil by remember{mutableLongStateOf(0L)};var settling by remember{mutableStateOf<Job?>(null)}
  val scope=rememberCoroutineScope();val orderedIds = remember(data) { data.map { it.id } };val open by rememberUpdatedState<(Int)->Unit> { id -> onOpen(id, orderedIds) };val hold by rememberUpdatedState(onLongPress)
  Column(modifier.fillMaxWidth().padding(horizontal=24.dp).padding(top=8.dp)) {
    MusicEyebrow(if(album)"02 / ALBUM CONTENTS" else if(videos)"02 / VIDEOS" else "02 / PHOTOS");Spacer(Modifier.height(8.dp))
    BoxWithConstraints(Modifier.weight(1f).fillMaxWidth().clipToBounds()) {
      val width=with(density){maxWidth.toPx()};val height=with(density){maxHeight.toPx()}
      val layouts=remember(data,width,unit,fontScale){(0..2).map{timePhotoLayout(data,width,it,unit,fontScale)}}
      val requested by remember(data,layouts,height){derivedStateOf{data.filter{photo->timePhotoRect(layouts,photo.id,level)?.let{it.top+it.height>=scroll-height*.5f&&it.top<scroll+height*1.5f}?:false}.take(240).map{catalog[it.id].image}}}
      val privateGrid=LocalGalleryConnection.current?.backend?.privateMode==true
      var firstReady by remember{mutableStateOf(false)}
      val firstScreen=if(privateGrid && !firstReady)data.filter{photo->
        timePhotoRect(layouts,photo.id,level)?.let{it.top+it.height>=scroll && it.top<scroll+height}==true
      }.map{catalog[it.id].image} else emptyList()
      val images=galleryImages(requested,firstScreen=firstScreen,onFirstScreenReady=
        if(firstScreen.isNotEmpty())({firstReady=true}) else null)
      val pen=remember{Paint(Paint.ANTI_ALIAS_FLAG)}
      fun maximum(at:Float)=(timePhotoHeight(layouts,at)-height).coerceAtLeast(0f)
      fun rect(id:Int,at:Float=level)=timePhotoRect(layouts,id,at)
      fun pick(point:Offset):Int? = data.filter{(rect(it.id)?.alpha?:0f)>.1f}.minByOrNull{photo->val r=rect(photo.id)!!;val x=r.left+r.width/2+shiftX;val y=r.top+r.height/2-scroll;(x-point.x).pow(2)+(y-point.y).pow(2)}?.id
      fun animate(target:Int,point:Offset) {
        settling?.cancel();val id=pick(point);val r=id?.let{rect(it)};val fx=if(r!=null)((point.x-shiftX-r.left)/r.width).coerceIn(0f,1f) else .5f;val fy=if(r!=null)((point.y+scroll-r.top)/r.height).coerceIn(0f,1f) else .5f
        val from=level;val fromX=shiftX;val fromScroll=scroll
        settling=scope.launch {Animatable(0f).animateTo(1f,tween(240,easing=FastOutSlowInEasing)) {
          level=from+(target-from)*value;shiftX=fromX*(1f-value)
          scroll=(id?.let{rect(it,level)}?.let{it.top+fy*it.height-point.y}?:fromScroll).coerceIn(0f,maximum(level))
        };level=target.toFloat();shiftX=0f}
      }
      val scrolling=rememberScrollableState{delta->val old=scroll;scroll=(scroll-delta).coerceIn(0f,maximum(level));old-scroll}
      LaunchedEffect(layouts,height){scroll=scroll.coerceIn(0f,maximum(level))}
      Canvas(Modifier.fillMaxSize().musicListEntrance(!privateGrid||firstReady||(data.isNotEmpty()&&firstScreen.isEmpty())).clipToBounds()
        .scrollable(scrolling,Orientation.Vertical,enabled=!pinching,reverseDirection=false)
        .semantics {
          contentDescription=(if(album)"相册内容" else if(videos)"视频片段" else "所有照片")+"，双指捏合按月或年查看，张开按日查看"
          customActions=buildList {
            listOf("按日查看","按月查看","按年查看").forEachIndexed{mode,label->add(CustomAccessibilityAction(label){animate(mode,Offset(width/2,height/2));true})}
            ids.forEach{id->add(CustomAccessibilityAction("预览${catalog[id].name}"){open(id);true})}
          }
        }
        .pointerInput(layouts,width,height){awaitEachGesture {
          val down=awaitFirstDown(requireUnconsumed=false);val interrupted=settling?.isActive==true;settling?.cancel()
          var used=false;var anchor:Int?=null;var fx=.5f;var fy=.5f;var center=down.position
          try {
            do {
              val event=awaitPointerEvent(PointerEventPass.Initial)
              if(event.changes.count{it.pressed}>=2) {
                val centroid=event.calculateCentroid(useCurrent=true)
                if(centroid.x.isFinite()&&centroid.y.isFinite()) {
                  center=centroid
                  if(!used){used=true;pinching=true;suppressUntil=Long.MAX_VALUE;anchor=pick(center);anchor?.let{rect(it)}?.let{r->fx=((center.x-shiftX-r.left)/r.width).coerceIn(0f,1f);fy=((center.y+scroll-r.top)/r.height).coerceIn(0f,1f)}}
                  val zoom=event.calculateZoom()
                  if(zoom.isFinite()&&zoom>0f){level=(level-ln(zoom)/ln(2f)*2f).coerceIn(0f,2f);anchor?.let{rect(it)}?.let{r->shiftX=center.x-r.left-fx*r.width;scroll=(r.top+fy*r.height-center.y).coerceIn(0f,maximum(level))}}
                }
              }
              if(used)event.changes.forEach{it.consume()}
            } while(event.changes.any{it.pressed})
          } finally {
            if(used){pinching=false;suppressUntil=SystemClock.uptimeMillis()+250L;animate(level.roundToInt().coerceIn(0,2),center)}else if(interrupted)animate(level.roundToInt().coerceIn(0,2),center)
          }
        }}
        .pointerInput(layouts,width,height,selectionMode){detectTapGestures(onLongPress={point->data.firstOrNull{photo->rect(photo.id)?.let{r->photoEntryHit(r,0f,point.x-shiftX,point.y+scroll,unit)}?:false}?.let{hold(it.id)}},onTap={point->
          if(SystemClock.uptimeMillis()<suppressUntil)return@detectTapGestures
          val hit=data.firstOrNull{photo->rect(photo.id)?.let{r->photoEntryHit(r,0f,point.x-shiftX,point.y+scroll,unit)}?:false}
          if(selectionMode&&hit!=null)open(hit.id)
          else if(level>=1.5f){if(hit!=null||layouts[2].months.any{m->point.x>=m.rect.left&&point.x<=m.rect.left+m.rect.width&&point.y+scroll>=m.rect.top&&point.y+scroll<=m.rect.top+m.rect.height})animate(1,point)}
          else if(hit!=null)open(hit.id)
          else if(level>=.5f&&layouts[1].labels.any{point.y+scroll in it.y..(it.y+16*unit*fontScale)})animate(0,point)
        })}
      ) {
        data.forEach{photo->val r=rect(photo.id)?:return@forEach;if(r.alpha<=0f)return@forEach;val entry=0f;val tileAlpha=r.alpha*(1f-entry).coerceIn(0f,1f);val y=r.top-scroll+28*unit*entry;val x=r.left+shiftX;if(y+r.height<0||y>size.height||x+r.width<0||x>size.width)return@forEach
          val image=images[catalog[photo.id].image]?:return@forEach
          val factor=max(r.width/image.width,r.height/image.height);val sw=(r.width/factor).roundToInt().coerceIn(1,image.width);val sh=(r.height/factor).roundToInt().coerceIn(1,image.height)
          drawImage(image,srcOffset=IntOffset((image.width-sw)/2,(image.height-sh)/2),srcSize=IntSize(sw,sh),dstOffset=IntOffset(x.roundToInt(),y.roundToInt()),dstSize=IntSize(r.width.roundToInt().coerceAtLeast(1),r.height.roundToInt().coerceAtLeast(1)),alpha=tileAlpha)
          if(photo.id in selectedIds)drawRect(androidx.compose.ui.graphics.Color.Black.copy(alpha=.28f*tileAlpha),Offset(x,y),androidx.compose.ui.geometry.Size(r.width,r.height))
          if(catalog[photo.id].video&&r.width>=48*unit){
            pen.textSize=9*unit*fontScale;pen.color=android.graphics.Color.WHITE;pen.alpha=(tileAlpha*255).toInt();pen.setShadowLayer(2*unit,0f,unit,android.graphics.Color.BLACK)
            drawIntoCanvas{it.nativeCanvas.drawText(videoBadge(catalog[photo.id].seconds),x+4*unit,y+r.height-4*unit,pen)};pen.clearShadowLayer()
          }
        }
        val lo=floor(level).toInt().coerceIn(0,2);val hi=(lo+1).coerceAtMost(2);val t=level-lo
        fun labels(layout:TimeLayout,alpha:Float){if(alpha<=0)return;pen.color=MusicVisual.caption.toArgb();pen.alpha=(alpha*255).toInt().coerceIn(0,255);pen.textSize=11*unit*fontScale;val metrics=pen.fontMetrics;val baseline=(max(16f,13f*fontScale)*unit-metrics.top-metrics.bottom)/2
          drawIntoCanvas{canvas->layout.labels.forEach{label->val y=label.y-scroll;if(y+baseline>=0&&y<size.height)canvas.nativeCanvas.drawText(label.text,label.x+shiftX,y+baseline,pen)}}
        }
        labels(layouts[lo],1f-t);if(hi!=lo)labels(layouts[hi],t)
      }
      if(selectionMode)data.forEach{photo->val r=rect(photo.id)?:return@forEach;val entry=0f;val y=r.top-scroll+28*unit*entry;val x=r.left+shiftX
        if(r.alpha>.1f&&y+r.height>=0&&y<height&&r.width>14*unit){
          val side=with(density){minOf(24*unit,r.width*.4f).toDp()}
          Box(Modifier.offset{IntOffset((x+r.width-with(density){side.toPx()}-3*unit).roundToInt(),(y+r.height-with(density){side.toPx()}-3*unit).roundToInt())}.size(side).quietClick{open(photo.id)}){BatchCheckboxGlyph(photo.id in selectedIds,Modifier.fillMaxSize().background(androidx.compose.ui.graphics.Color.White.copy(alpha=.9f),androidx.compose.foundation.shape.RoundedCornerShape(3.dp)))}
        }
      }
    }
  }
}




