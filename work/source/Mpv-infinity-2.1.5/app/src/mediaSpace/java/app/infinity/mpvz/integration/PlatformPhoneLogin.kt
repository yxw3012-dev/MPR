package app.infinity.mpvz.integration

import androidx.compose.foundation.layout.*
import androidx.compose.foundation.*
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.res.painterResource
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
  val qq = platform == "tx"
  var regionsOpen by remember { mutableStateOf(false) }
  val regions = if (kugou) listOf("86" to "中国大陆") else listOf("86" to "中国大陆","852" to "中国香港","853" to "中国澳门","886" to "中国台湾","1" to "美国 / 加拿大","81" to "日本","82" to "韩国","65" to "新加坡","44" to "英国")
  val scope = rememberCoroutineScope()
  var phone by remember { mutableStateOf("") }
  var country by remember { mutableStateOf("86") }
  var code by remember { mutableStateOf("") }
  var busy by remember { mutableStateOf(false) }
  var feedback by remember(phone, country) { mutableStateOf("") }
  var offerWebLogin by remember(phone, country) { mutableStateOf(false) }
  var cooldown by remember { mutableIntStateOf(0) }
  LaunchedEffect(cooldown) {
    if (cooldown > 0) { delay(1000); cooldown-- }
  }
  fun submit(sendCode: Boolean) {
    if (busy || offerWebLogin) return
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
  Surface(Modifier.fillMaxSize(),color=Color.White) {
    Box(Modifier.fillMaxSize().clipToBounds().windowInsetsPadding(WindowInsets.safeDrawing.only(WindowInsetsSides.Top))) {
    PlatformLoginDisc(platform,Modifier.align(Alignment.TopEnd))
    Column(Modifier.fillMaxSize().windowInsetsPadding(WindowInsets.safeDrawing.only(WindowInsetsSides.Horizontal + WindowInsetsSides.Bottom)).imePadding(),
      verticalArrangement = Arrangement.spacedBy(12.dp)) {
      com.mediaspace.prototype.MusicPageBack(onClick=onBack)
      Box(Modifier.weight(1f).fillMaxWidth().padding(bottom=48.dp),contentAlignment=Alignment.Center) {
      Column(Modifier.fillMaxWidth().verticalScroll(rememberScrollState()).padding(horizontal=32.dp,vertical=12.dp),verticalArrangement=Arrangement.spacedBy(16.dp)){
      PlatformLoginHeading(platform,false)
      Spacer(Modifier.height(8.dp))
      val shape=RoundedCornerShape(12.dp)
      val field=Modifier.fillMaxWidth().shadow(1.dp,shape).background(Color.White,shape)
      val colors=OutlinedTextFieldDefaults.colors(unfocusedBorderColor=Color(0xffdedede),focusedBorderColor=Color.Black)
      Box {
        Row(field.heightIn(min=56.dp).border(1.dp,Color(0xffdedede),shape).clickable(enabled=!busy){regionsOpen=true}.padding(horizontal=16.dp),verticalAlignment=Alignment.CenterVertically){
          Text("+$country",color=Color.Black)
          VerticalDivider(Modifier.padding(start=12.dp).height(18.dp))
          Text(regions.firstOrNull{it.first==country}?.second ?: "其他地区",Modifier.weight(1f).padding(start=12.dp),color=Color.DarkGray)
          Text("›",color=Color.DarkGray)
        }
        Text("国家或地区区号",Modifier.padding(start=12.dp).offset(y=(-9).dp).background(Color.White).padding(horizontal=4.dp),
          style=MaterialTheme.typography.labelMedium,color=Color.Black)
        if(regionsOpen){
          var custom by remember { mutableStateOf("") }
          AlertDialog(onDismissRequest={regionsOpen=false},title={Text("国家或地区")},text={
            Column(Modifier.verticalScroll(rememberScrollState())) {
              regions.forEach{(dial,region)-> Text("$region  +$dial",Modifier.fillMaxWidth().clickable{country=dial;regionsOpen=false}.padding(12.dp)) }
              if(!kugou) OutlinedTextField(custom,{custom=it.filter(Char::isDigit).take(4)},label={Text("其他区号")},singleLine=true,keyboardOptions=KeyboardOptions(keyboardType=KeyboardType.Number))
            }
          },confirmButton={TextButton(onClick={if(custom.isNotEmpty())country=custom;regionsOpen=false}){Text("完成")}})
        }
      }
      OutlinedTextField(phone,{feedback="";phone=it.filter(Char::isDigit).take(15)},field,enabled=!busy && !qq,shape=shape,colors=colors,
        leadingIcon={Box(Modifier.size(13.dp,20.dp).border(1.5.dp,Color.DarkGray,RoundedCornerShape(3.dp)),contentAlignment=Alignment.BottomCenter){Spacer(Modifier.padding(bottom=3.dp).size(4.dp,1.dp).background(Color.DarkGray))}},
        placeholder={Text("手机号")},singleLine=true,keyboardOptions=KeyboardOptions(keyboardType=KeyboardType.Phone))
      val validPhone=country.isNotBlank() && if(kugou) phone.length==11 else phone.length>=6
      OutlinedTextField(code,{code=it.filter(Char::isDigit).take(8)},field,enabled=!busy && !qq && !offerWebLogin,shape=shape,colors=colors,
        leadingIcon={Image(painterResource(com.mediaspace.prototype.R.drawable.ms_shield),null,Modifier.size(20.dp))},
        placeholder={Text("短信验证码")},singleLine=true,keyboardOptions=KeyboardOptions(keyboardType=KeyboardType.NumberPassword),
        trailingIcon={Row(Modifier.padding(end=8.dp),verticalAlignment=Alignment.CenterVertically){
          VerticalDivider(Modifier.height(20.dp))
          TextButton(onClick={submit(true)},enabled=!busy && validPhone && cooldown==0 && !qq && !offerWebLogin) {
            Text(if(cooldown>0) "${cooldown} 秒后重发" else "获取验证码",
              Modifier.border(1.dp,Color.LightGray,RoundedCornerShape(20.dp)).padding(horizontal=8.dp,vertical=3.dp),
              style=MaterialTheme.typography.labelMedium)
          }
        }})
      if(feedback.isNotBlank()) Text(feedback)
      if(qq) Text("QQ 音乐的手机号验证需在官方网页完成。",color=Color.DarkGray)
      Button(onClick={
        if(qq || offerWebLogin)onWeb() else if(!validPhone)feedback="请输入有效的手机号"
        else if(code.length<4)feedback="请输入短信验证码" else submit(false)
      },enabled=!busy,modifier=Modifier.fillMaxWidth().height(48.dp),shape=RoundedCornerShape(24.dp),
        colors=ButtonDefaults.buttonColors(containerColor=Color.Black,contentColor=Color.White)){
        Text(if(offerWebLogin) "前往网易云网页登录" else "登录")
      }
      if (offerWebLogin) {
        TextButton(onClick={offerWebLogin=false;feedback=""},modifier=Modifier.fillMaxWidth()) {
          Text("返回短信登录")
        }
      }
      }
      }
    }
    }
  }
}
