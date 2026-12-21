/* SPDX-License-Identifier: AGPL-3.0-or-later */
package app.infinity.mpvz.music

import android.annotation.SuppressLint
import android.graphics.Bitmap
import android.os.Message
import android.webkit.*
import androidx.compose.foundation.layout.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import androidx.lifecycle.viewmodel.compose.viewModel
import app.infinity.mpvz.presentation.Screen
import app.infinity.mpvz.ui.icons.Icon
import app.infinity.mpvz.ui.icons.Icons
import app.infinity.mpvz.ui.utils.LocalBackStack
import app.infinity.mpvz.ui.utils.popSafely
import kotlinx.coroutines.delay
import kotlinx.serialization.Serializable

@Serializable data class MusicAccountLoginScreen(val platform:String,val phoneEntry:Boolean=false):Screen{
  @SuppressLint("SetJavaScriptEnabled")
  @OptIn(ExperimentalMaterial3Api::class)
  @Composable override fun Content(){
    val stack=LocalBackStack.current;val vm:OnlineMusicViewModel=viewModel(key="music-login-$platform")
    val busy by vm.working.collectAsState();val message by vm.message.collectAsState()
    var phoneMode by remember{mutableStateOf(phoneEntry)};var desktop by remember{mutableStateOf(true)}
    var phone by remember{mutableStateOf("")};var code by remember{mutableStateOf("")};var country by remember{mutableStateOf("86")};var cooldown by remember{mutableIntStateOf(0)}
    var web by remember{mutableStateOf<WebView?>(null)};var popup by remember{mutableStateOf<WebView?>(null)};var pageLoading by remember{mutableStateOf(false)}
    val url=when(platform){"wy"->"https://music.163.com/";"tx"->"https://y.qq.com/";else->"https://www.kugou.com/"}
    val desktopAgent="Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/131.0.0.0 Safari/537.36"
    LaunchedEffect(message){if(message?.startsWith("已") == true)stack.popSafely()}
    LaunchedEffect(cooldown){if(cooldown>0){delay(1000);cooldown--}}
    DisposableEffect(Unit){onDispose{phone="";code="";popup?.destroy();popup=null}}
    fun allowed(uri:android.net.Uri):Boolean{
      val domains=when(platform){"wy"->listOf("163.com","126.com");"tx"->listOf("qq.com","weixin.qq.com");else->listOf("kugou.com")}
      return uri.scheme=="https"&&domains.any{uri.host==it||uri.host.orEmpty().endsWith(".$it")}
    }
    fun configure(view:WebView){
      view.settings.apply{javaScriptEnabled=true;domStorageEnabled=true;allowFileAccess=false;allowContentAccess=false;useWideViewPort=true;loadWithOverviewMode=true;setSupportMultipleWindows(true);javaScriptCanOpenWindowsAutomatically=true;mixedContentMode=WebSettings.MIXED_CONTENT_NEVER_ALLOW;userAgentString=if(desktop)desktopAgent else WebSettings.getDefaultUserAgent(view.context)}
      CookieManager.getInstance().apply{setAcceptCookie(true);setAcceptThirdPartyCookies(view,true)}
      view.webViewClient=object:WebViewClient(){
        override fun shouldOverrideUrlLoading(v:WebView?,r:WebResourceRequest?):Boolean{
          val uri=r?.url?:return true
          if(uri.toString()=="about:blank")return false
          if(allowed(uri))return false
          if(r.isForMainFrame)vm.message.value="平台要求打开其他应用，可返回后选择其他登录方式"
          return true
        }
        override fun onPageStarted(v:WebView?,url:String?,favicon:Bitmap?){pageLoading=true}
        override fun onPageFinished(v:WebView?,url:String?){pageLoading=false}
        override fun onReceivedError(v:WebView?,r:WebResourceRequest?,error:WebResourceError?){if(r?.isForMainFrame==true){pageLoading=false;vm.message.value="登录网页加载失败，可刷新或切换电脑版／手机版"}}
      }
      view.webChromeClient=object:WebChromeClient(){
        override fun onCreateWindow(v:WebView?,dialog:Boolean,gesture:Boolean,result:Message?):Boolean{
          val child=WebView(view.context);configure(child);popup?.destroy();popup=child
          (result?.obj as? WebView.WebViewTransport)?.webView=child;result?.sendToTarget();return result!=null
        }
        override fun onCloseWindow(window:WebView?){if(popup===window){popup?.destroy();popup=null}}
      }
    }
    var resetting by remember { mutableStateOf(false) }
    @Composable fun ResetAction() {
      WebLoginReset(platform,!busy && !resetting,before={
        resetting=true
        web?.stopLoading()
        popup?.stopLoading()
      },finished={success->
        resetting=false
        popup?.destroy()
        popup=null
        vm.message.value=if(success) null else "网页登录未完全重置，请在平台网页退出账号后重试"
        web?.loadUrl(url)
      })
    }
    fun finishWebLogin(){vm.perform{
      val cookie=CookieManager.getInstance().getCookie(webLoginEndpoint(platform)).orEmpty()
      vm.repo.verifyWebLogin(platform,cookie)
      CookieManager.getInstance().flush();"已核验并保存登录信息"
    }}
    Scaffold(topBar={TopAppBar(title={Text("${musicPlatforms[platform]} 登录")},navigationIcon={IconButton(onClick={stack.popSafely()}){Icon(Icons.RoundedFilled.ArrowBack,"返回")}},actions={if(!(phoneMode&&platform in listOf("wy","kg")))TextButton(enabled=!busy && !resetting,onClick=::finishWebLogin){Text("完成登录")}})}){padding->
      Column(Modifier.fillMaxSize().padding(padding)){
        Row(Modifier.fillMaxWidth().padding(horizontal=16.dp),horizontalArrangement=Arrangement.spacedBy(8.dp)){
          FilterChip(selected=phoneMode,onClick={phoneMode=true;vm.message.value=null},label={Text("手机号登录")})
          FilterChip(selected=!phoneMode,onClick={phoneMode=false;vm.message.value=null},label={Text("网页登录")})
        }
        if(busy||pageLoading&&!(phoneMode&&platform in listOf("wy","kg")))LinearProgressIndicator(Modifier.fillMaxWidth())
        message?.let{Text(it,Modifier.padding(12.dp),color=MaterialTheme.colorScheme.error,style=MaterialTheme.typography.bodySmall)}
        if(!message.isNullOrBlank() && popup==null && !(phoneMode && platform in listOf("wy","kg"))) ResetAction()
        if(phoneMode&&platform in listOf("wy","kg")){
          Column(Modifier.padding(20.dp),verticalArrangement=Arrangement.spacedBy(12.dp)){
            Text("使用${musicPlatforms[platform]}手机号和短信验证码登录。",style=MaterialTheme.typography.bodyMedium)
            OutlinedTextField(country,{country=it.filter(Char::isDigit).take(4)},label={Text("国家区号")},prefix={Text("+")},singleLine=true,keyboardOptions=KeyboardOptions(keyboardType=KeyboardType.Number),enabled=!busy)
            OutlinedTextField(phone,{phone=it.filter(Char::isDigit).take(15)},label={Text("手机号")},singleLine=true,keyboardOptions=KeyboardOptions(keyboardType=KeyboardType.Phone),enabled=!busy,modifier=Modifier.fillMaxWidth())
            Row(verticalAlignment=androidx.compose.ui.Alignment.CenterVertically,horizontalArrangement=Arrangement.spacedBy(8.dp)){
              OutlinedTextField(code,{code=it.filter(Char::isDigit).take(8)},label={Text("短信验证码")},singleLine=true,keyboardOptions=KeyboardOptions(keyboardType=KeyboardType.NumberPassword),enabled=!busy,modifier=Modifier.weight(1f))
              TextButton(enabled=!busy&&cooldown==0&&phone.length>=6,onClick={vm.perform{if(platform=="kg")vm.repo.sendKugouCode(phone,country)else vm.repo.sendPhoneCode(phone,country);cooldown=60;"验证码已发送"}}){Text(if(cooldown>0)"${cooldown}秒后重发"else "获取验证码")}
            }
            Button(enabled=!busy&&phone.length>=6&&code.length>=4,onClick={val p=phone;val c=code;val area=country;vm.perform{if(platform=="kg")vm.repo.loginKugouPhone(p,c,area)else vm.repo.loginPhone(p,c,area)}},modifier=Modifier.fillMaxWidth()){Text("登录")}
            Text(if(platform=="kg")"酷狗网页凭据与客户端可能不通用。若平台要求安全验证，请先在官方客户端完成验证，再重试。"else "若平台要求滑块或其他验证，可切换“网页登录”完成。",style=MaterialTheme.typography.bodySmall,color=MaterialTheme.colorScheme.onSurfaceVariant)
          }
        }else{
          Text(if(phoneMode)"在官方登录窗口选择“手机号／验证码”。完成后点击右上角保存登录状态。"else "在官方网页完成登录后点击右上角。可切换电脑版显示登录入口。",Modifier.padding(horizontal=16.dp,vertical=8.dp),style=MaterialTheme.typography.bodySmall)
          Row(Modifier.padding(horizontal=12.dp),horizontalArrangement=Arrangement.spacedBy(8.dp)){
            FilterChip(selected=desktop,onClick={desktop=true;web?.apply{settings.userAgentString=desktopAgent;loadUrl(url)}},label={Text("电脑版")})
            FilterChip(selected=!desktop,onClick={desktop=false;web?.apply{settings.userAgentString=WebSettings.getDefaultUserAgent(context);loadUrl(url)}},label={Text("手机版")})
            TextButton(onClick={web?.reload()}){Text("刷新网页")}
          }
          AndroidView(modifier=Modifier.weight(1f).fillMaxWidth(),factory={ctx->WebView(ctx).apply{web=this;configure(this);loadUrl(url)}},onRelease={it.stopLoading();it.destroy();if(web===it)web=null})
        }
      }
    }
    popup?.let{child->Dialog(onDismissRequest={child.destroy();popup=null},properties=DialogProperties(usePlatformDefaultWidth=false)){
      Surface(Modifier.fillMaxSize()){
        Column(Modifier.fillMaxSize().statusBarsPadding().navigationBarsPadding()){
          Row(Modifier.fillMaxWidth(),horizontalArrangement=Arrangement.End){TextButton(onClick={child.destroy();popup=null}){Text("关闭登录窗口")};TextButton(enabled=!busy && !resetting,onClick=::finishWebLogin){Text("完成登录")}}
          message?.let{Text(it,Modifier.padding(12.dp),color=MaterialTheme.colorScheme.error)}
          if(!message.isNullOrBlank()) ResetAction()
          AndroidView(factory={child},modifier=Modifier.weight(1f).fillMaxWidth())
        }
      }
    }}
  }
}
