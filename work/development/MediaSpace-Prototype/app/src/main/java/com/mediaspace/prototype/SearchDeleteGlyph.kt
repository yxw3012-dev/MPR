package com.mediaspace.prototype

import android.graphics.Paint
import android.graphics.Path
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.CubicBezierEasing
import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Canvas
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.nativeCanvas
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import org.json.JSONArray
import org.json.JSONObject
import kotlin.math.roundToInt

/** Scoped renderer for the bundled useAnimations Delete composition; fine strokes are intentional. */
@Composable internal fun SearchDeleteGlyph(replay:Int,expanded:Boolean,modifier:Modifier,onFrame:(Float)->Unit) {
  val resources=LocalContext.current.resources
  val composition=remember(resources) {
    resources.openRawResource(R.raw.search_delete).bufferedReader().use{DeleteComposition(JSONObject(it.readText()))}
  }
  val frame=remember{Animatable(composition.first)}
  val advance by rememberUpdatedState(onFrame)
  LaunchedEffect(replay,expanded) {
    frame.snapTo(composition.first)
    if(expanded&&replay>0)frame.animateTo(composition.last,tween(composition.durationMs,easing=LinearEasing)){advance(value)}
  }
  val paint=remember{Paint(Paint.ANTI_ALIAS_FLAG).apply {
    style=Paint.Style.STROKE;color=android.graphics.Color.rgb(24,24,24)
    strokeCap=Paint.Cap.ROUND;strokeJoin=Paint.Join.ROUND
  }}
  Canvas(modifier.semantics{contentDescription="清空搜索内容"}) {
    val canvas=drawContext.canvas.nativeCanvas
    val unit=size.minDimension/composition.width
    // Fixed 1dp visible stroke, independent of the source's heavier 2-unit stroke.
    paint.strokeWidth=1.dp.toPx()/unit
    canvas.save()
    canvas.translate((size.width-composition.width*unit)/2f,(size.height-composition.height*unit)/2f)
    canvas.scale(unit,unit)
    composition.layers.asReversed().forEach { layer ->
      val position=layer.position.at(frame.value)
      val scale=layer.scale.at(frame.value)
      canvas.save()
      canvas.translate(position[0],position[1])
      canvas.rotate(layer.rotation.at(frame.value)[0])
      canvas.scale(scale[0]/100f,scale[1]/100f)
      canvas.translate(-layer.anchor[0],-layer.anchor[1])
      layer.paths.forEach{canvas.drawPath(it,paint)}
      canvas.restore()
    }
    canvas.restore()
  }
}

private fun JSONArray.deleteValues()=FloatArray(length()){getDouble(it).toFloat()}
private fun JSONObject.deleteHandle(name:String,index:Int):Float {
  val value=get(name)
  return if(value is JSONArray)value.getDouble(index.coerceAtMost(value.length()-1)).toFloat() else (value as Number).toFloat()
}
internal class DeleteTrack(property:JSONObject) {
  private class Key(val time:Float,val values:FloatArray,val easing:Array<CubicBezierEasing>?)
  private val keys:List<Key>
  private val output:FloatArray
  init {
    if(property.getInt("a")==0) {
      val source=property.get("k")
      val values=if(source is JSONArray)source.deleteValues() else floatArrayOf((source as Number).toFloat())
      keys=listOf(Key(0f,values,null))
    } else {
      val frames=property.getJSONArray("k")
      keys=List(frames.length()){index->
        val key=frames.getJSONObject(index);val values=key.getJSONArray("s").deleteValues()
        val easing=if(index==frames.length()-1)null else {
          val outgoing=key.getJSONObject("o");val incoming=key.getJSONObject("i")
          Array(values.size){dimension->CubicBezierEasing(outgoing.deleteHandle("x",dimension),outgoing.deleteHandle("y",dimension),incoming.deleteHandle("x",dimension),incoming.deleteHandle("y",dimension))}
        }
        Key(key.getDouble("t").toFloat(),values,easing)
      }
    }
    output=FloatArray(keys[0].values.size)
  }
  fun at(frame:Float):FloatArray {
    if(keys.size==1||frame<=keys[0].time)return keys[0].values
    for(index in 0 until keys.lastIndex) {
      val start=keys[index];val end=keys[index+1]
      if(frame<end.time) {
        val t=((frame-start.time)/(end.time-start.time)).coerceIn(0f,1f)
        for(dimension in output.indices) {
          val fraction=start.easing!![dimension].transform(t)
          output[dimension]=start.values[dimension]+(end.values[dimension]-start.values[dimension])*fraction
        }
        return output
      }
    }
    return keys.last().values
  }
}
internal class DeleteLayer(json:JSONObject) {
  private val transform=json.getJSONObject("ks")
  val position=DeleteTrack(transform.getJSONObject("p"))
  val scale=DeleteTrack(transform.getJSONObject("s"))
  val rotation=DeleteTrack(transform.getJSONObject("r"))
  val anchor=transform.getJSONObject("a").getJSONArray("k").deleteValues()
  val paths:List<Path>
  init {
    check(json.getInt("ty")==4)
    val groups=json.getJSONArray("shapes");check(groups.length()==1)
    val items=groups.getJSONObject(0).getJSONArray("it")
    paths=(0 until items.length()).mapNotNull { index ->
      val item=items.getJSONObject(index)
      if(item.getString("ty")!="sh")null else {
        val property=item.getJSONObject("ks");check(property.getInt("a")==0)
        val shape=property.getJSONObject("k")
        val vertices=shape.getJSONArray("v");val incoming=shape.getJSONArray("i");val outgoing=shape.getJSONArray("o")
        fun coordinate(points:JSONArray,index:Int,axis:Int)=points.getJSONArray(index).getDouble(axis).toFloat()
        Path().apply {
          moveTo(coordinate(vertices,0,0),coordinate(vertices,0,1))
          val closed=shape.getBoolean("c")
          val segments=if(closed)vertices.length() else vertices.length()-1
          for(i in 0 until segments) {
            val next=(i+1)%vertices.length()
            cubicTo(coordinate(vertices,i,0)+coordinate(outgoing,i,0),coordinate(vertices,i,1)+coordinate(outgoing,i,1),
              coordinate(vertices,next,0)+coordinate(incoming,next,0),coordinate(vertices,next,1)+coordinate(incoming,next,1),
              coordinate(vertices,next,0),coordinate(vertices,next,1))
          }
          if(closed)close()
        }
      }
    }
  }
}
internal class DeleteComposition(json:JSONObject) {
  val width=json.getDouble("w").toFloat()
  val height=json.getDouble("h").toFloat()
  val first=json.getDouble("ip").toFloat()
  val last=json.getDouble("op").toFloat()
  val durationMs=((last-first)*1000/json.getDouble("fr")).roundToInt()
  private val source=json.getJSONArray("layers")
  val layers=(0 until source.length()).map{DeleteLayer(source.getJSONObject(it))}
}
