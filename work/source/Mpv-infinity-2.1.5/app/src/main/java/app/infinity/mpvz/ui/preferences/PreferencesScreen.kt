/*
 * SPDX-License-Identifier: AGPL-3.0-or-later
 *
 * This program is free software: you can redistribute it and/or modify
 * it under the terms of the GNU Affero General Public License as published
 * by the Free Software Foundation, either version 3 of the License, or
 * (at your option) any later version.
 */

package app.infinity.mpvz.ui.preferences

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.IntrinsicSize
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.VerticalDivider
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.ui.unit.dp
import androidx.navigation3.runtime.NavBackStack
import androidx.navigation3.runtime.rememberNavBackStack
import app.infinity.mpvz.R
import app.infinity.mpvz.presentation.Screen
import app.infinity.mpvz.music.MusicSettingsDetailScreen
import app.infinity.mpvz.ui.securefolder.PrivateLibrarySettingsScreen
import app.infinity.mpvz.ui.icons.AppIcon
import app.infinity.mpvz.ui.icons.Icon
import app.infinity.mpvz.ui.icons.Icons
import app.infinity.mpvz.ui.utils.LocalBackStack
import app.infinity.mpvz.ui.utils.LocalShowSettingsBackArrow
import kotlinx.serialization.Serializable
import app.infinity.mpvz.BuildConfig
import com.mediaspace.prototype.*
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.unit.sp

internal data class SettingsDestination(
  val title: String,
  val summary: String,
  val icon: AppIcon,
  val screen: Screen,
)

internal data class SettingsSection(
  val title: String,
  val tint: Color,
  val items: List<SettingsDestination>,
)

@Serializable
object PreferencesScreen : Screen {
  @OptIn(ExperimentalMaterial3Api::class)
  @Composable
  override fun Content() {
    val backstack = LocalBackStack.current
    val colorScheme = MaterialTheme.colorScheme
    val sections = settingsSections()

    val configuration = LocalConfiguration.current
    val isTablet = configuration.smallestScreenWidthDp >= 600

    var selectedScreen by remember { mutableStateOf<Screen>(AppearancePreferencesScreen) }

    if (isTablet) {
      Row(modifier = Modifier.fillMaxSize()) {
        Box(modifier = Modifier.weight(0.4f)) {
          SettingsPane(
            sections = sections,
            selectedScreen = selectedScreen,
            onScreenSelected = { selectedScreen = it },
          )
        }
        VerticalDivider(
          modifier = Modifier.fillMaxHeight(),
          color = colorScheme.outlineVariant.copy(alpha = 0.5f),
          thickness = 1.dp,
        )
        Box(modifier = Modifier.weight(0.6f)) {
          key(selectedScreen) {
            @Suppress("UNCHECKED_CAST")
            val detailBackstack = rememberNavBackStack(selectedScreen) as NavBackStack<Screen>
            CompositionLocalProvider(
              LocalBackStack provides detailBackstack,
              LocalShowSettingsBackArrow provides (detailBackstack.size > 1),
            ) {
              val activeScreen = detailBackstack.lastOrNull() ?: selectedScreen
              key(activeScreen) {
                activeScreen.Content()
              }
            }
          }
        }
      }
    } else {
      SettingsPane(
        sections = sections,
        selectedScreen = null,
        onScreenSelected = { backstack.add(it) },
      )
    }
  }

