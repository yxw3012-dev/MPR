package com.mediaspace.prototype

import android.content.res.Resources
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Canvas as AndroidCanvas
import android.graphics.LinearGradient
import android.graphics.Matrix
import android.graphics.Paint
import android.graphics.Path
import android.graphics.PorterDuff
import android.graphics.PorterDuffXfermode
import android.graphics.RectF
import android.graphics.Shader
import android.util.LruCache
import androidx.annotation.DrawableRes
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.CubicBezierEasing
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectHorizontalDragGestures
import androidx.compose.foundation.layout.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.graphics.TransformOrigin
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.nativeCanvas
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.input.pointer.util.VelocityTracker
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.CustomAccessibilityAction
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.customActions
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.zIndex
import kotlin.math.abs
import kotlin.math.roundToInt

private val CoverEase=CubicBezierEasing(0.25f,1f,0.5f,1f)

/** Presentation only. Track selection still goes through the existing previous/next callbacks. */
@Composable internal fun CoverFlow(
  song:Song,queue:List<Int>,direction:Int,session:Int,cover:Dp,modifier:Modifier,
  onPrevious:()->Unit,onNext:()->Unit,
  resolveSong:(Int)->Song={demo[it]},onOpen:(()->Unit)?=null,
) = key(session) {
  val position=remember{Animatable(0f)}
  val slots=remember{mutableStateMapOf(0 to song)}
  var target by remember{mutableIntStateOf(0)}
  var appliedName by remember{mutableStateOf(song.identity)}
  var dragging by remember{mutableStateOf(false)}
  var dragPosition by remember{mutableFloatStateOf(0f)}
  var dragAnchor by remember{mutableIntStateOf(0)}
  var releasedPosition by remember{mutableStateOf<Float?>(null)}
  val previous by rememberUpdatedState(onPrevious)
  val next by rememberUpdatedState(onNext)
  val selected by rememberUpdatedState(song)
  val trackQueue by rememberUpdatedState(queue)
  val resolve by rememberUpdatedState(resolveSong)
  val density=LocalDensity.current
  val coverPx=with(density){cover.toPx()}
  val travel=coverPx*0.6f
  val flingThreshold=with(density){600.dp.toPx()}
  val reflection=30.dp
  val planeHeight=cover+reflection
  val planeHeightPx=with(density){planeHeight.toPx()}

  // Position is owned by selection and drag state, not by title/duration/artwork refreshes.
  // A same-identity metadata update must not cancel/restart an in-flight cover transition.
  LaunchedEffect(song.identity,dragging) {
    if(appliedName!=song.identity) {
      target+=if(direction<0)-1 else 1
      slots[target]=song
      appliedName=song.identity
    }
    if(!dragging) {
      releasedPosition?.let{position.snapTo(it);releasedPosition=null}
      val distance=abs(target-position.value)
      if(distance>0.0001f)position.animateTo(target.toFloat(),
        tween((600f*distance.coerceIn(0.25f,1f)).roundToInt(),easing=CoverEase))
      else position.snapTo(target.toFloat())
      slots.keys.filter{abs(it-target)>1}.toList().forEach{slots.remove(it)}
    }
  }
  LaunchedEffect(song) {
    // Refresh this slot's drawing without touching the other slot or its animation.
    if(appliedName==song.identity && slots[target]!=song)slots[target]=song
  }
  val shown=if(dragging)dragPosition else releasedPosition?:position.value
  val settled=!dragging&&releasedPosition==null&&!position.isRunning&&abs(shown-target)<0.0001f
  val gesture=if(queue.size<2)Modifier else Modifier.pointerInput(travel,flingThreshold) {
    val velocity=VelocityTracker()
    detectHorizontalDragGestures(
      onDragStart={
        // Don't replace a still-visible slot with different artwork during a retarget.
        if(slots[target]?.identity==selected.identity) {
          dragAnchor=target
          dragPosition=releasedPosition?:position.value
          releasedPosition=null
          velocity.resetTracking()
          val ids=trackQueue
          val index=(ids.indices.firstOrNull{it==1&&resolve(ids[it]).identity==selected.identity}?:ids.indexOfFirst{resolve(it).identity==selected.identity}).coerceAtLeast(0)
          if(ids.isNotEmpty()) {
            slots[dragAnchor-1]=resolve(ids[(index-1+ids.size)%ids.size])
            slots[dragAnchor+1]=resolve(ids[(index+1)%ids.size])
          }
          dragging=true
        }
      },
      onHorizontalDrag={change,amount->
        if(dragging) {
          change.consume();velocity.addPosition(change.uptimeMillis,change.position)
          dragPosition=(dragPosition-amount/travel).coerceIn(dragAnchor-1f,dragAnchor+1f)
        }
      },
      onDragEnd={
        if(dragging) {
          val speed=velocity.calculateVelocity().x
          val destination=mprCoverDestination(dragAnchor,dragPosition,speed,flingThreshold)
          releasedPosition=dragPosition;dragging=false
          if(destination>dragAnchor)next() else if(destination<dragAnchor)previous()
        }
      },
      onDragCancel={if(dragging){releasedPosition=dragPosition;dragging=false}},
    )
  }
  Box(modifier.clipToBounds().then(gesture).then(if(onOpen!=null)Modifier.clickable(interactionSource=null,indication=null,onClickLabel="打开完整播放器",onClick=onOpen) else Modifier).semantics {
    contentDescription="当前封面：${song.name}"
    if(queue.size>1)customActions=listOf(
      CustomAccessibilityAction("上一首"){previous();true},CustomAccessibilityAction("下一首"){next();true})
  }) {
    slots.toList().sortedBy{it.first}.forEach { (slot,track) ->
      val relative=slot-shown
      val distance=abs(relative)
      if((settled&&slot==target)||(!settled&&distance<1f))key(slot) {
        // Source cover-flow tilt/scale. The last quarter fades the side cards away so
        // no neighboring artwork remains at rest; all movement stays in the cover column.
        val a=relative.coerceIn(-1f,1f)
        NativeCoverPlane(track.cover,cover,reflection,
          Modifier.align(Alignment.TopEnd).width(cover).height(planeHeight).zIndex(1f-distance)
            .graphicsLayer {
              translationX=relative*travel
              rotationY=-a*62f
              scaleX=1f-0.12f*abs(a);scaleY=scaleX
              // Android's RenderNode camera uses Skia's 72-point camera-location unit.
              cameraDistance=coverPx*3.5f/72f
              transformOrigin=TransformOrigin(0.5f,coverPx/(2f*planeHeightPx))
              alpha=if(settled)1f else ((1f-distance)/0.25f).coerceIn(0f,1f)
            },artwork=track.artwork)
      }
    }
  }
}

