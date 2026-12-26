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
  Column(Modifier.fillMaxWidth().padding(horizontal=MprDesign.s24)) {
    if(version.isNotBlank()) {
      Row(Modifier.fillMaxWidth(),horizontalArrangement=Arrangement.spacedBy(MprDesign.s8),verticalAlignment=Alignment.CenterVertically) {
        MusicLabel("应用设置",Modifier.weight(1f),size=13,line=20,weight=500,color=MusicVisual.secondary,maxLines=2)
        MusicLabel(version,Modifier.weight(1f,fill=false),size=11,line=16,color=MusicVisual.caption,maxLines=2,editorial=true)
      }
      Spacer(Modifier.height(MprDesign.s8))
    }
    BoxWithConstraints(Modifier.fillMaxWidth()) {
      val size=MprLayoutPolicy.fittedHeadingSize(maxSize,constraints.maxWidth) { candidate ->
        measurer.measure(title,TextStyle(fontFamily=MusicVisual.latin,fontWeight=FontWeight(850),
          fontSize=candidate.sp,letterSpacing=letterSpacing),softWrap=false).size.width
      }
      MusicLabel(title,Modifier.semantics{heading()},size=size,line=size+8,weight=850,
        color=MusicVisual.heading,spacing=letterSpacing,editorial=true,accentPeriod=true,opticalStart=true)
    }
    if(version.isNotBlank()) {
      Spacer(Modifier.height(MprDesign.s4))
      MusicLabel("MAKE IT YOURS.",size=MprDesign.subtitleSize,line=MprDesign.subtitleLine,weight=500,
        color=MusicVisual.caption,spacing=1.2.sp,editorial=true,maxLines=2)
      Spacer(Modifier.height(MprDesign.s16))
      Row(Modifier.fillMaxWidth(),verticalAlignment=Alignment.CenterVertically) {
        Box(Modifier.width(MprDesign.s32).height(2.dp).background(mprVisibleAccent()))
        Box(Modifier.weight(1f).height(MprDesign.ruleWidth).background(MusicVisual.divider))
      }
    }
  }
}
