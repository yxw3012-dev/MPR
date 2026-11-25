package app.infinity.mpvz.integration

import androidx.compose.foundation.*
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.*
import androidx.compose.runtime.Composable
import androidx.compose.ui.*
import androidx.compose.ui.draw.*
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.*
import com.mediaspace.prototype.R

@Composable
internal fun PlatformLoginHeader(platform:String, web:Boolean, onBack:()->Unit, onSwitch:()->Unit) {
  Column(Modifier.fillMaxWidth().background(Color.White)) {
    Box(Modifier.fillMaxWidth().clipToBounds()
      .windowInsetsPadding(WindowInsets.safeDrawing.only(WindowInsetsSides.Top)).heightIn(min=160.dp)) {
      PlatformLoginDisc(platform,Modifier.align(Alignment.TopEnd))
      Column(Modifier.fillMaxWidth()) {
        com.mediaspace.prototype.MusicPageBack(onClick=onBack)
        Spacer(Modifier.height(8.dp))
        PlatformLoginHeading(platform,web,Modifier.padding(start=32.dp,bottom=6.dp))
      }
    }
    if(web) Row(Modifier.fillMaxWidth().padding(horizontal=24.dp,vertical=12.dp).clip(RoundedCornerShape(12.dp)).background(Color(0xfff2f2f2)).padding(3.dp)) {
      listOf("手机号登录","网页登录").forEachIndexed { index,label ->
        val selected=(index==1)==web
        Box(Modifier.weight(1f).height(46.dp).clip(RoundedCornerShape(10.dp)).background(if(selected) Color.Black else Color.Transparent)
          .clickable(enabled=!selected,onClick=onSwitch),contentAlignment=Alignment.Center) {
          Text(label,color=if(selected) Color.White else Color.DarkGray)
        }
      }
    }
  }
}

@Composable internal fun LoginButton(label:String,modifier:Modifier,enabled:Boolean=true,onClick:()->Unit) {
  Button(onClick,modifier.height(50.dp),enabled=enabled,shape=RoundedCornerShape(13.dp),
    colors=ButtonDefaults.buttonColors(containerColor=Color.Black,contentColor=Color.White),
    elevation=ButtonDefaults.buttonElevation(defaultElevation=2.dp)){Text(label)}
}

private fun loginAccent(platform:String)=when(platform){
  "wy"->Color(0xffed1628)
  "tx"->Color(0xffffe900)
  else->Color(0xff087dff)
}

@Composable internal fun PlatformLoginDisc(platform:String,modifier:Modifier=Modifier){
  val logo=when(platform){
    "wy"->app.infinity.mpvz.R.drawable.mpr_login_mark_wy
    "tx"->app.infinity.mpvz.R.drawable.mpr_login_mark_qq
    else->app.infinity.mpvz.R.drawable.mpr_login_mark_kg
  }
  val accent=loginAccent(platform)
  val topInset=with(LocalDensity.current){WindowInsets.safeDrawing.getTop(this).toDp()}
  val centerBelowInset=maxOf(28.dp,63.dp-topInset)
  Box(modifier.offset(x=76.dp,y=centerBelowInset-123.dp).size(246.dp),contentAlignment=Alignment.Center){
    Canvas(Modifier.fillMaxSize()){
      val outerRadius=size.minDimension/2
      val accentRadius=maxOf(72.dp,topInset+centerBelowInset+3.dp).toPx()
      val ringCount=7
      val strokeWidth=.65.dp.toPx()
      val gap=(outerRadius-accentRadius-(ringCount-.5f)*strokeWidth)/ringCount
      if(gap>0f) {
        for(ring in 1..ringCount) {
          val ringRadius=accentRadius+ring*(gap+strokeWidth)-strokeWidth/2
          drawCircle(Color(0xffd4d4d4),ringRadius,style=Stroke(strokeWidth))
        }
      }
      drawCircle(accent,accentRadius)
    }
    Image(painterResource(logo),null,Modifier.size(52.dp))
  }
}

@Composable internal fun PlatformLoginHeading(platform:String,web:Boolean,modifier:Modifier=Modifier){
  val name=when(platform){"wy"->"网易云音乐";"tx"->"QQ音乐";else->"酷狗音乐"}
  Column(modifier){
    Text(name,color=Color.Black,fontSize=32.sp,fontWeight=FontWeight.ExtraBold)
    Spacer(Modifier.height(5.dp))
    Text(if(web)"网页登录" else "手机号登录",color=Color.Black,fontSize=16.sp)
    Spacer(Modifier.height(8.dp))
    Spacer(Modifier.size(21.dp,2.dp).background(loginAccent(platform)))
  }
}
