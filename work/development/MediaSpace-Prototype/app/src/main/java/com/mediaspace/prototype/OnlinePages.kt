package com.mediaspace.prototype

import androidx.compose.animation.*
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.activity.compose.BackHandler
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.CubicBezierEasing
import androidx.compose.animation.core.tween
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.input.pointer.PointerEventPass
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.unit.*
import androidx.compose.ui.window.Popup
import androidx.compose.ui.window.PopupProperties
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

@Composable internal fun MusicMenu(expanded:Boolean,onDismiss: () -> Unit, onChoose: (String) -> Unit,items:List<Pair<String,Int>> = listOf("音源" to R.drawable.ms_source,"导入" to R.drawable.ms_import,"设置" to R.drawable.ms_settings)) {
  val offset = with(LocalDensity.current) { 44.dp.roundToPx() }
  val density=LocalDensity.current
  val rows=remember(items.size) {List(items.size){Animatable(0f)}}
  val entryAlpha=remember{Animatable(0f)}
  var pendingChoice by remember{mutableStateOf<String?>(null)}
  val choose by rememberUpdatedState(onChoose)
  LaunchedEffect(expanded) {
    if(!expanded&&pendingChoice==null&&rows.all{it.value==0f}) {
      entryAlpha.snapTo(0f)
      return@LaunchedEffect
    }
    if(expanded)pendingChoice=null
    coroutineScope {
      if(expanded)launch{entryAlpha.animateTo(1f,tween(80))}
      rows.forEachIndexed{index,progress->launch {
        delay((if(expanded)index else items.lastIndex-index)*50L)
        progress.animateTo(if(expanded)1f else 0f,tween(220,easing=if(expanded)CubicBezierEasing(0f,0f,0.58f,1f) else CubicBezierEasing(0.42f,0f,1f,1f)))
      }}
    }
    if(!expanded){delay(40);val choice=pendingChoice;pendingChoice=null;if(choice!=null)choose(choice);entryAlpha.snapTo(0f)}
  }
  val visible=expanded||rows.any{it.value>0f||it.isRunning}
  BackHandler(visible){onDismiss()}
  if(visible)Popup(alignment = Alignment.TopEnd, offset = IntOffset(0,offset), onDismissRequest = onDismiss,
    properties = PopupProperties(focusable=false,dismissOnBackPress=false,dismissOnClickOutside=false)) {
    Column(Modifier.width(104.dp)) {
      items.forEachIndexed { index,(label, icon) ->
        val progress=rows[index].value
        Box(Modifier.width(104.dp).height(48.dp).graphicsLayer {
          alpha=progress*entryAlpha.value;translationY=with(density){(-8).dp.toPx()}*(1f-progress)
        }.quietClick {if(expanded){pendingChoice=label;onDismiss()}},contentAlignment=Alignment.Center) {
          Row(Modifier.width(104.dp).height(40.dp).shadow(2.dp,RoundedCornerShape(20.dp)).background(Color.White,RoundedCornerShape(20.dp)).padding(horizontal=16.dp),verticalAlignment=Alignment.CenterVertically) {
            MusicAsset(icon,Modifier.size(16.dp));Spacer(Modifier.width(8.dp));MusicLabel(label,size=12,line=16)
          }
        }
      }
    }
  }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable internal fun AccountSheet(selected:Int,onDismiss:()->Unit,onChoose:(Int)->Unit) {
  var managing by remember { mutableStateOf(false) }
  var mode by remember{mutableStateOf("accounts")}
  var accountPlatform by remember{mutableIntStateOf(selected)}
  val accounts=LocalAccountDemo.current
  val connected=LocalConnectedOnline.current
  val state=rememberModalBottomSheetState(skipPartiallyExpanded=true)
  val close=rememberSheetDismissMotion(state,onDismiss)
  ModalBottomSheet(onDismissRequest=onDismiss,sheetState=state,containerColor=Color.White,shape=RoundedCornerShape(topStart=24.dp,topEnd=24.dp),
    dragHandle={Box(Modifier.fillMaxWidth().height(24.dp),contentAlignment=Alignment.Center){Box(Modifier.width(40.dp).height(4.dp).background(MusicVisual.divider,RoundedCornerShape(2.dp)))}}) {
    BackHandler(mode!="accounts"){mode="accounts"}
    fun depth(value:String)=when(value){"accounts"->0;"platforms","detail","refresh"->1;else->2}
    fun family(value:String)=when(value){"refresh"->"detail";"waiting","failed"->"login";else->value}
    AnimatedContent(targetState=mode,modifier=Modifier.fillMaxWidth(),contentAlignment=Alignment.BottomStart,
      transitionSpec={
        val direction=if(depth(targetState)<depth(initialState))-1 else 1
        val movement=if(family(targetState)==family(initialState)) {
          fadeIn(tween(180)) togetherWith fadeOut(tween(160))
        } else {
          (slideInHorizontally(tween(220)){it*direction}+fadeIn(tween(180))) togetherWith
            (slideOutHorizontally(tween(220)){-it*direction}+fadeOut(tween(160)))
        }
        movement.using(SizeTransform(clip=true){_,_->tween(220)})
      },label="account internal pages") { shownMode ->
    Box(Modifier.fillMaxWidth().pointerInput(shownMode==mode){
      if(shownMode!=mode)awaitPointerEventScope{while(true)awaitPointerEvent(PointerEventPass.Initial).changes.forEach{it.consume()}}
    }) {
    if(shownMode!="accounts")AccountContent(shownMode,accountPlatform,selected,{if(shownMode==mode)mode=it},{if(shownMode==mode)accountPlatform=it})
    else Column(Modifier.padding(horizontal=24.dp)) {
      Row(Modifier.fillMaxWidth().height(56.dp),verticalAlignment=Alignment.CenterVertically) {
        MusicLabel("账号管理",Modifier.weight(1f),size=20,line=28,weight=700)
        QuietTextButton({managing=!managing}) { MusicLabel(if(managing) "完成" else "管理",size=16,line=24) }
      }
      val names=listOf("网易云音乐","QQ 音乐","酷狗音乐")
      names.forEachIndexed { index,label ->
        Column(Modifier.fillMaxWidth()) {
          Row(Modifier.fillMaxWidth().height(60.dp).quietClick { if(managing){accountPlatform=index;mode="detail"} else {onChoose(index);close()} },verticalAlignment=Alignment.CenterVertically) {
            Box(Modifier.size(48.dp).background(MusicVisual.surface,RoundedCornerShape(12.dp)),contentAlignment=Alignment.Center) { if(accounts.loggedIn[index]&&accounts.avatars[index]!=null)MusicCover(listOf(R.drawable.ms_wy,R.drawable.ms_qq,R.drawable.ms_kg)[index],Modifier.size(48.dp),artwork=accounts.avatars[index]) else MusicLabel(if(accounts.connected)accounts.nickname(index).take(1).ifBlank{listOf("网","Q","K")[index]} else listOf("林","午","K")[index],size=16,line=24) }
            Spacer(Modifier.width(16.dp));Column(Modifier.weight(1f)) {
              Row(verticalAlignment=Alignment.CenterVertically) { MusicLabel(label,size=16,line=24);Spacer(Modifier.width(8.dp));Box(Modifier.size(6.dp).background(if(accounts.loggedIn[index]) Color(0xFF20884B) else MusicVisual.secondary,RoundedCornerShape(3.dp))) }
              MusicLabel(accounts.summary(index),color=MusicVisual.secondary)
            }
            Box(Modifier.size(48.dp),contentAlignment=Alignment.Center) { if(index==selected) MusicAsset(R.drawable.ms_ui_check,Modifier.size(18.dp)) }
          };MusicRule()
        }
      }
      Row(Modifier.fillMaxWidth().height(48.dp).quietClick {mode="platforms"},verticalAlignment=Alignment.CenterVertically) {
        MusicAsset(R.drawable.ms_ui_add,Modifier.size(20.dp));Spacer(Modifier.width(16.dp));MusicLabel("登录平台账号",Modifier.weight(1f),size=16,line=24);MusicAsset(R.drawable.ms_chevron_black,Modifier.size(20.dp))
      }
    }
  }
  }
  }
}

private data class Feature(val label:String,val icon:Int)
@Composable internal fun OnlinePlatformPage(platform:Int,onPlatform:(Int)->Unit,onBack:()->Unit,likes:Set<Int>,onPlay:(Int,List<Int>)->Unit,onLike:(Int)->Unit,onOpen:(OnlineRoute)->Unit,onFeature:(String)->Unit) {
  val connected=LocalConnectedOnline.current
  var picker by remember{mutableStateOf(false)}
  val accounts=LocalAccountDemo.current
  val logos=listOf(R.drawable.ms_wy,R.drawable.ms_qq,R.drawable.ms_kg)
  val scrolls=listOf(rememberScrollState(),rememberScrollState(),rememberScrollState())
  val recommendations=onlineFeatures(platform).filter{it.key in listOf("daily","recommended")}
  val dailyTracks=(connected?.daily(platform)?:onlineTrackIds).filter{it !in LocalOnlineCollections.current.get(platform).hidden.value}
  Column(Modifier.fillMaxSize()) {
    MusicPageBack("返回音乐首页",onBack)
    Column(Modifier.weight(1f).fillMaxWidth().verticalScroll(scrolls[platform])) {
      MusicPageHeading("ONLINE","YOUR MUSIC, CONNECTED.")
      Spacer(Modifier.height(12.dp))
      Column(Modifier.padding(horizontal=24.dp)) {
        val platformShape=RoundedCornerShape(12.dp)
        Column(Modifier.fillMaxWidth().border(MprDesign.ruleWidth,MprDesign.divider,platformShape).clip(platformShape)) {
          Row(Modifier.fillMaxWidth().heightIn(min=64.dp).background(MusicVisual.surface).clickable(role=Role.Button){picker=true}
            .padding(MprDesign.s12),verticalAlignment=Alignment.CenterVertically) {
            MusicCover(logos[platform],Modifier.size(36.dp),artwork=accounts.avatars[platform].takeIf{accounts.loggedIn[platform]})
            Spacer(Modifier.width(MprDesign.s12))
            Column(Modifier.weight(1f),verticalArrangement=Arrangement.spacedBy(MprDesign.s4)) {
              MusicLabel(platformNames[platform],size=16,line=24,weight=700,maxLines=2)
              MusicLabel(accounts.summary(platform),size=12,line=18,color=MusicVisual.secondary,maxLines=2)
            }
            MusicAsset(R.drawable.ms_down,Modifier.size(16.dp),tint=MusicVisual.secondary)
          }
          MusicRule()
          Row(Modifier.fillMaxWidth().heightIn(min=56.dp).padding(horizontal=MprDesign.s12),verticalAlignment=Alignment.CenterVertically) {
            Row(Modifier.weight(1f).heightIn(min=52.dp).clickable(role=Role.Button){onFeature("我的")},verticalAlignment=Alignment.CenterVertically) {
              MusicAsset(R.drawable.ms_my_profile,Modifier.size(20.dp));Spacer(Modifier.width(MprDesign.s12))
              MusicLabel("我的",Modifier.weight(1f),size=15,line=22,weight=700,maxLines=2)
              MusicAsset(R.drawable.ms_chevron_black,Modifier.size(16.dp),tint=MusicVisual.secondary)
            }
            if(platform==0){Spacer(Modifier.width(MprDesign.s8));val mode=LocalOnlineCollections.current.get(0).heartbeat
              HeartbeatModeButton(mode.value){if(connected!=null)connected.backend.heartbeat(platform,it) else mode.value=it}}
          }
        }
        Spacer(Modifier.height(8.dp))
        key(platform) {
          CompositionLocalProvider(LocalMusicEntranceSeen provides remember{mutableSetOf<String>()}) {
            recommendations.forEachIndexed { block,feature ->
              Column(Modifier.fillMaxWidth().musicEntrance(block)) {
                Spacer(Modifier.height(20.dp));MusicEyebrow("${(block+2).toString().padStart(2,'0')} / ${feature.word}")
                Row(Modifier.fillMaxWidth().heightIn(min=48.dp),verticalAlignment=Alignment.CenterVertically) {
                  MusicLabel(feature.label,Modifier.weight(1f),size=18,line=26,weight=700,maxLines=2)
                  QuietTextButton(onClick={onFeature(feature.label)}){MusicLabel("查看全部",size=12,line=18,color=MusicVisual.secondary)}
                }
                MusicRule();Spacer(Modifier.height(12.dp))
                val empty=if(feature.key=="recommended")connected?.recommendations(platform)?.isEmpty()==true else dailyTracks.isEmpty()
                if(empty)MediaEmptyState(MprGlyph.MUSIC,"暂无"+feature.label,"暂未取得内容，可以稍后再试。")
                else BoxWithConstraints(Modifier.fillMaxWidth()) {
                  val cardWidth=(maxWidth*.32f).coerceIn(84.dp,144.dp)
                  androidx.compose.foundation.lazy.LazyRow(Modifier.fillMaxWidth(),horizontalArrangement=Arrangement.spacedBy(16.dp),contentPadding=PaddingValues(end=8.dp)) {
                    if(feature.key=="recommended") {
                      val live=connected?.recommendations(platform)
                      items(live?.size?:playlistDemos.size,key={live?.get(it)?.id?:"playlist:$platform:$it"}) { index ->
                        val item=playlistDemos.getOrNull(index)
                        val actual=live?.get(index)
                        Column(Modifier.width(cardWidth).quietClick{onOpen(actual?.let{connected!!.route(it)}?:OnlineRoute(platform,"playlist",index))}) {
                          MusicAsset(if(actual!=null)R.drawable.ms_cover_empty else item!!.cover,Modifier.size(cardWidth).clip(RoundedCornerShape(8.dp)),artwork=actual?.artwork)
                          Spacer(Modifier.height(8.dp));MusicLabel(actual?.name?:item!!.name,size=13,line=18,maxLines=2)
                        }
                      }
                    } else {
                      items(dailyTracks.size,key={"daily:$platform:${dailyTracks[it]}"}) { index ->
                        val id=dailyTracks[index];val song=demo[id]
                        Column(Modifier.width(cardWidth).quietClick{onPlay(id,dailyTracks)}) {
                          MusicAsset(song.cover,Modifier.size(cardWidth).clip(RoundedCornerShape(8.dp)),artwork=song.artwork)
                          Spacer(Modifier.height(8.dp));MusicLabel(song.name,size=13,line=18,maxLines=2)
                          MusicLabel(song.artist,size=11,line=16,color=MusicVisual.secondary)
                        }
                      }
                    }
                  }
                }
                Spacer(Modifier.height(12.dp))
              }
            }
          }
        }
        Spacer(Modifier.height(12.dp))
      }
    }
  }
  if(picker)AccountSheet(platform,{picker=false},onPlatform)
}

@Composable private fun SectionTitle(number:String,title:String) {
  MusicEyebrow(number);Spacer(Modifier.height(8.dp));MusicLabel(title,size=18,line=28)
}
@Composable private fun FeatureRow(label:String,icon:Int,modifier:Modifier=Modifier,onClick:()->Unit) {
  Column(modifier) {
    Row(Modifier.fillMaxWidth().height(55.dp).quietClick(onClick),verticalAlignment=Alignment.CenterVertically) {
      MusicAsset(icon,Modifier.size(24.dp));Spacer(Modifier.width(16.dp));MusicLabel(label,Modifier.weight(1f),size=13,line=20)
      MusicAsset(R.drawable.ms_chevron_black,Modifier.size(20.dp))
    };MusicRule()
  }
}