/** Decode the original photo once at an appropriate size, not once per animation frame. */
private object CoverBitmaps {
  private val cache=object:LruCache<String,Bitmap>(12*1024*1024) {
    override fun sizeOf(key:String,value:Bitmap)=value.allocationByteCount
  }
  @Synchronized fun load(resources:Resources,@DrawableRes image:Int,pixels:Int):Bitmap {
    val bounds=BitmapFactory.Options().apply{inJustDecodeBounds=true;inScaled=false}
    BitmapFactory.decodeResource(resources,image,bounds)
    var sample=1
    while(bounds.outWidth/(sample*2)>=pixels&&bounds.outHeight/(sample*2)>=pixels)sample*=2
    val key="$image:$sample"
    return cache.get(key)?:requireNotNull(BitmapFactory.decodeResource(resources,image,
      BitmapFactory.Options().apply{inScaled=false;inSampleSize=sample})).also{cache.put(key,it)}
  }
}

@Composable private fun NativeCoverPlane(@DrawableRes image:Int,cover:Dp,reflection:Dp,modifier:Modifier,artwork:String?=null) {
  val resources=LocalContext.current.resources
  val density=LocalDensity.current
  val width=with(density){cover.roundToPx().toFloat()}
  val depth=with(density){reflection.roundToPx().toFloat()}
  val source=if(image==R.drawable.ms_cover_square)R.drawable.ms_cover_diiv_source else image
  val local=localArtwork(artwork)
  val placeholder=remember(resources,source,width){CoverBitmaps.load(resources,source,(width*1.2f).roundToInt())}
  val bitmap=local?:placeholder
  val drawing=remember(bitmap,width,depth,density.density){CoverPlaneDrawing(bitmap,width,depth,density.density)}
  Canvas(modifier){drawing.draw(drawContext.canvas.nativeCanvas)}
}

