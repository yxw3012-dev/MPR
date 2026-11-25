/* SPDX-License-Identifier: AGPL-3.0-or-later */
package app.infinity.mpvz.music

import android.webkit.CookieManager
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.Alignment
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.viewmodel.compose.viewModel
import app.infinity.mpvz.presentation.Screen
import app.infinity.mpvz.ui.icons.Icon
import app.infinity.mpvz.ui.icons.Icons
import app.infinity.mpvz.ui.utils.LocalBackStack
import kotlinx.coroutines.*
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.*
import app.infinity.mpvz.ui.preferences.PreferenceCard
import app.infinity.mpvz.ui.preferences.PreferenceDivider
import app.infinity.mpvz.ui.preferences.PreferenceSectionHeader
import app.infinity.mpvz.ui.preferences.OriginalSettingsPage
import app.infinity.mpvz.ui.preferences.SettingsCategory
import app.infinity.mpvz.ui.preferences.SettingsCategoryScreen
import app.infinity.mpvz.ui.preferences.components.SwitchPreference
import me.zhanghai.compose.preference.ListPreference
import me.zhanghai.compose.preference.Preference
import androidx.compose.ui.text.AnnotatedString

@OptIn(ExperimentalMaterial3Api::class)
@Composable fun MusicSettingsContent(selectedSection: Int = -1){
  val titles = listOf("音源管理", "播放与音质", "自动换源", "平台账号", "音乐缓存", "显示布局", "高级选项")
  if (selectedSection == -1) {
    SettingsCategoryScreen(SettingsCategory.MUSIC).Content()
    return
  }

  val vm:OnlineMusicViewModel=viewModel(key="online-music-settings")
  val repo=vm.repo;val sources by repo.sources.collectAsState();val options by repo.options.collectAsState()
  val accountLabels by repo.accountLabels.collectAsState()
  val accounts by repo.accounts.collectAsState()
  val busy by vm.working.collectAsState();val message by vm.message.collectAsState();val scope=rememberCoroutineScope()
  val stack=LocalBackStack.current;val snack=remember{SnackbarHostState()}
  var urlDialog by remember{mutableStateOf(false)};var url by remember{mutableStateOf("")}
  var deleting by remember{mutableStateOf<MusicSource?>(null)}
  var lockedAction by remember{mutableStateOf<Pair<String,String>?>(null)}
  fun sourceAction(id:String,action:String,unlock:Boolean=false) {
    vm.perform {
      try {
        val result=when(action){
          "disable"->repo.changeSource(id,false,unlockLockedSource=unlock)
          "revoke"->repo.revokeSourceAuthorization(id,unlock)
          "delete"->repo.deleteSource(id,unlock)
          else->repo.changeSource(id,true)
        }
        if(result.cleanupPending)if(result.sourceRemoved)"音源已移除，部分文件待后台清理" else "音源状态已更新，部分临时文件待清理"
        else if(result.sourceRemoved)if(result.changed)"音源已移除并清理" else "音源已不存在，残留文件已清理"
        else if(result.changed)"音源操作已完成" else if(result.invalidatedWork)"当前状态未变，旧预览已失效" else "当前状态无需更改"
      }catch(error:MusicSourceLockedException){lockedAction=id to action;"请确认是否同时解除固定音源"}
    }
  }
  var sourcePreview by remember{mutableStateOf<MusicSourceCandidate?>(null)}
  var closingPreview by remember{mutableStateOf(false)}
  var confirmation by remember{mutableStateOf("")}
  var executionConsent by remember{mutableStateOf(false)}
  var networkConsent by remember{mutableStateOf(false)}
  var httpConsent by remember{mutableStateOf(false)}
  DisposableEffect(sourcePreview?.id) {
    val id=sourcePreview?.id
    onDispose { if(id!=null)repo.discardCandidate(id) }
  }
  suspend fun present(candidate:MusicSourceCandidate):String {
    try {
      val checked=repo.previewCandidate(candidate.id)
      currentCoroutineContext().ensureActive()
      sourcePreview=checked;confirmation="";executionConsent=false;networkConsent=false;httpConsent=false
      return "静态预览未执行脚本；安装、授权与启用分别确认"
    } catch(error:Throwable) {
      withContext(NonCancellable){repo.cancelCandidate(candidate.id)}
      throw error
    }
  }
  fun closeSourcePreview() {
    val candidate=sourcePreview ?: return
    if(closingPreview)return
    closingPreview=true
    scope.launch {
      try{repo.cancelCandidate(candidate.id);sourcePreview=null}
      catch(error:Exception){vm.message.value=OnlineMusicRepository.safeMessage(error)}
      finally{closingPreview=false}
    }
  }
  val section = selectedSection
  var refreshAccounts by remember{mutableIntStateOf(0)}
  var accountInput by remember{mutableStateOf<String?>(null)};var cookie by remember{mutableStateOf("")}
  var playlists by remember{mutableStateOf<JsonArray?>(null)}
  val picker=rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()){uri->if(uri!=null)vm.perform{present(repo.importUri(uri))}}
  LaunchedEffect(message){message?.let{vm.message.value=null;snack.showSnackbar(it)}}
  fun change(value:MusicOptionsPatch){scope.launch{try{repo.patchOptions(value)}catch(e:Exception){vm.message.value=OnlineMusicRepository.safeMessage(e)}}}
  OriginalSettingsPage(titles.getOrElse(section){"音乐设置"}, snackbarHost = { SnackbarHost(snack) }) {
    if (busy) item {
      Row(Modifier.fillMaxWidth().padding(horizontal=16.dp),verticalAlignment=Alignment.CenterVertically){
        LinearProgressIndicator(Modifier.weight(1f));TextButton(onClick=vm::cancelAction){Text("取消等待")}
      }
    }
    item { PreferenceSectionHeader(titles.getOrElse(section){"音乐设置"}) }
        if(section==0){
          item{Row(Modifier.fillMaxWidth().padding(horizontal=16.dp),horizontalArrangement=Arrangement.spacedBy(12.dp)){
            OutlinedButton(enabled=!busy,onClick={picker.launch(arrayOf("*/*"))},modifier=Modifier.weight(1f)){Text("本地文件")}
            OutlinedButton(enabled=!busy,onClick={url="";urlDialog=true},modifier=Modifier.weight(1f)){Text("音源链接")}
          }}
          if(sources.isEmpty())item{Text("尚未安装音源。先静态预览，再确认安装；安装后默认停用，需要明确授权后手动启用。",Modifier.padding(16.dp),color=MaterialTheme.colorScheme.onSurfaceVariant)}
          items(sources,key={it.id}){source->
            PreferenceCard {
              SwitchPreference(value=source.enabled,enabled=!busy,onValueChange={enabled->sourceAction(source.id,if(enabled)"enable" else "disable")},
                title={Text(source.name,maxLines=2,overflow=TextOverflow.Ellipsis)},summary={Text(source.version+" · "+source.status+"\n"+source.platforms.keys.map{musicPlatforms[it]?:it}.joinToString(" / "),color=MaterialTheme.colorScheme.outline)})
              FlowRow(Modifier.fillMaxWidth().padding(horizontal=8.dp),horizontalArrangement=Arrangement.spacedBy(4.dp)){
                TextButton(enabled=!busy,onClick={vm.perform{present(repo.checkSource(source))}}){Text("检查 / 授权")}
                TextButton(enabled=!busy,onClick={vm.perform{present(repo.update(source))}}){Text("检查更新")}
                TextButton(enabled=!busy&&source.authorization!=null,onClick={sourceAction(source.id,"revoke")}){Text("撤销授权")}
                TextButton(enabled=!busy&&sources.indexOf(source)>0,onClick={vm.perform{if(repo.changeSource(source.id,move=-1).changed)"已提高优先级" else "已经位于首位"}}){Text("上移")}
                TextButton(enabled=!busy,onClick={deleting=source}){Text("删除",color=MaterialTheme.colorScheme.error)}
              }
            }
          }
          item{Text("历史音源需重新明确授权。静态检查与更新预览不运行脚本；启用时进行受限初始化，成功不代表已验证实际播放。",Modifier.padding(16.dp),style=MaterialTheme.typography.bodySmall,color=MaterialTheme.colorScheme.onSurfaceVariant)}
        }
        if(section==1){
          item{PreferenceCard { MusicChoiceRow("优先音质",options.quality,linkedMapOf("128k" to "标准 · 128k","320k" to "高品质 · 320k","flac" to "无损 · FLAC","flac24bit" to "24 bit · FLAC","hires" to "Hi-Res")){change(MusicOptionsPatch(quality=it))}}}
          item{PreferenceCard { MusicChoiceRow("解析音源",options.lockedSource,linkedMapOf("" to "自动 · 按音源顺序")+sources.filter{it.enabled && runCatching{it.requireAuthorization()}.isSuccess}.associate{it.id to it.name}){change(MusicOptionsPatch(lockedSource=it))}}}

          item{PreferenceCard { SettingsSwitch("音质不可用时降级","依次尝试较低音质，实际规格以播放文件为准",options.downgrade){change(MusicOptionsPatch(downgrade=it))}}}
          item{Text("播放、切歌和下载时自动解析；过期或失效链接会重新获取。",Modifier.padding(16.dp),color=MaterialTheme.colorScheme.onSurfaceVariant)}

        }
        if(section==2){
          item{PreferenceCard { SettingsSwitch("启用自动换源","解析失败后尝试下一个可用音源",options.autoSwitch){change(MusicOptionsPatch(autoSwitch=it))}}}

          item{PreferenceCard { SettingsSwitch("允许跨平台匹配","同平台失败后，核对歌名、歌手和时长再尝试其他平台；固定音源时不跨平台",options.crossPlatform){change(MusicOptionsPatch(crossPlatform=it))}}}
        }
        if(section==3){
          item{Text("账号用于平台个人内容，音源脚本无法读取这里保存的登录凭据。",Modifier.padding(16.dp),color=MaterialTheme.colorScheme.onSurfaceVariant)}
          items(listOf("wy","tx","kg")){p->
            val label=accountLabels[p].orEmpty()
            PreferenceCard {
            Preference(title={Text(musicPlatforms[p].orEmpty())},summary={Text(if(label.isBlank())"尚未登录" else (accounts[p]?.nickname?.takeIf{it.isNotBlank()}?:"已保存登录信息")+if(accounts[p]?.verified==true)" · 已验证"else " · 待验证")})
            PreferenceDivider()
            FlowRow(Modifier.fillMaxWidth().padding(horizontal=12.dp),horizontalArrangement=Arrangement.spacedBy(6.dp),verticalArrangement=Arrangement.spacedBy(4.dp)){
              TextButton(enabled=!busy,onClick={stack.add(MusicAccountLoginScreen(p,true))}){Text("手机号登录")}
              TextButton(enabled=!busy,onClick={stack.add(MusicAccountLoginScreen(p))}){Text("网页登录")}
              TextButton(enabled=!busy&&label.isNotBlank(),onClick={vm.perform{repo.refreshAccount(p);"已验证账号状态"}}){Text("验证状态")}
              TextButton(enabled=!busy,onClick={cookie="";accountInput=p}){Text("导入登录信息")}
              TextButton(enabled=!busy&&label.isNotBlank(),onClick={vm.perform{repo.logout(p);clearPlatformCookies(p);refreshAccounts++;"已退出账号"}}){Text("退出")}
            }
            }
          }
          item{TextButton(enabled=!busy&&accountLabels["wy"].orEmpty().isNotBlank(),onClick={vm.perform{playlists=repo.accountPlaylists();"已读取网易云歌单"}},modifier=Modifier.padding(horizontal=12.dp)){Text("查看网易云账号歌单")}}
          item{TextButton(enabled=!busy&&accountLabels["wy"].orEmpty().isNotBlank(),onClick={stack.add(MusicAccountSongsScreen("daily","网易云每日推荐"))},modifier=Modifier.padding(horizontal=12.dp)){Text("网易云每日推荐")}}
        }
        if (section == 2) item { PreferenceCard { Preference(title={Text("高级选项")}, summary={Text("超时与最多尝试次数",color=MaterialTheme.colorScheme.outline)},
          onClick={stack.add(MusicSettingsDetailScreen(6))}) } }
        if (section == 6) {
          item{PreferenceCard { MusicChoiceRow("单次解析超时",options.timeoutSeconds.toString(),listOf(5,10,15,20,30).associate{it.toString() to "$it 秒"}){change(MusicOptionsPatch(timeoutSeconds=it.toInt()))}}}
          item{PreferenceCard { MusicChoiceRow("最多解析尝试",options.attempts.toString(),(1..5).associate{it.toString() to "$it 次"}){change(MusicOptionsPatch(attempts=it.toInt()))}}}
        }
        if (section == 4) {
          item{PreferenceCard { MusicChoiceRow("歌曲缓存容量",options.audioCacheMb.toString(),linkedMapOf("0" to "关闭","128" to "128 MB","256" to "256 MB","512" to "512 MB","1024" to "1 GB")){change(MusicOptionsPatch(audioCacheMb=it.toInt()))}}}
          item{Text("优先播放已下载歌曲和完整缓存；容量用满后清理较早使用的缓存。主动下载的文件单独保留。",Modifier.padding(16.dp),style=MaterialTheme.typography.bodySmall,color=MaterialTheme.colorScheme.onSurfaceVariant)}
        item{HorizontalDivider(Modifier.padding(vertical=12.dp))}
        item { PreferenceCard { Preference(title={Text("清理音乐缓存")},summary={Text("清理搜索、链接、封面、歌曲与平台歌单缓存，保留下载文件、音源、账号和收藏",color=MaterialTheme.colorScheme.outline)},enabled=!busy,onClick={vm.perform{repo.clearCaches();"音乐缓存已清理"}}) } }
        }
  }
  if(urlDialog)AlertDialog(onDismissRequest={urlDialog=false},title={Text("从链接预览音源")},text={OutlinedTextField(value=url,onValueChange={url=it},label={Text("音源 JS 地址")},singleLine=false,modifier=Modifier.fillMaxWidth())},confirmButton={TextButton(enabled=url.isNotBlank(),onClick={urlDialog=false;val u=url;url="";vm.perform{present(repo.importUrl(u))}}){Text("获取预览")}},dismissButton={TextButton(onClick={urlDialog=false}){Text("取消")}})
  sourcePreview?.let{candidate->
    if(confirmation.isNotEmpty()) {
      val authorizing=confirmation=="authorize"
      AlertDialog(onDismissRequest={if(!busy)confirmation=""},title={Text(if(authorizing)"明确授权音源" else "确认安装（默认停用）")},
        text={Column(Modifier.heightIn(max=440.dp).verticalScroll(rememberScrollState()),verticalArrangement=Arrangement.spacedBy(8.dp)){
          Text(candidate.name+" · "+candidate.version)
          Text("SHA-256："+candidate.sha256,style=MaterialTheme.typography.bodySmall)
          if(authorizing) {
            Text("授权仅对这个内容摘要和当前权限策略有效。不会提供 App 文件或平台登录凭据。授权后仍需手动启用，才会执行脚本并检查 LX 声明。",style=MaterialTheme.typography.bodySmall)
            Row(verticalAlignment=Alignment.CenterVertically){Checkbox(executionConsent,{executionConsent=it});Text("允许执行此摘要的脚本",Modifier.weight(1f))}
            Row(verticalAlignment=Alignment.CenterVertically){Checkbox(networkConsent,{networkConsent=it;if(!it)httpConsent=false});Text("允许访问公网（包括获取音频）",Modifier.weight(1f))}
            Row(verticalAlignment=Alignment.CenterVertically){Checkbox(httpConsent,{httpConsent=it},enabled=networkConsent);Text("额外允许不加密 HTTP",Modifier.weight(1f))}
            Text("默认仅 HTTPS 标准端口；禁止内网、回环、代理和自动跳转，受请求与资源额度限制。可能与部分音源不兼容。",style=MaterialTheme.typography.bodySmall)
          } else Text("只复制已预览内容，不运行、不授权、不自动启用。",style=MaterialTheme.typography.bodySmall)
        }},confirmButton={TextButton(enabled=!busy&&(!authorizing||executionConsent),onClick={
          vm.perform {
            if(authorizing) {
              repo.authorizeCandidate(candidate.id,candidate.sha256,MusicSourcePermissions(networkConsent,httpConsent))
              repo.cancelCandidate(candidate.id);sourcePreview=null;confirmation=""
              "授权已保存；请手动启用以进行受限初始化"
            } else {
              repo.confirmInstall(candidate.id,candidate.sha256);sourcePreview=null;confirmation=""
              "已安装，默认停用；请检查并明确授权"
            }
          }
        }){Text(if(authorizing)"保存授权（不执行）" else "确认安装")}},dismissButton={TextButton(enabled=!busy,onClick={confirmation=""}){Text("返回预览")}})
    } else AlertDialog(onDismissRequest=::closeSourcePreview,title={Text("音源静态预览")},
      text={Column(Modifier.heightIn(max=440.dp).verticalScroll(rememberScrollState()),verticalArrangement=Arrangement.spacedBy(10.dp)){
        Text(candidate.notice,style=MaterialTheme.typography.bodySmall)
        Text("名称：${candidate.name}\n版本：${candidate.version}\n大小：${candidate.sizeBytes} 字节\n类型：${candidate.kind}")
        Text("SHA-256：\n${candidate.sha256}",style=MaterialTheme.typography.bodySmall)
        if(candidate.originalUrl.isNotBlank())Text("原始来源：${candidate.originalUrl}",style=MaterialTheme.typography.bodySmall)
        if(candidate.finalUrl.isNotBlank())Text("最终来源：${candidate.finalUrl}",style=MaterialTheme.typography.bodySmall)
        Text(if(candidate.duplicateSourceIds.isEmpty())"与已安装音源无相同内容" else "与已安装音源重复（${candidate.duplicateSourceIds.size} 项）；未覆盖现有音源",style=MaterialTheme.typography.bodySmall)
        candidate.installedDigestMatches?.let{matches->Text(if(matches)"已安装文件与登记摘要一致" else "已安装文件与登记摘要不一致，请勿将此预览视为验证通过",style=MaterialTheme.typography.bodySmall)}
        Text("支持平台、音质与接口兼容性：未知，未运行初始化。",style=MaterialTheme.typography.bodySmall)
      }},confirmButton={
        when {
          candidate.kind=="已安装文件静态检查" && candidate.installedDigestMatches!=false -> TextButton(enabled=!busy&&!closingPreview,onClick={confirmation="authorize"}){Text("设置授权")}
          candidate.kind in listOf("本地文件","链接文件") && candidate.duplicateSourceIds.isEmpty() -> TextButton(enabled=!busy&&!closingPreview,onClick={confirmation="install"}){Text("安装（默认停用）")}
        }
      },dismissButton={TextButton(enabled=!busy&&!closingPreview,onClick=::closeSourcePreview){Text("关闭并清理")}})
  }
  lockedAction?.let{(id,action)->AlertDialog(onDismissRequest={lockedAction=null},title={Text("同时解除固定音源？")},
    text={Text("此音源当前被固定。继续将解除固定，并完成本次停用、撤销或移除操作；之后允许按自动模式选择音源。")},
    confirmButton={TextButton(enabled=!busy,onClick={lockedAction=null;sourceAction(id,action,true)}){Text("解除固定并继续")}},
    dismissButton={TextButton(onClick={lockedAction=null}){Text("取消")}})}
  deleting?.let{source->AlertDialog(onDismissRequest={deleting=null},title={Text("删除音源？")},text={Text(source.name+" 将从本应用移除，已下载歌曲和收藏会保留。")},confirmButton={TextButton(onClick={deleting=null;sourceAction(source.id,"delete")}){Text("删除")}},dismissButton={TextButton(onClick={deleting=null}){Text("取消")}})}
  accountInput?.let{p->AlertDialog(onDismissRequest={accountInput=null;cookie=""},title={Text("导入 ${musicPlatforms[p]} 登录信息")},text={OutlinedTextField(value=cookie,onValueChange={cookie=it},label={Text("Cookie")},visualTransformation=PasswordVisualTransformation(),modifier=Modifier.fillMaxWidth())},confirmButton={TextButton(onClick={val c=cookie;cookie="";accountInput=null;vm.perform{val result=repo.saveAccount(p,c);refreshAccounts++;result}}){Text("保存")}},dismissButton={TextButton(onClick={cookie="";accountInput=null}){Text("取消")}})}
  playlists?.let{list->ModalBottomSheet(onDismissRequest={playlists=null}){
    Text("网易云账号歌单 · ${list.size}",Modifier.padding(16.dp),style=MaterialTheme.typography.titleMedium)
    LazyColumn(Modifier.fillMaxWidth().weight(1f,false),contentPadding=PaddingValues(bottom=24.dp)){
      items(list.size){i->val p=list[i].jsonObject;ListItem(headlineContent={Text(p["name"]?.jsonPrimitive?.content.orEmpty())},supportingContent={Text("${p["trackCount"]?.jsonPrimitive?.content?:"0"} 首")},modifier=Modifier.clickable{playlists=null;stack.add(MusicAccountSongsScreen(p["id"]?.jsonPrimitive?.content.orEmpty(),p["name"]?.jsonPrimitive?.content.orEmpty()))})}
    }
  }}
}

