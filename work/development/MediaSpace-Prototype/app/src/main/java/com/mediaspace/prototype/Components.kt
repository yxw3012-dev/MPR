/* SPDX-License-Identifier: AGPL-3.0-or-later */
package com.mediaspace.prototype

import androidx.annotation.DrawableRes
import androidx.compose.foundation.Image
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.layout.*
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.draw.clip
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ColorFilter
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asAndroidBitmap
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.nativeCanvas
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.res.imageResource
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.text.PlatformTextStyle
import androidx.compose.ui.text.ExperimentalTextApi
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.withStyle
import androidx.compose.ui.text.font.*
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.*
import androidx.compose.material3.Text
import com.mediaspace.prototype.R

@OptIn(ExperimentalTextApi::class)
internal object MusicVisual {
  val heading = MprDesign.ink
  val ink = MprDesign.ink
  val secondary = MprDesign.secondary
  val subtitle = MprDesign.auxiliary
  val caption = MprDesign.auxiliary
  val divider = MprDesign.divider
  val entryDivider = MprDesign.divider
  val surface = Color(0xFFF7F7F7)
  private fun family(resource: Int) = FontFamily(listOf(400, 500, 600, 700, 800, 850).map { weight ->
    Font(resource, FontWeight(weight), variationSettings = FontVariation.Settings(FontVariation.weight(weight)))
  })
  val latin = family(R.font.mediaspace_inter)
  val body = FontFamily.SansSerif
  val chinese = body
}

// Keep the original home typography scoped to the three scrolling columns.
private val LocalHomeTypography = androidx.compose.runtime.staticCompositionLocalOf { false }

@Composable internal fun HomeColumn(modifier: Modifier, content: @Composable ColumnScope.() -> Unit) {
  androidx.compose.runtime.CompositionLocalProvider(LocalHomeTypography provides true) {
    Column(modifier, content = content)
  }
}

@Composable internal fun MusicLabel(
  text: String, modifier: Modifier = Modifier, size: Int = 12, line: Int = 16,
  weight: Int = 400, color: Color = MusicVisual.ink, spacing: TextUnit = 0.sp,
  maxLines: Int = 1,
  editorial: Boolean = false, opticalStart: Boolean = false, accentPeriod: Boolean = false,
) {
  val isChinese=text.any { it.code >= 0x2E80 }
  val actualWeight=if(isChinese)weight.coerceAtMost(MprDesign.textEmphasisWeight) else weight
  val displayHeading=!isChinese&&actualWeight>=800&&size>=36
  // Chinese copy (including playlist subtitles) must never inherit editorial Inter.
  val useInter=(!isChinese&&editorial)||displayHeading
  // Align the visible first glyph, rather than the font's left side bearing.
  val inset=if(opticalStart&&useInter&&text.isNotEmpty()) {
    val context=LocalContext.current
    val em=remember(context,text,actualWeight) {
      val paint=android.graphics.Paint(android.graphics.Paint.ANTI_ALIAS_FLAG).apply {
        typeface=context.resources.getFont(R.font.mediaspace_inter)
        textSize=1000f;fontVariationSettings="'wght' $actualWeight"
      }
      val bounds=android.graphics.Rect()
      paint.getTextBounds(text,0,1,bounds)
      bounds.left/1000f
    }
    with(LocalDensity.current){(em*size).sp.toPx()}
  } else 0f
  val textModifier=if(inset==0f)modifier else modifier.graphicsLayer{translationX=-inset}
  val accent=mprVisibleAccent()
  val label=buildAnnotatedString {
    if(accentPeriod&&text.endsWith(".")){append(text.dropLast(1));withStyle(SpanStyle(color=accent)){append(".")}}
    else append(text)
  }
  Text(label, textModifier, color = color, maxLines = maxLines, overflow = TextOverflow.Ellipsis,
    style = TextStyle(fontFamily = if(useInter)MusicVisual.latin else MusicVisual.body,
      fontWeight = if(LocalHomeTypography.current && !useInter) FontWeight.Normal else FontWeight(actualWeight),fontSynthesis=FontSynthesis.None,fontSize = size.sp, lineHeight = line.sp,
      letterSpacing = spacing, platformStyle = PlatformTextStyle(includeFontPadding = false)))
}

