package com.mediaspace.prototype

import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import kotlin.math.abs
import kotlin.math.roundToInt

/** Stable vertical measurement contract for the home player's left column.
 * Values are converted from the actual scaled line heights, not from any song data.
 * The player grows at large system font sizes instead of placing controls over metadata.
 */
data class MprPlayerGeometry(val title:Dp,val artist:Dp,val time:Dp,val height:Dp) {
  val seekTop: Dp get() = title+MprDesign.s8+artist+MprDesign.s32
  val controlTop: Dp get() = height-56.dp
}

fun mprPlayerGeometry(title:Dp,artist:Dp,time:Dp):MprPlayerGeometry {
  val metadataBottom=title+MprDesign.s8+artist+MprDesign.s32+MprDesign.s48+time
  return MprPlayerGeometry(title,artist,time,maxOf(216.dp,metadataBottom+56.dp+MprDesign.s8))
}

/** Pure selection rule used after a horizontal drag. Reversals are relative to its own anchor. */
fun mprCoverDestination(anchor:Int,position:Float,velocity:Float,flingThreshold:Float):Int =
  if(abs(velocity)>flingThreshold) anchor+(if(velocity<0)1 else -1)
  else position.roundToInt().coerceIn(anchor-1,anchor+1)
