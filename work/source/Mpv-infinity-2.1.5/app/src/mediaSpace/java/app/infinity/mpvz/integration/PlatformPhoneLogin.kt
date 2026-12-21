package app.infinity.mpvz.integration

import androidx.compose.foundation.layout.*
import androidx.compose.foundation.*
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.ui.graphics.Color
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import app.infinity.mpvz.music.OnlineMusicRepository
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

@Composable
internal fun PlatformPhoneLogin(
  platform: String, repo: OnlineMusicRepository, onBack: () -> Unit,
  onWeb: () -> Unit, onSuccess: () -> Unit,
) {
  val kugou = platform == "kg"
  var regionsOpen by remember { mutableStateOf(false) }
  val regions = if (kugou) listOf("86" to "中国大陆") else listOf("86" to "中国大陆","852" to "中国香港","853" to "中国澳门","886" to "中国台湾","1" to "美国 / 加拿大","81" to "日本","82" to "韩国","65" to "新加坡","44" to "英国")
  val scope = rememberCoroutineScope()
  var phone by remember { mutableStateOf("") }
  var country by remember { mutableStateOf("86") }
  var code by remember(phone, country) { mutableStateOf("") }
  var busy by remember { mutableStateOf(false) }
  var feedback by remember(phone, country) { mutableStateOf("") }
  var offerWebLogin by remember(phone, country) { mutableStateOf(false) }
  var cooldown by remember { mutableIntStateOf(0) }
  LaunchedEffect(cooldown) {
    if (cooldown > 0) { delay(1000); cooldown-- }
  }
  val keyboard = androidx.compose.ui.platform.LocalSoftwareKeyboardController.current
  fun submit(sendCode: Boolean) {
    if (busy || offerWebLogin) return
    keyboard?.hide()
    busy = true
    feedback = ""
    scope.launch {
      try {
        if (sendCode) {
          if (kugou) repo.sendKugouCode(phone,country) else repo.sendPhoneCode(phone,country)
          code = ""
          cooldown = 60
          feedback = "验证码已发送"
        } else {
          if (kugou) repo.loginKugouPhone(phone,code,country) else repo.loginPhone(phone,code,country)
          code = ""
          onSuccess()
        }
      } catch (e: CancellationException) { throw e }
      catch (e: app.infinity.mpvz.music.WyPhoneFailure) {
        offerWebLogin = e.offerWebLogin
        if (offerWebLogin) code = ""
        feedback = e.hint
      }
      catch (_: Exception) {
        feedback = if (sendCode) "验证码发送失败，请检查号码或使用网页登录。" else "登录失败，请检查验证码或使用网页登录。"
      } finally { busy = false }
    }
  }
  val validPhone = if (kugou) phone.length == 11 else phone.length in 6..15 && country.isNotBlank()
  val canSubmit = !busy && validPhone && code.length in 4..8
  fun openWeb() {
    keyboard?.hide()
    code = ""
    onWeb()
  }
  Surface(Modifier.fillMaxSize(), color = Color.White) {
    Column(Modifier.fillMaxSize()
      .windowInsetsPadding(WindowInsets.safeDrawing.only(WindowInsetsSides.Horizontal + WindowInsetsSides.Bottom))
      .imePadding(), horizontalAlignment = Alignment.CenterHorizontally) {
      PlatformLoginHeader(platform, false, onBack, ::openWeb, switchEnabled = !busy, showSwitch = !offerWebLogin)
      BoxWithConstraints(Modifier.weight(1f).fillMaxWidth(), contentAlignment = Alignment.TopCenter) {
        val topSpace = (maxHeight * .10f).coerceIn(12.dp, 72.dp)
        val tight = maxWidth < 360.dp || androidx.compose.ui.platform.LocalDensity.current.fontScale > 1.2f
        val shape = RoundedCornerShape(12.dp)
        val colors = OutlinedTextFieldDefaults.colors(
          unfocusedBorderColor = Color(0xffdedede), focusedBorderColor = Color.Black,
          focusedTextColor = Color.Black, unfocusedTextColor = Color.Black,
          focusedLabelColor = Color.Black, unfocusedLabelColor = Color.DarkGray, cursorColor = Color.Black)
        val textButtons = ButtonDefaults.textButtonColors(contentColor = Color.Black)
        Column(Modifier.widthIn(max=480.dp).fillMaxWidth().verticalScroll(rememberScrollState())
          .padding(horizontal = if (tight) 20.dp else 28.dp).padding(top=topSpace,bottom=24.dp),
          verticalArrangement = Arrangement.spacedBy(14.dp)) {
          Text(loginPlatformName(platform),
            style = MaterialTheme.typography.headlineLarge, fontWeight = androidx.compose.ui.text.font.FontWeight.Bold,
            color = Color.Black)
          Text(if (offerWebLogin) "需要安全验证" else if (kugou) "使用中国大陆手机号（+86）登录" else "使用绑定该账号的手机号接收验证码",
            style = MaterialTheme.typography.bodyMedium, color = Color.DarkGray)
          if (!offerWebLogin) {
            if (!kugou) {
              Row(Modifier.fillMaxWidth().heightIn(min=48.dp).clickable(enabled=!busy){ regionsOpen=true },
                verticalAlignment=Alignment.CenterVertically) {
                Text("国家或地区", Modifier.weight(1f), color=Color.DarkGray)
                val region = regions.firstOrNull { it.first == country }?.second.orEmpty()
                Text("$region  +$country", color=Color.Black)
                Text("›", Modifier.padding(start=12.dp), color=Color.DarkGray)
              }
            }
            OutlinedTextField(phone, { phone=it.filter { c -> c in '0'..'9' }.take(15) },
              Modifier.fillMaxWidth(), enabled=!busy, shape=shape, colors=colors,
              label={Text("手机号")}, singleLine=true,
              keyboardOptions=KeyboardOptions(keyboardType=KeyboardType.Phone,imeAction=androidx.compose.ui.text.input.ImeAction.Next))
            val send: @Composable () -> Unit = {
              TextButton(onClick={submit(true)},enabled=!busy && validPhone && cooldown==0,colors=textButtons) {
                Text(if(cooldown>0) "${cooldown} 秒后重发" else "获取验证码")
              }
            }
            OutlinedTextField(code, { code=it.filter { c -> c in '0'..'9' }.take(8) },
              Modifier.fillMaxWidth(), enabled=!busy, shape=shape, colors=colors,
              label={Text("短信验证码")}, singleLine=true,
              keyboardOptions=KeyboardOptions(keyboardType=KeyboardType.NumberPassword,imeAction=androidx.compose.ui.text.input.ImeAction.Done),
              keyboardActions=androidx.compose.foundation.text.KeyboardActions(onDone={
                if(canSubmit) submit(false) else keyboard?.hide()
              }), trailingIcon=if(tight) null else send)
            if(tight) Box(Modifier.align(Alignment.End)) { send() }
          }
          if(feedback.isNotBlank()) Text(feedback,color=Color.DarkGray,style=MaterialTheme.typography.bodyMedium)
          LoginButton(when {
            offerWebLogin -> "前往网易云网页登录"
            busy -> "正在处理…"
            else -> "登录"
          }, Modifier.fillMaxWidth(), enabled=offerWebLogin || canSubmit) {
            if(offerWebLogin) openWeb() else submit(false)
          }
          if(offerWebLogin) {
            TextButton(onClick={offerWebLogin=false;feedback=""},modifier=Modifier.fillMaxWidth(),colors=textButtons) {
              Text("返回短信登录")
            }
          }
        }
      }
    }
  }
  if(regionsOpen) {
    var custom by remember { mutableStateOf("") }
    AlertDialog(onDismissRequest={regionsOpen=false},title={Text("国家或地区")},text={
      Column(Modifier.verticalScroll(rememberScrollState())) {
        regions.forEach { (dial,region) ->
          Row(Modifier.fillMaxWidth().heightIn(min=48.dp).clickable{country=dial;regionsOpen=false},
            verticalAlignment=Alignment.CenterVertically) {
            Text(region,Modifier.weight(1f))
            Text(if(country==dial) "✓  +$dial" else "+$dial")
          }
        }
        OutlinedTextField(custom,{custom=it.filter{ c -> c in '0'..'9' }.take(4)},
          label={Text("其他区号")},singleLine=true,keyboardOptions=KeyboardOptions(keyboardType=KeyboardType.Number))
      }
    },dismissButton={TextButton(onClick={regionsOpen=false}){Text("取消")}},
      confirmButton={TextButton(enabled=custom.isNotEmpty(),onClick={country=custom;regionsOpen=false}){Text("使用其他区号")}})
  }
}
