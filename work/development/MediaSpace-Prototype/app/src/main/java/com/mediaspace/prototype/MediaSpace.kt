package com.mediaspace.prototype

import androidx.activity.compose.BackHandler
import androidx.compose.animation.animateContentSize
import androidx.compose.animation.core.tween
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.foundation.*
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.pager.*
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.graphicsLayer
import kotlin.math.abs
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.semantics.CustomAccessibilityAction
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.customActions
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.rememberTextMeasurer
import androidx.compose.ui.unit.*
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import androidx.compose.ui.window.DialogWindowProvider
import androidx.compose.ui.platform.LocalView
import kotlinx.coroutines.launch

internal class ModuleNavigation {val homes=mutableStateMapOf(0 to true,1 to true,2 to true)}
internal val LocalModuleActive=compositionLocalOf{true}
internal val LocalModuleNavigation=staticCompositionLocalOf<ModuleNavigation>{error("ModuleNavigation missing")}

@Composable internal fun Modifier.moduleReveal(visible:Boolean,animate:Boolean,direction:Float=1f):Modifier {
  val reveal by animateFloatAsState(if(visible)1f else 0f,tween(200),label="moduleReveal")
  return drawWithContent {
    if(visible)drawContent()
  }.graphicsLayer {
    if(animate){
      alpha=if(visible)reveal else 0f
      translationY=direction*size.height*.06f*(1f-reveal)
    }
  }
}

