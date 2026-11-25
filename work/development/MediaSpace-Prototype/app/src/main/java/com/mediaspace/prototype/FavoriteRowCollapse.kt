package com.mediaspace.prototype

import androidx.compose.animation.core.CubicBezierEasing
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.tween
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.layout.Layout
import kotlin.math.roundToInt

internal const val FavoriteRowCollapseMillis=140

/** The bottom rule leads a bottom-to-top wipe; measured height moves following rows with it. */
@Composable internal fun FavoriteCollapsingRow(collapsing:Boolean,modifier:Modifier=Modifier,showDivider:Boolean=true,content:@Composable ()->Unit) {
  val fraction by animateFloatAsState(if(collapsing)0f else 1f,
    tween(FavoriteRowCollapseMillis,easing=CubicBezierEasing(0f,0f,0.58f,1f)),label="favoriteRowHeight")
  Layout(modifier=modifier.fillMaxWidth().clipToBounds(),content={
    Box{content()}
    MusicRule(Modifier.graphicsLayer{alpha=if(showDivider)1f else 0f})
  }) { measurables,constraints ->
    val childConstraints=constraints.copy(minHeight=0)
    val body=measurables[0].measure(childConstraints)
    val rule=measurables[1].measure(childConstraints)
    val fullHeight=body.height+rule.height
    val height=(fullHeight*fraction).roundToInt().coerceIn(0,fullHeight)
    layout(maxOf(body.width,rule.width),height) {
      // Keep text/artwork in place; the rising rule clips them rather than squeezing them.
      body.placeRelative(0,0)
      if(height>0)rule.placeRelative(0,height-rule.height)
    }
  }
}