  @OptIn(ExperimentalMaterial3Api::class)
  @Composable
  private fun SettingsPane(
    sections: List<SettingsSection>,
    selectedScreen: Screen?,
    onScreenSelected: (Screen) -> Unit,
  ) {
    val backstack = LocalBackStack.current
    val onBack = rememberSettingsBackAction()

    Scaffold(
      topBar = {
        Row(
          modifier = Modifier.fillMaxWidth().statusBarsPadding()
            .padding(start = MprDesign.s8, top = MprDesign.s4, end = MprDesign.s24, bottom = MprDesign.s8),
          horizontalArrangement = Arrangement.spacedBy(8.dp),
          verticalAlignment = Alignment.CenterVertically,
        ) {
          IconButton(onClick = onBack, modifier = Modifier.size(48.dp)) {
            Icon(Icons.RoundedFilled.ArrowBack, stringResource(R.string.back))
          }
          if (!BuildConfig.MEDIA_SPACE_INTEGRATION) {
            com.mediaspace.prototype.MprSettingsSearchEntry(
              label = stringResource(R.string.settings_search_hint),
              modifier = Modifier.weight(1f),
            ) { backstack.add(SettingsSearchScreen) }
          }
        }
      },
    ) { padding ->
      LazyColumn(
        modifier =
          Modifier
            .fillMaxSize()
            .padding(padding),
        contentPadding = PaddingValues(bottom = MprDesign.s32),
        verticalArrangement = Arrangement.spacedBy(if(BuildConfig.MEDIA_SPACE_INTEGRATION) MprDesign.s24 else 4.dp),
      ) {
        item {
          com.mediaspace.prototype.MprSettingsHeading(if(BuildConfig.MEDIA_SPACE_INTEGRATION) BuildConfig.VERSION_NAME else "")
        }

        itemsIndexed(sections, key = { _, section -> section.title }) { index, section ->
          SettingsSectionBlock(
            section = section,
            index = index + 1,
            selectedScreen = selectedScreen,
            onItemClick = { destination -> onScreenSelected(destination.screen) },
          )
        }
      }
    }
  }

  @Composable
  private fun settingsSections(): List<SettingsSection> {
    val colorScheme = MaterialTheme.colorScheme
    fun entry(title: String, summary: String, icon: AppIcon, screen: Screen) =
      SettingsDestination(title, summary, icon, screen)
    fun section(title: String, vararg entries: SettingsDestination) =
      SettingsSection(title, colorScheme.onSurfaceVariant, entries.toList())
    if (BuildConfig.MEDIA_SPACE_INTEGRATION) return listOf(
      section("MODULES", *moduleSettingsDestinations().toTypedArray()),
      section("APPEARANCE",
        entry("点缀色", "选择全局点缀色或自定义颜色", Icons.RoundedFilled.Palette, AccentPreferencesScreen),
        entry(stringResource(R.string.pref_appearance_title), stringResource(R.string.pref_appearance_summary), Icons.RoundedFilled.Palette, AppearancePreferencesScreen)),
      section("SYSTEM",
        entry(stringResource(settingsAudioTitle), stringResource(settingsAudioSummary), Icons.RoundedFilled.VolumeUp, AudioPreferencesScreen),
        entry("存储与安全", "播放器资源目录与存储设置", Icons.RoundedFilled.Folder, SettingsCategoryScreen(SettingsCategory.LIBRARY)),
        entry("网络", "网络播放、P2P 与 yt-dlp", Icons.RoundedFilled.CloudDone, AdvancedSettingsScreen(AdvancedSettingsSection.NETWORK)),
        entry("数据与缓存", "视频记录与播放器缓存", Icons.RoundedFilled.Memory, SettingsCategoryScreen(SettingsCategory.DATA)),
        entry(stringResource(R.string.pref_about_title), "版本、原项目、修改说明与开源许可", Icons.RoundedFilled.Info, AboutScreen)),
      section("ADVANCED",
        entry("高级", "播放高级、诊断、实验与系统高级", Icons.RoundedFilled.Tune, SettingsCategoryScreen(SettingsCategory.ADVANCED))),
    )
    return listOfNotNull(
      section("原生页面与播放器外观",
        entry(stringResource(R.string.pref_appearance_title), stringResource(R.string.pref_appearance_summary),
          Icons.RoundedFilled.Palette, AppearancePreferencesScreen),
        *(if(app.infinity.mpvz.BuildConfig.MEDIA_SPACE_INTEGRATION) emptyList<SettingsDestination>() else listOf(entry(stringResource(R.string.pref_section_app_language), "应用显示语言", Icons.RoundedFilled.Tune, AdvancedSettingsScreen(AdvancedSettingsSection.LANGUAGE)))).toTypedArray()),
      section("模块设置", *moduleSettingsDestinations().toTypedArray()),
      if(app.infinity.mpvz.BuildConfig.MEDIA_SPACE_INTEGRATION)null else section("显示布局",
        entry("显示布局", "统一使用网格或列表", Icons.RoundedFilled.GridView,
          app.infinity.mpvz.ui.library.LibraryDisplaySettings())),
      section("播放器音频与输出",
        entry(stringResource(settingsAudioTitle), stringResource(settingsAudioSummary),
          Icons.RoundedFilled.VolumeUp, AudioPreferencesScreen)),
      section("存储与安全",
        entry("存储与安全", "播放器资源位置与私密库保护", Icons.RoundedFilled.Folder,
          SettingsCategoryScreen(SettingsCategory.LIBRARY))),
      section("网络",
        entry("网络", "网络播放、P2P 与 yt-dlp", Icons.RoundedFilled.CloudDone,
          AdvancedSettingsScreen(AdvancedSettingsSection.NETWORK))),
      section("数据与缓存",
        entry("数据与缓存", "视频记录、播放器缓存与音乐缓存", Icons.RoundedFilled.Memory,
          SettingsCategoryScreen(SettingsCategory.DATA))),
      if(app.infinity.mpvz.BuildConfig.MEDIA_SPACE_INTEGRATION)null else section("备份与恢复",
        entry(stringResource(R.string.pref_section_backup_restore), "导出或导入现有应用设置",
          Icons.RoundedFilled.Folder, AdvancedSettingsScreen(AdvancedSettingsSection.BACKUP))),
      section("扩展功能与诊断",
        entry("扩展功能与诊断", "扩展功能、AI、设备能力与日志", Icons.RoundedFilled.Tune,
          SettingsCategoryScreen(SettingsCategory.EXTENSIONS))),
      section(stringResource(R.string.pref_section_about),
        entry(stringResource(R.string.pref_about_title), "版本、原项目、修改说明与开源许可",
          Icons.RoundedFilled.Info, AboutScreen)),
    )
  }
}