@Composable internal fun MediaSpace(realMusic:(@Composable ()->Unit)?=null) {
  val pager=rememberPagerState(pageCount={3});val nav=remember{ModuleNavigation()};val scope=rememberCoroutineScope()
  BackHandler(pager.currentPage>0&&nav.homes[pager.currentPage]==true){scope.launch{pager.animateScrollToPage(pager.currentPage-1,animationSpec=tween(350))}}
  val fling=PagerDefaults.flingBehavior(state=pager,snapPositionalThreshold=.30f,snapAnimationSpec=tween(350))
  CompositionLocalProvider(LocalModuleNavigation provides nav) {
    VerticalPager(pager,Modifier.fillMaxSize().background(Color.White).semantics{customActions=if(nav.homes[pager.currentPage]==true)listOf("音乐","相册","阅读").mapIndexed{index,label->CustomAccessibilityAction("切换到$label"){scope.launch{pager.animateScrollToPage(index,animationSpec=tween(350))};true}} else emptyList()},beyondViewportPageCount=0,flingBehavior=fling,userScrollEnabled=nav.homes[pager.currentPage]==true) { index ->
      val gateOpen by remember(index){derivedStateOf {
        index==pager.settledPage||abs(pager.currentPage+pager.currentPageOffsetFraction-pager.settledPage)>.30f
      }}
      Box(Modifier.fillMaxSize().moduleReveal(gateOpen,index!=pager.settledPage,if(index>pager.settledPage)1f else -1f)){
        CompositionLocalProvider(LocalModuleActive provides (pager.settledPage==index)){when(index){0->if(realMusic!=null)realMusic() else MusicPrototype();1->GalleryModule();else->ReadingModule()}}
      }
    }
  }
}
@Composable internal fun MediaHeading(word:String,subtitle:String,reading:Boolean) {
  MusicPageHeading(word,subtitle,eyebrow=if(reading)"01 / READING SPACE" else "01 / VISUAL SPACE")
}
@Composable internal fun MediaHomeTitle(word:String,tagline:String,eyebrow:String) {
  MusicEyebrow(eyebrow);Spacer(Modifier.height(MprDesign.s16))
  BoxWithConstraints(Modifier.fillMaxWidth().musicEntrance(0,startDelay=100,fromLeft=true,stiffness=320f)) {
    val measurer=rememberTextMeasurer()
    val widestAt: (Int)->Int = { candidate ->
      listOf("MUSIC.","FRAMES.","READ.").maxOf { title ->
        measurer.measure(title,TextStyle(fontFamily=MusicVisual.latin,fontWeight=FontWeight(MprDesign.headingWeight),
          fontSize=candidate.sp,letterSpacing=(-.095).em),softWrap=false).size.width
      }
    }
    val size=MprLayoutPolicy.fittedHeadingSize(MprDesign.headingSize,constraints.maxWidth,widestAt)
    MusicLabel(word,Modifier.semantics{heading()},size=size,line=size+4,weight=MprDesign.headingWeight,
      color=MusicVisual.heading,spacing=(-.095).em,opticalStart=true,accentPeriod=true,editorial=true)
  }
  Spacer(Modifier.height(MprDesign.s8))
  Box(Modifier.musicEntrance(1,startDelay=100,fromLeft=true,stiffness=320f)){
    MusicLabel(tagline,size=MprDesign.subtitleSize,line=MprDesign.subtitleLine,weight=500,color=MusicVisual.subtitle,
      spacing=1.2.sp,editorial=true,maxLines=2)
  }
}
@Composable internal fun MediaTopBar(onBack:()->Unit,onSearch:()->Unit,onMenu:()->Unit,showMenu:Boolean=true) {
  Row(Modifier.fillMaxWidth().padding(top=8.dp,start=16.dp,end=8.dp).height(40.dp),verticalAlignment=Alignment.CenterVertically) {
    MusicAction(R.drawable.ms_back,"返回",Modifier.height(40.dp),visual=20.dp,onClick=onBack);Spacer(Modifier.weight(1f))
    MusicAction(R.drawable.ms_search,"搜索",Modifier.height(40.dp),visual=48.dp,onClick=onSearch)
    if(showMenu)MusicAction(R.drawable.ms_menu,"菜单",Modifier.height(40.dp),visual=48.dp,onClick=onMenu)
  }
}
/** Editorial shortcuts, with an adaptive one-column fallback for narrow layouts and large fonts. */
@Composable internal fun MediaHomeEntryPair(
  first:@Composable (Modifier)->Unit,
  second:@Composable (Modifier)->Unit,
) {
  BoxWithConstraints(Modifier.fillMaxWidth()) {
    if(MprLayoutPolicy.useColumns(maxWidth.value,2,128f,12f,LocalDensity.current.fontScale)) {
      Row(Modifier.fillMaxWidth().height(IntrinsicSize.Min),horizontalArrangement=Arrangement.spacedBy(MprDesign.s12)) {
        first(Modifier.weight(1f).fillMaxHeight());second(Modifier.weight(1f).fillMaxHeight())
      }
    } else {
      Column(Modifier.fillMaxWidth(),verticalArrangement=Arrangement.spacedBy(MprDesign.s8)) {
        first(Modifier.fillMaxWidth());second(Modifier.fillMaxWidth())
      }
    }
  }
  Spacer(Modifier.height(MprDesign.s8))
}
@Composable internal fun MediaHomeEntry(title:String,caption:String,glyph:MprGlyph,modifier:Modifier=Modifier,onClick:()->Unit) {
  val shape=RoundedCornerShape(12.dp)
  Column(modifier.heightIn(min=112.dp).clip(shape).background(MusicVisual.surface)
    .border(MprDesign.ruleWidth,MprDesign.divider,shape)
    .clickable(role=Role.Button,onClick=onClick).padding(MprDesign.s12),
    verticalArrangement=Arrangement.spacedBy(MprDesign.s8)) {
    Row(Modifier.fillMaxWidth(),verticalAlignment=Alignment.CenterVertically) {
      MprLineIcon(glyph,Modifier.size(24.dp),mprReadableAccent())
      Spacer(Modifier.weight(1f))
      MusicAsset(R.drawable.ms_chevron_black,Modifier.size(16.dp),tint=MusicVisual.secondary)
    }
    Column(verticalArrangement=Arrangement.spacedBy(MprDesign.s4)) {
      MusicLabel(title,size=15,line=22,weight=700,color=MusicVisual.heading,maxLines=2)
      MusicLabel(caption,size=12,line=18,color=MusicVisual.caption,maxLines=3)
    }
  }
}
@Composable internal fun MediaHomeFullEntry(title:String,glyph:MprGlyph,onClick:()->Unit) {
  val shape=RoundedCornerShape(12.dp)
  Row(Modifier.fillMaxWidth().heightIn(min=56.dp).clip(shape).border(MprDesign.ruleWidth,MprDesign.divider,shape)
    .clickable(role=Role.Button,onClick=onClick).padding(MprDesign.s12),verticalAlignment=Alignment.CenterVertically,
    horizontalArrangement=Arrangement.spacedBy(MprDesign.s12)) {
    MprLineIcon(glyph,Modifier.size(24.dp),mprReadableAccent())
    MusicLabel(title,Modifier.weight(1f),size=15,line=22,weight=700,color=MusicVisual.heading,maxLines=2)
    MusicAsset(R.drawable.ms_chevron_black,Modifier.size(16.dp),tint=MusicVisual.secondary)
  }
}

