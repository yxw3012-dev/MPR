/* SPDX-License-Identifier: AGPL-3.0-or-later */
package app.infinity.mpvz.music

import androidx.compose.animation.*
import androidx.compose.animation.core.*
import androidx.compose.foundation.*
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.*
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.*
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.*
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.*
import app.infinity.mpvz.ui.icons.Icon
import app.infinity.mpvz.ui.icons.Icons
import app.infinity.mpvz.ui.theme.AppMotion

// Standalone vector approximations. Replace via the brand slot if official drawables exist.
@Composable
internal fun PlatformMark(id: String, modifier: Modifier) {
    Canvas(modifier) {
        val u = size.minDimension/24f
        fun p(x:Float,y:Float)=Offset(x*u,y*u)
        drawCircle(when(id){"tx"->Color(0xFFFFD632);"wy"->Color(0xFFE92D38);else->Color(0xFF178BFF)})
        val line=Stroke(1.8f*u,cap=StrokeCap.Round)
        when(id) {
            "tx" -> {
                val green=Color(0xFF00AD68)
                drawCircle(green,4*u,p(10f,16f))
                drawPath(Path().apply {
                    moveTo(11*u,16*u);lineTo(11*u,4*u);quadraticTo(20*u,6*u,18*u,12*u)
                    quadraticTo(17*u,9*u,14*u,9*u);lineTo(14*u,16*u);close()
                },green)
            }
            "wy" -> {
                drawCircle(Color.White,6.6f*u,p(12f,13f),style=line)
                drawPath(Path().apply {
                    moveTo(15*u,3*u);cubicTo(7*u,4*u,19*u,17*u,11*u,16*u)
                    cubicTo(6*u,15*u,11*u,7*u,15*u,12*u)
                },Color.White,style=line)
            }
            else -> {
                drawLine(Color.White,p(8f,5f),p(8f,19f),2*u)
                drawLine(Color.White,p(8f,13f),p(18f,5f),2*u)
                drawLine(Color.White,p(10f,12f),p(18f,19f),2*u)
            }
        }
    }
}

@Composable
private fun SourcePicker(ui: OriginalUi, choose: (String)->Unit,
                         brand: @Composable (String,Modifier)->Unit) {
    var opened by remember(ui.generation) { mutableStateOf(false) }
    val reduce = AppMotion.shouldReduceMotion()
    val options = ui.sourceOptions
    val many = options.size>1
    val active = ui.current.platform
    val compact = ui.chosen!=null
    val xSpan by animateDpAsState(if(compact) 0.dp else (options.size-1)*14.dp,
        tween(if(reduce) 0 else 190),label="source-width")
    Box {
        Row(Modifier.height(48.dp).widthIn(min=48.dp).clip(RoundedCornerShape(12.dp))
            .semantics { contentDescription="当前来源 "+musicPlatforms[active] }
            .clickable(enabled=many,role=Role.Button,onClickLabel="选择来源"){opened=true},
            verticalAlignment=Alignment.CenterVertically) {
            Box(Modifier.width(22.dp+xSpan).height(22.dp)) {
                options.forEachIndexed { i,option -> val s=option.song; key(s.platform) {
                    val on = active==s.platform
                    val alpha by animateFloatAsState(if(compact && !on) 0f else 1f,
                        tween(if(reduce) 0 else 155),label="source-alpha")
                    val x by animateDpAsState(if(compact) 0.dp else i*14.dp,
                        tween(if(reduce) 0 else 190),label="source-x")
                    Box(Modifier.offset(x=x).zIndex(if(on) 5f else i.toFloat()).size(22.dp)
                        .graphicsLayer { this.alpha=alpha }.background(Color(0xFF171719),CircleShape).padding(1.dp)) {
                        brand(s.platform,Modifier.fillMaxSize())
                    }
                } }
            }
            if(many) Canvas(Modifier.padding(start=7.dp).size(9.dp,6.dp)) {
                drawPath(Path().apply { moveTo(0f,0f);lineTo(size.width,0f);lineTo(size.width/2,size.height);close() },Color.White)
            }
        }
        DropdownMenu(expanded=opened && many,onDismissRequest={opened=false}) {
            options.forEach { option ->
                val s=option.song
                DropdownMenuItem(text={
                    Column {
                        Text(musicPlatforms.getValue(s.platform))
                        if(option.availability!=OriginalAvailability.PLAYABLE)
                            Text(option.availability.label,style=MaterialTheme.typography.bodySmall,
                                color=MaterialTheme.colorScheme.onSurfaceVariant)
                    }
                },
                    leadingIcon={brand(s.platform,Modifier.size(22.dp))},
                    trailingIcon={if(s.platform==active) Icon(Icons.RoundedFilled.Check,"当前来源",Modifier.size(18.dp))},
                    onClick={opened=false;choose(s.platform)})
            }
        }
    }
}

