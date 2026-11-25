package com.mediaspace.prototype

import android.graphics.BitmapFactory
import android.os.SystemClock
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.tween
import androidx.compose.foundation.background
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.gestures.detectHorizontalDragGestures
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.MotionDurationScale
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.geometry.RoundRect
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.drawscope.clipPath
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.CustomAccessibilityAction
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.customActions
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.dp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.repeatOnLifecycle
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.withContext
import kotlin.math.ceil
import kotlin.math.max
import kotlin.math.roundToInt
import kotlin.random.Random

internal data class MosaicTile(val photo:Int,val x:Float,val y:Float,val width:Float,val height:Float)
/** Stable seeded packing: each six-photo group exactly fills a rectangle without overlaps. */
internal fun recentMosaicTiles(photos:List<Int>):List<MosaicTile> {
  val ids=photos.distinct();if(ids.isEmpty())return emptyList()
  if(ids.size==1)return listOf(MosaicTile(ids[0],0f,0f,1f,1f))
  val random=Random(ids.fold(17){seed,id->31*seed+id})
  return buildList {
    repeat((ids.size+5)/6){group->
      val a=.28f+random.nextFloat()*.12f;val b=.22f+random.nextFloat()*.12f;val c=1f-a-b
      val split=.4f+random.nextFloat()*.22f;val top=.30f+random.nextFloat()*.16f;val middle=c*(.42f+random.nextFloat()*.18f)
      val x=group.toFloat();val start=group*6
      fun tile(index:Int,left:Float,y:Float,width:Float,height:Float){add(MosaicTile(ids[(start+index)%ids.size],x+left,y,width,height))}
      tile(0,0f,0f,a,1f);tile(1,a,0f,b,split);tile(2,a,split,b,1f-split)
      tile(3,a+b,0f,middle,top);tile(4,a+b+middle,0f,c-middle,top);tile(5,a+b,top,c,1f-top)
    }

  }
}
private fun wrapMosaic(value:Float,width:Float)=if(width>0f)((value%width)+width)%width else 0f
private fun mosaicRect(tile:MosaicTile,band:Float,height:Float,gap:Float)=Rect(tile.x*band+gap/2,tile.y*height+if(tile.y==0f)0f else gap/2,(tile.x+tile.width)*band-gap/2,(tile.y+tile.height)*height-if(tile.y+tile.height>=.9999f)0f else gap/2)

