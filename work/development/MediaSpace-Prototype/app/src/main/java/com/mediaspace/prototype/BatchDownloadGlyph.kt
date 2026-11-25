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

internal object BatchDownloadData {
  @Volatile private var cached:DeleteComposition?=null
  fun get(resources:android.content.res.Resources):DeleteComposition=cached?:synchronized(this) {
    cached?:resources.openRawResource(R.raw.batch_download).bufferedReader().use{DeleteComposition(JSONObject(it.readText()))}.also{cached=it}
  }
}
/** Original Download V2; initialized before the batch toolbar is revealed. */
@Composable internal fun BatchDownloadGlyph(replay:Int,modifier:Modifier) {
  val resources=LocalContext.current.resources
  val composition=remember(resources) {
    BatchDownloadData.get(resources)
  }
  val frame=remember{Animatable(composition.first)}
  LaunchedEffect(replay) {
    frame.snapTo(composition.first)
    if(replay>0)frame.animateTo(composition.last,tween(composition.durationMs,easing=LinearEasing))
  }
  val paint=remember{Paint(Paint.ANTI_ALIAS_FLAG).apply {
    style=Paint.Style.STROKE;color=android.graphics.Color.rgb(24,24,24)
    strokeCap=Paint.Cap.ROUND;strokeJoin=Paint.Join.ROUND
  }}
  Canvas(modifier.semantics{contentDescription="下载"}) {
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