@Composable
private fun SettingsSearchEntry(
  onClick: () -> Unit,
  modifier: Modifier = Modifier,
) {
  Surface(
    modifier =
      modifier
        .fillMaxWidth()
        .clip(RoundedCornerShape(12.dp))
        .clickable(onClick = onClick),
    shape = RoundedCornerShape(12.dp),
    color = MaterialTheme.colorScheme.secondaryContainer,
    tonalElevation = 0.dp,
    shadowElevation = 0.dp,
  ) {
    Row(
      modifier =
        Modifier
          .fillMaxWidth()
          .padding(horizontal = 18.dp, vertical = 16.dp),
      verticalAlignment = Alignment.CenterVertically,
    ) {
      Icon(
        imageVector = Icons.RoundedFilled.Search,
        contentDescription = null,
        modifier = Modifier.size(22.dp),
        tint = MaterialTheme.colorScheme.onSecondaryContainer,
      )
      Spacer(modifier = Modifier.width(14.dp))
      Column(modifier = Modifier.weight(1f)) {
        Text(
          text = stringResource(R.string.settings_search_hint),
          style = MaterialTheme.typography.titleMedium,
          fontWeight = FontWeight.Normal,
          color = MaterialTheme.colorScheme.onSecondaryContainer,
        )
      }
      Icon(
        imageVector = Icons.RoundedFilled.ChevronRight,
        contentDescription = null,
        modifier = Modifier.size(24.dp),
        tint = MaterialTheme.colorScheme.onSecondaryContainer.copy(alpha = 0.72f),
      )
    }
  }
}

