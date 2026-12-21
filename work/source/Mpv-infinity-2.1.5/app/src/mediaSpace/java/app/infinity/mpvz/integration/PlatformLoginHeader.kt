package app.infinity.mpvz.integration

import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.*
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.mediaspace.prototype.R

internal fun loginPlatformName(platform: String) = when (platform) {
  "wy" -> "网易云音乐"
  "tx" -> "QQ 音乐"
  else -> "酷狗音乐"
}

@Composable
internal fun PlatformLoginHeader(
  platform: String, web: Boolean, onBack: () -> Unit, onSwitch: () -> Unit,
  switchEnabled: Boolean = true, showSwitch: Boolean = true,
) {
  val title = if (web) loginPlatformName(platform) + "网页登录" else "手机号登录"
  Row(
    Modifier.fillMaxWidth().background(Color.White)
      .windowInsetsPadding(WindowInsets.safeDrawing.only(WindowInsetsSides.Top))
      .heightIn(min = 56.dp).padding(horizontal = 8.dp),
    verticalAlignment = Alignment.CenterVertically,
  ) {
    IconButton(onClick = onBack) {
      Image(painterResource(R.drawable.ms_back), "返回", Modifier.size(20.dp))
    }
    Text(title, Modifier.weight(1f), color = Color.Black, fontSize = 18.sp,
      fontWeight = FontWeight.Medium, maxLines = 1, overflow = TextOverflow.Ellipsis)
    if (platform != "tx" && showSwitch) {
      TextButton(onClick = onSwitch, enabled = switchEnabled,
        colors = ButtonDefaults.textButtonColors(contentColor = Color.Black)) {
        Text(if (web) "短信登录" else "网页登录")
      }
    }
  }
}

@Composable internal fun LoginButton(label:String,modifier:Modifier,enabled:Boolean=true,onClick:()->Unit) {
  Button(onClick,modifier.heightIn(min=50.dp),enabled=enabled,shape=RoundedCornerShape(13.dp),
    colors=ButtonDefaults.buttonColors(containerColor=Color.Black,contentColor=Color.White)){
    Text(label, fontSize = 16.sp, fontWeight = FontWeight.Medium)
  }
}
