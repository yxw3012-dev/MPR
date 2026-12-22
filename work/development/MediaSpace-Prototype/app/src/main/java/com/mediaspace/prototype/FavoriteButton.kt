package com.mediaspace.prototype

import android.content.res.Resources
import android.graphics.Matrix
import android.graphics.Paint
import android.graphics.Path
import android.util.Xml
import androidx.annotation.RawRes
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.AnimationVector3D
import androidx.compose.animation.core.CubicBezierEasing
import androidx.compose.animation.core.KeyframesSpec
import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.TwoWayConverter
import androidx.compose.animation.core.keyframes
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.selection.toggleable
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.MotionDurationScale
import androidx.compose.ui.graphics.nativeCanvas
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.unit.dp
import androidx.core.graphics.PathParser
import org.xmlpull.v1.XmlPullParser
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlin.math.ceil
import kotlin.math.floor
import kotlin.math.roundToLong

/** One state-driven control for every song; changing songs never reuses an old animation. */
@Composable internal fun FavoriteButton(
  checked:Boolean,identity:String,modifier:Modifier=Modifier,enabled:Boolean=true,visualScale:Float=1f,onClick:()->Unit,
) {
  key(identity) {
    val animation=remember{Animatable(FavoritePose(fill=if(checked)1f else 0f),FavoritePoseConverter)}
    var previousTarget by remember{mutableStateOf(checked)}
    LaunchedEffect(checked) {
      val changed=previousTarget!=checked
      previousTarget=checked
      if(changed) {
        val start=animation.value
        val target=FavoriteMotion.target(checked,start)
        animation.animateTo(target,FavoriteMotion.sequence(checked,start,target))
      }
    }
    Box(modifier.size(48.dp).toggleable(value=checked,enabled=enabled,role=Role.Checkbox,
      interactionSource=null,indication=null,onValueChange={onClick()})
      .semantics{contentDescription="收藏";stateDescription=if(checked)"已收藏" else "未收藏"}) {
      FavoriteGlyph(animation.value,Modifier.fillMaxSize().graphicsLayer{scaleX=visualScale;scaleY=visualScale})
    }
  }
}

internal data class FavoriteRowsPresentation<T>(val ids:List<T>,val collapsing:Set<T>)

/** Retain rows through the heart choreography and then their upward wipe. */
@Composable internal fun <T> rememberFavoriteRows(
  activeIds:List<T>,owner:String,retainRemovals:Boolean=true,
  batchIds:Set<T> = emptySet(), visibleIds:()->Set<T> = { emptySet() },
  onBatchConsumed:(Set<T>)->Unit = {},
):FavoriteRowsPresentation<T> = key(owner) {
  var displayed by remember{mutableStateOf(activeIds)}
  var collapsing by remember{mutableStateOf(emptySet<T>())}
  val latest by rememberUpdatedState(activeIds)
  val removals=remember{mutableMapOf<T,Job>()}
  val batchRetained=remember{mutableSetOf<T>()}
  val batchJobs=remember{mutableSetOf<Job>()}
  val requested by rememberUpdatedState(batchIds)
  val viewport by rememberUpdatedState(visibleIds)
  val consumed by rememberUpdatedState(onBatchConsumed)
  val scope=rememberCoroutineScope()
  LaunchedEffect(activeIds,retainRemovals) {
    if(!retainRemovals) {
      removals.values.forEach{it.cancel()};removals.clear();batchJobs.toList().forEach{it.cancel()};batchJobs.clear();batchRetained.clear();collapsing=emptySet();displayed=activeIds
    } else {
      activeIds.forEach{id->removals.remove(id)?.cancel()}
      collapsing=collapsing-activeIds.toSet()
      val active=activeIds.toHashSet()
      val newlyRemoved=displayed.filter{it !in active&&it !in removals&&it !in batchRetained}
      val batched=newlyRemoved.filter{it in requested}.toSet()
      val animated=batchFavoriteRemovalRows(displayed,activeIds,viewport()).filter{it in batched}.toSet()
      displayed=(displayed.filter{it !in batched||it in animated}+activeIds).distinct()
      if(animated.isNotEmpty()){
        batchRetained.addAll(animated)
        collapsing=collapsing+animated
        val job=scope.launch {
          val scale=coroutineContext[MotionDurationScale]?.scaleFactor?.coerceAtLeast(0f)?:1f
          delay((FavoriteRowCollapseMillis*scale).roundToLong()+32L)
          val stillRemoved=animated-latest.toSet()
          displayed=displayed.filterNot{it in stillRemoved}
          collapsing=collapsing-animated
          batchRetained.removeAll(animated)
        }
        batchJobs.add(job)
        job.invokeOnCompletion{batchJobs.remove(job)}
      }
      if(batched.isNotEmpty())consumed(batched)
      newlyRemoved.filter{it !in batched}.forEach { id ->
        removals[id]=scope.launch {
          val scale=coroutineContext[MotionDurationScale]?.scaleFactor?.coerceAtLeast(0f)?:1f
          delay((FavoriteMotion.cancelDuration*scale).roundToLong()+32L)
          if(id !in latest) {
            collapsing=collapsing+id
            delay((FavoriteRowCollapseMillis*scale).roundToLong()+32L)
            if(id !in latest)displayed=displayed-id
            collapsing=collapsing-id
          }
          removals.remove(id)
        }
      }
    }
  }
  FavoriteRowsPresentation(if(retainRemovals)(displayed+activeIds).distinct() else activeIds,
    if(retainRemovals)collapsing-activeIds.toSet() else emptySet())
}

