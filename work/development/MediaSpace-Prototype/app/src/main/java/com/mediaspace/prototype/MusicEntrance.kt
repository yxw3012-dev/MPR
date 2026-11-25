package com.mediaspace.prototype

import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.spring
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Modifier
import androidx.compose.ui.MotionDurationScale
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.delay
import java.util.UUID

internal val LocalMusicEntranceSeen=compositionLocalOf{mutableSetOf<String>()}
internal val LocalAppEntranceReady=compositionLocalOf{true}
internal val LocalMusicEntranceReady=compositionLocalOf{true}

/** The list owns its entrance; scrolling rows never owns animation state or a permanent layer. */
@Composable internal fun Modifier.musicListEntrance(contentReady:Boolean=true):Modifier {
  val ready=contentReady&&LocalMusicEntranceReady.current&&LocalAppEntranceReady.current
  val active=LocalModuleActive.current
  var finished by remember{mutableStateOf(false)}
  val position=remember{Animatable(1f)}
  LaunchedEffect(ready,active){
    if(!active){finished=false;position.snapTo(1f);return@LaunchedEffect}
    if(ready&&!finished){playMusicEntrance(position,0);finished=true}
  }
  return if(finished)this else graphicsLayer{
    translationY=28.dp.toPx()*position.value
    alpha=(1f-position.value).coerceIn(0f,1f)
  }
}

/** Visual translation only: rows reserve their final size while entering. */
@Composable internal fun Modifier.musicEntrance(index:Int=0,startDelay:Int=0,fromLeft:Boolean=false,stiffness:Float=650f):Modifier {
  val id=rememberSaveable{UUID.randomUUID().toString()}
  val seen=LocalMusicEntranceSeen.current
  val ready=LocalMusicEntranceReady.current&&LocalAppEntranceReady.current
  val moduleActive=LocalModuleActive.current
  val position=remember{Animatable(if(id in seen)0f else 1f)}
  LaunchedEffect(ready,moduleActive) {
    if(!moduleActive){seen.remove(id);position.snapTo(1f);return@LaunchedEffect}
    if(ready&&id !in seen) {
      playMusicEntrance(position,index,startDelay,stiffness)
      seen.add(id)
    }
  }
  return graphicsLayer {
    translationX=if(fromLeft)-28.dp.toPx()*position.value else 0f
    translationY=if(fromLeft)0f else 28.dp.toPx()*position.value
    alpha=(1f-position.value).coerceIn(0f,1f)
  }
}


/** Shared timing for composable rows and canvas media tiles. */
internal suspend fun playMusicEntrance(position:Animatable<Float,androidx.compose.animation.core.AnimationVector1D>,index:Int,startDelay:Int=0,stiffness:Float=650f,staggerAll:Boolean=false) {
      val scale=kotlin.coroutines.coroutineContext[MotionDurationScale]?.scaleFactor?:1f
      val order=index.coerceIn(0,10)
      withFrameNanos{ }
      withFrameNanos{ }
      delay(((startDelay+(if(staggerAll)index.coerceAtLeast(0) else order)*28L)*scale).toLong())
      position.animateTo(0f,spring(dampingRatio=0.68f,stiffness=stiffness/(1f+order*0.22f),visibilityThreshold=0.001f))
}
