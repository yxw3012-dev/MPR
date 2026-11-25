package com.mediaspace.prototype

import androidx.activity.compose.PredictiveBackHandler
import androidx.compose.animation.*
import androidx.compose.animation.core.*
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveableStateHolder
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.input.pointer.PointerEventPass
import androidx.compose.ui.input.pointer.pointerInput
import kotlinx.coroutines.CancellationException

internal data class MusicScene(val name:String,val parent:String="home",val trail:List<String> =emptyList()) {
  val depth:Int get()=if(trail.isNotEmpty())trail.size else when(name){"home"->0;"liked","daily"->if(parent=="online")2 else 1;else->1}
  val key:String get()=if(trail.isNotEmpty())(trail+name).joinToString("|") else "$parent/$name"
  fun previous():MusicScene {if(trail.isEmpty())return MusicScene(parent);val previous=trail.last();return MusicScene(previous,trail=if(previous.startsWith("o:"))trail.dropLast(1) else emptyList())}
}

// Figma 98:814 -> 408:91211: MOVE_IN LEFT, 150ms, EASE_OUT.
// Underlying page stays still; the top page exits along the same path on return.
private val PageEasing=CubicBezierEasing(0f,0f,0.58f,1f)
private const val PageDuration=150

@OptIn(ExperimentalAnimationApi::class)
@Composable internal fun MusicPageMotion(
  scene:MusicScene,canBack:Boolean,onBack:()->Unit,content:@Composable (MusicScene)->Unit,
) {
  val moduleActive=LocalModuleActive.current
  val state=remember{SeekableTransitionState(scene)}
  val transition=rememberTransition(state,label="music page")
  val savedPages=rememberSaveableStateHolder()
  var seeking by remember{mutableStateOf(false)}
  val latestScene by rememberUpdatedState(scene)
  val latestBack by rememberUpdatedState(onBack)
  LaunchedEffect(scene,seeking) {
    if(!seeking)state.animateTo(scene,animationSpec=tween(PageDuration,easing=PageEasing))
  }
  PredictiveBackHandler(enabled=canBack) { events->
    val origin=latestScene
    val destination=origin.previous()
    seeking=true
    try {
      events.collect { event->state.seekTo(event.progress.coerceIn(0f,1f),destination) }
      if(latestScene==origin)latestBack()
    } catch (_:CancellationException) {
      // The effect above animates to the still-current scene from the interrupted fraction.
    } finally {seeking=false}
  }
  Box(Modifier.fillMaxSize().clipToBounds()) {
    transition.AnimatedContent(
      modifier=Modifier.fillMaxSize(),
      transitionSpec={
        if(targetState.depth>initialState.depth) {
          (slideInHorizontally(tween(PageDuration,easing=PageEasing)){it} togetherWith ExitTransition.None)
            .apply{targetContentZIndex=targetState.depth.toFloat()}.using(SizeTransform(clip=false){_,_->snap()})
        } else {
          (EnterTransition.None togetherWith slideOutHorizontally(tween(PageDuration,easing=PageEasing)){it})
            .apply{targetContentZIndex=targetState.depth.toFloat()}.using(SizeTransform(clip=false){_,_->snap()})
        }
      },contentKey={it.key},
    ) { shown->
      val entranceSeen=remember{mutableSetOf<String>()}
      val interactive=shown==scene&&!seeking
      savedPages.SaveableStateProvider(shown.key) {
        Box(Modifier.fillMaxSize().background(Color.White).pointerInput(interactive){
          if(!interactive)awaitPointerEventScope {
            while(true)awaitPointerEvent(PointerEventPass.Initial).changes.forEach{it.consume()}
          }
        }) {
          CompositionLocalProvider(LocalMusicEntranceSeen provides entranceSeen,
            LocalMusicEntranceReady provides (moduleActive&&shown==scene&&!seeking&&!transition.isRunning)) {content(shown)}
        }
      }
    }
  }
}