/** A batch only animates previously displayed rows that intersect the actual viewport. */
fun <T> batchFavoriteRemovalRows(previous:List<T>,active:List<T>,visible:Set<T>):List<T>{
  val remaining=active.toHashSet()
  return previous.filter{it !in remaining && it in visible}.distinct()
}

private data class FavoritePose(val rotation:Float=0f,val compact:Float=0f,val fill:Float=0f)
private val FavoritePoseConverter=TwoWayConverter<FavoritePose,AnimationVector3D>(
  convertToVector={AnimationVector3D(it.rotation,it.compact,it.fill)},
  convertFromVector={FavoritePose(it.v1,it.v2,it.v3)},
)

/** Keep the original like choreography; unlike has its own spin-then-contract order. */
private object FavoriteMotion {
  const val duration=1073
  const val cancelDuration=duration
  private val shrink=CubicBezierEasing(0.42f,0f,0.58f,1f)
  private val rebound=CubicBezierEasing(0.7941843867f,-2.5338263512f,0.3013677597f,3.5616514683f)
  fun target(liking:Boolean,start:FavoritePose):FavoritePose {
    val turn=if(liking)floor(start.rotation/360f)+1f else ceil(start.rotation/360f)-1f
    return FavoritePose(turn*360f,0f,if(liking)1f else 0f)
  }
  fun sequence(liking:Boolean,start:FavoritePose,end:FavoritePose):KeyframesSpec<FavoritePose> = keyframes {
    durationMillis=if(liking)duration else cancelDuration
    val turn=end.rotation-start.rotation
    val initialFill=start.fill.coerceIn(0f,1f)
    val lean=FavoritePose(start.rotation+(if(liking)-17.972267f else 17.972267f),0f,initialFill)
    fun spin(fraction:Float)=FavoritePose(start.rotation+turn*fraction,0f,initialFill)
    start at 0 using LinearEasing
    lean at 100 using LinearEasing
    lean at 250 using LinearEasing
    spin(0.25f) at 290 using LinearEasing
    spin(0.25f) at 291 using LinearEasing
    spin(0.5f) at 331 using LinearEasing
    spin(0.5f) at 332 using LinearEasing
    spin(0.75f) at 372 using LinearEasing
    spin(0.75f) at 373 using LinearEasing
    spin(1f) at 413 using LinearEasing
    spin(1f) at 414 using shrink
    if(liking) {
      FavoritePose(end.rotation,1f,initialFill) at 639 using LinearEasing
      FavoritePose(end.rotation,1f,initialFill) at 640 using rebound
      end at duration
    } else {
      // Remain filled throughout the reverse spin. Remove black only while moving inward.
      FavoritePose(end.rotation,1f,0f) at 639 using LinearEasing
      // Match the original deeper inward contraction and elastic overshoot, staying hollow.
      FavoritePose(end.rotation,1f,0f) at 640 using rebound
      end at cancelDuration
    }
  }
}

