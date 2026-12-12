package com.mediaspace.prototype

import android.content.res.Resources
import android.graphics.Paint
import android.graphics.Path
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.CubicBezierEasing
import androidx.compose.animation.core.Easing
import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Canvas
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.nativeCanvas
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.platform.LocalContext
import org.json.JSONArray
import org.json.JSONObject
import kotlin.math.abs
import kotlin.math.roundToInt

/** Original useAnimations composition, controlled by the existing global playback state. */
@Composable internal fun PlayPauseGlyph(playing:Boolean,modifier:Modifier,tint:Color=Color.White) {
  val resources=LocalContext.current.resources
  val composition=remember(resources){PlayPauseComposition.get(resources)}
  // Source frame 0 is pause; source frame 8 is play. Mount at the correct endpoint.
  val progress=remember{Animatable(if(playing)0f else 1f)}
  LaunchedEffect(playing) {
    val target=if(playing)0f else 1f
    val remaining=abs(target-progress.value)
    if(remaining>0f)progress.animateTo(target,tween(
      (composition.durationMs*remaining).roundToInt().coerceAtLeast(1),easing=LinearEasing))
  }
  val path=remember{Path()}
  val paint=remember{Paint(Paint.ANTI_ALIAS_FLAG).apply {
    style=Paint.Style.STROKE;color=android.graphics.Color.WHITE;strokeCap=Paint.Cap.ROUND;strokeJoin=Paint.Join.ROUND
  }}
  Canvas(modifier) {
    paint.color=tint.toArgb()
    val frame=composition.firstFrame+progress.value*(composition.lastFrame-composition.firstFrame)
    val canvas=drawContext.canvas.nativeCanvas
    // Keep the existing 24-unit glyph slot, framing the source's centered 32-unit artboard.
    // Source geometry is at most 20 units high, so it remains inside the slot at both ends.
    val unit=size.minDimension/24f
    canvas.save()
    try {
      canvas.translate(size.width/2f,size.height/2f)
      canvas.scale(unit,unit)
      canvas.translate(-composition.width/2f+composition.layerX,-composition.height/2f+composition.layerY)
      composition.groups.forEach { group ->
        val opacity=group.opacity.at(frame)[0].coerceIn(0f,100f)/100f
        if(opacity>0f) {
          val scale=group.scale.at(frame)
          val shape=group.shape.at(frame)
          path.rewind()
          path.moveTo(shape.vertices[0][0],shape.vertices[0][1])
          val segments=if(shape.closed)shape.vertices.size else shape.vertices.size-1
          for(i in 0 until segments) {
            val next=(i+1)%shape.vertices.size
            path.cubicTo(shape.vertices[i][0]+shape.outgoing[i][0],shape.vertices[i][1]+shape.outgoing[i][1],
              shape.vertices[next][0]+shape.incoming[next][0],shape.vertices[next][1]+shape.incoming[next][1],
              shape.vertices[next][0],shape.vertices[next][1])
          }
          if(shape.closed)path.close()
          canvas.save()
          try {
            canvas.translate(group.x,group.y)
            canvas.scale(scale[0]/100f,scale[1]/100f)
            paint.alpha=(opacity*255f).roundToInt();paint.strokeWidth=group.strokeWidth
            canvas.drawPath(path,paint)
          } finally {canvas.restore()}
        }
      }
    } finally {canvas.restore()}
  }
}

private fun JSONArray.values()=FloatArray(length()){getDouble(it).toFloat()}
private fun JSONArray.points()=Array(length()){getJSONArray(it).values()}
private fun JSONObject.handle(name:String):Float {
  val value=get(name)
  return if(value is JSONArray)value.getDouble(0).toFloat() else (value as Number).toFloat()
}
private fun JSONObject.easing():Easing {
  val outgoing=getJSONObject("o");val incoming=getJSONObject("i")
  return CubicBezierEasing(outgoing.handle("x"),outgoing.handle("y"),incoming.handle("x"),incoming.handle("y"))
}

private data class PlayPauseTrack(
  val start:FloatArray,val end:FloatArray,val first:Float=0f,val last:Float=0f,val easing:Easing=LinearEasing,
) {
  fun at(frame:Float):FloatArray {
    if(last<=first)return start
    val t=easing.transform(((frame-first)/(last-first)).coerceIn(0f,1f))
    return FloatArray(start.size){start[it]+(end[it]-start[it])*t}
  }
  companion object {
    fun read(property:JSONObject):PlayPauseTrack {
      if(property.getInt("a")==0) {
        val value=property.get("k")
        val values=if(value is JSONArray)value.values() else floatArrayOf((value as Number).toFloat())
        return PlayPauseTrack(values,values)
      }
      val keys=property.getJSONArray("k")
      check(keys.length()==2)
      val start=keys.getJSONObject(0);val end=keys.getJSONObject(1)
      return PlayPauseTrack(start.getJSONArray("s").values(),end.getJSONArray("s").values(),
        start.getDouble("t").toFloat(),end.getDouble("t").toFloat(),start.easing())
    }
  }
}

