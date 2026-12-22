package com.mediaspace.prototype

import androidx.compose.animation.core.animateDpAsState
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalFocusManager

@Composable internal fun MusicMoreMenu(labels:List<String>, current:Int = -1, onOpen:(Int)->Unit) {
  var open by remember { mutableStateOf(false) }
  Box {
    Box(Modifier.size(48.dp).semantics { contentDescription="更多选项" }
      .clickable { open=true }, contentAlignment=Alignment.Center) {
      Row(horizontalArrangement=Arrangement.spacedBy(3.dp)) {
        repeat(3) { Spacer(Modifier.size(4.dp).background(MusicVisual.ink,CircleShape)) }
      }
    }
    DropdownMenu(expanded=open,onDismissRequest={open=false}) {
      labels.forEachIndexed { index,label ->
        DropdownMenuItem(text={MusicLabel(label,weight=if(current==index) 600 else 400)},
          onClick={open=false;onOpen(index)})
      }
    }
  }
}

@Composable internal fun FavoriteMenu(onOpen:(Int)->Unit) {
  MusicMoreMenu(listOf("歌单","歌手","专辑")) { onOpen(it+1) }
}

@Composable internal fun FavoriteSearch(value:String, change:(String)->Unit) {
  var focused by remember { mutableStateOf(false) }
  val focus=LocalFocusManager.current
  val maxWidth=(LocalConfiguration.current.screenWidthDp-232).coerceIn(88,208)
  val width by animateDpAsState(if(focused || value.isNotEmpty()) maxWidth.dp else minOf(116,maxWidth).dp)
  BasicTextField(value,change,modifier=Modifier.width(width).height(48.dp)
    .semantics { contentDescription="搜索收藏" }.onFocusChanged { focused=it.isFocused },
    singleLine=true,cursorBrush=SolidColor(MusicVisual.ink),
    textStyle=TextStyle(color=MusicVisual.ink,fontSize=14.sp),
    keyboardActions=androidx.compose.foundation.text.KeyboardActions(onSearch={focus.clearFocus()}),
    keyboardOptions=androidx.compose.foundation.text.KeyboardOptions(imeAction=androidx.compose.ui.text.input.ImeAction.Search),
    decorationBox={field->
      Box(Modifier.fillMaxSize(),contentAlignment=Alignment.Center){
        Row(Modifier.fillMaxWidth().height(36.dp).background(MusicVisual.ink.copy(alpha=.06f),CircleShape)
          .padding(start=12.dp,end=6.dp),verticalAlignment=Alignment.CenterVertically) {
          Box(Modifier.weight(1f)){
            if(value.isEmpty()) MusicLabel("搜索收藏",size=13,line=18,color=MusicVisual.secondary)
            field()
          }
          if(value.isNotEmpty()) Box(Modifier.size(32.dp).semantics{contentDescription="清空搜索"}
            .clickable{change("")},contentAlignment=Alignment.Center){MusicLabel("×",size=18,line=22)}
        }
      }
    })
}