/** Original exported SVGs stay unmodified in res/raw; the native renderer reads their paths. */
private data class FavoriteSvg(
  val pathData:String,val nodes:Array<PathParser.PathDataNode>,val strokeWidth:Float,val stroke:Int,
  val width:Float,val height:Float,val fill:Int?,
) {
  companion object {
    fun read(resources:Resources,@RawRes resource:Int):FavoriteSvg {
      val parser=Xml.newPullParser()
      return resources.openRawResource(resource).use { stream ->
        parser.setInput(stream,"UTF-8")
        var width=0f;var height=0f;var result:FavoriteSvg?=null
        while(parser.eventType!=XmlPullParser.END_DOCUMENT) {
          if(parser.eventType==XmlPullParser.START_TAG)when(parser.name) {
            "svg" -> {
              width=requireNotNull(parser.getAttributeValue(null,"width")).toFloat()
              height=requireNotNull(parser.getAttributeValue(null,"height")).toFloat()
            }
            "path" -> {
              check(result==null){"Favorite SVG must contain its single original heart path"}
              val data=requireNotNull(parser.getAttributeValue(null,"d"))
              result=FavoriteSvg(data,requireNotNull(PathParser.createNodesFromPathData(data)),
                requireNotNull(parser.getAttributeValue(null,"stroke-width")).toFloat(),
                android.graphics.Color.parseColor(parser.getAttributeValue(null,"stroke")),width,height,
                parser.getAttributeValue(null,"fill")?.takeUnless{it=="none"}?.let{android.graphics.Color.parseColor(it)})
            }
          }
          parser.next()
        }
        requireNotNull(result)
      }
    }
  }
}

private data class FavoriteArtwork(val full:FavoriteSvg,val compact:FavoriteSvg,val filled:FavoriteSvg) {
  companion object {
    @Volatile private var cached:FavoriteArtwork?=null
    fun get(resources:Resources):FavoriteArtwork=cached?:synchronized(this) {
      cached?:run {
        val full=FavoriteSvg.read(resources,R.raw.favorite_off)
        val compact=FavoriteSvg.read(resources,R.raw.favorite_compact)
        val filled=FavoriteSvg.read(resources,R.raw.favorite_on)
        check(full.pathData==filled.pathData&&PathParser.canMorph(full.nodes,compact.nodes))
        check(full.width==48f&&full.height==56f&&compact.width==48f&&compact.height==56f)
        check(filled.fill!=null)
        FavoriteArtwork(full,compact,filled).also{cached=it}
      }
    }
  }
}

@Composable private fun FavoriteGlyph(pose:FavoritePose,modifier:Modifier) {
  val resources=LocalContext.current.resources
  val artwork=remember(resources){FavoriteArtwork.get(resources)}
  val nodes=remember(artwork){requireNotNull(PathParser.deepCopyNodes(artwork.full.nodes))}
  val path=remember{Path()}
  val transform=remember{Matrix()}
  val stroke=remember(artwork){Paint(Paint.ANTI_ALIAS_FLAG).apply {
    style=Paint.Style.STROKE;color=artwork.full.stroke;strokeCap=Paint.Cap.ROUND;strokeJoin=Paint.Join.ROUND
  }}
  val fill=remember(artwork){Paint(Paint.ANTI_ALIAS_FLAG).apply{style=Paint.Style.FILL;color=requireNotNull(artwork.filled.fill)}}
  val accent=mprVisibleAccent().toArgb()
  Canvas(modifier) {
    // Interpolate original SVG coordinates so the 1.5dp stroke does not thin while shrinking.
    PathParser.interpolatePathDataNodes(nodes,artwork.full.nodes,artwork.compact.nodes,pose.compact)
    path.rewind()
    PathParser.PathDataNode.nodesToPath(nodes,path)
    val unit=size.width/artwork.full.width
    transform.setRotate(pose.rotation,artwork.full.width/2f,artwork.full.height/2f)
    transform.postScale(unit,unit)
    transform.postTranslate(0f,(size.height-artwork.full.height*unit)/2f)
    path.transform(transform)
    val fillAmount=pose.fill.coerceIn(0f,1f)
    if(fillAmount>0f) {
      fill.color=accent
      fill.alpha=(fillAmount*255f).toInt()
      drawContext.canvas.nativeCanvas.drawPath(path,fill)
    }
    stroke.color=if(fillAmount>0f)accent else artwork.full.stroke
    stroke.strokeWidth=artwork.full.strokeWidth*unit
    drawContext.canvas.nativeCanvas.drawPath(path,stroke)
  }
}
