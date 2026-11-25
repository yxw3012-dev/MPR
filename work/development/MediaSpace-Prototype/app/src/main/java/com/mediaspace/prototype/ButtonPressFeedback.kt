package com.mediaspace.prototype

import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.AnimationVector1D
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.spring
import androidx.compose.animation.core.tween
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.PressInteraction
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.Stable
import androidx.compose.runtime.remember
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.filter

@Stable internal class ButtonPressFeedback(
  val interactions:MutableInteractionSource,private val animation:Animatable<Float,AnimationVector1D>,
) {
  val scale:Float get()=animation.value
}

/** Process events rather than a pressed Boolean: even same-frame taps retain their pulse. */
@Composable internal fun rememberButtonPressFeedback(pressedScale:Float=0.94f,damping:Float=0.35f):ButtonPressFeedback {
  val interactions=remember{MutableInteractionSource()}
  val animation=remember{Animatable(1f)}
  LaunchedEffect(interactions,pressedScale,damping) {
    interactions.interactions.filter{it is PressInteraction}.collectLatest { event ->
      when(event) {
        is PressInteraction.Press -> animation.animateTo(pressedScale,tween(80,easing=FastOutSlowInEasing))
        is PressInteraction.Release -> {
          // A quick release can cancel Press before its first animation frame. Finish a
          // short dip instead of letting that release turn a tap into an invisible 1 -> 1.
          // Business onClick remains immediate and independent from this visual pulse.
          if(animation.value>pressedScale+0.0001f)animation.animateTo(pressedScale,tween(55,easing=FastOutSlowInEasing))
          animation.animateTo(1f,spring(dampingRatio=damping,stiffness=450f))
        }
        is PressInteraction.Cancel -> animation.animateTo(1f,spring(dampingRatio=0.6f,stiffness=500f))
      }
    }
  }
  return remember(interactions,animation){ButtonPressFeedback(interactions,animation)}
}