@Composable
private fun SettingsSectionBlock(
  section: SettingsSection,
  index: Int,
  selectedScreen: Screen?,
  onItemClick: (SettingsDestination) -> Unit,
) {
  if (BuildConfig.MEDIA_SPACE_INTEGRATION) {
    Column(Modifier.fillMaxWidth().padding(horizontal=MprDesign.s24)) {
      MprSectionLabel("%02d / %s".format(index,section.title),Modifier.semantics{heading()})
      Spacer(Modifier.height(MprDesign.s8))
      if(section.title=="MODULES") MprModuleStrip(section.items,onItemClick)
      else SettingsDestinationGroup(section,selectedScreen,onItemClick)
    }
    return
  }
  Column(
    modifier =
      Modifier
        .fillMaxWidth()
        .padding(top = 6.dp, bottom = 4.dp),
  ) {
    Column(
      modifier = Modifier.padding(horizontal = 24.dp),
    ) {
      Text(
        text = "%02d / %s".format(index, when(section.title) {
 "原生页面与播放器外观" -> "APPEARANCE"; "模块设置" -> "MODULES"; "播放器音频与输出" -> "AUDIO"; "存储与安全" -> "PRIVACY"; "网络" -> "NETWORK"; "数据与缓存" -> "STORAGE"; "扩展功能与诊断" -> "DIAGNOSTICS"; else -> "ABOUT" }),
        style = MaterialTheme.typography.labelMedium,
        fontWeight = FontWeight.Normal,
        color = MaterialTheme.colorScheme.onSurfaceVariant,
        modifier = Modifier.semantics { heading() },
      )
    }

    Spacer(modifier = Modifier.height(4.dp))

    SettingsDestinationGroup(
      section = section,
      selectedScreen = selectedScreen,
      onItemClick = onItemClick,
      modifier = Modifier.padding(horizontal = 24.dp),
      compact = true,
    )
  }
}

@Composable
internal fun SettingsDestinationGroup(
  section: SettingsSection,
  selectedScreen: Screen?,
  onItemClick: (SettingsDestination) -> Unit,
  modifier: Modifier = Modifier,
  compact: Boolean = false,
) {
  if(BuildConfig.MEDIA_SPACE_INTEGRATION) {
    Column(modifier.fillMaxWidth()) {
      HorizontalDivider(thickness=MprDesign.ruleWidth,color=MaterialTheme.colorScheme.outlineVariant)
      section.items.forEach { item ->
        MprSettingsRow(item,selectedScreen==item.screen){onItemClick(item)}
        HorizontalDivider(thickness=MprDesign.ruleWidth,color=MaterialTheme.colorScheme.outlineVariant)
      }
    }
    return
  }
  Surface(
    modifier = modifier.fillMaxWidth(),
    shape = RoundedCornerShape(12.dp),
    color = MaterialTheme.colorScheme.surfaceContainerLow,
    tonalElevation = 0.dp,
  ) {
    Column(modifier = Modifier.fillMaxWidth()) {
      section.items.forEachIndexed { index, item ->
        SettingsDestinationRow(
          item = item,
          tint = section.tint,
          isSelected = selectedScreen == item.screen,
          onClick = { onItemClick(item) },
          compact = compact,
        )
        if (index < section.items.lastIndex) {
          HorizontalDivider(
            modifier = Modifier.padding(start = 46.dp, end = 0.dp),
            color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.45f),
          )
        }
      }
    }
  }
}

@Composable
private fun SettingsDestinationRow(
  item: SettingsDestination,
  tint: Color,
  isSelected: Boolean,
  onClick: () -> Unit,
  compact: Boolean,
) {
  val rowBgColor =
    if (isSelected) {
      MaterialTheme.colorScheme.secondaryContainer.copy(alpha = 0.5f)
    } else {
      Color.Transparent
    }
  Row(
    modifier =
      Modifier
        .fillMaxWidth()
        .heightIn(min = 48.dp)
        .background(rowBgColor)
        .clickable(onClick = onClick)
        .padding(vertical = if (compact) 12.dp else 16.dp),
    verticalAlignment = Alignment.CenterVertically,
  ) {
    Surface(
      shape = MaterialTheme.shapes.largeIncreased,
      color = Color.Transparent,
    ) {
      Box(
        modifier = Modifier.size(32.dp),
        contentAlignment = Alignment.Center,
      ) {
        Icon(
          imageVector = item.icon,
          contentDescription = null,
          modifier = Modifier.size(22.dp),
          tint = tint,
        )
      }
    }

    Spacer(modifier = Modifier.width(14.dp))

    Column(modifier = Modifier.weight(1f)) {
      Text(
        text = item.title,
        style = MaterialTheme.typography.titleMedium,
        fontWeight = FontWeight.Normal,
        color = MaterialTheme.colorScheme.onSurface,
        maxLines = 1,
        overflow = TextOverflow.Ellipsis,
      )
      Text(
        text = item.summary,
        style = MaterialTheme.typography.bodySmall,
        color = MaterialTheme.colorScheme.onSurfaceVariant,
        maxLines = 2,
        overflow = TextOverflow.Ellipsis,
      )
    }

    Spacer(modifier = Modifier.width(10.dp))

    Icon(
      imageVector = Icons.RoundedFilled.ChevronRight,
      contentDescription = null,
      modifier = Modifier.size(24.dp),
      tint = MaterialTheme.colorScheme.outline,
    )
  }
}