/** Use a quiet empty state instead of unexplained whitespace. Existing callbacks own every action. */
@Composable internal fun MediaEmptyState(
  glyph:MprGlyph,title:String,description:String,modifier:Modifier=Modifier,
  actionLabel:String?=null,onAction:(()->Unit)?=null,
) {
  val shape=RoundedCornerShape(12.dp)
  Column(modifier.fillMaxWidth().background(MusicVisual.surface,shape).border(MprDesign.ruleWidth,MprDesign.divider,shape)
    .padding(MprDesign.s16),verticalArrangement=Arrangement.spacedBy(MprDesign.s8)) {
    MprLineIcon(glyph,Modifier.size(28.dp),mprReadableAccent())
    MusicLabel(title,size=16,line=24,weight=700,maxLines=2)
    MusicLabel(description,size=13,line=20,color=MusicVisual.secondary,maxLines=5)
    if(actionLabel!=null&&onAction!=null)QuietTextButton(onAction){
      MusicLabel(actionLabel,size=14,line=20,weight=700,color=mprReadableAccent(),maxLines=2)
    }
  }
}
@Composable internal fun MediaImage(asset:Int,modifier:Modifier,label:String?=null,fit:Boolean=false) {
  if(asset>=0)Image(painterResource(asset),label,modifier,contentScale=if(fit)ContentScale.Fit else ContentScale.Crop)
  else {val images=galleryImages(listOf(asset),if(fit)2048 else 256);val image=images[asset]
    if(image!=null)Image(image,label,modifier,contentScale=if(fit)ContentScale.Fit else ContentScale.Crop)else Box(modifier.background(MusicVisual.surface))}
}
@Composable internal fun MediaDialog(title:String,description:String,onClose:()->Unit,primary:String,onConfirm:()->Unit,enabled:Boolean=true,secondary:String?=null,onSecondary:()->Unit={},showCancel:Boolean=true,content:@Composable ColumnScope.()->Unit){
  Dialog(onDismissRequest=onClose,properties=DialogProperties(usePlatformDefaultWidth=false)){
    val window=(LocalView.current.parent as? DialogWindowProvider)?.window
    SideEffect{window?.setDimAmount(.2f)}
    BoxWithConstraints(Modifier.fillMaxWidth().safeDrawingPadding().imePadding().padding(horizontal=24.dp),contentAlignment=Alignment.Center){
      Column(Modifier.widthIn(max=360.dp).fillMaxWidth().heightIn(max=maxHeight).background(Color.White,RoundedCornerShape(16.dp)).padding(20.dp)){
        MusicLabel(title,size=18,line=26,maxLines=2)
        Column(Modifier.weight(1f,fill=false).verticalScroll(rememberScrollState())){
          if(description.isNotBlank()){Spacer(Modifier.height(8.dp));MusicLabel(description,size=13,line=21,color=MusicVisual.secondary,maxLines=12)}
          Spacer(Modifier.height(16.dp));content()
        }
        Spacer(Modifier.height(24.dp))
        val actionCount=1+(if(showCancel)1 else 0)+(if(secondary!=null)1 else 0)
        BoxWithConstraints(Modifier.fillMaxWidth()){
          if(MprLayoutPolicy.useColumns(maxWidth.value,actionCount,80f,8f,LocalDensity.current.fontScale)){
            Row(Modifier.fillMaxWidth(),horizontalArrangement=Arrangement.spacedBy(8.dp)){
              if(showCancel)SheetActionButton("取消",Modifier.weight(1f),onClick=onClose)
              if(secondary!=null)SheetActionButton(secondary,Modifier.weight(1f),onClick=onSecondary)
              SheetActionButton(primary,Modifier.weight(1f),primary=true,enabled=enabled,onClick=onConfirm)
            }
          }else{
            Column(Modifier.fillMaxWidth(),verticalArrangement=Arrangement.spacedBy(8.dp)){
              SheetActionButton(primary,Modifier.fillMaxWidth(),primary=true,enabled=enabled,onClick=onConfirm)
              if(secondary!=null)SheetActionButton(secondary,Modifier.fillMaxWidth(),onClick=onSecondary)
              if(showCancel)SheetActionButton("取消",Modifier.fillMaxWidth(),onClick=onClose)
            }
          }
        }
      }
    }
  }
}

@Composable internal fun MediaNameField(value:String,onValue:(String)->Unit,hint:String) {
  BasicTextField(value,{onValue(it.take(40))},Modifier.fillMaxWidth().heightIn(min=40.dp).background(MusicVisual.surface,RoundedCornerShape(8.dp)).padding(horizontal=16.dp,vertical=10.dp),singleLine=true,textStyle=TextStyle(fontFamily=MusicVisual.body,fontSize=12.sp,lineHeight=20.sp,color=MusicVisual.ink),cursorBrush=SolidColor(MusicVisual.ink),decorationBox={inner->Box{if(value.isEmpty())MusicLabel(hint,size=12,line=20,color=MusicVisual.secondary);inner()}})
}
@Composable internal fun MediaPickerRow(name:String,caption:String,image:Int,checked:Boolean,onClick:()->Unit) {
  Row(Modifier.fillMaxWidth().heightIn(min=56.dp).quietClick(onClick).padding(vertical=MprDesign.s4),verticalAlignment=Alignment.CenterVertically) {
    MediaImage(image,Modifier.size(36.dp).clip(RoundedCornerShape(4.dp)))
    Spacer(Modifier.width(12.dp));Column(Modifier.weight(1f)){MusicLabel(name,size=13,line=20);MusicLabel(caption,size=11,line=16,color=MusicVisual.secondary)}
    BatchCheckboxGlyph(checked,Modifier.size(22.dp))
  }
}




/** No adjacent content before 30%; reclaim the gap over the next 10% of travel. */
internal fun moduleSwipeReveal(distance:Float):Float {
  val t=((distance-.30f)/.10f).coerceIn(0f,1f)
  return t*t*(3f-2f*t)
}

