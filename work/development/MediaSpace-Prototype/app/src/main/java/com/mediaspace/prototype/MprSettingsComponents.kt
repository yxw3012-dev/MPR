package com.mediaspace.prototype

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.rememberTextMeasurer
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.em
import androidx.compose.ui.unit.sp

@Composable
fun MprSettingsSearchEntry(label: String, modifier: Modifier = Modifier, onClick: () -> Unit) {
  Row(
    modifier = modifier
      .heightIn(min = 48.dp)
      .clip(RoundedCornerShape(24.dp))
      .background(MusicVisual.surface)
      .clickable(role = Role.Button, onClick = onClick)
      .padding(start = 16.dp, end = 8.dp),
    verticalAlignment = Alignment.CenterVertically,
  ) {
    MusicLabel(label, Modifier.weight(1f), size = 14, line = 20, color = MusicVisual.secondary)
    MusicAsset(R.drawable.ms_search, Modifier.size(32.dp))
  }
}

/** Uses the application's existing animated search input and erase interaction. */
@Composable
fun MprSettingsSearchPage(query:String,onQuery:(String)->Unit,onBack:()->Unit,content:@Composable ColumnScope.()->Unit) {
  Box(Modifier.fillMaxSize().safeDrawingPadding()) { MusicSearchMotion(expanded=true,query=query,onQuery=onQuery,onOpen={},onClose=onBack,onConfirm={},
    menu=false,onMenuToggle={},onMenuDismiss={},onMenuChoose={},placeholder="搜索设置",menuEnabled=false,content=content) }
}

@Composable
fun MprSettingsHeading(version: String = "") {
  val title = "SETTINGS."
  val maxSize = if(version.isBlank())48 else 56
  val letterSpacing = (-0.06).em
  val measurer = rememberTextMeasurer()
  Column(Modifier.fillMaxWidth().padding(horizontal = MprDesign.s24)) {
    if(version.isNotBlank()) {
      Row(Modifier.fillMaxWidth(), horizontalArrangement=Arrangement.End) {
        MusicLabel(version,size=11,line=16,color=MusicVisual.caption,editorial=true)
      }
    }
    BoxWithConstraints(Modifier.fillMaxWidth()) {
      val fullSize=measurer.measure(title,TextStyle(fontFamily=MusicVisual.latin,fontWeight=FontWeight(850),
        fontSize=maxSize.sp,letterSpacing=letterSpacing),softWrap=false).size.width
      val size=(maxSize*(constraints.maxWidth.toFloat()/fullSize.coerceAtLeast(1)).coerceAtMost(1f)).toInt().coerceAtLeast(16)
      MusicLabel(title,Modifier.semantics{heading()},size=size,line=size+8,weight=850,
        color=MusicVisual.heading,spacing=letterSpacing,editorial=true,accentPeriod=true)
    }
    if(version.isNotBlank()) {
      Spacer(Modifier.height(MprDesign.s8))
      MusicLabel("MAKE IT YOURS.",size=MprDesign.subtitleSize,line=MprDesign.subtitleLine,weight=500,
        color=MusicVisual.caption,spacing=1.2.sp,editorial=true)
    }
  }
}