@Composable internal fun RecentPhotoMosaic(photos:List<Int>,active:Boolean,onLongPress:(Int)->Unit = {},catalog:List<GalleryItem> = galleryCatalog,selectionMode:Boolean=false,selectedIds:Set<Int> = emptySet(),onOpen:(Int)->Unit) {
  if(photos.isEmpty()){Spacer(Modifier.fillMaxWidth().height(232.dp));return}
  val tiles=remember(photos){recentMosaicTiles(photos)}
  val resources=LocalContext.current.resources;val density=LocalDensity.current
  val drawables=remember(photos){photos.map{catalog[it].image}.distinct()}
  val images=galleryImages(drawables)
  val alpha=animateFloatAsState(if(images.isEmpty())0f else 1f,tween(220),label="recent photos ready")
  var scroll by remember{mutableFloatStateOf(0f)}
  var pressed by remember{mutableStateOf(false)};var dragging by remember{mutableStateOf(false)}
  var resumeAt by remember{mutableLongStateOf(0L)}
  var manuallyPaused by remember{mutableStateOf(false)}
  val enabled=!selectionMode&&active&&LocalModuleActive.current&&photos.size>1&&!pressed&&!dragging&&!manuallyPaused&&images.isNotEmpty()
  val lifecycle=LocalLifecycleOwner.current.lifecycle;val onPhoto by rememberUpdatedState(onOpen);val onHold by rememberUpdatedState(onLongPress)
  BoxWithConstraints(Modifier.fillMaxWidth().height(232.dp).musicListEntrance().clipToBounds()) {
    val widthPx=with(density){maxWidth.toPx()};val heightPx=with(density){232.dp.toPx()};val gap=with(density){6.dp.toPx()}
    val band=widthPx*(if(photos.size==1)1f else 1.4f)
    val cycle=band*ceil(photos.distinct().size/6f).coerceAtLeast(1f)
    val speed=with(density){12.dp.toPx()}
    LaunchedEffect(enabled,cycle,lifecycle) {
      if(enabled)lifecycle.repeatOnLifecycle(Lifecycle.State.STARTED) {
        val motion=coroutineContext[MotionDurationScale]?.scaleFactor?:1f
        if(motion<=0f)return@repeatOnLifecycle
        delay((resumeAt-SystemClock.elapsedRealtime()).coerceAtLeast(0L))
        var previous=withFrameNanos{it}
        while(true){val now=withFrameNanos{it};val dt=((now-previous)/1_000_000_000f).coerceIn(0f,.05f);previous=now;scroll=wrapMosaic(scroll+speed*dt/motion,cycle)}
      }
    }
    LaunchedEffect(cycle){scroll=wrapMosaic(scroll,cycle)}
    Canvas(Modifier.fillMaxSize().clipToBounds().graphicsLayer{this.alpha=alpha.value}
      .semantics {
        contentDescription="最近拍摄照片拼图，可左右拖动或点击预览"
        customActions=buildList {
          add(CustomAccessibilityAction(if(manuallyPaused)"继续滚动" else "暂停滚动"){manuallyPaused=!manuallyPaused;true})
          photos.distinct().forEach{id->add(CustomAccessibilityAction("预览${catalog[id].name}"){onPhoto(id);true})}
        }
      }
      .pointerInput(tiles,band,heightPx){detectTapGestures(
        onPress={pressed=true;try{tryAwaitRelease()}finally{pressed=false;resumeAt=SystemClock.elapsedRealtime()+900L}},
        onLongPress={point->val x=wrapMosaic(point.x+scroll,cycle);tiles.firstOrNull{mosaicRect(it,band,heightPx,gap).contains(androidx.compose.ui.geometry.Offset(x,point.y))}?.let{onHold(it.photo)}},
        onTap={point->val x=wrapMosaic(point.x+scroll,cycle);tiles.firstOrNull{mosaicRect(it,band,heightPx,gap).contains(androidx.compose.ui.geometry.Offset(x,point.y))}?.let{onPhoto(it.photo)}}
      )}
      .pointerInput(tiles,cycle){detectHorizontalDragGestures(
        onDragStart={dragging=true},onDragEnd={dragging=false;resumeAt=SystemClock.elapsedRealtime()+900L},
        onDragCancel={dragging=false;resumeAt=SystemClock.elapsedRealtime()+900L},
        onHorizontalDrag={change,amount->if(photos.size>1){change.consume();scroll=wrapMosaic(scroll-amount,cycle)}}
      )}
    ) {
      val radius=4.dp.toPx();val clip=Path()
      for(copy in -1..1)for(tile in tiles) {
        val original=mosaicRect(tile,band,size.height,gap)
        val x=original.left+copy*cycle-scroll
        if(x+original.width<=0f||x>=size.width)continue
        val bitmap=images[catalog[tile.photo].image]?:continue
        val rect=Rect(x,original.top,x+original.width,original.bottom)
        val scale=max(rect.width/bitmap.width,rect.height/bitmap.height)
        val srcW=(rect.width/scale).roundToInt().coerceIn(1,bitmap.width);val srcH=(rect.height/scale).roundToInt().coerceIn(1,bitmap.height)
        clip.reset();clip.addRoundRect(RoundRect(rect,radius,radius))
        clipPath(clip){drawImage(bitmap,srcOffset=IntOffset((bitmap.width-srcW)/2,(bitmap.height-srcH)/2),srcSize=IntSize(srcW,srcH),dstOffset=IntOffset(rect.left.roundToInt(),rect.top.roundToInt()),dstSize=IntSize(rect.width.roundToInt().coerceAtLeast(1),rect.height.roundToInt().coerceAtLeast(1)));if(tile.photo in selectedIds)drawRect(androidx.compose.ui.graphics.Color.Black.copy(alpha=.28f),androidx.compose.ui.geometry.Offset(rect.left,rect.top),androidx.compose.ui.geometry.Size(rect.width,rect.height))}
      }
    }
    if(selectionMode)for(copy in -1..1)for(tile in tiles){val r=mosaicRect(tile,band,heightPx,gap);val x=r.left+copy*cycle-scroll
      if(x+r.width>0&&x<widthPx){Box(Modifier.offset{IntOffset((x+r.width-27*density.density).roundToInt(),(r.bottom-27*density.density).roundToInt())}.size(24.dp).quietClick{onPhoto(tile.photo)}){BatchCheckboxGlyph(tile.photo in selectedIds,Modifier.fillMaxSize().background(androidx.compose.ui.graphics.Color.White.copy(alpha=.9f),androidx.compose.foundation.shape.RoundedCornerShape(3.dp)))}}
    }
  }
}