@Composable
private fun MprModuleStrip(items: List<SettingsDestination>, onItemClick:(SettingsDestination)->Unit) {
  val origin=LocalMprSettingsOrigin.current
  val modules=listOf(MprModule.MUSIC,MprModule.PHOTOS,MprModule.READING)
  val english=listOf("MUSIC","PHOTOS","READING")
  BoxWithConstraints(Modifier.fillMaxWidth()) {
    if(MprLayoutPolicy.useColumns(maxWidth.value,3,86f,12f,LocalDensity.current.fontScale)) {
      Row(Modifier.fillMaxWidth().height(IntrinsicSize.Min),horizontalArrangement=Arrangement.spacedBy(MprDesign.s12)) {
        items.forEachIndexed { index,item ->
          val current=origin==modules[index]
          val color=if(current) mprReadableAccent() else MaterialTheme.colorScheme.onSurfaceVariant
          Column(Modifier.weight(1f).fillMaxHeight().heightIn(min=48.dp)
            .clickable(role=Role.Button){onItemClick(item)}.semantics { selected=current },
            horizontalAlignment=Alignment.CenterHorizontally) {
            Spacer(Modifier.height(MprDesign.s8))
            MprLineIcon(mprSettingsGlyph(item.screen),Modifier.size(24.dp),if(current)mprReadableAccent() else MaterialTheme.colorScheme.onSurface)
            Spacer(Modifier.height(MprDesign.s8))
            Text(item.title,style=MaterialTheme.typography.titleMedium,color=MaterialTheme.colorScheme.onSurface)
            Text(english[index],fontSize=11.sp,letterSpacing=0.6.sp,color=color,maxLines=1,overflow=TextOverflow.Ellipsis)
            Spacer(Modifier.weight(1f))
            Spacer(Modifier.height(MprDesign.s12))
            Box(Modifier.fillMaxWidth().height(2.dp),contentAlignment=Alignment.BottomCenter) {
              HorizontalDivider(thickness=if(current)2.dp else MprDesign.ruleWidth,
                color=if(current)mprVisibleAccent() else MaterialTheme.colorScheme.outlineVariant)
            }
          }
        }
      }
    } else {
      Column(Modifier.fillMaxWidth()) {
        HorizontalDivider(thickness=MprDesign.ruleWidth,color=MaterialTheme.colorScheme.outlineVariant)
        items.forEachIndexed { index,item ->
          MprSettingsRow(item,origin==modules[index]){onItemClick(item)}
          HorizontalDivider(thickness=MprDesign.ruleWidth,color=MaterialTheme.colorScheme.outlineVariant)
        }
      }
    }
  }
}

