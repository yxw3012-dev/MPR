package com.mediaspace.prototype

import androidx.activity.compose.BackHandler
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.fadeIn
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.animateDpAsState
import androidx.compose.animation.core.CubicBezierEasing
import androidx.compose.animation.core.tween
import androidx.compose.foundation.background
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.platform.LocalSoftwareKeyboardController
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.TextRange
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.TextFieldValue
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import kotlin.math.floor

private class SearchEraseRun(val text:String) {
  val boundaries=buildList {
    val iterator=android.icu.text.BreakIterator.getCharacterInstance()
    iterator.setText(text)
    var boundary=iterator.first()
    while(boundary!=android.icu.text.BreakIterator.DONE){add(boundary);boundary=iterator.next()}
  }
  var removed=0
}

/** One fixed header supplies both ends of the Figma Smart Animate transition. */
@Composable internal fun MusicSearchMotion(
  expanded:Boolean,query:String,onQuery:(String)->Unit,onOpen:()->Unit,onClose:()->Unit,onConfirm:()->Unit,
  menu:Boolean,onMenuToggle:()->Unit,onMenuDismiss:()->Unit,onMenuChoose:(String)->Unit,
  placeholder:String="搜索音乐",menuItems:List<Pair<String,Int>> = listOf("音源" to R.drawable.ms_source,"导入" to R.drawable.ms_import,"设置" to R.drawable.ms_settings),menuEnabled:Boolean=true,
  betweenSearchAndMenu: (@Composable () -> Unit)? = null,
  navigationVisible: Boolean = true,
  content:@Composable ColumnScope.()->Unit,
) {
  val progress=remember{Animatable(if(expanded)1f else 0f)}
  var clearReplay by remember{mutableIntStateOf(0)}
  var fieldValue by remember{mutableStateOf(TextFieldValue(query,TextRange(query.length)))}
  var eraseRun by remember{mutableStateOf<SearchEraseRun?>(null)}
  val fieldFocus=remember{FocusRequester()}
  var fieldFocused by remember{mutableStateOf(false)}
  var cursorSweep by remember{mutableFloatStateOf(0f)}
  var cursorOn by remember{mutableStateOf(true)}
  val sweepOut=remember{CubicBezierEasing(0f,0f,0.58f,1f)}
  val sweepBack=remember{CubicBezierEasing(0.34f,1.45f,0.64f,1f)}
  LaunchedEffect(fieldFocused) {
    cursorOn=true
    while(fieldFocused){kotlinx.coroutines.delay(500);cursorOn=!cursorOn}
  }
  val focus=LocalFocusManager.current
  val keyboard=LocalSoftwareKeyboardController.current
  fun close(){eraseRun=null;cursorSweep=0f;focus.clearFocus();keyboard?.hide();onClose()}
  fun confirm(){eraseRun=null;cursorSweep=0f;focus.clearFocus();keyboard?.hide();onConfirm()}
  LaunchedEffect(query) {
    if(query!=fieldValue.text){eraseRun=null;cursorSweep=0f;fieldValue=TextFieldValue(query,TextRange(query.length))}
  }
  LaunchedEffect(expanded){
    if(!expanded){eraseRun=null;cursorSweep=0f;focus.clearFocus();keyboard?.hide();clearReplay=0}
    progress.animateTo(if(expanded)1f else 0f,tween(200,easing=CubicBezierEasing(0f,0f,0.58f,1f)))
  }
  val p=progress.value
  val visible=expanded||p>0f
  val extraActionWidth by animateDpAsState(
    targetValue = if (betweenSearchAndMenu != null) 48.dp else 0.dp,
    animationSpec = tween(220, easing = FastOutSlowInEasing),
    label = "toolbar action spacing",
  )
  BackHandler(visible){close()}
  BoxWithConstraints(Modifier.fillMaxSize()) {
    val menuLeft = maxWidth - 56.dp
    val trailingActionLeft = menuLeft - (if (menuEnabled) 48.dp else 0.dp)
    val extraWidth = extraActionWidth * (1f - p)
    val slotLeft = maxWidth - 104.dp + (if (menuEnabled) 0.dp else 48.dp * (1f - p)) - extraWidth
    val fieldLeft=slotLeft+(24.dp-slotLeft)*p
    val fieldWidth=(menuLeft-fieldLeft).coerceAtLeast(48.dp)
    if(visible) {
      // Keep the search surface mounted until the closing transition completes.
      Column(Modifier.fillMaxSize().graphicsLayer{alpha=p}.background(Color.White).quietClick{}) {
        Spacer(Modifier.height(56.dp))
        content()
      }
    }
    MediaNavigationVisibility(navigationVisible) {
      Box(Modifier.fillMaxSize()) {
        if (visible) {
          Box(Modifier.offset(x=fieldLeft,y=12.dp).width(fieldWidth).height(40.dp)
            .graphicsLayer{alpha=p}.clip(RoundedCornerShape(20.dp)).background(MusicVisual.surface)) {
            if(fieldWidth>80.dp)BasicTextField(fieldValue,{
              if(it.text!=fieldValue.text||it.selection!=fieldValue.selection){eraseRun=null;cursorSweep=0f;}
              fieldValue=it;onQuery(it.text)
            },Modifier.fillMaxSize().padding(start=16.dp,end=48.dp).wrapContentHeight(Alignment.CenterVertically).focusRequester(fieldFocus).onFocusChanged{fieldFocused=it.isFocused},
              singleLine=true,cursorBrush=SolidColor(Color.Transparent),textStyle=TextStyle(fontFamily=MusicVisual.chinese,fontSize=14.sp,lineHeight=20.sp),
              keyboardOptions=KeyboardOptions(imeAction=ImeAction.Search),keyboardActions=KeyboardActions(onSearch={confirm()}),
              decorationBox={input->Box{if(query.isBlank())MusicLabel(placeholder,size=14,line=20,color=MusicVisual.secondary);input()}})
            if(fieldFocused)Canvas(Modifier.fillMaxSize()) {
              val left=16.dp.toPx()
              // Resting arrow tip includes its internal canvas inset; keep a 2dp visible edge gap.
              val origin=(size.width-35.25.dp.toPx()).coerceAtLeast(left)
              val x=origin+(left-origin)*cursorSweep
              val alpha=if(eraseRun!=null||cursorOn)1f else 0f
              drawLine(MusicVisual.ink.copy(alpha=alpha),Offset(x,size.height/2-8.dp.toPx()),Offset(x,size.height/2+8.dp.toPx()),1.dp.toPx())
            }
          }
        }
        Box(Modifier.offset(x=slotLeft,y=8.dp).size(48.dp).quietClick{
          if(expanded){
            cursorSweep=0f
            cursorOn=true
            eraseRun=SearchEraseRun(query)
            fieldValue=TextFieldValue(query,TextRange(query.length))
            if(fieldWidth>80.dp)fieldFocus.requestFocus()
            clearReplay++
          } else onOpen()
        },contentAlignment=Alignment.Center) {
          MusicAsset(R.drawable.ms_search,Modifier.size(48.dp).graphicsLayer{alpha=1f-p},"搜索")
          SearchDeleteGlyph(clearReplay,expanded,Modifier.size(24.dp).graphicsLayer{alpha=p}) { frame ->
            eraseRun?.let { run ->
              val count=run.boundaries.size-1
              val leftward=sweepOut.transform(((frame-5f)/5f).coerceIn(0f,1f))
              cursorSweep=if(frame<=13f)leftward else (1f-sweepBack.transform(((frame-13f)/11f).coerceIn(0f,1f))).coerceAtLeast(-0.02f)
              val removed=floor(leftward*count).toInt()
              if(removed>run.removed) {
                run.removed=removed
                val remaining=run.text.substring(0,run.boundaries[count-removed])
                fieldValue=TextFieldValue(remaining,TextRange(remaining.length))
                onQuery(remaining)
              }
              if(frame>=24f){cursorSweep=0f;eraseRun=null;cursorOn=true}
            }
          }
        }
        if (!visible && betweenSearchAndMenu != null) {
          AnimatedVisibility(
            visible = extraActionWidth == 48.dp,
            modifier = Modifier.offset(x = trailingActionLeft, y = 8.dp).size(48.dp),
            enter = fadeIn(tween(140)),
          ) {
            betweenSearchAndMenu()
          }
        }
        if(menuEnabled||expanded||p>0f)Box(Modifier.offset(x=menuLeft,y=8.dp).size(48.dp).quietClick{if(expanded)close() else onMenuToggle()},contentAlignment=Alignment.Center) {
          MusicAsset(R.drawable.ms_menu,Modifier.size(48.dp).graphicsLayer{alpha=1f-p},"菜单")
          MusicLabel("取消",Modifier.graphicsLayer{alpha=p})
          MusicMenu(menu,onMenuDismiss,onMenuChoose,items=menuItems)
        }
      }
    }
  }
}