@Serializable data class MusicSettingsDetailScreen(val section: Int) : Screen {
  @Composable override fun Content() { MusicSettingsContent(section) }
}

@Composable private fun SettingsSwitch(title:String,summary:String,value:Boolean,onChange:(Boolean)->Unit){
  SwitchPreference(value=value,onValueChange=onChange,title={Text(title)},summary={Text(summary,color=MaterialTheme.colorScheme.outline)})
}
@Composable fun MusicChoiceRow(title:String,value:String,choices:Map<String,String>,onChange:(String)->Unit){
  ListPreference(value=value,onValueChange=onChange,values=choices.keys.toList(),
    valueToText={AnnotatedString(choices[it]?:it)},title={Text(title)},
    summary={Text(choices[value]?:"请选择",color=MaterialTheme.colorScheme.outline)})
}

internal fun platformHosts(p:String)=when(p){"wy"->listOf("music.163.com");"tx"->listOf("y.qq.com","qq.com");else->listOf("kugou.com","m.kugou.com","www.kugou.com")}
internal fun clearPlatformCookies(p:String){val manager=CookieManager.getInstance();for(host in platformHosts(p)){manager.getCookie("https://$host")?.split(';')?.forEach{v->val name=v.substringBefore('=').trim();manager.setCookie("https://$host","$name=; Max-Age=0; Path=/")}};manager.flush()}

