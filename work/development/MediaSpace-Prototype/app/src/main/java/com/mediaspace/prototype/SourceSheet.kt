package com.mediaspace.prototype

import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.animation.*
import androidx.compose.animation.core.tween
import androidx.compose.foundation.*
import androidx.compose.foundation.selection.toggleable
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalClipboardManager
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import kotlinx.coroutines.launch

/** In-memory prototype only. These controls never load or execute source scripts. */
internal class SourceDemoState(val connected:Boolean=false) {
  var backend:OnlineBackend?=null
  var preview by mutableStateOf<OnlineSourcePreview?>(null)
  var error by mutableStateOf<String?>(null)
  val sources=mutableStateListOf<SourceDemo>().apply{if(!connected)addAll(listOf(
    SourceDemo(1,"1.2.0",enabled=true),SourceDemo(2,"1.0.3"),
    SourceDemo(3,"2.0.0",authorized=false),SourceDemo(4,"1.1.0",status="初始化中"),
    SourceDemo(5,"0.9.8",status="初始化失败")))}
  var fixed by mutableStateOf<Int?>(null)
  var playbackFamilies by mutableStateOf<OnlinePlaybackFamilies?>(if(connected)null else OnlinePlaybackFamilies())
}
internal data class SourceDemo(val id:Int,val version:String,val enabled:Boolean=false,val authorized:Boolean=true,val status:String="",val internet:Boolean=true,val http:Boolean=false,
  val nativeId:String="",val realName:String?=null,val digest:String="",val origin:String="") {
  val name get()=realName?:"自定义音源 ${id.toString().padStart(2,'0')}"
  val summary get()="v$version · ${when {status.isNotEmpty()->status;!authorized->"待授权";enabled->"已启用";else->"已停用"}}"
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable internal fun SourceSheet(state:SourceDemoState,onDismiss:()->Unit) {
  var screen by remember {mutableStateOf("list")}
  var selectedId by remember {mutableIntStateOf(1)}
  var link by remember {mutableStateOf("")}
  var localFile by remember {mutableStateOf(false)}
  var execute by remember {mutableStateOf(false)}
  var internet by remember {mutableStateOf(true)}
  var http by remember {mutableStateOf(false)}
  var hashExpanded by remember {mutableStateOf(false)}
  var busy by remember{mutableStateOf(false)}
  val scope=rememberCoroutineScope()
  fun perform(block:suspend ()->Unit){if(busy)return;busy=true;scope.launch{try{block()}catch(e:kotlinx.coroutines.CancellationException){throw e}catch(e:Exception){state.error=e.message?.take(200)?:"音源操作失败，请重试"}finally{busy=false}}}
  val picker=rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()){uri->if(uri!=null)perform{state.preview=state.backend!!.previewSource(uri.toString(),true);screen="preview"}}
  val clipboard=LocalClipboardManager.current
  val preview=state.preview
  val sampleHash=if(state.connected)preview?.digest?:state.sources.firstOrNull{it.id==selectedId}?.digest.orEmpty() else "a90f62e1403a123bd68a274fd6f5297f7e948c05bd418fd3572807c67dc842fa"
  val source=if(state.connected&&preview!=null&&(screen=="preview"||screen=="authorize"&&preview.update))SourceDemo(Int.MIN_VALUE,preview.version,authorized=false,nativeId=preview.id,realName=preview.name,digest=preview.digest,origin=preview.origin) else state.sources.firstOrNull {it.id==selectedId}?:SourceDemo(6,"1.3.0",authorized=false)
  fun update(transform:(SourceDemo)->SourceDemo) {val i=state.sources.indexOfFirst {it.id==selectedId};if(i>=0)state.sources[i]=transform(state.sources[i])}
  fun back() {screen=when(screen){"link"->"add";"preview"->"add";"permissions","remove","update"->"detail";else->"list"}}
  fun openPermissions(auth:Boolean=false) {execute=false;internet=if(auth)false else source.internet;http=if(auth)false else source.http;screen=if(auth)"authorize" else "permissions"}
  fun setFamily(family:OnlinePlaybackFamily,enabled:Boolean) {
    if(state.connected) perform { requireNotNull(state.backend).setPlaybackFamily(family,enabled) }
    else state.playbackFamilies=state.playbackFamilies?.with(family,enabled)
  }
  fun toggle(s:SourceDemo) {selectedId=s.id;state.preview=null;if(!s.authorized)openPermissions(true) else if(state.connected)perform{state.backend!!.sourceAction(if(s.enabled)"disable" else "enable",s.nativeId)} else {if(s.enabled&&state.fixed==s.id)state.fixed=null;update{it.copy(enabled=!it.enabled,status="")}}}
  ModalBottomSheet(onDismissRequest=onDismiss,sheetState=rememberModalBottomSheetState(skipPartiallyExpanded=true),
    shape=RoundedCornerShape(topStart=28.dp,topEnd=28.dp),containerColor=Color.White,scrimColor=Color.Black.copy(alpha=0.42f),
    dragHandle={Box(Modifier.fillMaxWidth().height(24.dp),contentAlignment=Alignment.Center){Box(Modifier.width(40.dp).height(4.dp).background(Color(0xFFC9CECA),CircleShape))}}) {
    BackHandler(screen!="list"){back()}
    fun depth(value:String)=when(value){"list"->0;"add","detail","menu","strategy","authorize"->1;"preview"->3;else->2}
    AnimatedContent(targetState=screen,modifier=Modifier.fillMaxWidth(),contentAlignment=Alignment.BottomStart,
      transitionSpec={
        val direction=if(depth(targetState)<depth(initialState))-1 else 1
        (slideInHorizontally(tween(220)){it*direction}+fadeIn(tween(180)) togetherWith
          slideOutHorizontally(tween(220)){-it*direction}+fadeOut(tween(160)))
          .using(SizeTransform(clip=true){_,_->tween(220)})
      },label="source internal pages") { shownScreen ->
  val compact=shownScreen in listOf("list","add","link")
  val title=when(shownScreen){"list"->"音源管理";"add"->"添加音源";"link"->"通过链接添加";"preview"->"音源预览";"detail"->"音源详情";"menu"->source.name;"strategy"->"检查已安装文件";"authorize"->"音源授权";"permissions"->"权限管理";"remove"->"移除音源";else->"检查更新"}
    Box(Modifier.fillMaxWidth().pointerInput(shownScreen==screen){if(shownScreen!=screen)awaitPointerEventScope{while(true)awaitPointerEvent(androidx.compose.ui.input.pointer.PointerEventPass.Initial).changes.forEach{it.consume()}}}) {
    Column(Modifier.fillMaxWidth().heightIn(max=if(shownScreen=="list")512.dp else if(compact)328.dp else 560.dp)) {
      Row(Modifier.fillMaxWidth().height(56.dp).padding(horizontal=24.dp),verticalAlignment=Alignment.CenterVertically) {
        if(shownScreen!="list")MusicAction(R.drawable.ms_back,"返回音源列表",visual=20.dp){back()}
        MusicLabel(title,Modifier.weight(1f),size=20,line=28,weight=500)
        if(shownScreen=="list")MusicAction(R.drawable.ms_add,"添加音源",visual=20.dp){screen="add"}
      }
      if(shownScreen=="list") {
        val families=state.playbackFamilies
        Column(Modifier.weight(1f,fill=false).fillMaxWidth().padding(horizontal=24.dp).verticalScroll(rememberScrollState())) {
          val editable=families!=null && !busy
          SourceFamilyRow("官方直连","使用 QQ 音乐、网易云音乐账号的播放权限",families?.official==true,editable) {
            setFamily(OnlinePlaybackFamily.OFFICIAL,it)
          }
          SourceFamilyRow("第三方音源","控制已启用脚本的播放，不改变下方各脚本设置",families?.scripts==true,editable) {
            setFamily(OnlinePlaybackFamily.SCRIPTS,it)
          }
          SourceFamilyRow("B 站","仅用于获准播放的内容，可独立点播或匹配歌曲。",families?.bili==true,editable) {
            setFamily(OnlinePlaybackFamily.BILI,it)
          }
          if(families!=null && !families.official && !families.scripts && !families.bili) {
            SourceHint("当前可用的在线播放音源均已关闭，本地歌曲和已有音频缓存仍可播放。",3)
          }
          if(state.sources.isNotEmpty()) {
            Spacer(Modifier.height(12.dp))
            MusicLabel("已安装脚本",size=13,line=20,weight=500,color=MusicVisual.secondary)
          }
          state.sources.forEach {s->
            Column {
              Row(Modifier.fillMaxWidth().height(71.dp),verticalAlignment=Alignment.CenterVertically,horizontalArrangement=Arrangement.spacedBy(8.dp)) {
                Row(Modifier.weight(1f).fillMaxHeight().quietClick {selectedId=s.id;state.preview=null;screen="detail"},verticalAlignment=Alignment.CenterVertically,horizontalArrangement=Arrangement.spacedBy(8.dp)) {
                  Box(Modifier.width(32.dp),contentAlignment=Alignment.Center){MusicAsset(R.drawable.ms_puzzle,Modifier.size(20.dp))}
                  Column(Modifier.weight(1f)){MusicLabel(s.name,size=16,line=24);MusicLabel(s.summary,size=12,line=16,color=MusicVisual.secondary,maxLines=3)}
                }
                SourceToggle(s.enabled,s.status=="初始化中"){toggle(s)}
                MusicAction(R.drawable.ms_more,"${s.name}更多操作",visual=20.dp){selectedId=s.id;screen="menu"}
              };MusicRule(color=Color(0xFFE5E9E5))
            }
          }
        }
        Box(Modifier.padding(horizontal=24.dp)){SourceRow("检查已安装文件",trailing=state.fixed?.let {if(families?.scripts==false)"固定已暂停" else "音源 ${it.toString().padStart(2,'0')}"}?:"自动",height=56){screen="strategy"}}
      } else {
        Column(Modifier.weight(1f).fillMaxWidth().padding(horizontal=24.dp).verticalScroll(rememberScrollState()),verticalArrangement=Arrangement.spacedBy(16.dp)) {
          when(shownScreen) {
            "add"->{
              SourceHint("添加后先进行静态预览，安装完成后再单独授权。",2)
              SourceRow("从本地文件添加","选择 .js 音源文件",R.drawable.ms_upload){localFile=true;if(state.connected)picker.launch(arrayOf("*/*")) else screen="preview"}
              SourceRow("通过链接添加","获取文件并查看静态信息",R.drawable.ms_link){localFile=false;screen="link"}
            }
            "link"->{
              Column(verticalArrangement=Arrangement.spacedBy(8.dp)) {
                SourceHint("音源链接")
                BasicTextField(link,{link=it},Modifier.fillMaxWidth().height(56.dp).background(MusicVisual.surface,RoundedCornerShape(12.dp)).padding(16.dp),singleLine=true,
                  textStyle=TextStyle(fontFamily=MusicVisual.chinese,fontSize=16.sp),decorationBox={input->Box{if(link.isEmpty())MusicLabel("https://example.invalid/source.js",size=16,line=24,color=MusicVisual.caption);input()}})
              }
              SourceHint("仅获取文件进行预览，不会运行脚本。")
            }
            "detail"->{
              MusicLabel(source.name,size=20,line=28,weight=500);SourceHint(source.summary,3)
              Column(verticalArrangement=Arrangement.spacedBy(4.dp)){SourceHint("来源");MusicLabel(if(state.connected)source.origin.ifBlank{"本地文件"} else "https://example.invalid/source.js",size=16,line=24)}
              SourceRow("权限管理","互联网：${if(source.internet)"允许" else "未允许"} · HTTP：${if(source.http)"允许" else "未允许"}",R.drawable.ms_shield){openPermissions(!source.authorized)}
              SourceRow("检查更新","当前版本 v${source.version}",R.drawable.ms_refresh){screen="update";if(state.connected)perform{state.preview=state.backend!!.sourceAction("update",source.nativeId);screen="preview"}}
              SourceRow("移除音源",height=56,danger=true){screen="remove"}
            }
            "menu"->{
              SourceRow("检查更新",height=56){screen="update";if(state.connected)perform{state.preview=state.backend!!.sourceAction("update",source.nativeId);screen="preview"}}
              SourceRow("权限管理",height=56){openPermissions(!source.authorized)}
              SourceRow("上移",height=56){if(state.connected)perform{state.backend!!.sourceAction("up",source.nativeId);screen="list"} else{val i=state.sources.indexOfFirst{it.id==selectedId};if(i>0){val item=state.sources.removeAt(i);state.sources.add(i-1,item)};screen="list"}}
              SourceRow("下移",height=56){if(state.connected)perform{state.backend!!.sourceAction("down",source.nativeId);screen="list"} else{val i=state.sources.indexOfFirst{it.id==selectedId};if(i>=0&&i<state.sources.lastIndex){val item=state.sources.removeAt(i);state.sources.add(i+1,item)};screen="list"}}
              SourceRow("撤销授权",height=56){if(state.connected)perform{state.backend!!.sourceAction("revoke",source.nativeId);screen="list"} else{update{it.copy(authorized=false,enabled=false,status="")};if(state.fixed==selectedId)state.fixed=null;screen="list"}}
              SourceRow("移除音源",height=56,danger=true){screen="remove"}
            }
            "strategy"->{
              SourceHint("固定只限制第三方脚本，不影响官方直连和 B 站。关闭第三方音源会暂停固定选择。",3)
              SourceRow("自动","推荐",checked=state.fixed==null){if(state.connected)perform{state.backend!!.sourceAction("fixed","")} else state.fixed=null}
              state.sources.filter{it.authorized&&(state.connected||it.status.isEmpty())}.forEach{s->SourceRow(s.name,if(s.enabled)s.summary else "已停用，启用后可选择",checked=state.fixed==s.id,enabled=s.enabled){if(state.connected)perform{state.backend!!.sourceAction("fixed",s.nativeId)} else state.fixed=s.id}}
            }
            "preview"->{
              MusicLabel(if(state.connected)preview?.name.orEmpty() else "自定义音源 06",size=20,line=28,weight=500)
              Row{Column(Modifier.weight(1f)){SourceHint("版本");MusicLabel(if(state.connected)"v${preview?.version.orEmpty()}" else "v1.3.0",size=16,line=24)};Column(Modifier.weight(1f)){SourceHint("文件大小");MusicLabel(if(state.connected)"${preview?.bytes?:0} B" else "24.6 KB",size=16,line=24)}}
              Column(verticalArrangement=Arrangement.spacedBy(4.dp)){SourceHint(if(localFile)"来源文件" else "来源地址");MusicLabel(if(state.connected)preview?.origin.orEmpty() else if(localFile)"source.js" else link.ifBlank{"https://example.invalid/source.js"},size=16,line=24)}
              Row(Modifier.fillMaxWidth().heightIn(min=72.dp),verticalAlignment=Alignment.CenterVertically,horizontalArrangement=Arrangement.spacedBy(8.dp)) {
                Column(Modifier.weight(1f)){MusicLabel("SHA-256",size=16,line=24);MusicLabel(if(hashExpanded)sampleHash else sampleHash.take(8)+"…"+sampleHash.takeLast(8),size=12,line=16,maxLines=if(hashExpanded)4 else 1,color=MusicVisual.secondary)}
                MusicAction(if(hashExpanded)R.drawable.ms_down else R.drawable.ms_chevron_black,"展开文件摘要",visual=20.dp){hashExpanded=!hashExpanded}
                MusicAction(R.drawable.ms_copy,"复制文件摘要",visual=20.dp){clipboard.setText(AnnotatedString(sampleHash))}
              }
              SourceHint("静态格式检查通过");SourceHint("预览不会运行脚本，静态检查不能保证脚本安全。",3)
            }
            "authorize","permissions"->{
              MusicLabel(source.name,size=20,line=28,weight=500);SourceHint(source.summary,3)
              if(shownScreen=="authorize")SourceCheck("允许执行此摘要的脚本",execute){execute=it}
              SourceCheck("允许访问互联网",internet){internet=it;if(!it)http=false}
              SourceCheck("允许不安全的 HTTP 连接",http,enabled=internet,caption="HTTP 连接可能泄露传输内容，仅在你信任音源时允许。"){http=it}
              SourceHint(if(state.connected&&preview?.update==true)"确认后按所选权限初始化此摘要的候选，成功后更新旧版本。" else if(shownScreen=="authorize")"授权仅针对当前摘要。保存后保持停用，手动启用才初始化。" else "修改权限后保持停用，手动启用才初始化。",3)
            }
            "remove"->{MusicLabel(source.name,size=20,line=28,weight=500);SourceHint("移除后将不再显示此音源。",3)}
            "update"->{MusicLabel(source.name,size=20,line=28,weight=500);SourceHint("当前版本 v${source.version}");SourceHint(if(state.connected)if(busy)"正在检查更新…" else "检查未完成，可返回后重试" else "暂无可用更新。")}
          }
        }
        Row(Modifier.fillMaxWidth().height(64.dp).padding(horizontal=24.dp),verticalAlignment=Alignment.CenterVertically,horizontalArrangement=Arrangement.spacedBy(8.dp)) {
          when(shownScreen) {
            "link"->{SourceButton("取消",Modifier.weight(1f)){screen="add"};SourceButton(if(busy)"获取中…" else "获取预览",Modifier.weight(1f),primary=true,enabled=link.isNotBlank()&&!busy){if(state.connected)perform{state.preview=state.backend!!.previewSource(link,false);screen="preview"} else screen="preview"}}
            "preview"->{SourceButton("取消",Modifier.weight(1f)){if(state.connected&&preview!=null)perform{state.backend!!.sourceAction("cancel",preview.id);state.preview=null;screen="add"} else screen="add"};SourceButton(if(preview?.update==true)"确认更新" else "安装",Modifier.weight(1f),primary=true,enabled=!busy){if(state.connected){if(preview?.update==true){execute=false;internet=false;http=false;screen="authorize"}else perform{state.backend!!.sourceAction("install",preview!!.id,preview.digest);state.preview=null;screen="list"}}else{if(state.sources.none{it.id==6})state.sources.add(SourceDemo(6,"1.3.0",authorized=false));screen="list"}}}
            "authorize","permissions"->{SourceButton(if(shownScreen=="authorize")"暂不授权" else "取消",Modifier.weight(1f)){screen="list"};SourceButton(if(preview?.update==true)"确认并更新" else if(shownScreen=="authorize")"保存授权" else "保存更改",Modifier.weight(1f),primary=true,enabled=!busy&&(shownScreen!="authorize"||execute)){if(state.connected)perform{state.backend!!.sourceAction(if(preview?.update==true)"activateUpdate" else "authorize",source.nativeId,source.digest,internet,http);state.preview=null;screen="list"}else{update{it.copy(authorized=true,internet=internet,http=http)};screen="list"}}}
            "remove"->{SourceButton("取消",Modifier.weight(1f)){screen="detail"};SourceButton("移除",Modifier.weight(1f),primary=true,enabled=!busy){if(state.connected)perform{state.backend!!.sourceAction("remove",source.nativeId);screen="list"}else{state.sources.removeAll{it.id==selectedId};if(state.fixed==selectedId)state.fixed=null;screen="list"}}}
            else->SourceButton(when(shownScreen){"detail"->"返回音源列表";"strategy","update"->"返回";else->"取消"},Modifier.weight(1f)){screen="list"}
          }
        }
      }
    }
    }
    }
  }
  state.error?.let{message->MediaDialog("提示",message,{state.error=null},"知道了",{state.error=null},showCancel=false){}}
}

