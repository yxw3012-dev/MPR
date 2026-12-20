package com.mediaspace.prototype

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.tween
import androidx.compose.animation.core.LinearEasing
import androidx.compose.ui.graphics.graphicsLayer

internal class AccountDemoState(val connected:Boolean=false) {
  val loggedIn=mutableStateListOf(!connected,!connected,false)
  val names=mutableStateListOf(if(connected)"" else "林间",if(connected)"" else "午后","")
  val avatars=mutableStateListOf<String?>(null,null,null)
  val verified=mutableStateListOf(!connected,!connected,false)
  var requestLogin:((Int,Boolean,(Boolean)->Unit)->Unit)?=null
  var refresh:(suspend (Int)->Unit)?=null
  var logout:(suspend (Int)->Unit)?=null
  var loginOutcome by mutableIntStateOf(0)
  fun nickname(index:Int)=names[index]
  fun summary(index:Int)=if(loggedIn[index])"${nickname(index)} · ${if(!connected||verified[index])"资料有效" else "有效性待确认"}" else "未登录"
}
internal val LocalAccountDemo=staticCompositionLocalOf<AccountDemoState>{error("Missing account UI state")}

@Composable internal fun AccountContent(mode:String,platform:Int,selected:Int,onMode:(String)->Unit,onPlatform:(Int)->Unit) {
  val accounts=LocalAccountDemo.current
  val refreshRotation=remember{Animatable(0f)}
  val refreshScope=rememberCoroutineScope()
  var refreshing by remember{mutableStateOf(false)}
  val title=when(mode){"platforms"->"登录平台账号";"detail","refresh"->"账号详情";"logout"->"退出登录";"replace"->"更换账号";else->"登录${platformNames[platform].replace(" ","")}"}
  LaunchedEffect(mode){if(mode=="waiting"&&!accounts.connected){delay(900);onMode("failed")};if(mode=="refresh"&&!accounts.connected){delay(500);onMode("detail")}}
  LaunchedEffect(mode,accounts.loginOutcome){if(accounts.connected&&mode=="waiting"&&accounts.loginOutcome!=0)onMode(if(accounts.loginOutcome>0)"accounts" else "failed")}
  Column(Modifier.fillMaxWidth().heightIn(max=560.dp).padding(horizontal=24.dp)) {
    Row(Modifier.fillMaxWidth().height(56.dp),verticalAlignment=Alignment.CenterVertically){MusicAction(R.drawable.ms_back,"返回账号管理",visual=20.dp){onMode(if(mode=="login"||mode=="failed"||mode=="waiting")"platforms" else "accounts")};MusicLabel(title,size=20,line=28,weight=500)}
    Column(Modifier.weight(1f).fillMaxWidth().verticalScroll(rememberScrollState()),verticalArrangement=Arrangement.spacedBy(8.dp)) {
      when(mode) {
        "platforms"->platformNames.take(3).forEachIndexed{index,name->AccountAction(name,if(accounts.loggedIn[index])"已有账号：${accounts.nickname(index)}" else "未登录",height=56){onPlatform(index);onMode("login")}}
        "detail","refresh"->{
          Row(verticalAlignment=Alignment.CenterVertically,horizontalArrangement=Arrangement.spacedBy(16.dp)){
            Box(Modifier.size(48.dp).background(MusicVisual.surface,RoundedCornerShape(12.dp)),contentAlignment=Alignment.Center){MusicLabel(if(accounts.connected)accounts.nickname(platform).take(1).ifBlank{listOf("网","Q","K")[platform]} else listOf("林","午","K")[platform],size=16,line=24)}
            MusicLabel(platformNames[platform],size=20,line=28,weight=500)
          }
          Column(verticalArrangement=Arrangement.spacedBy(4.dp)){MusicLabel("昵称",color=MusicVisual.secondary);MusicLabel(if(accounts.loggedIn[platform])accounts.nickname(platform) else "未登录",size=16,line=24)}
          Column(verticalArrangement=Arrangement.spacedBy(4.dp)) {
            Row(verticalAlignment=Alignment.CenterVertically) {
              MusicLabel("账号状态",color=MusicVisual.secondary)
              // The 32dp slot keeps the compact row; the actual button has 48dp touch bounds.
              Box(Modifier.size(32.dp),contentAlignment=Alignment.Center) {
                MusicAction(R.drawable.ms_account_refresh,"刷新账号状态",Modifier.requiredSize(48.dp).graphicsLayer{rotationZ=refreshRotation.value},visual=14.dp) {
                  if(!refreshing)refreshScope.launch{refreshing=true;try{kotlinx.coroutines.coroutineScope{val request=launch{accounts.refresh?.invoke(platform)};refreshRotation.animateTo(refreshRotation.value+360f,tween(600,easing=LinearEasing));request.join()}}finally{refreshing=false}}
                }
              }
            }
            MusicLabel(if(mode=="refresh"||refreshing)"正在刷新" else if(accounts.loggedIn[platform])"${if(!accounts.connected||accounts.verified[platform])"资料有效" else "有效性待确认"}${if(platform==selected)" · 当前平台" else ""}" else "未登录",size=16,line=24)
          }
          MusicLabel("账号资料有效不代表每首歌都有播放权限。详情不展示登录凭证。",color=MusicVisual.secondary,maxLines=3)

          AccountAction(if(accounts.loggedIn[platform])"更换账号" else "登录账号",height=44){onMode(if(accounts.loggedIn[platform])"replace" else "login")}
          if(accounts.loggedIn[platform])AccountAction("退出登录",height=44,danger=true){onMode("logout")}
        }
        "logout","replace"->{MusicLabel(platformNames[platform],size=20,line=28,weight=500);MusicLabel(if(mode=="logout")"确认退出当前账号？" else "确认更换当前平台账号？",size=16,line=24,maxLines=3)}
        else->{
          Row(Modifier.fillMaxWidth().padding(vertical=12.dp),verticalAlignment=Alignment.CenterVertically,horizontalArrangement=Arrangement.spacedBy(16.dp)){
            MusicCover(listOf(R.drawable.ms_wy,R.drawable.ms_qq,R.drawable.ms_kg)[platform],Modifier.size(48.dp))
            Column {
              MusicLabel(platformNames[platform],size=20,line=28,weight=500)
              MusicLabel(accounts.summary(platform),color=MusicVisual.secondary)
            }
          }
          MusicRule()
          MusicLabel(when(mode){
            "waiting"->"正在等待平台授权结果…"
            "failed"->"未能完成授权，可以重新登录。"
            else->if(platform==1)"使用 QQ 音乐官方网页完成账号验证。" else "可选择短信验证码或平台网页登录。"
          },Modifier.padding(vertical=12.dp),color=if(mode=="failed")Color(0xFFD92D20) else MusicVisual.secondary,maxLines=3)
          if(mode!="waiting") {
            fun openLogin(web:Boolean) {
              accounts.loginOutcome=0
              onMode("waiting")
              accounts.requestLogin?.invoke(platform,web){accounts.loginOutcome=if(it)1 else -1}
            }
            Row(Modifier.fillMaxWidth(),horizontalArrangement=Arrangement.spacedBy(12.dp)){
              AccountButton("手机号登录",Modifier.weight(1f),true){openLogin(false)}
              AccountButton("网页登录",Modifier.weight(1f),true){openLogin(true)}
            }
          }
        }
      }
    }
    Row(Modifier.fillMaxWidth().height(64.dp),verticalAlignment=Alignment.CenterVertically,horizontalArrangement=Arrangement.spacedBy(8.dp)){
      AccountButton(if(mode=="detail"||mode=="refresh")"返回账号管理" else "取消",Modifier.weight(1f)){onMode("accounts")}
      if(mode=="logout"||mode=="replace")AccountButton("确认",Modifier.weight(1f),true){if(mode=="logout"){if(accounts.connected)refreshScope.launch{accounts.logout?.invoke(platform);onMode("accounts")} else{accounts.loggedIn[platform]=false;onMode("accounts")}}else onMode("login")}
    }
  }
}
@Composable private fun AccountAction(title:String,caption:String?=null,icon:Int?=null,height:Int=72,danger:Boolean=false,onClick:()->Unit) {
  Row(Modifier.fillMaxWidth().height(height.dp).quietClick(onClick),verticalAlignment=Alignment.CenterVertically,horizontalArrangement=Arrangement.spacedBy(16.dp)){
    if(icon!=null)MusicAsset(icon,Modifier.size(20.dp))
    Column(Modifier.weight(1f)){MusicLabel(title,size=16,line=24,color=if(danger)Color(0xFFD92D20) else MusicVisual.ink);if(caption!=null)MusicLabel(caption,color=MusicVisual.secondary)}
    MusicAsset(R.drawable.ms_chevron_black,Modifier.size(20.dp))
  }
}
@Composable private fun AccountButton(text:String,modifier:Modifier,primary:Boolean=false,onClick:()->Unit){SheetActionButton(text,modifier,primary,onClick=onClick)}