private data class PlayPauseShape(val vertices:Array<FloatArray>,val incoming:Array<FloatArray>,val outgoing:Array<FloatArray>,val closed:Boolean) {
  companion object {
    fun read(shape:JSONObject)=PlayPauseShape(shape.getJSONArray("v").points(),shape.getJSONArray("i").points(),
      shape.getJSONArray("o").points(),shape.getBoolean("c"))
  }
}
private data class PlayPauseShapeTrack(val start:PlayPauseShape,val end:PlayPauseShape,val timing:PlayPauseTrack) {
  fun at(frame:Float):PlayPauseShape {
    val t=timing.at(frame)[0]
    fun points(a:Array<FloatArray>,b:Array<FloatArray>)=Array(a.size){i->FloatArray(2){j->a[i][j]+(b[i][j]-a[i][j])*t}}
    return PlayPauseShape(points(start.vertices,end.vertices),points(start.incoming,end.incoming),points(start.outgoing,end.outgoing),start.closed)
  }
  companion object {
    fun read(property:JSONObject):PlayPauseShapeTrack {
      if(property.getInt("a")==0)return PlayPauseShape.read(property.getJSONObject("k")).let {
        PlayPauseShapeTrack(it,it,PlayPauseTrack(floatArrayOf(0f),floatArrayOf(0f)))
      }
      val keys=property.getJSONArray("k");check(keys.length()==2)
      val first=keys.getJSONObject(0);val last=keys.getJSONObject(1)
      val start=PlayPauseShape.read(first.getJSONArray("s").getJSONObject(0))
      val end=PlayPauseShape.read(last.getJSONArray("s").getJSONObject(0))
      check(start.vertices.size==end.vertices.size&&start.closed==end.closed)
      return PlayPauseShapeTrack(start,end,PlayPauseTrack(floatArrayOf(0f),floatArrayOf(1f),
        first.getDouble("t").toFloat(),last.getDouble("t").toFloat(),first.easing()))
    }
  }
}
private data class PlayPauseGroup(val shape:PlayPauseShapeTrack,val scale:PlayPauseTrack,val opacity:PlayPauseTrack,val x:Float,val y:Float,val strokeWidth:Float)
private data class PlayPauseComposition(
  val width:Float,val height:Float,val firstFrame:Float,val lastFrame:Float,val durationMs:Int,
  val layerX:Float,val layerY:Float,val groups:List<PlayPauseGroup>,
) {
  companion object {
    @Volatile private var cached:PlayPauseComposition?=null
    fun get(resources:Resources):PlayPauseComposition=cached?:synchronized(this) {
      cached?:resources.openRawResource(R.raw.play_pause).bufferedReader().use{it.readText()}.let{data->
        val json=JSONObject(data)
        check(json.getJSONArray("assets").length()==0&&json.getJSONArray("layers").length()==1)
        val layer=json.getJSONArray("layers").getJSONObject(0);check(layer.getInt("ty")==4)
        val transform=layer.getJSONObject("ks")
        val position=transform.getJSONObject("p").getJSONArray("k").values()
        val anchor=transform.getJSONObject("a").getJSONArray("k").values()
        val shapes=layer.getJSONArray("shapes")
        val groups=(0 until shapes.length()).map { index ->
          val group=shapes.getJSONObject(index);check(group.getString("ty")=="gr")
          val items=group.getJSONArray("it")
          val byType=(0 until items.length()).associate{items.getJSONObject(it).getString("ty") to items.getJSONObject(it)}
          check(byType.keys==setOf("sh","st","tr"))
          val groupTransform=byType.getValue("tr")
          val groupPosition=groupTransform.getJSONObject("p").getJSONArray("k").values()
          val stroke=byType.getValue("st");check(stroke.getInt("lc")==2&&stroke.getInt("lj")==2)
          PlayPauseGroup(PlayPauseShapeTrack.read(byType.getValue("sh").getJSONObject("ks")),
            PlayPauseTrack.read(groupTransform.getJSONObject("s")),PlayPauseTrack.read(groupTransform.getJSONObject("o")),
            groupPosition[0],groupPosition[1],stroke.getJSONObject("w").getDouble("k").toFloat())
        }
        val first=json.getDouble("ip").toFloat();val last=json.getDouble("op").toFloat()
        PlayPauseComposition(json.getDouble("w").toFloat(),json.getDouble("h").toFloat(),first,last,
          ((last-first)*1000/json.getDouble("fr")).roundToInt(),position[0]-anchor[0],position[1]-anchor[1],groups)
      }.also{cached=it}
    }
  }
}