@Composable private fun SourceFamilyRow(title:String,caption:String,checked:Boolean,enabled:Boolean,change:(Boolean)->Unit) {
  Row(Modifier.fillMaxWidth().toggleable(value=checked,enabled=enabled,role=androidx.compose.ui.semantics.Role.Switch,
    onValueChange=change).heightIn(min=64.dp).padding(vertical=7.dp),
    verticalAlignment=Alignment.CenterVertically,horizontalArrangement=Arrangement.spacedBy(12.dp)) {
    Column(Modifier.weight(1f)) {
      MusicLabel(title,size=16,line=24)
      SourceHint(caption,3)
    }
    Switch(checked=checked,onCheckedChange=null,enabled=enabled,colors=SwitchDefaults.colors(
      checkedTrackColor=MusicVisual.ink,checkedThumbColor=Color.White,uncheckedTrackColor=Color(0xFFCED4CF),
      uncheckedThumbColor=Color.White,uncheckedBorderColor=Color.Transparent))
  }
  MusicRule(color=Color(0xFFE5E9E5))
}

@Composable private fun SourceToggle(on:Boolean,loading:Boolean,onClick:()->Unit) {
  val position by androidx.compose.animation.core.animateFloatAsState(if(on)1f else 0f,
    androidx.compose.animation.core.spring(dampingRatio=0.65f,stiffness=500f),label="source switch")
  val track by androidx.compose.animation.animateColorAsState(if(on)MusicVisual.ink else Color(0xFFCED4CF),tween(180),label="source switch track")
  Box(Modifier.size(48.dp).toggleable(value=on,enabled=!loading,role=androidx.compose.ui.semantics.Role.Switch,
    interactionSource=null,indication=null,onValueChange={onClick()}),contentAlignment=Alignment.Center) {
    Box(Modifier.width(40.dp).height(24.dp).background(track,CircleShape)) {
      if(loading)CircularProgressIndicator(Modifier.align(Alignment.Center).size(14.dp),color=Color.White,strokeWidth=1.5.dp)
      else Box(Modifier.offset(x=2.dp,y=2.dp).size(20.dp).graphicsLayer{translationX=16.dp.toPx()*position}.background(Color.White,CircleShape))
    }
  }
}
@Composable private fun SourceHint(text:String,maxLines:Int=1){MusicLabel(text,size=13,line=20,color=MusicVisual.secondary,maxLines=maxLines)}
@Composable private fun SourceRow(title:String,caption:String?=null,icon:Int?=null,trailing:String?=null,height:Int=72,danger:Boolean=false,checked:Boolean?=null,enabled:Boolean=true,onClick:()->Unit) {
  Row(Modifier.fillMaxWidth().height(height.dp).quietClick {if(enabled)onClick()},verticalAlignment=Alignment.CenterVertically,horizontalArrangement=Arrangement.spacedBy(16.dp)) {
    if(icon!=null)MusicAsset(icon,Modifier.size(20.dp))
    Column(Modifier.weight(1f)){MusicLabel(title,size=16,line=24,color=if(danger)Color(0xFFD92D20) else if(enabled)MusicVisual.ink else MusicVisual.secondary);if(caption!=null)MusicLabel(caption,size=12,line=16,color=MusicVisual.secondary)}
    if(trailing!=null)MusicLabel(trailing,size=16,line=24,color=MusicVisual.secondary)
    if(checked==true)MusicAsset(R.drawable.ms_check,Modifier.size(20.dp))
    else if(checked==null)MusicAsset(R.drawable.ms_chevron_black,Modifier.size(20.dp))
  }
}
@Composable private fun SourceButton(text:String,modifier:Modifier,primary:Boolean=false,enabled:Boolean=true,onClick:()->Unit) {SheetActionButton(text,modifier,primary,enabled,onClick)}
@Composable private fun SourceCheck(text:String,on:Boolean,enabled:Boolean=true,caption:String?=null,onChange:(Boolean)->Unit) {
  Row(Modifier.fillMaxWidth().heightIn(min=56.dp).toggleable(value=on,enabled=enabled,role=androidx.compose.ui.semantics.Role.Checkbox,interactionSource=null,indication=null,onValueChange=onChange),verticalAlignment=Alignment.CenterVertically) {
    Box(Modifier.size(48.dp),contentAlignment=Alignment.Center){BatchCheckboxGlyph(on,Modifier.size(26.dp).graphicsLayer{alpha=if(enabled)1f else 0.35f})}
    Spacer(Modifier.width(8.dp));Column(Modifier.weight(1f)){MusicLabel(text,size=16,line=24,color=if(enabled)MusicVisual.ink else Color.LightGray);if(caption!=null)MusicLabel(caption,size=12,line=16,color=MusicVisual.secondary,maxLines=3)}
  }
}



