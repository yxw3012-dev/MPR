package app.infinity.mpvz.integration

import android.annotation.SuppressLint
import android.app.Activity
import androidx.core.widget.doAfterTextChanged
import android.os.Bundle
import android.os.Message
import android.graphics.Bitmap
import android.view.View
import android.view.ViewGroup
import android.webkit.*
import android.widget.*
import androidx.appcompat.app.AppCompatActivity
import androidx.activity.compose.setContent
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.ui.platform.ComposeView
import androidx.compose.foundation.layout.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import androidx.lifecycle.lifecycleScope
import app.infinity.mpvz.music.OnlineMusic
import app.infinity.mpvz.music.WebLoginFailure
import app.infinity.mpvz.music.WebLoginReset
import app.infinity.mpvz.music.webLoginEndpoint
import kotlinx.coroutines.*

/** Platform authorization window only; the app's account sheet stays the original frontend. */
class PlatformWebLoginActivity:AppCompatActivity() {
  private lateinit var web:WebView
  private var popup:WebView?=null
  private val webLogin=registerForActivityResult(ActivityResultContracts.StartActivityForResult()) { result ->
    if(result.resultCode==Activity.RESULT_OK){setResult(Activity.RESULT_OK);finish()}
  }
  @SuppressLint("SetJavaScriptEnabled")
  override fun onCreate(savedInstanceState:Bundle?){
    super.onCreate(savedInstanceState)
    androidx.core.view.WindowCompat.setDecorFitsSystemWindows(window,false)
    if(android.os.Build.VERSION.SDK_INT >= 28) {
      window.attributes=window.attributes.apply {
        layoutInDisplayCutoutMode=android.view.WindowManager.LayoutParams.LAYOUT_IN_DISPLAY_CUTOUT_MODE_SHORT_EDGES
      }
    }
    androidx.core.view.WindowCompat.getInsetsController(window,window.decorView)
      .apply {
        isAppearanceLightStatusBars=true
        show(androidx.core.view.WindowInsetsCompat.Type.statusBars())
      }
    val index=intent.getIntExtra("platform",-1)
    if(index !in 0..2){finish();return}
    val platform=ConnectedOnlineRepository.platforms[index]
    if (platform != "tx" && !intent.getBooleanExtra("web",false)) {
      setContent {
        app.infinity.mpvz.ui.theme.MprSettingsTheme {
          PlatformPhoneLogin(platform, OnlineMusic.get(applicationContext),
            onBack = { finish() },
            onWeb = { webLogin.launch(android.content.Intent(this,PlatformWebLoginActivity::class.java).putExtra("platform",index).putExtra("web",true)) },
            onSuccess = { setResult(Activity.RESULT_OK); finish() })
        }
      }
    } else openWeb(platform)
  }