@Composable internal fun MusicLibraryBar(title:String,onBack:()->Unit,actions:@Composable RowScope.()->Unit={}) {
  Row(Modifier.fillMaxWidth().padding(horizontal=12.dp).heightIn(min=56.dp),verticalAlignment=Alignment.CenterVertically) {
    MusicAction(R.drawable.ms_back,"返回",Modifier.size(48.dp),visual=20.dp,onClick=onBack)
    MusicLabel(title,Modifier.weight(1f).padding(end=8.dp),size=17,line=24,weight=700,maxLines=2)
    actions()
  }
}

@Composable fun MusicPageBack(label:String="返回",onClick:()->Unit) {
  Row(Modifier.fillMaxWidth().padding(top=8.dp,start=16.dp).height(40.dp)){
    MusicAction(R.drawable.ms_back,label,Modifier.height(40.dp),visual=20.dp,onClick=onClick)
  }
}

@Composable internal fun MusicTrackTitle(text:String,modifier:Modifier=Modifier,size:Int=16,line:Int=24,maxLines:Int=1) {
  MusicLabel(text,modifier,size=size,line=line,maxLines=maxLines)
}

@Composable internal fun MusicTrackArtist(text:String,modifier:Modifier=Modifier) {
  MusicLabel(text,modifier,size=12,line=16,color=MusicVisual.secondary)
}

@Composable internal fun MusicAsset(@DrawableRes image: Int, modifier: Modifier = Modifier, label: String? = null,tint:Color?=null,artwork:String?=null) {
  val bitmap=localArtwork(artwork)
  if(bitmap!=null)Image(bitmap.asImageBitmap(),label,modifier,contentScale=ContentScale.Fit)
  else Image(painterResource(image), label, modifier, contentScale = ContentScale.Fit,colorFilter=tint?.let{ColorFilter.tint(it)})
}

/** Small library artwork only; main-player CoverFlow and reflections intentionally bypass this. */
@Composable internal fun MusicCover(@DrawableRes image:Int,modifier:Modifier=Modifier,label:String?=null,artwork:String?=null) {
  val bitmap=localArtwork(artwork)
  if(bitmap!=null)Image(bitmap.asImageBitmap(),label,modifier.clip(RoundedCornerShape(4.dp)),contentScale=ContentScale.Crop)
  else MusicAsset(image,modifier.clip(RoundedCornerShape(4.dp)),label)
}

@Composable internal fun MusicAction(
  @DrawableRes image: Int, label: String, modifier: Modifier = Modifier,
  visual: Dp = 24.dp, enabled: Boolean = true, tint:Color?=null, onClick: () -> Unit,
) {
  Box(modifier.size(48.dp).clickable(interactionSource = null, indication = null, enabled = enabled, role = Role.Button, onClickLabel = label, onClick = onClick),
    contentAlignment = Alignment.Center) {
    MusicAsset(image, Modifier.size(visual), label,tint)
  }
}

@Composable internal fun MusicRule(modifier: Modifier = Modifier, color: Color = MusicVisual.divider) {
  Box(modifier.fillMaxWidth().height(MprDesign.ruleWidth).background(color))
}

@Composable fun MprSectionLabel(text: String, modifier: Modifier = Modifier) {
  val accent=mprReadableAccent()
  val split=text.indexOf(" / ")
  val label=buildAnnotatedString {
    if(split>0&&text.take(split).all(Char::isDigit)){withStyle(SpanStyle(color=accent)){append(text.take(split))};append(text.substring(split))}
    else append(text)
  }
  val isChinese = text.any { it.code >= 0x2E80 }
  Text(label,modifier,color=MusicVisual.secondary,maxLines=2,overflow=TextOverflow.Ellipsis,
    style=TextStyle(fontFamily=if(isChinese)MusicVisual.body else MusicVisual.latin,fontWeight=FontWeight(MprDesign.labelWeight),fontSynthesis=FontSynthesis.Weight,
      fontSize=11.sp,lineHeight=16.sp,letterSpacing=if(isChinese)0.2.sp else 1.sp,
      platformStyle=PlatformTextStyle(includeFontPadding=false)))
}