/** Buttons are scoped to one playback ticket by the host. */
data class VersionChoice(val title:String, val detail:String, val index:Int)
data class VersionAction(val title:String, val invoke:()->Unit)

@OptIn(ExperimentalMaterial3Api::class)
@Composable fun SongVersionSheet(
  track:LocalAudioTrack, source:String, detail:String, prompt:Boolean, dismiss:()->Unit,
  primary:VersionAction?=null, secondary:VersionAction?=null, actions:List<VersionAction> = emptyList(),
  lookup:(suspend (String,Int?)->List<VersionChoice>)?=null, platformName:String?=null, listen:(Int)->Unit={},
) {
  var page by remember { mutableIntStateOf(0) }
  var query by remember { mutableStateOf((track.title+" "+track.artist).trim()) }
  var videos by remember { mutableStateOf(emptyList<VersionChoice>()) }
  var parts by remember { mutableStateOf(emptyList<VersionChoice>()) }
  var error by remember { mutableStateOf("") }
  var job by remember { mutableStateOf<kotlinx.coroutines.Job?>(null) }
  val scope = rememberCoroutineScope()
  val busy = job != null
  fun back() {
    if (busy) { job?.cancel(); job=null; return }
    if(page==0) dismiss() else { error=""; page-- }
  }
  val keyboard=androidx.compose.ui.platform.LocalSoftwareKeyboardController.current
  fun search(index:Int?=null) {
    val fetch=lookup ?: return
    if(busy || query.isBlank()) return
    error=""
    keyboard?.hide()
    if(index==null) videos=emptyList()
    job=scope.launch(start=kotlinx.coroutines.CoroutineStart.LAZY) {
      try {
        val results=fetch(query.trim(),index)
        if(results.isEmpty()) error=if(index==null)"没有找到版本，试试其他关键词" else "没有可用分集"
        else if(index==null) videos=results else { parts=results;page=2 }
      } catch(e:kotlinx.coroutines.CancellationException){ throw e }
        catch(e:IllegalArgumentException){ error="请输入歌名、BV 号或完整的 B 站视频链接" }
        catch(e:Exception){ error="暂时无法获取版本，请稍后重试" }
      finally { if(job===coroutineContext[kotlinx.coroutines.Job]) job=null }
    }
    job?.start()
  }
  ModalBottomSheet(onDismissRequest=dismiss,sheetState=rememberModalBottomSheetState(skipPartiallyExpanded=true),
    shape=RoundedCornerShape(topStart=28.dp,topEnd=28.dp),containerColor=MaterialTheme.colorScheme.surface,
    scrimColor=MaterialTheme.colorScheme.scrim.copy(alpha=.42f),
    dragHandle={Box(Modifier.fillMaxWidth().height(24.dp),contentAlignment=Alignment.Center){
      Box(Modifier.width(40.dp).height(4.dp).background(MusicVisual.caption.copy(alpha=.45f),CircleShape))
    }}) {
    BackHandler(page>0){back()}
    Column(Modifier.fillMaxWidth().heightIn(max=560.dp).imePadding().padding(horizontal=24.dp)) {
      Row(Modifier.fillMaxWidth().heightIn(min=72.dp),verticalAlignment=Alignment.CenterVertically) {
        if(page>0) MusicAction(R.drawable.ms_back,"返回",visual=20.dp){back()}
        else {
          MusicCover(R.drawable.ms_cover_empty,Modifier.size(48.dp),artwork=track.artworkPath)
          Spacer(Modifier.width(12.dp))
        }
        Column(Modifier.weight(1f)) {
          MusicLabel(when(page){1->"查找 B 站版本";2->"选择分集或章节";else->track.title},size=20,line=28,weight=500)
          SourceHint(if(page>0)"先试听，再决定是否绑定" else listOf(track.artist,musicTime(track.durationMs/1000))
            .filter{it.isNotBlank() && it!="0:00"}.joinToString(" · "))
        }
      }
      if(page==0) {
        Column(Modifier.fillMaxWidth().verticalScroll(rememberScrollState()).padding(bottom=20.dp)) {
          Spacer(Modifier.height(12.dp))
          MusicLabel(if(prompt)"这是你想听的版本吗？" else "当前播放来源",size=16,line=24,weight=500)
          Spacer(Modifier.height(12.dp))
          Column(Modifier.fillMaxWidth().background(MusicVisual.surface,RoundedCornerShape(16.dp)).padding(16.dp)) {
            MusicLabel(source,size=16,line=24,weight=500,maxLines=2)
            if(!platformName.isNullOrBlank()) {
              Spacer(Modifier.height(4.dp))
              MusicLabel("来源平台 · $platformName",size=14,line=22)
            }
            if(detail.isNotBlank()) SourceHint(detail,3)
          }
          Spacer(Modifier.height(16.dp))
          Row(Modifier.fillMaxWidth(),horizontalArrangement=Arrangement.spacedBy(12.dp)) {
            primary?.let { SourceButton(it.title,Modifier.weight(1f),true,onClick=it.invoke) }
            secondary?.let { SourceButton(it.title,Modifier.weight(1f),onClick=it.invoke) }
          }
          if(prompt) SourceRow("暂不判断",height=56,checked=false,onClick=dismiss)
          else {
            if(lookup!=null) SourceRow("手动绑定音源","搜索其他版本或粘贴 B 站视频链接") { page=1;search() }
            actions.forEach { SourceRow(it.title,height=56,onClick=it.invoke) }
          }
        }
      } else {
        if(page==1) Row(Modifier.fillMaxWidth(),verticalAlignment=Alignment.CenterVertically) {
          BasicTextField(query,{query=it.take(512);videos=emptyList();error=""},
            Modifier.weight(1f).background(MusicVisual.surface,RoundedCornerShape(12.dp)).padding(14.dp),
            keyboardOptions=androidx.compose.foundation.text.KeyboardOptions(imeAction=androidx.compose.ui.text.input.ImeAction.Search),
            keyboardActions=androidx.compose.foundation.text.KeyboardActions(onSearch={search()}),
            enabled=!busy,singleLine=true,textStyle=TextStyle(fontFamily=MusicVisual.chinese,fontSize=16.sp,color=MusicVisual.ink),
            decorationBox={input->Row(verticalAlignment=Alignment.CenterVertically) {
              Box(Modifier.weight(1f)){if(query.isBlank())SourceHint("歌名、BV 号或视频链接");input()}
              if(query.isNotBlank()) MusicLabel("清空",Modifier.clickable(enabled=!busy){query="";videos=emptyList();error=""},size=13,color=MusicVisual.secondary)
            }})
          Spacer(Modifier.width(8.dp))
          SourceButton("搜索",Modifier.width(80.dp),true,!busy && query.isNotBlank()){search()}
        }
        if(busy) SourceHint("正在查找…")
        if(error.isNotEmpty()) SourceHint(error,2)
        androidx.compose.foundation.lazy.LazyColumn(Modifier.fillMaxWidth().weight(1f,fill=false).padding(vertical=12.dp)) {
          val rows=if(page==1) videos else parts
          items(rows.size) { i ->
            val row=rows[i]
            Row(Modifier.fillMaxWidth().clickable(enabled=!busy){
              if(page==1)search(row.index) else listen(row.index)
            }.heightIn(min=72.dp).padding(vertical=10.dp),verticalAlignment=Alignment.CenterVertically) {
              Column(Modifier.weight(1f)) {
                MusicLabel(row.title,size=16,line=22,maxLines=2)
                SourceHint(row.detail)
              }
              Spacer(Modifier.width(12.dp))
              if(page==1)MusicAsset(R.drawable.ms_chevron_black,Modifier.size(20.dp))
              else MusicLabel("试听",size=15,line=22,weight=500)
            }
          }
        }
      }
    }
  }
}
