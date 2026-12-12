package app.infinity.mpvz.ui.preferences

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import app.infinity.mpvz.presentation.Screen
import com.mediaspace.prototype.*
import kotlinx.serialization.Serializable

@Serializable
object AccentPreferencesScreen : Screen {
  @Composable override fun Content() {
    val context=LocalContext.current
    val current=LocalMprAccent.current.toArgb()
    var custom by remember { mutableStateOf(false) }
    var hex by remember { mutableStateOf("") }
    OriginalSettingsPage("点缀色") {
      item { PreferenceSectionHeader("点缀色",index=1,englishTitle="ACCENT COLOR") }
      item {
        Column(Modifier.fillMaxWidth().padding(horizontal=MprDesign.s24)) {
          HorizontalDivider(thickness=MprDesign.ruleWidth,color=MprDesign.divider)
          MprDesign.presets.forEach { (label,argb) ->
            AccentOption(label,argb,current==argb){ MprAccentStore.write(context,argb) }
            HorizontalDivider(thickness=MprDesign.ruleWidth,color=MprDesign.divider)
          }
          AccentOption("自定义",current,MprDesign.presets.none{it.second==current}){
            hex=MprDesign.formatAccent(current);custom=true
          }
          HorizontalDivider(thickness=MprDesign.ruleWidth,color=MprDesign.divider)
          Text("仅用于编号、句点、选中状态及操作控件；背景保持白色。",Modifier.padding(vertical=MprDesign.s16),
            style=MaterialTheme.typography.bodySmall,color=MprDesign.auxiliary)
        }
      }
    }
    if(custom) {
      val parsed=MprDesign.parseAccent(hex)
      AlertDialog(onDismissRequest={custom=false},title={Text("自定义点缀色")},text={
        Column(verticalArrangement=Arrangement.spacedBy(MprDesign.s12)) {
          OutlinedTextField(value=hex,onValueChange={hex=it},label={Text("HEX (#RRGGBB)")},singleLine=true,
            isError=hex.isNotBlank()&&parsed==null,modifier=Modifier.fillMaxWidth())
          parsed?.let{ Box(Modifier.fillMaxWidth().height(MprDesign.s48).background(Color(it)).border(MprDesign.ruleWidth,MprDesign.divider)) }
        }
      },confirmButton={TextButton(enabled=parsed!=null,onClick={parsed?.let{MprAccentStore.write(context,it)};custom=false}){Text("应用")}},
      dismissButton={TextButton(onClick={custom=false}){Text("取消")}})
    }
  }
}

@Composable private fun AccentOption(label:String,argb:Int,isSelected:Boolean,onClick:()->Unit) {
  Row(Modifier.fillMaxWidth().clickable(role=Role.RadioButton,onClick=onClick).semantics{selected=isSelected}
    .padding(vertical=MprDesign.s16),verticalAlignment=Alignment.CenterVertically,
    horizontalArrangement=Arrangement.spacedBy(MprDesign.s12)) {
    Box(Modifier.size(MprDesign.s32).background(Color(argb)).border(MprDesign.ruleWidth,MprDesign.divider))
    Column(Modifier.weight(1f)) {
      Text(label,style=MaterialTheme.typography.titleMedium,color=MprDesign.ink)
      Text(MprDesign.formatAccent(argb),style=MaterialTheme.typography.bodySmall,color=MprDesign.auxiliary)
    }
    RadioButton(selected=isSelected,onClick=null)
  }
}
