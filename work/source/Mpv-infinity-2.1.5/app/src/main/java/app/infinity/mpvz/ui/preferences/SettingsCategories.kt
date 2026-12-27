/* SPDX-License-Identifier: AGPL-3.0-or-later */
package app.infinity.mpvz.ui.preferences

import androidx.activity.compose.LocalOnBackPressedDispatcherOwner
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListScope
import androidx.compose.material3.*
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import app.infinity.mpvz.BuildConfig
import app.infinity.mpvz.R
import app.infinity.mpvz.music.MusicSettingsDetailScreen
import app.infinity.mpvz.presentation.Screen
import app.infinity.mpvz.ui.icons.Icon
import app.infinity.mpvz.ui.icons.Icons
import app.infinity.mpvz.ui.securefolder.PrivateLibrarySettingsScreen
import app.infinity.mpvz.ui.utils.LocalBackStack
import app.infinity.mpvz.ui.utils.LocalShowSettingsBackArrow
import app.infinity.mpvz.ui.utils.popSafely
import kotlinx.serialization.Serializable
import com.mediaspace.prototype.MprDesign
import me.zhanghai.compose.preference.ProvidePreferenceLocals

@Composable
internal fun rememberSettingsBackAction(): () -> Unit {
  val stack = LocalBackStack.current
  val dispatcher = LocalOnBackPressedDispatcherOwner.current?.onBackPressedDispatcher
  return remember(stack, dispatcher) {
    { if (!stack.popSafely()) dispatcher?.onBackPressed() }
  }
}

/** Uses the upstream settings toolbar, preference locals and card components without a new skin. */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun OriginalSettingsPage(
  title: String,
  snackbarHost: @Composable () -> Unit = {},
  content: LazyListScope.() -> Unit,
) {
  val onBack = rememberSettingsBackAction()
  Scaffold(
    topBar = {
      MprSettingsTopBar(title = {
        Text(title, style = MaterialTheme.typography.titleLarge,
          fontWeight = if(BuildConfig.MEDIA_SPACE_INTEGRATION) FontWeight.SemiBold else FontWeight.ExtraBold, color = MaterialTheme.colorScheme.primary)
      }, navigationIcon = {
        if (LocalShowSettingsBackArrow.current) {
          IconButton(onClick = onBack) {
            Icon(Icons.RoundedFilled.ArrowBack, stringResource(R.string.back), tint = MaterialTheme.colorScheme.secondary)
          }
        }
      })
    }, snackbarHost = snackbarHost,
  ) { padding ->
    ProvidePreferenceLocals {
      LazyColumn(Modifier.fillMaxSize().padding(padding),
        contentPadding = PaddingValues(bottom = if(BuildConfig.MEDIA_SPACE_INTEGRATION) MprDesign.s32 else 28.dp),
        verticalArrangement=Arrangement.spacedBy(0.dp),
        content = content)
    }
  }
}

@Serializable
enum class AdvancedSettingsSection(val title: String) {
  LANGUAGE("应用语言"), BACKUP("备份与恢复"), STORAGE("存储根目录"),
  MPV("播放器高级配置与脚本"), NETWORK("网络"), DATA("数据与缓存"), LOGGING("日志"),
}

@Serializable
data class AdvancedSettingsScreen(val section: AdvancedSettingsSection) : Screen {
  @Composable override fun Content() { AdvancedPreferencesScreen.Content(section) }
}

@Serializable
enum class SettingsCategory(val title: String) {
  MODULES("模块设置"), MUSIC("音乐"), ALBUM("相册"), READING("阅读"),
  LIBRARY("存储与安全"), DATA("数据与缓存"), EXTENSIONS("扩展功能与诊断"), ADVANCED("高级"),
}

internal val settingsAudioTitle =
  if (BuildConfig.MEDIA_SPACE_INTEGRATION) R.string.pref_player_audio_title else R.string.pref_audio
internal val settingsAudioSummary =
  if (BuildConfig.MEDIA_SPACE_INTEGRATION) R.string.pref_player_audio_summary else R.string.pref_audio_summary

