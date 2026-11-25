/* SPDX-License-Identifier: AGPL-3.0-or-later */
package app.infinity.mpvz.music

import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.font.FontWeight
import app.infinity.mpvz.R
import app.infinity.mpvz.ui.browser.music.musicHomeFade
import app.infinity.mpvz.ui.browser.music.musicPress
import app.infinity.mpvz.ui.browser.music.musicTint
import coil3.compose.AsyncImage
import androidx.compose.foundation.clickable
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.lazy.rememberLazyListState
import kotlinx.coroutines.delay
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.lifecycle.viewmodel.compose.viewModel
import app.infinity.mpvz.ui.components.SearchHeader
import app.infinity.mpvz.ui.components.SearchEmptyState
import app.infinity.mpvz.ui.browser.components.BrowserTopBar
import app.infinity.mpvz.ui.browser.selection.SelectionState
import app.infinity.mpvz.presentation.Screen
import app.infinity.mpvz.ui.browser.LocalNavigationBarHeight
import app.infinity.mpvz.ui.icons.Icon
import app.infinity.mpvz.ui.icons.Icons
import app.infinity.mpvz.ui.utils.LocalBackStack
import app.infinity.mpvz.ui.utils.popSafely
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.launch
import kotlinx.serialization.Serializable

private data class PlatformAction(val key: String, val title: String, val description: String, val login: Boolean = true)
private fun platformActions(platform: String): List<PlatformAction> {
  val main = listOf(
    PlatformAction("liked", "我喜欢", "平台喜欢的歌曲"),
    PlatformAction("my", "我的歌单", "自己创建的歌单"),
    PlatformAction("daily", "每日推荐", if (platform == "tx") "今日私享" else "每天更新"),
    PlatformAction("sub", "收藏歌单", "关注或收藏的歌单"),
  )
  return main + when (platform) {
    "wy" -> listOf(PlatformAction("albums", "收藏专辑", "保存的专辑"), PlatformAction("artists", "收藏歌手", "关注的歌手"),
      PlatformAction("fm", "私人 FM", "个性化推荐"), PlatformAction("heartbeat", "心动模式", "智能推荐队列"), PlatformAction("new", "最新专辑", "发现新音乐", false), PlatformAction("cloud", "云盘", "浏览已上传的歌曲"))
    "tx" -> listOf(PlatformAction("albums", "收藏专辑", "收藏的专辑"), PlatformAction("recommend", "推荐歌单", "精选歌单内容", false))
    else -> emptyList()
  }
}
private fun platformName(platform: String) = when (platform) { "wy" -> "网易云音乐"; "tx" -> "QQ 音乐"; else -> "酷狗音乐" }
private fun actionIcon(key: String) = when (key) {
  "liked", "heartbeat" -> Icons.RoundedFilled.Favorite
  "albums", "new" -> Icons.RoundedFilled.NewReleases
  "artists" -> Icons.RoundedFilled.Person
  "cloud" -> Icons.RoundedFilled.CloudDownload
  "daily" -> Icons.RoundedFilled.CalendarToday
  "fm" -> Icons.RoundedFilled.PlayCircle
  else -> Icons.RoundedFilled.QueueMusic
}
private fun actionAccent(key: String) = when (key) {
  "liked" -> Color(0xFFB45D68); "my" -> Color(0xFF527DA8); "daily" -> Color(0xFFB77D35); else -> Color(0xFF548875)
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable fun MusicPlatformsContent(platform: String, onPlatformChange: (String) -> Unit, state: LazyListState) {
  val context = LocalContext.current; val repo = remember { OnlineMusic.get(context) }
  val stack = LocalBackStack.current; val scope = rememberCoroutineScope()
  var switching by remember { mutableStateOf(false) }
  val accounts by repo.accounts.collectAsState(); val labels by repo.accountLabels.collectAsState()
  var messages by remember { mutableStateOf(emptyMap<String, String>()) }
  var refreshing by remember { mutableStateOf(emptySet<String>()) }
  var failures by remember { mutableStateOf(emptySet<String>()) }
  var checked by remember { mutableStateOf(emptySet<String>()) }
  val account = accounts[platform]; val logged = labels[platform].orEmpty().isNotBlank()
  val actions = remember(platform) { platformActions(platform) }
  suspend fun refresh(selected: String, explicit: Boolean) {
    if (selected in refreshing) return
    refreshing = refreshing + selected
    try {
      repo.refreshAccount(selected)
      checked = checked + selected
      failures = failures - selected
      messages = messages - selected
      if (explicit) messages = messages + (selected to "账号信息已更新")
    } catch (e: CancellationException) { throw e }
    catch (e: Exception) { failures = failures + selected; messages = messages + (selected to OnlineMusicRepository.safeMessage(e)) }
    finally { refreshing = refreshing - selected }
  }
  LaunchedEffect(platform, logged) { if (logged) refresh(platform, false) }
  val expired = logged && (messages[platform].orEmpty().let { text ->
    listOf("登录已失效", "登录已过期", "未登录", "登录失效", "token已失效").any { text.contains(it, true) }
  } || platform in checked && account?.verified == false && platform !in refreshing && platform !in failures)

  fun open(action: PlatformAction) {
    if (action.login && !logged) stack.add(MusicAccountLoginScreen(platform))
    else stack.add(PlatformContentScreen(platform, action.key, action.title))
  }
  val bottom = LocalNavigationBarHeight.current
  LazyColumn(Modifier.fillMaxSize().then(musicHomeFade()), state = state,
    contentPadding = PaddingValues(start = 16.dp, end = 16.dp, top = 16.dp, bottom = bottom + 24.dp),
    verticalArrangement = Arrangement.spacedBy(10.dp)) {
    item(key = "account") {
      Surface(color = MaterialTheme.colorScheme.surfaceContainerLow, shape = RoundedCornerShape(20.dp)) {
        Row(Modifier.fillMaxWidth().padding(start = 16.dp, end = 12.dp, top = 14.dp, bottom = 14.dp), verticalAlignment = Alignment.CenterVertically) {
          Row(Modifier.weight(1f).clip(RoundedCornerShape(12.dp)).clickable { switching = true }.padding(vertical = 4.dp),
            verticalAlignment = Alignment.CenterVertically) {
            PlatformLogo(platform, Modifier.size(48.dp))
            Spacer(Modifier.width(12.dp))
            Column(Modifier.weight(1f)) {
              Row(verticalAlignment = Alignment.CenterVertically) {
                Text(platformName(platform), Modifier.weight(1f, fill = false), style = MaterialTheme.typography.titleSmall, fontWeight = FontWeight.SemiBold, maxLines = 1, overflow = TextOverflow.Ellipsis)
                val status = when { !logged -> "未登录"; expired -> "登录失效"; platform in failures -> "平台请求异常"; account?.verified == true -> "登录有效"; else -> "待验证" }
                val dot = when { !logged -> MaterialTheme.colorScheme.onSurfaceVariant; expired -> Color(0xFFC54B4B); platform in failures -> Color(0xFFC54B4B); account?.verified == true -> Color(0xFF39945B); else -> MaterialTheme.colorScheme.onSurfaceVariant }
                Box(Modifier.padding(start = 7.dp).size(7.dp).background(dot, CircleShape).semantics { contentDescription = if (platform in failures) "$status，点击查看原因" else status })
              }
              Text(if (logged) account?.nickname?.takeIf { it.isNotBlank() } ?: "已保存登录信息" else "未登录",
                style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant, maxLines = 1, overflow = TextOverflow.Ellipsis)
            }
          }
          IconButton(onClick = { if (logged) switching = true else stack.add(MusicAccountLoginScreen(platform)) }) {
            PlatformAvatar(if (logged) account?.avatar else null, platform, Modifier.size(44.dp), "账号头像")
          }

        }
      }
    }
    item { Text("主要功能", Modifier.padding(top = 8.dp, bottom = 2.dp), style = MaterialTheme.typography.titleSmall, color = MaterialTheme.colorScheme.onSurfaceVariant, fontWeight = FontWeight.Medium) }
    items(actions.take(4).chunked(2), key = { it.first().key }) { pair ->
      Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(10.dp)) {
        pair.forEach { action -> PlatformMainAction(action, logged, Modifier.weight(1f)) { open(action) } }
      }
    }
    if (actions.size > 4) {
      item { Text("更多功能", Modifier.padding(top = 14.dp, bottom = 2.dp), style = MaterialTheme.typography.titleSmall, color = MaterialTheme.colorScheme.onSurfaceVariant, fontWeight = FontWeight.Medium) }
      items(actions.drop(4), key = { it.key }) { action ->
        Column { Row(Modifier.fillMaxWidth().clip(RoundedCornerShape(12.dp)).clickable { open(action) }
          .heightIn(min = 64.dp).padding(horizontal = 2.dp, vertical = 8.dp), verticalAlignment = Alignment.CenterVertically) {
          Box(Modifier.size(38.dp).background(MaterialTheme.colorScheme.surfaceContainerLow, RoundedCornerShape(12.dp)), contentAlignment = Alignment.Center) {
            Icon(actionIcon(action.key), null, Modifier.size(22.dp), tint = MaterialTheme.colorScheme.onSurfaceVariant)
          }
          Spacer(Modifier.width(12.dp))
          Column(Modifier.weight(1f)) {
            Text(action.title, style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
            Text(if (action.login && !logged) "登录后查看" else action.description, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant,
              maxLines = 1, overflow = TextOverflow.Ellipsis)
          }
          Icon(Icons.RoundedFilled.ChevronRight, null, Modifier.size(18.dp), tint = MaterialTheme.colorScheme.onSurfaceVariant)
        }
          app.infinity.mpvz.ui.components.QuietListDivider()
        }
      }
    }
  }
  if (switching) ModalBottomSheet(onDismissRequest = { switching = false }, containerColor = MaterialTheme.colorScheme.surface,
    shape = RoundedCornerShape(topStart = 28.dp, topEnd = 28.dp)) {
    Text("切换平台 / 账号", Modifier.padding(start = 20.dp, end = 20.dp, bottom = 12.dp), style = MaterialTheme.typography.titleLarge)
    Column(Modifier.verticalScroll(rememberScrollState()).navigationBarsPadding().padding(horizontal = 12.dp, vertical = 4.dp)) {
      listOf("wy", "tx", "kg").forEach { p ->
        val saved = labels[p].orEmpty().isNotBlank()
        val selected = platform == p
        Row(Modifier.fillMaxWidth().clip(RoundedCornerShape(16.dp))
          .background(if (selected) MaterialTheme.colorScheme.onSurface.copy(alpha = .045f) else Color.Transparent)
          .selectable(selected = selected, role = Role.RadioButton, onClick = { onPlatformChange(p); switching = false })
          .heightIn(min = 72.dp).padding(horizontal = 12.dp, vertical = 10.dp), verticalAlignment = Alignment.CenterVertically) {
          PlatformAvatar(if (saved) accounts[p]?.avatar else null, p, Modifier.size(46.dp), null)
          Spacer(Modifier.width(12.dp))
          Column(Modifier.weight(1f)) {
            Text(platformName(p), style = MaterialTheme.typography.titleSmall)
            Text(if (saved) accounts[p]?.nickname?.takeIf { it.isNotBlank() } ?: "已保存登录信息" else "未登录",
              style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant, maxLines = 1, overflow = TextOverflow.Ellipsis)
          }
          if (selected) Icon(Icons.RoundedFilled.Check, "当前平台", Modifier.size(22.dp))
        }
      }
      Row(Modifier.fillMaxWidth().clip(RoundedCornerShape(16.dp)).clickable { switching = false; stack.add(MusicSettingsDetailScreen(3)) }
        .heightIn(min = 68.dp).padding(horizontal = 12.dp, vertical = 10.dp), verticalAlignment = Alignment.CenterVertically) {
        Box(Modifier.size(46.dp).background(MaterialTheme.colorScheme.surfaceContainerLow, CircleShape), contentAlignment = Alignment.Center) {
          Icon(Icons.RoundedFilled.Add, null, Modifier.size(22.dp))
        }
        Text("添加账号 / 账号管理", Modifier.padding(start = 12.dp), style = MaterialTheme.typography.titleSmall)
      }
      messages[platform]?.let { message -> Text(message, Modifier.fillMaxWidth().padding(horizontal = 12.dp, vertical = 8.dp),
        style = MaterialTheme.typography.bodySmall, color = if (platform in failures) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.onSurfaceVariant) }
      TextButton(onClick = { switching = false; stack.add(MusicAccountLoginScreen(platform)) }, modifier = Modifier.fillMaxWidth()) { Text(if (logged) "重新登录当前平台" else "登录当前平台") }
      TextButton(enabled = logged && platform !in refreshing, onClick = { switching = false; val selected = platform; scope.launch { refresh(selected, true) } }, modifier = Modifier.fillMaxWidth()) { Text("刷新当前账号") }
      Spacer(Modifier.height(12.dp))
    }
  }
}

@Composable private fun PlatformMainAction(action: PlatformAction, logged: Boolean, modifier: Modifier, onClick: () -> Unit) {
  val accent = actionAccent(action.key)
  val source = remember { MutableInteractionSource() }
  Surface(onClick = onClick, interactionSource = source, modifier = modifier.then(musicPress(source)), shape = RoundedCornerShape(17.dp), color = musicTint(accent)) {
    Row(Modifier.heightIn(min = 84.dp).padding(horizontal = 12.dp, vertical = 12.dp), verticalAlignment = Alignment.CenterVertically) {
      Icon(actionIcon(action.key), null, Modifier.size(24.dp), tint = accent)
      Spacer(Modifier.width(10.dp))
      Column(Modifier.weight(1f)) {
        Text(action.title, style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant, maxLines = 1, overflow = TextOverflow.Ellipsis)
      }
    }
  }
}

@Composable private fun PlatformLogo(platform: String, modifier: Modifier) {
  Image(painterResource(when (platform) { "wy" -> R.drawable.music_platform_wy; "tx" -> R.drawable.music_platform_tx; else -> R.drawable.music_platform_kg }),
    contentDescription = platformName(platform), modifier = modifier.clip(CircleShape), contentScale = ContentScale.Fit)
}

/** Reuses the existing artwork cache; both absent and failed avatar loads fall back. */
@Composable private fun PlatformAvatar(url: String?, platform: String, modifier: Modifier, description: String?) {
  val context = LocalContext.current
  val image by produceState<java.io.File?>(initialValue = null, key1 = url) { value = null; value = url?.let { MusicArtworkStore.resolve(context, it) } }
  var failed by remember(url) { mutableStateOf(false) }
  Box(modifier.clip(CircleShape), contentAlignment = Alignment.Center) {
    if (image != null && !failed) AsyncImage(model = image, contentDescription = description, modifier = Modifier.fillMaxSize(),
      contentScale = ContentScale.Crop, onError = { failed = true })
    else PlatformLogo(platform, Modifier.fillMaxSize())
  }
}

@Serializable data class PlatformContentScreen(val platform:String,val section:String,val title:String,val contentId:String=""):Screen{
  @Composable override fun Content() { PlatformPlaylistContent(platform, section, title, contentId) }
}