@Composable private fun HomeSectionLabel(text: String, modifier: Modifier = Modifier) {
  val accent=mprReadableAccent()
  val split=text.indexOf(" / ")
  val label=buildAnnotatedString {
    if(split>0&&text.take(split).all(Char::isDigit)){withStyle(SpanStyle(color=accent)){append(text.take(split))};append(text.substring(split))}
    else append(text)
  }
  Text(label,modifier,color=MusicVisual.secondary,maxLines=1,overflow=TextOverflow.Ellipsis,
    style=TextStyle(fontFamily=MusicVisual.latin,fontWeight=FontWeight.Bold,fontSynthesis=FontSynthesis.Weight,
      fontSize=10.sp,lineHeight=16.sp,letterSpacing=1.6.sp,
      platformStyle=PlatformTextStyle(includeFontPadding=false)))
}

@Composable internal fun MusicEyebrow(text: String) {
  if (LocalHomeTypography.current) HomeSectionLabel(text) else MprSectionLabel(text)
}

/** Preserve the pre-body-font-change MUSIC tagline independently of body styles. */
@Composable internal fun MusicHomeTagline() {
  MusicLabel("YOUR SOUND, YOUR SPACE.",size=MprDesign.subtitleSize,line=MprDesign.subtitleLine,weight=500,
    color=MusicVisual.subtitle,spacing=1.2.sp,editorial=true)
}

@Composable internal fun MusicPageHeading(word: String, subtitle: String,headingSize:Int=64,homeEyebrow:Boolean=false,eyebrow:String="01 / SOUND SPACE") {
  Column(Modifier.fillMaxWidth().padding(horizontal=MprDesign.s24).padding(top=MprDesign.s8,bottom=MprDesign.s12),
    verticalArrangement=Arrangement.spacedBy(MprDesign.s8)) {
    MusicEyebrow(eyebrow)
    val measurer=androidx.compose.ui.text.rememberTextMeasurer()
    val title=if(word.endsWith("."))word else "$word."
    BoxWithConstraints(Modifier.fillMaxWidth().musicEntrance(0,startDelay=100,fromLeft=true,stiffness=320f)) {
      val size=MprLayoutPolicy.fittedHeadingSize(headingSize,constraints.maxWidth) { candidate ->
        measurer.measure(title,TextStyle(fontFamily=MusicVisual.latin,fontWeight=FontWeight(MprDesign.headingWeight),
          fontSize=candidate.sp,letterSpacing=MprDesign.headingTracking),softWrap=false).size.width
      }
      MusicLabel(title,Modifier.semantics{heading()},size=size,line=size+6,weight=MprDesign.headingWeight,
        color=MusicVisual.heading,spacing=MprDesign.headingTracking,opticalStart=true,accentPeriod=true,editorial=true)
    }
    Box(Modifier.musicEntrance(1,startDelay=100,fromLeft=true,stiffness=320f)){
      MusicLabel(subtitle,size=MprDesign.subtitleSize,line=MprDesign.subtitleLine,weight=500,
        spacing=if(subtitle.any{it.code>=0x2E80})0.sp else 1.sp,color=MusicVisual.subtitle,editorial=true,maxLines=2)
    }
  }
}

internal fun musicTime(seconds: Long): String = "%d:%02d".format(seconds.coerceAtLeast(0) / 60, seconds.coerceAtLeast(0) % 60)

internal fun Modifier.quietClick(onClick: () -> Unit): Modifier = clickable(interactionSource = null, indication = null, onClick = onClick)