internal fun moduleSettingsDestinations(): List<SettingsDestination> = listOf(
  SettingsDestination("音乐", "平台账号、音源与下载", Icons.RoundedFilled.Audiotrack, SettingsCategoryScreen(SettingsCategory.MUSIC)),
  SettingsDestination(
    "相册",
    if (BuildConfig.MEDIA_SPACE_INTEGRATION) "私密相册与视频播放器" else "视频播放、字幕、手势与播放器配置",
    Icons.RoundedFilled.Slideshow,
    SettingsCategoryScreen(SettingsCategory.ALBUM),
  ),
  SettingsDestination("阅读", "字号与夜间阅读", app.infinity.mpvz.ui.icons.MprReadingIcon, SettingsCategoryScreen(SettingsCategory.READING)),
)

@Composable
private fun privateAlbumProtectionDestination() = SettingsDestination(
  title = stringResource(R.string.pref_private_album_protection_title),
  summary = stringResource(R.string.pref_private_album_protection_summary),
  icon = Icons.RoundedFilled.Lock,
  screen = PrivateLibrarySettingsScreen,
)

@Serializable
data class SettingsCategoryScreen(val category: SettingsCategory) : Screen {
  @Composable override fun Content() {
    if (category == SettingsCategory.READING) {
      ReadingPreferencesContent()
      return
    }
    val stack = LocalBackStack.current
    if (category == SettingsCategory.ADVANCED) {
      val groups = advancedMprSettingsSections(MaterialTheme.colorScheme.onSurfaceVariant)
      OriginalSettingsPage(category.title) {
        groups.forEachIndexed { index, section ->
          item { PreferenceSectionHeader(section.title,index=index+1,englishTitle=section.title) }
          item { SettingsDestinationGroup(section,null,{stack.add(it.screen)},Modifier.padding(horizontal=MprDesign.s24)) }
        }
      }
      return
    }
    val entries = when (category) {
      SettingsCategory.MODULES -> moduleSettingsDestinations()
      SettingsCategory.MUSIC -> listOf(
        SettingsDestination("平台与账号", "登录、验证、管理与退出", Icons.RoundedFilled.CloudDone, MusicSettingsDetailScreen(3)),
        SettingsDestination("音源管理", "导入、启用、优先级、检测与更新", Icons.RoundedFilled.Tune, MusicSettingsDetailScreen(0)),
        SettingsDestination("播放与音质", "优先音质、降级与解析音源", Icons.RoundedFilled.Audiotrack, MusicSettingsDetailScreen(1)),
        SettingsDestination("自动换源", "失败重试与跨平台匹配", Icons.RoundedFilled.Tune, MusicSettingsDetailScreen(2)),
        SettingsDestination("下载管理", "已下载与下载中的文件", Icons.RoundedFilled.CloudDownload, app.infinity.mpvz.ui.downloads.DownloadsScreen),
        *(if(BuildConfig.MEDIA_SPACE_INTEGRATION) listOf(SettingsDestination("音乐缓存", "容量、平台歌单缓存与清理", Icons.RoundedFilled.Audiotrack, MusicSettingsDetailScreen(4))) else emptyList()).toTypedArray())
      SettingsCategory.ALBUM -> listOfNotNull(
        if (BuildConfig.MEDIA_SPACE_INTEGRATION) privateAlbumProtectionDestination() else null,
        SettingsDestination("视频播放", "常规、定位跳转、显示控制与截图", Icons.RoundedFilled.Slideshow, PlayerPreferencesScreen),
        if(!BuildConfig.MEDIA_SPACE_INTEGRATION) SettingsDestination("解码器", "硬件解码与画面处理", Icons.RoundedFilled.DeveloperBoard, DecoderPreferencesScreen) else null,
        SettingsDestination("字幕", if(BuildConfig.MEDIA_SPACE_INTEGRATION) "字幕加载、字体与在线字幕（样式与同步在播放器中调整）" else "加载、样式、同步与在线字幕", Icons.RoundedFilled.Subtitles, SubtitlesPreferencesScreen),
        SettingsDestination("播放器手势", "亮度、音量、定位与媒体控制", Icons.RoundedFilled.Gesture, GesturePreferencesScreen),
        SettingsDestination("播放器控制布局", "控制位置与样式", Icons.RoundedFilled.GridView, PlayerControlsPreferencesScreen),
        if(!BuildConfig.MEDIA_SPACE_INTEGRATION) SettingsDestination("播放器高级配置与脚本", "mpv.conf、input.conf、Lua / JS 与自定义按钮", Icons.Alternatives.AdvancedSettings, AdvancedSettingsScreen(AdvancedSettingsSection.MPV)) else null)
      SettingsCategory.LIBRARY -> listOf(
        *(if(app.infinity.mpvz.BuildConfig.MEDIA_SPACE_INTEGRATION) emptyList<SettingsDestination>() else listOf(SettingsDestination("媒体库与扫描", "扫描范围与排除文件夹", Icons.RoundedFilled.Folder, FoldersPreferencesScreen))).toTypedArray(),
        SettingsDestination("播放器资源目录", "配置、字幕、字体与脚本位置，不影响相册导入目录", Icons.RoundedFilled.Folder, AdvancedSettingsScreen(AdvancedSettingsSection.STORAGE)),
        privateAlbumProtectionDestination())
      SettingsCategory.DATA -> listOfNotNull(
        SettingsDestination("视频记录与播放器缓存", "视频播放记录、配置重置与字幕字体缓存", Icons.RoundedFilled.Memory, AdvancedSettingsScreen(AdvancedSettingsSection.DATA)),
        if(!BuildConfig.MEDIA_SPACE_INTEGRATION) SettingsDestination("音乐缓存", "容量、平台歌单缓存与清理", Icons.RoundedFilled.Audiotrack, MusicSettingsDetailScreen(4)) else null)
      SettingsCategory.EXTENSIONS -> listOf(
        SettingsDestination("视频统计与播放诊断", "视频观看统计和播放器诊断", Icons.RoundedFilled.Tune, ExtraFeaturesScreen),
        SettingsDestination("AI 字幕功能", "字幕处理、翻译与语音转文字", Icons.RoundedFilled.AutoAwesome, AiIntegrationScreen),
        SettingsDestination("设备解码能力", "查看设备音视频解码能力", Icons.RoundedFilled.Memory, CodecCapabilitiesScreen),
        SettingsDestination("日志", "详细日志与日志导出", Icons.RoundedFilled.Info, AdvancedSettingsScreen(AdvancedSettingsSection.LOGGING)))
      SettingsCategory.READING, SettingsCategory.ADVANCED -> emptyList()
    }
    OriginalSettingsPage(category.title) {
      item { PreferenceSectionHeader(category.title, index = 1) }
      item {
        SettingsDestinationGroup(SettingsSection(category.title, MaterialTheme.colorScheme.onSurfaceVariant, entries),
          selectedScreen = null, onItemClick = { stack.add(it.screen) }, modifier = Modifier.padding(horizontal = if(BuildConfig.MEDIA_SPACE_INTEGRATION) MprDesign.s24 else 16.dp))
      }
    }
  }
}