/** Identity-based mapping so translations and shared destinations retain the same semantic icon. */
internal fun mprSettingsGlyph(screen: Screen): MprGlyph = when (screen) {
  SettingsCategoryScreen(SettingsCategory.MUSIC) -> MprGlyph.MUSIC
  SettingsCategoryScreen(SettingsCategory.ALBUM) -> MprGlyph.PHOTOS
  SettingsCategoryScreen(SettingsCategory.READING) -> MprGlyph.BOOK
  SettingsCategoryScreen(SettingsCategory.MODULES) -> MprGlyph.CONTROLS
  SettingsCategoryScreen(SettingsCategory.LIBRARY) -> MprGlyph.STORAGE_SECURITY
  SettingsCategoryScreen(SettingsCategory.DATA) -> MprGlyph.CACHE
  SettingsCategoryScreen(SettingsCategory.EXTENSIONS) -> MprGlyph.DIAGNOSTICS
  SettingsCategoryScreen(SettingsCategory.ADVANCED) -> MprGlyph.ADVANCED
  AccentPreferencesScreen -> MprGlyph.ACCENT
  AppearancePreferencesScreen -> MprGlyph.APPEARANCE
  AudioPreferencesScreen -> MprGlyph.VOLUME
  AboutScreen -> MprGlyph.INFO
  AdvancedSettingsScreen(AdvancedSettingsSection.NETWORK) -> MprGlyph.NETWORK
  AdvancedSettingsScreen(AdvancedSettingsSection.LANGUAGE) -> MprGlyph.LANGUAGE
  AdvancedSettingsScreen(AdvancedSettingsSection.BACKUP) -> MprGlyph.BACKUP
  AdvancedSettingsScreen(AdvancedSettingsSection.STORAGE) -> MprGlyph.FOLDER
  AdvancedSettingsScreen(AdvancedSettingsSection.MPV) -> MprGlyph.SCRIPT
  AdvancedSettingsScreen(AdvancedSettingsSection.DATA) -> MprGlyph.HISTORY
  AdvancedSettingsScreen(AdvancedSettingsSection.LOGGING) -> MprGlyph.LOG
  MusicSettingsDetailScreen(3) -> MprGlyph.ACCOUNT
  MusicSettingsDetailScreen(0) -> MprGlyph.SOURCE
  MusicSettingsDetailScreen(1) -> MprGlyph.AUDIO_QUALITY
  MusicSettingsDetailScreen(2) -> MprGlyph.SWITCH_SOURCE
  MusicSettingsDetailScreen(4) -> MprGlyph.MUSIC_CACHE
  app.infinity.mpvz.ui.downloads.DownloadsScreen -> MprGlyph.DOWNLOAD
  PrivateLibrarySettingsScreen -> MprGlyph.LOCK
  PlayerPreferencesScreen -> MprGlyph.VIDEO
  DecoderPreferencesScreen -> MprGlyph.TUNE
  SubtitlesPreferencesScreen -> MprGlyph.SUBTITLES
  GesturePreferencesScreen -> MprGlyph.GESTURE
  PlayerControlsPreferencesScreen -> MprGlyph.CONTROLS
  ExtraFeaturesScreen -> MprGlyph.DIAGNOSTICS
  AiIntegrationScreen -> MprGlyph.AI_SUBTITLE
  CodecCapabilitiesScreen -> MprGlyph.DEVICE
  FoldersPreferencesScreen -> MprGlyph.FOLDER
  else -> MprGlyph.TUNE
}

@Composable
private fun MprSettingsRow(item:SettingsDestination,isSelected:Boolean,onClick:()->Unit) {
  Row(Modifier.fillMaxWidth().heightIn(min=56.dp)
    .background(if(isSelected)mprVisibleAccent().copy(alpha=.07f) else Color.Transparent)
    .clickable(role=Role.Button,onClick=onClick).semantics{selected=isSelected}
    .padding(vertical=MprDesign.s8),verticalAlignment=Alignment.CenterVertically,
    horizontalArrangement=Arrangement.spacedBy(MprDesign.s12)) {
    Box(Modifier.size(24.dp),contentAlignment=Alignment.Center) {
      MprLineIcon(mprSettingsGlyph(item.screen),Modifier.size(24.dp),if(isSelected)mprReadableAccent() else MaterialTheme.colorScheme.onSurface)
    }
    Column(Modifier.weight(1f),verticalArrangement=Arrangement.spacedBy(MprDesign.s4)) {
      Text(item.title,style=MaterialTheme.typography.titleMedium,fontWeight=FontWeight.Medium,color=MaterialTheme.colorScheme.onSurface)
      if(item.summary.isNotBlank())Text(item.summary,style=MaterialTheme.typography.bodySmall,color=MaterialTheme.colorScheme.onSurfaceVariant)
    }
    Icon(Icons.RoundedFilled.ChevronRight,contentDescription=null,modifier=Modifier.size(20.dp),tint=MaterialTheme.colorScheme.onSurfaceVariant)
  }
}