/** One continuous cover plane and a real mirrored image, never sliced into narrow strips. */
private class CoverPlaneDrawing(val bitmap:Bitmap,val width:Float,val depth:Float,density:Float) {
  private val left=width*(164.55896f/184f)
  private val source=floatArrayOf(0f,0f,bitmap.width.toFloat(),0f,bitmap.width.toFloat(),bitmap.height.toFloat(),0f,bitmap.height.toFloat())
  private val coverMatrix=Matrix().apply{setPolyToPoly(source,0,floatArrayOf(0f,0f,width,0f,width,width,0f,left),0,4)}
  private val mirrorMatrix=Matrix().apply{setPolyToPoly(source,0,
    floatArrayOf(0f,2f*left,width,2f*width,width,width,0f,left),0,4)}
  private val coverPath=Path().apply{moveTo(0f,0f);lineTo(width,0f);lineTo(width,width);lineTo(0f,left);close()}
  private val imagePaint=Paint(Paint.ANTI_ALIAS_FLAG or Paint.FILTER_BITMAP_FLAG)
  private val shadow=Paint(Paint.ANTI_ALIAS_FLAG).apply {
    color=android.graphics.Color.WHITE;setShadowLayer(12f*density,-8f*density,8f*density,0x2E000000)
  }
  private val mask=Paint().apply {
    // Finish fading before the clip boundary so its final raster row cannot form a line.
    shader=LinearGradient(0f,0f,0f,1f,intArrayOf(0x2EFFFFFF,0x0FFFFFFF,0x00FFFFFF,0x00FFFFFF),floatArrayOf(0f,0.45f,0.82f,1f),Shader.TileMode.CLAMP).apply {
      setLocalMatrix(Matrix().apply {setPolyToPoly(floatArrayOf(0f,0f,1f,0f,1f,1f,0f,1f),0,
        floatArrayOf(0f,left,width,width,width,width+depth,0f,left+depth),0,4)})
    }
    xfermode=PorterDuffXfermode(PorterDuff.Mode.DST_IN)
  }
  private val reflectionBounds=RectF(0f,left,width,width+depth)
  private val reflectionMaskBounds=RectF(reflectionBounds).apply{inset(-2f,-2f)}
  private val shadowBounds=RectF(-24f*density,0f,width,width+depth)
  private val shadowMaskBounds=RectF(shadowBounds).apply{inset(-2f,-2f)}
  private val shadowMask=Paint().apply {
    shader=LinearGradient(0f,0f,0f,1f,android.graphics.Color.WHITE,android.graphics.Color.TRANSPARENT,Shader.TileMode.CLAMP).apply {
      setLocalMatrix(Matrix().apply {setPolyToPoly(floatArrayOf(0f,0f,1f,0f,1f,1f,0f,1f),0,
        floatArrayOf(0f,left,width,width,width,width+depth*0.65f,0f,left+depth*0.65f),0,4)})
    }
    xfermode=PorterDuffXfermode(PorterDuff.Mode.DST_IN)
  }
  fun draw(canvas:AndroidCanvas) {
    val shadowSave=canvas.saveLayer(shadowBounds,null)
    canvas.drawPath(coverPath,shadow)
    canvas.drawRect(shadowMaskBounds,shadowMask)
    canvas.restoreToCount(shadowSave)
    val save=canvas.saveLayer(reflectionBounds,null)
    canvas.clipRect(reflectionBounds)
    canvas.drawBitmap(bitmap,mirrorMatrix,imagePaint)
    // DST_IN must cover every pixel of this layer. An antialiased path mask leaves
    // partly uncovered bitmap pixels on its zero-alpha edge, producing a dotted seam.
    // A non-antialiased full-layer rectangle removes that edge entirely.
    canvas.drawRect(reflectionMaskBounds,mask)
    canvas.restoreToCount(save)
    // Both images meet on exactly the same slanted edge. Draw the opaque cover last.
    canvas.drawBitmap(bitmap,coverMatrix,imagePaint)
  }
}