@OptIn(ExperimentalFoundationApi::class)
internal fun Modifier.musicTrackClick(onLongClick: (() -> Unit)?, onClick: () -> Unit): Modifier =
  if (onLongClick == null) quietClick(onClick)
  else combinedClickable(
    interactionSource = null,
    indication = null,
    onLongClickLabel = "多选歌曲",
    onLongClick = onLongClick,
    onClick = onClick,
  )

@Composable internal fun QuietTextButton(onClick: () -> Unit, enabled:Boolean=true, content: @Composable () -> Unit) {
  Box(Modifier.heightIn(min = 48.dp).clickable(interactionSource=null,indication=null,enabled=enabled,onClick=onClick).padding(horizontal = 16.dp), contentAlignment = Alignment.Center) { content() }
}

@Composable internal fun PlaybackButton(playing: Boolean, modifier: Modifier = Modifier, size: Dp = 56.dp, enabled:Boolean=true, onClick: () -> Unit) {
  val accent=LocalMprAccent.current
  val foreground=mprAccentForeground()
  val feedback=rememberButtonPressFeedback()
  // Keep the hit target and layout fixed; only the circle and glyph respond to pressure.
  Box(modifier.size(if(LocalHomeTypography.current) size else maxOf(size, MprDesign.s48))
    .clickable(interactionSource=feedback.interactions,indication=null,role=Role.Button,enabled=enabled,onClickLabel=if(playing)"暂停" else "播放",onClick=onClick)
    .semantics{contentDescription=if(playing)"暂停" else "播放";stateDescription=if(playing)"正在播放" else "已暂停"},contentAlignment = Alignment.Center) {
    Box(Modifier.size(size).graphicsLayer{scaleX=feedback.scale;scaleY=feedback.scale}
      .background(accent,androidx.compose.foundation.shape.CircleShape),contentAlignment=Alignment.Center) {
      PlayPauseGlyph(playing,Modifier.size(size*(24f/56f)),foreground)
    }
  }
}

@Composable internal fun TrackStepButton(
  @DrawableRes image:Int,label:String,modifier:Modifier=Modifier,visual:Dp=20.dp,onClick:()->Unit,
) {
  val feedback=rememberButtonPressFeedback()
  Box(modifier.size(48.dp).clickable(interactionSource=feedback.interactions,indication=null,
    role=Role.Button,onClickLabel=label,onClick=onClick),contentAlignment=Alignment.Center) {
    MusicAsset(image,Modifier.size(visual).graphicsLayer{scaleX=feedback.scale;scaleY=feedback.scale},label)
  }
}

/** Dynamic artwork follows the same Figma plane: left edge 164.55896 / right edge 184. */
@Composable internal fun PerspectiveCover(@DrawableRes image:Int,modifier:Modifier=Modifier) {
  val bitmap=ImageBitmap.imageResource(image).asAndroidBitmap()
  Canvas(modifier) {
    val w=size.width;val h=size.height;val left=h*(164.55896f/184f)
    val matrix=android.graphics.Matrix().apply {
      setPolyToPoly(floatArrayOf(0f,0f,bitmap.width.toFloat(),0f,bitmap.width.toFloat(),bitmap.height.toFloat(),0f,bitmap.height.toFloat()),0,
        floatArrayOf(0f,0f,w,0f,w,h,0f,left),0,4)
    }
    val path=android.graphics.Path().apply {moveTo(0f,0f);lineTo(w,0f);lineTo(w,h);lineTo(0f,left);close()}
    val canvas=drawContext.canvas.nativeCanvas
    val shadow=android.graphics.Paint(android.graphics.Paint.ANTI_ALIAS_FLAG).apply {
      color=android.graphics.Color.WHITE;setShadowLayer(12.dp.toPx(),(-8).dp.toPx(),8.dp.toPx(),0x2E000000)
    }
    canvas.drawPath(path,shadow)
    canvas.drawBitmap(bitmap,matrix,android.graphics.Paint(android.graphics.Paint.ANTI_ALIAS_FLAG or android.graphics.Paint.FILTER_BITMAP_FLAG))
  }
}