  @SuppressLint("SetJavaScriptEnabled")
  private fun openWeb(platform:String) {
    val hosts=when(platform){"wy"->listOf("music.163.com","163.com","126.com");"tx"->listOf("y.qq.com","qq.com","weixin.qq.com");else->listOf("www.kugou.com","kugou.com")}
    val start=when(platform){"wy"->"https://music.163.com/";"tx"->"https://y.qq.com/";else->"https://www.kugou.com/"}
    val content=LinearLayout(this).apply{orientation=LinearLayout.VERTICAL;setBackgroundColor(android.graphics.Color.WHITE)}
    androidx.core.view.ViewCompat.setOnApplyWindowInsetsListener(content){ view,insets ->
      val safe=insets.getInsets(androidx.core.view.WindowInsetsCompat.Type.systemBars() or
        androidx.core.view.WindowInsetsCompat.Type.displayCutout() or androidx.core.view.WindowInsetsCompat.Type.ime())
      view.setPadding(safe.left,0,safe.right,safe.bottom)
      insets
    }
    val header=ComposeView(this).apply{setContent{
      PlatformLoginHeader(platform,true,{finish()},{
        if(intent.getBooleanExtra("directWeb",false)){
          intent.putExtra("web",false)
          intent.removeExtra("directWeb")
          recreate()
        } else finish()
      })
    }}
    val status=TextView(this).apply {
      val dp=resources.displayMetrics.density
      setPadding((20*dp).toInt(),(6*dp).toInt(),(20*dp).toInt(),(6*dp).toInt())
      setTextColor(android.graphics.Color.DKGRAY)
      visibility=View.GONE
      doAfterTextChanged { visibility=if(it.isNullOrBlank()) View.GONE else View.VISIBLE }
    }
    val retry=Button(this).apply{text="重试";visibility=android.view.View.GONE;setOnClickListener{(popup?:web).reload()}}
    val frame=FrameLayout(this)
    content.addView(header);content.addView(status);content.addView(retry)
    content.addView(frame,LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT,0,1f))
    fun allowed(value:String):Boolean{val uri=android.net.Uri.parse(value);return uri.scheme=="https"&&hosts.any{uri.host==it||uri.host.orEmpty().endsWith(".$it")}}
    fun configure(view:WebView){
      view.settings.apply{javaScriptEnabled=true;domStorageEnabled=true;allowFileAccess=false;allowContentAccess=false;mixedContentMode=WebSettings.MIXED_CONTENT_NEVER_ALLOW;useWideViewPort=true;loadWithOverviewMode=true;setSupportMultipleWindows(true)
        setSupportZoom(true);builtInZoomControls=true;displayZoomControls=false;userAgentString=desktopAgent}
      CookieManager.getInstance().apply{setAcceptCookie(true);setAcceptThirdPartyCookies(view,true)}
      view.webViewClient=object:WebViewClient(){
        override fun shouldOverrideUrlLoading(v:WebView?,request:WebResourceRequest?):Boolean {
          val url=request?.url?.toString()?:return true
          val target=request.url
          if(request.isForMainFrame && (target.host.orEmpty().startsWith("m.") || target.host=="m3ws.kugou.com" || target.path.orEmpty().startsWith("/m/"))){
            status.text="平台跳转到了移动版，请重试电脑版页面";retry.visibility=android.view.View.VISIBLE;return true
          }
          if(url=="about:blank"||allowed(url))return false
          if(request.isForMainFrame)status.text="平台要求打开其他应用，请选择网页内提供的登录方式"
          return true
        }
        override fun onPageStarted(v:WebView?,url:String?,favicon:Bitmap?){retry.visibility=android.view.View.GONE;status.text="正在打开平台登录…"}
        override fun onPageFinished(v:WebView?,url:String?){if(retry.visibility!=android.view.View.VISIBLE)status.text=""}
        override fun onReceivedError(v:WebView?,request:WebResourceRequest?,error:WebResourceError?){if(request?.isForMainFrame==true){status.text="登录页面加载失败";retry.visibility=android.view.View.VISIBLE}}
        override fun onReceivedHttpError(v:WebView?,request:WebResourceRequest?,response:WebResourceResponse?){if(request?.isForMainFrame==true){status.text="平台网页暂时不可用";retry.visibility=android.view.View.VISIBLE}}
      }
      view.webChromeClient=object:WebChromeClient(){
        override fun onCreateWindow(v:WebView?,dialog:Boolean,gesture:Boolean,result:Message?):Boolean{
          if(result?.obj !is WebView.WebViewTransport)return false
          val child=WebView(this@PlatformWebLoginActivity);configure(child);popup?.let{frame.removeView(it);it.destroy()};popup=child
          frame.addView(child);web.visibility=android.view.View.GONE
          (result.obj as WebView.WebViewTransport).webView=child;result.sendToTarget();return true
        }
        override fun onCloseWindow(window:WebView?){window?.let{frame.removeView(it);it.destroy()};popup=null;web.visibility=android.view.View.VISIBLE}
      }
    }
    web=WebView(this);configure(web);frame.addView(web)
    var verifying by mutableStateOf(false)
    var resetting by mutableStateOf(false)
    var loginError by mutableStateOf("")
    fun complete(){if(verifying || resetting)return;verifying=true;loginError="";lifecycleScope.launch{
      try {
        val cookie=CookieManager.getInstance().getCookie(webLoginEndpoint(platform)).orEmpty()
        OnlineMusic.get(applicationContext).verifyWebLogin(platform,cookie)
        CookieManager.getInstance().flush();setResult(Activity.RESULT_OK);finish()
      }catch(e:CancellationException){throw e}catch(e:WebLoginFailure){loginError=e.message.orEmpty()}catch(_:Exception){loginError="无法读取网页登录状态，请重新打开登录页面"}finally{verifying=false}
    }}
    content.addView(ComposeView(this).apply{setContent{
      Column(Modifier.fillMaxWidth().padding(horizontal=20.dp,vertical=10.dp),
        horizontalAlignment=androidx.compose.ui.Alignment.CenterHorizontally) {
        if(loginError.isNotBlank()) androidx.compose.material3.Text(loginError,Modifier.padding(bottom=8.dp),
          color=androidx.compose.material3.MaterialTheme.colorScheme.error)
        if(loginError.isNotBlank()) WebLoginReset(platform,!verifying && !resetting,before={
          resetting=true
          popup?.let { frame.removeView(it);it.stopLoading();it.destroy() }
          popup=null
          web.visibility=View.VISIBLE
          web.stopLoading()
        },finished={success->
          resetting=false
          loginError=if(success) "" else "网页登录未完全重置，请在平台网页退出账号后重试"
          web.loadUrl(start)
        })
        LoginButton(if(resetting) "正在重置…" else if(verifying) "正在核验账号…" else "完成登录",
          Modifier.widthIn(max=480.dp).fillMaxWidth(),!verifying && !resetting,::complete)
      }
    }})
    setContentView(content);web.loadUrl(start)
  }
  override fun onDestroy(){popup?.destroy();if(::web.isInitialized)web.destroy();super.onDestroy()}
  private val desktopAgent="Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 Chrome/131.0.0.0 Safari/537.36"
}