@Composable
internal fun OriginalCard(
    ui: OriginalUi, favorite: Boolean, enabled: Boolean,
    onPlay: ()->Unit, onFavorite: ()->Unit, onChoose: (String)->Unit,
    brand: @Composable (String,Modifier)->Unit = { id,m -> PlatformMark(id,m) }
) {
    val song=ui.current
    val canPlay=enabled && ui.canPlayCurrent
    val dark=Color(0xFF141416)
    val gold=Color(0xFFFFDF91)
    BoxWithConstraints(Modifier.fillMaxWidth().padding(horizontal=16.dp,vertical=10.dp)
        .clip(RoundedCornerShape(22.dp)).background(dark)) {
        val compact=maxWidth<330.dp || LocalDensity.current.fontScale>1.15f
        val imageWidth=maxWidth*(if(compact) .32f else .41f)
        val stacked=compact && maxWidth>=255.dp
        Box(Modifier.matchParentSize()) {
            val url=ui.portrait.ifBlank { song.cover }
            key(url) { MusicCover(url,Modifier.width(imageWidth).fillMaxHeight(),null) }
            Box(Modifier.width(imageWidth).fillMaxHeight().background(
                Brush.horizontalGradient(0f to Color.Transparent,.55f to dark.copy(alpha=.06f),1f to dark)))
            Box(Modifier.matchParentSize().clickable(enabled=canPlay,role=Role.Button,
                onClickLabel="播放原唱",onClick=onPlay))
        }
        Row(Modifier.fillMaxWidth().heightIn(min=136.dp).padding(
            start=if(maxWidth<255.dp) 12.dp else imageWidth*.92f,end=6.dp,top=12.dp,bottom=3.dp),
            verticalAlignment=Alignment.CenterVertically) {
            Column(Modifier.weight(1f)) {
                Text("原唱",Modifier.border(1.dp,gold,RoundedCornerShape(8.dp)).padding(horizontal=6.dp,vertical=1.dp),
                    color=gold,fontSize=11.sp,lineHeight=15.sp)
                Text(song.title,Modifier.padding(top=4.dp),color=Color.White,fontWeight=FontWeight.Bold,
                    fontSize=if(compact) 17.sp else 20.sp,lineHeight=24.sp,maxLines=2,overflow=TextOverflow.Ellipsis)
                Text(song.artist,style=MaterialTheme.typography.bodyMedium,color=Color(0xFFD1D1D3),
                    maxLines=1,overflow=TextOverflow.Ellipsis)
                if(!ui.canPlayCurrent)Text(ui.selectedSource.availability.label,
                    color=Color(0xFFD1D1D3),fontSize=11.sp,lineHeight=15.sp)
                SourcePicker(ui,onChoose,brand)
            }
            val heart: @Composable ()->Unit = {
                IconButton(enabled=enabled,onClick=onFavorite) {
                    Icon(if(favorite) Icons.RoundedFilled.Favorite else Icons.RoundedFilled.FavoriteBorder,
                        if(favorite)"取消收藏" else "收藏",Modifier.size(22.dp),
                        tint=if(favorite)Color(0xFFFF627C) else Color.White)
                }
            }
            val play: @Composable ()->Unit = {
                IconButton(enabled=canPlay,onClick=onPlay) {
                    Canvas(Modifier.size(36.dp).semantics { contentDescription="播放"+song.title }) {
                        drawCircle(if(canPlay) Color.White else Color(0xFF66666A))
                        val u=size.width
                        drawPath(Path().apply {
                            moveTo(.40f*u,.30f*u);lineTo(.72f*u,.50f*u);lineTo(.40f*u,.70f*u);close()
                        },dark)
                    }
                }
            }
            if(stacked) Column { play();heart() } else Row { heart();play() }
        }
    }
}

@Composable
internal fun OriginalEntrance(show:Boolean, content:@Composable ()->Unit) {
    val reduced=AppMotion.shouldReduceMotion()
    val state=remember { MutableTransitionState(false) }
    state.targetState=show
    AnimatedVisibility(visibleState=state,
        enter=if(reduced) EnterTransition.None else
            expandVertically(expandFrom=Alignment.Top,animationSpec=AppMotion.IntSizeSpring)+
            fadeIn(tween(160))+slideInVertically(tween(210)){ -it/5 },
        exit=ExitTransition.None) { content() }
}

@Composable
internal fun PromotableSong(hidden:Boolean, content:@Composable ()->Unit) {
    // Late-composed, already promoted rows have no enter animation.
    val reduced=AppMotion.shouldReduceMotion()
    val state=remember { MutableTransitionState(!hidden) }
    state.targetState=!hidden
    if (!state.currentState && !state.targetState) return
    AnimatedVisibility(visibleState=state,enter=EnterTransition.None,
        exit=if(reduced) ExitTransition.None else
            shrinkVertically(shrinkTowards=Alignment.Top,animationSpec=AppMotion.IntSizeSpring)+
            fadeOut(tween(130))) { content() }
}