internal fun advancedMprSettingsSections(tint: androidx.compose.ui.graphics.Color): List<SettingsSection> {
  fun section(title:String,vararg items:SettingsDestination)=SettingsSection(title,tint,items.toList())
  return listOf(
    section("PLAYBACK",
      SettingsDestination("解码器","硬件解码与画面处理",Icons.RoundedFilled.DeveloperBoard,DecoderPreferencesScreen),
      SettingsDestination("播放器高级配置与脚本","mpv.conf、input.conf、Lua / JS 与自定义按钮",Icons.Alternatives.AdvancedSettings,AdvancedSettingsScreen(AdvancedSettingsSection.MPV))),
    section("DIAGNOSTICS",
      SettingsDestination("视频统计与播放诊断","视频观看统计和播放器诊断",Icons.RoundedFilled.Tune,ExtraFeaturesScreen),
      SettingsDestination("设备解码能力","查看设备音视频解码能力",Icons.RoundedFilled.Memory,CodecCapabilitiesScreen),
      SettingsDestination("日志","详细日志与日志导出",Icons.RoundedFilled.Info,AdvancedSettingsScreen(AdvancedSettingsSection.LOGGING))),
    section("EXPERIMENTAL",
      SettingsDestination("AI 字幕功能","字幕处理、翻译与语音转文字",Icons.RoundedFilled.AutoAwesome,AiIntegrationScreen)),
    section("SYSTEM",
      SettingsDestination("应用语言","应用显示语言",Icons.RoundedFilled.Tune,AdvancedSettingsScreen(AdvancedSettingsSection.LANGUAGE)),
      SettingsDestination("备份与恢复","导出或恢复可迁移设置",Icons.RoundedFilled.Folder,AdvancedSettingsScreen(AdvancedSettingsSection.BACKUP)),
      SettingsDestination("存储根目录","播放器资源与存储位置",Icons.RoundedFilled.Folder,AdvancedSettingsScreen(AdvancedSettingsSection.STORAGE))),
  )
}
