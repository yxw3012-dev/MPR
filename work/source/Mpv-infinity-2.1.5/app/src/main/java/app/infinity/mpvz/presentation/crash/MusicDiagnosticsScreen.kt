/* SPDX-License-Identifier: AGPL-3.0-or-later */
package app.infinity.mpvz.presentation.crash

import android.widget.Toast
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import app.infinity.mpvz.music.*
import app.infinity.mpvz.ui.icons.Icon
import app.infinity.mpvz.ui.icons.Icons
import app.infinity.mpvz.utils.clipboard.SafeClipboard
import java.time.Instant
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import kotlin.math.roundToInt
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

private const val ALL_REPORTS_EXPORT = "all-reports"
private val displayTime = DateTimeFormatter.ofPattern("MM-dd HH:mm:ss").withZone(ZoneId.systemDefault())
private val periods = linkedMapOf("0" to "全部时间", "1" to "近 1 小时", "24" to "近 24 小时", "72" to "近 3 天")
private val failureLabels = mapOf(
  MusicFailureKind.DNS to "域名解析", MusicFailureKind.TCP to "连接失败", MusicFailureKind.TLS to "安全连接",
  MusicFailureKind.NETWORK to "网络异常", MusicFailureKind.TIMEOUT to "请求超时", MusicFailureKind.RATE_LIMIT to "限流",
  MusicFailureKind.HTTP to "HTTP 异常", MusicFailureKind.SERVER to "上游服务", MusicFailureKind.AUTH to "身份认证",
  MusicFailureKind.PERMISSION to "访问权限", MusicFailureKind.SEARCH_FAILED to "搜索异常",
  MusicFailureKind.SEARCH_EMPTY to "搜索为空", MusicFailureKind.MATCH_REJECTED to "匹配失败",
  MusicFailureKind.SCRIPT to "脚本执行", MusicFailureKind.PARSE to "解析失败",
  MusicFailureKind.NOT_FOUND to "资源不存在", MusicFailureKind.PREVIEW to "仅有试听", MusicFailureKind.EXPIRED to "地址过期",
  MusicFailureKind.INVALID_MEDIA to "无效媒体", MusicFailureKind.RANGE to "分段请求",
  MusicFailureKind.STREAM_INTERRUPTED to "断流", MusicFailureKind.PROXY to "本地代理",
  MusicFailureKind.DECODE to "解码失败", MusicFailureKind.AUDIO_OUTPUT to "音频输出",
  MusicFailureKind.BUFFER_TIMEOUT to "缓冲超时", MusicFailureKind.PLAYER to "播放器",
  MusicFailureKind.NO_ROUTE to "无可用音源", MusicFailureKind.BUDGET to "达到尝试上限",
)
private val MusicFailureKind.label get() = failureLabels[this] ?: name
private val MusicResult.label get() = when (this) {
  MusicResult.PLAYING -> "播放成功"
  MusicResult.RECOVERED -> "恢复成功"
  MusicResult.ENDED -> "播放结束"
  MusicResult.SKIPPED -> "已跳过"
  MusicResult.FAILED -> "失败"
  MusicResult.CANCELLED -> "已取消"
  MusicResult.SEARCHED -> "搜索完成"
  MusicResult.READY -> "已就绪"
}

private data class DiagnosticList(
  val reports: List<MusicDiagnosticReport>,
  val health: List<MusicHealthSnapshot>,
  val dropped: Int,
  val merged: Int,
)

@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun MusicDiagnosticsScreen(onBack: () -> Unit) {
  val context = LocalContext.current
  val scope = rememberCoroutineScope()
  var data by remember { mutableStateOf<DiagnosticList?>(null) }
  var failed by remember { mutableStateOf(false) }
  var search by rememberSaveable { mutableStateOf("") }
  var platform by rememberSaveable { mutableStateOf("") }
  var period by rememberSaveable { mutableStateOf("0") }
  var kind by rememberSaveable { mutableStateOf("") }
  var health by rememberSaveable { mutableStateOf(false) }
  var selectedId by rememberSaveable { mutableStateOf("") }
  var pendingExport by rememberSaveable { mutableStateOf("") }
  var bulkCopyPrompt by rememberSaveable { mutableStateOf("") }
  var copyingAll by remember { mutableStateOf(false) }
  val list = rememberLazyListState()

  LaunchedEffect(Unit) {
    try {
      val repo = withContext(Dispatchers.IO) { OnlineMusic.get(context) }
      repo.diagnostics.changes.collectLatest {
        data = withContext(Dispatchers.IO) {
          DiagnosticList(repo.diagnostics.read(), repo.resolutionHealth.snapshots(), repo.diagnostics.dropped.get(), repo.diagnostics.merged.get())
        }
      }
    } catch (e: CancellationException) { throw e }
      catch (_: Exception) { failed = true }
  }

  val selected = data?.reports?.find { it.traceId == selectedId }
  val rows = remember(data, search, platform, period, kind) {
    val cutoff = if (period == "0") 0L else System.currentTimeMillis() - period.toLong() * 3_600_000
    val filter = MusicFailureKind.entries.firstOrNull { it.name == kind }
    data?.reports.orEmpty().filter { it.matches(search, platform, filter, cutoff) }
  }

  fun message(text: String) = Toast.makeText(context, text, Toast.LENGTH_SHORT).show()
  val export = rememberLauncherForActivityResult(ActivityResultContracts.CreateDocument("application/json")) { uri ->
    val id = pendingExport
    pendingExport = ""
    if (uri != null && id.isNotEmpty()) scope.launch {
      try {
        val count = withContext(Dispatchers.IO) {
          val store = OnlineMusic.get(context).diagnostics
          fun writer() = requireNotNull(context.contentResolver.openOutputStream(uri, "wt")).bufferedWriter()
          if (id == ALL_REPORTS_EXPORT) {
            store.exportAll(::writer)
          } else {
            val report = data?.reports?.find { it.traceId == id } ?: store.read().first { it.traceId == id }
            val text = MusicDiagnosticStore.export(report)
            writer().use { it.write(text) }
            1
          }
        }
        message(when {
          count == 0 -> "当前没有可导出的诊断报告"
          id == ALL_REPORTS_EXPORT -> "已导出 $count 份完整报告"
          else -> "已导出完整报告"
        })
      } catch (e: CancellationException) { throw e }
        catch (_: Exception) { message("导出失败，请检查文件位置和剩余空间") }
    }
  }

  fun copy(report: MusicDiagnosticReport) {
    scope.launch {
      val text = withContext(Dispatchers.Default) { MusicDiagnosticStore.copy(report) }
      try {
        val result = SafeClipboard.copyPlainText(context, "音源诊断", text, showToast = false)
        message(if (result.truncated) "剪贴板容量不足，请导出完整报告" else "已复制完整报告")
      } catch (_: RuntimeException) { message("无法复制，请导出完整报告") }
    }
  }

  fun copyAll() {
    if (copyingAll) return
    copyingAll = true
    scope.launch {
      try {
        val complete = withContext(Dispatchers.IO) { OnlineMusic.get(context).diagnostics.copyAll() }
        when (complete) {
          MusicDiagnosticClipboard.Empty -> message("当前没有可复制的诊断报告")
          MusicDiagnosticClipboard.TooLarge -> bulkCopyPrompt = "报告太大，无法完整复制。可以导出为一个 JSON 文件。"
          is MusicDiagnosticClipboard.Complete -> try {
            SafeClipboard.copyCompletePlainText(context, "音源诊断：全部报告", complete.text, sensitive = true)
            message("已复制 ${complete.count} 份完整报告")
          } catch (e: CancellationException) { throw e }
            catch (_: Exception) { bulkCopyPrompt = "无法完整复制。可以导出为一个 JSON 文件。" }
        }
      } catch (e: CancellationException) { throw e }
        catch (_: Exception) { message("暂时无法读取诊断报告，请重试") }
        finally { copyingAll = false }
    }
  }

  fun back() = when {
    selectedId.isNotEmpty() -> selectedId = ""
    health -> health = false
    else -> onBack()
  }
  BackHandler { back() }
  Scaffold(topBar = {
    TopAppBar(
      title = { Text(if (health) "音源健康统计" else "音源诊断", maxLines = 1) },
      navigationIcon = {
        IconButton(onClick = ::back) { Icon(Icons.RoundedFilled.ArrowBack, contentDescription = "返回") }
      },
      actions = {
        if (selected != null) {
          IconButton(onClick = { copy(selected) }) {
            Icon(Icons.RoundedFilled.ContentCopy, contentDescription = "复制完整报告")
          }
          IconButton(onClick = {
            pendingExport = selected.traceId
            export.launch("MPR-${selected.traceId}.json")
          }) { Icon(Icons.RoundedFilled.Download, contentDescription = "导出完整报告") }
        } else if (selectedId.isEmpty()) {
          TextButton(onClick = { health = !health }) { Text(if (health) "查看报告" else "健康统计") }
        }
      },
    )
  }) { padding ->
    val modifier = Modifier.fillMaxSize().padding(padding)
    when {
      failed -> DiagnosticsHint(modifier, "暂时无法读取诊断记录")
      data == null -> Box(modifier, contentAlignment = Alignment.Center) { CircularProgressIndicator() }
      health -> HealthList(modifier, data?.health.orEmpty())
      selected != null -> ReportDetails(modifier, selected)
      selectedId.isNotEmpty() -> DiagnosticsHint(modifier, "这份报告已过期或已被新记录替换")
      else -> Column(modifier) {
        OutlinedTextField(
          search, { search = it.take(160) }, Modifier.fillMaxWidth().padding(horizontal = 16.dp),
          singleLine = true, label = { Text("歌曲、歌手、音源或追踪 ID") },
          trailingIcon = if (search.isBlank()) null else ({
            IconButton(onClick = { search = "" }) { Icon(Icons.RoundedFilled.Clear, contentDescription = "清除搜索") }
          }),
        )
        Row(Modifier.horizontalScroll(rememberScrollState()).padding(horizontal = 16.dp),
          horizontalArrangement = Arrangement.spacedBy(8.dp)) {
          Options(platform, mapOf("" to "全部平台") + musicPlatforms.filterKeys { it != "all" }) { platform = it }
          Options(period, periods) { period = it }
          Options(kind, mapOf("" to "全部错误") + failureLabels.mapKeys { it.key.name }) { kind = it }
        }
        Row(Modifier.horizontalScroll(rememberScrollState()).padding(horizontal = 16.dp),
          verticalAlignment = Alignment.CenterVertically) {
          Text("当前曲目无缓存试播", style = MaterialTheme.typography.labelMedium)
          for (provider in listOf(MusicProvider.ACCOUNT, MusicProvider.SCRIPT, MusicProvider.BILIBILI)) {
            TextButton(onClick = {
              message(app.infinity.mpvz.ui.player.PlaybackSession.probeMusic(provider))
            }) { Text(provider.label) }
          }
        }
        val dropped = data?.dropped ?: 0
        Row(Modifier.fillMaxWidth().padding(horizontal = 16.dp), verticalAlignment = Alignment.CenterVertically) {
          Text("${rows.size} 份报告 · 最多保留 7 天 · 合并 ${data?.merged ?: 0} 份快照" + (if (dropped > 0) " · 未写入 $dropped 份快照" else ""),
            Modifier.weight(1f).padding(end = 4.dp), style = MaterialTheme.typography.labelMedium)
          TextButton(onClick = ::copyAll, enabled = !copyingAll && !data?.reports.isNullOrEmpty()) {
            Icon(Icons.RoundedFilled.ContentCopy, contentDescription = null, modifier = Modifier.size(18.dp))
            Spacer(Modifier.width(6.dp))
            Text("复制全部报告")
          }
        }
        if (rows.isEmpty()) {
          DiagnosticsHint(Modifier.fillMaxSize(), if (data?.reports.isNullOrEmpty()) "搜索或播放在线音乐后，报告会显示在这里" else "没有符合条件的记录")
        } else {
          LazyColumn(state = list, contentPadding = PaddingValues(16.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
            items(rows, key = { it.traceId }) { report ->
              OutlinedCard(onClick = { selectedId = report.traceId }, modifier = Modifier.fillMaxWidth()) {
                Column(Modifier.fillMaxWidth().padding(14.dp), verticalArrangement = Arrangement.spacedBy(5.dp)) {
                  ReportTitle(report)
                  Text(report.summary(), style = MaterialTheme.typography.bodySmall)
                  report.events.lastOrNull { it.error != null }?.let {
                    Text("${it.source.ifBlank { it.layerName() }} · ${it.error?.kind?.label} ${it.status ?: ""}",
                      style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.error)
                  }
                  Text(report.traceId, fontFamily = FontFamily.Monospace, style = MaterialTheme.typography.labelSmall)
                }
              }
            }
          }
        }
      }
    }
  }
  if (bulkCopyPrompt.isNotEmpty()) {
    AlertDialog(
      onDismissRequest = { bulkCopyPrompt = "" },
      title = { Text("导出全部报告") },
      text = { Text("$bulkCopyPrompt\n会隐藏曲名、艺人、搜索词和自由文本。复制范围不受筛选影响。") },
      confirmButton = { TextButton(onClick = {
        bulkCopyPrompt = ""
        pendingExport = ALL_REPORTS_EXPORT
        export.launch("MPR-音源诊断-全部报告.json")
      }) { Text("选择保存位置") } },
      dismissButton = { TextButton(onClick = { bulkCopyPrompt = "" }) { Text("取消") } },
    )
  }
}

@Composable
private fun Options(value: String, values: Map<String, String>, onSelected: (String) -> Unit) {
  var expanded by remember { mutableStateOf(false) }
  Box {
    FilterChip(selected = value != values.keys.first(), onClick = { expanded = true },
      label = { Text(values[value].orEmpty() + " ▾") })
    DropdownMenu(expanded, onDismissRequest = { expanded = false }) {
      values.forEach { (id, name) ->
        DropdownMenuItem(text = { Text(name) }, onClick = { onSelected(id); expanded = false })
      }
    }
  }
}

@Composable
private fun ReportTitle(report: MusicDiagnosticReport) {
  val origin = musicPlatforms[report.platform] ?: report.platform
  val entry = when(report.entry) {
    "WEB_LOGIN" -> "网页登录"
    "SMS_LOGIN" -> "短信登录"
    "ACCOUNT_PAGE" -> "平台页面"
    "SEARCH" -> "搜索"
    "FAVORITES" -> "收藏"
    "HISTORY" -> "最近播放"
    "PLAYLIST" -> "歌单"
    "LIBRARY" -> "音乐库"
    else -> ""
  }
  if (report.loginStage.isNotBlank()) {
    Text("$origin · $entry", style = MaterialTheme.typography.titleMedium)
    Text(displayTime.format(Instant.ofEpochMilli(report.timeMillis)), style = MaterialTheme.typography.bodySmall)
    return
  }
  val search = report.generation == 0L && report.events.firstOrNull()?.stage == MusicPlaybackStage.SEARCH
  Text(listOf(report.title.ifBlank { "未识别歌曲" }, report.artist).filter { it.isNotBlank() }.joinToString(" · "),
    style = MaterialTheme.typography.titleMedium, maxLines = 2, overflow = TextOverflow.Ellipsis)
  Text(listOf(displayTime.format(Instant.ofEpochMilli(report.timeMillis)), origin, entry,
    (if (search) "检索 · " else "") + report.result.label).filter { it.isNotBlank() }.joinToString("  "),
    style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
}

private fun MusicDiagnosticReport.summary() = if (loginStage.isNotBlank()) {
  val label = when(loginStage) {
    "SUBMIT" -> "提交验证码失败"
    "SESSION" -> "读取登录信息失败"
    "PROFILE" -> "核验账号失败"
    "SAVE" -> "保存账号失败"
    "VERIFIED" -> "已核验并保存账号"
    else -> "登录状态未知"
  }
  label + events.lastOrNull()?.code?.let { " · 平台代码 $it" }.orEmpty()
} else listOfNotNull(
  selected.takeIf { it.isNotEmpty() }, selectedQuality.takeIf { it.isNotEmpty() },
  startupMs?.let { "启动 $it ms" } ?: "耗时 $elapsedMs ms", "HTTP $httpRequests 次",
  if (recoveries > 0) "恢复 $recoveries 次" else null,
).joinToString(" · ")

private fun MusicEvent.layerName() = error?.layer?.name ?: stage.name

private val MusicProvider.label get() = when (this) {
  MusicProvider.ACCOUNT -> "平台账号"
  MusicProvider.SCRIPT -> "自定义音源"
  MusicProvider.BILIBILI -> "B 站"
  MusicProvider.CACHE -> "链接缓存"
}

private val MusicRouteDecision.label get() = when (this) {
  MusicRouteDecision.NOT_APPLICABLE -> "本轮不适用"
  MusicRouteDecision.ACCOUNT_NOT_CONFIGURED -> "没有平台账号登录信息"
  MusicRouteDecision.FIXED_SOURCE -> "受固定音源设置限制"
  MusicRouteDecision.FIXED_SCRIPT_UNAVAILABLE -> "固定音源未启用或不在配置中"
  MusicRouteDecision.NO_SCRIPTS_CONFIGURED -> "当前没有配置自定义音源"
  MusicRouteDecision.SCRIPT_DISABLED -> "自定义音源未启用"
  MusicRouteDecision.PLATFORM_UNSUPPORTED -> "未声明此平台的能力"
  MusicRouteDecision.QUALITY_UNSUPPORTED -> "没有符合设置的音质"
  MusicRouteDecision.ROUTE_EXCLUDED -> "此路径在本次解析中已排除"
  MusicRouteDecision.DUPLICATE_ROUTE -> "同一候选已列入"
  MusicRouteDecision.PLAYBACK_FAMILY_OFF -> "已在音源管理中关闭这类播放音源"
  MusicRouteDecision.BILIBILI_PATH_DISABLED -> "当前版本没有可用的 B 站播放通道"
  MusicRouteDecision.AUTO_SWITCH_OFF -> "自动切换未开启"
  MusicRouteDecision.CROSS_PLATFORM_OFF -> "跨平台切换未开启"
  MusicRouteDecision.CATALOG_REJECTED -> "已有完整匹配失败记录"
  MusicRouteDecision.COOLDOWN -> "冷却中或暂不能探测"
  MusicRouteDecision.OTHER_SOURCE_WON -> "另一条路径先成功"
  MusicRouteDecision.ROUTE_LIMIT -> "已达音源尝试上限"
  MusicRouteDecision.MEDIA_LIMIT -> "已达媒体连接上限"
  MusicRouteDecision.REQUEST_ENDED -> "请求结束前未轮到"
  MusicRouteDecision.CANCELLED -> "请求取消"
  MusicRouteDecision.SUPERSEDED -> "已切换到其他播放请求"
  MusicRouteDecision.LINK_REJECTED -> "该链接此前已被拒绝"
  MusicRouteDecision.LINK_NOT_ADMITTED -> "链接未进入媒体连接"
  MusicRouteDecision.MEDIA_SLOT_TIMEOUT -> "等候媒体连接超时"
}

private fun routeCount(value: Int) = if (value >= MUSIC_ROUTE_COUNT_LIMIT) "≥$MUSIC_ROUTE_COUNT_LIMIT" else value.toString()
private fun MusicRouteDecisionCount.label() =
  listOfNotNull(provider?.label, reason.label, routeCount(count)).joinToString(" · ")

@Composable
private fun ReportDetails(modifier: Modifier, report: MusicDiagnosticReport) {
  LazyColumn(modifier, contentPadding = PaddingValues(16.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
    item {
      Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
        ReportTitle(report)
        Text(report.summary())
        if (report.catalogId.isNotBlank()) {
          Text(listOfNotNull("歌曲 ID ${report.catalogId}",
            report.mediaMid.takeIf { it.isNotEmpty() }?.let { "媒体 ID $it" },
            report.songType?.let { "歌曲类型 $it" }).joinToString(" · "), style = MaterialTheme.typography.bodySmall)
          report.profileVerified?.let {
            Text(if (it) "已核验账号资料" else "未确认账号资料",style = MaterialTheme.typography.bodySmall)
          }
        }
        if (report.schema >= 2 && report.loginStage.isBlank()) {
          val stages = mapOf(
            MusicPlaybackStage.SEARCH to "检索", MusicPlaybackStage.MATCH to "匹配",
            MusicPlaybackStage.RESOLVE to "取址", MusicPlaybackStage.HTTP_HEADERS to "响应头",
            MusicPlaybackStage.PREFIX to "媒体前缀", MusicPlaybackStage.MPV_LOADED to "加载",
            MusicPlaybackStage.PLAYBACK to "开始播放", MusicPlaybackStage.STABLE to "稳定播放",
          )
          val passed = report.stages.entries.lastOrNull { it.value in setOf(MusicPlaybackOutcome.OK,
            MusicPlaybackOutcome.REUSED, MusicPlaybackOutcome.CACHE_HIT, MusicPlaybackOutcome.LOCAL_HIT) }
          val last = passed?.let { stages[it.key] }
          Text("最后通过阶段 ${last ?: "尚未确认"} · 构建 ${report.buildSha} · 版本 ${report.versionCode}",
            style = MaterialTheme.typography.bodySmall)
          if (report.result == MusicResult.FAILED && report.routePlans.isEmpty()) {
            Text("请先查看报告中的失败阶段。", style = MaterialTheme.typography.bodySmall)
          }
        }
        report.media?.let { info ->
          val format = listOf(info.container, info.codec, info.output).filter { it.isNotBlank() }
          Text((format + listOfNotNull(info.sampleRateHz?.let { "$it Hz" },
            info.bitrateBps?.let { "$it bps" } ?: "码率未知", info.durationMs?.let { "时长 $it ms" }))
            .joinToString(" · "), style = MaterialTheme.typography.bodySmall)
        }
        if (report.generation > 0) {
          Text("队列 ${report.queueIndex + 1} / ${report.queueSize} · 代数 ${report.generation} · " +
            if (report.played) "已确认播放" else "未确认播放", style = MaterialTheme.typography.bodySmall)
        }
        SelectionContainer { Text(report.traceId, fontFamily = FontFamily.Monospace, style = MaterialTheme.typography.labelMedium) }
        Text("复制和导出包含 QQ 音乐、网易云歌曲的曲名、艺人、歌曲标识和点播入口。请留意分享范围。", style = MaterialTheme.typography.bodySmall,
          color = MaterialTheme.colorScheme.onSurfaceVariant)
      }
    }
    if (report.routePlans.isNotEmpty() || report.routesNotStarted.isNotEmpty()) {
      item {
        Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
          Text("音源候选与实际尝试", style = MaterialTheme.typography.titleMedium)
          Text("已记录开始 ${report.attempts.count { it.routeStarted == true }} 次 · 开始尝试不等于发出 HTTP 请求",
            style = MaterialTheme.typography.bodySmall)
          report.routePlans.forEachIndexed { index, plan ->
            val round = if (report.routePlansOmitted > 0 && index == report.routePlans.lastIndex) "末轮"
              else "第 ${index + 1} 轮"
            val candidates = plan.candidates.entries.joinToString(" · ") { "${it.key.label} ${routeCount(it.value)}" }
            Text(listOfNotNull(round, plan.configuredScripts?.let { "自定义音源配置 ${routeCount(it)} 个" },
              if (candidates.isBlank()) "符合计划的候选 0 条" else "候选路径：$candidates")
              .joinToString(" · "), style = MaterialTheme.typography.bodySmall)
            plan.excluded.forEach { Text(it.label(), style = MaterialTheme.typography.bodySmall) }
          }
          if (report.routePlansOmitted > 0) {
            Text("省略了 ${routeCount(report.routePlansOmitted)} 轮中间计划", style = MaterialTheme.typography.bodySmall)
          }
          if (report.routesNotStarted.isNotEmpty()) {
            Text("已入候选但未开始（按路径累计）", style = MaterialTheme.typography.labelMedium)
            report.routesNotStarted.forEach { Text(it.label(), style = MaterialTheme.typography.bodySmall) }
          }
        }
      }
    }
    items(report.attempts) { attempt ->
      OutlinedCard(Modifier.fillMaxWidth()) {
        Column(Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
          Text("#${attempt.operation}  ${musicPlatforms[attempt.platform].orEmpty()}  ${attempt.source}  ${attempt.quality}",
            fontWeight = FontWeight.SemiBold)
          Text(listOfNotNull(attempt.routeStarted?.let { if (it) "已开始尝试" else "未开始尝试" },
            attempt.stage.name, attempt.failure?.label ?: attempt.outcome.name,
            attempt.httpStatus?.let { "HTTP $it" }, "${attempt.elapsedMs} ms", attempt.firstByteMs?.let { "首包 $it ms" })
            .joinToString(" · "), style = MaterialTheme.typography.bodySmall)
          val why = attempt.routeDecision?.label ?: attempt.reason.takeIf { attempt.routeProvider == null }
          if (!why.isNullOrBlank()) Text(why, style = MaterialTheme.typography.bodySmall)
        }
      }
    }
    item { Text("事件时间线" + if (report.suppressed > 0) " · 已精简 ${report.suppressed} 条" else "",
      style = MaterialTheme.typography.titleMedium) }
    items(report.events) { event ->
      val heading = buildList {
        add("+${event.atMs} ms")
        if (event.operation > 0) add("#${event.operation}")
        if (event.http > 0) add("HTTP №${event.http}")
        event.error?.causeId?.let { add("原因 #$it") }
        add(event.stage.name)
        add(event.outcome.name)
        if (event.repeats > 1) add("×${event.repeats}")
      }.joinToString("  ")
      Text(heading, fontFamily = FontFamily.Monospace, style = MaterialTheme.typography.labelMedium,
        color = if (event.error != null) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.primary)
      val details = listOfNotNull(event.source, event.durationMs?.let { "$it ms" }, event.status?.let { "HTTP $it" },
        event.code?.let { "业务码 $it" }, event.count?.let { "$it 条" }, event.score?.let { "评分 $it" },
        event.cooldownKind?.let { "冷却原因 ${it.label}" }, event.cooldownMs?.let { "剩余 $it ms" },
        event.routeDecision?.label ?: event.detail, event.error?.let { "${it.layer} / ${it.kind.label} · ${it.message}" })
        .filter { it.isNotBlank() }.joinToString(" · ")
      if (details.isNotBlank()) Text(details, style = MaterialTheme.typography.bodySmall)
      event.error?.safeDiagnosticSummary()?.let { safe ->
        val origin = (listOf(safe.type) + safe.stack).filter { it.isNotBlank() }
        if (origin.isNotEmpty()) Text(origin.joinToString(" · "), fontFamily = FontFamily.Monospace,
          style = MaterialTheme.typography.bodySmall)
      }
      event.relatedTraceId?.let { linked ->
        SelectionContainer { Text("关联追踪 $linked", fontFamily = FontFamily.Monospace, style = MaterialTheme.typography.labelSmall) }
      }
    }
  }
}

private fun MusicRate.display() = value?.let { "${(it * 100).roundToInt()}% ($successes/$attempts)" } ?: "—"

@Composable
private fun HealthList(modifier: Modifier, rows: List<MusicHealthSnapshot>) {
  LazyColumn(modifier, contentPadding = PaddingValues(16.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
    item {
      Text("本次运行最近 15 分钟 · 每个音源最多保留 192 个阶段样本。括号内为成功次数和尝试次数，取消不计入失败。")
    }
    if (rows.isEmpty()) item { Text("暂无健康样本") }
    items(rows.sortedWith(compareBy({ it.platform }, { it.source }))) { row ->
      OutlinedCard(Modifier.fillMaxWidth()) {
        Column(Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
          Text("${musicPlatforms[row.platform]} · ${row.source}", fontWeight = FontWeight.SemiBold)
          Text("搜索 ${row.search.display()}    匹配 ${row.match.display()}")
          Text("解析 ${row.resolve.display()}    连接 ${row.media.display()}")
          Text("实际播放 ${row.play.display()}    连续失败 ${row.consecutiveFailures}    中断 ${row.interruptions}")
          Text("备用命中 ${row.fallback.display()}    恢复 ${row.recovery.display()}")
          Text("启动平均 ${row.averageStartupMs?.let { "$it ms" } ?: "—"}    P95 ${row.p95StartupMs?.let { "$it ms" } ?: "—"}")
          if (row.errors.isNotEmpty()) Text(row.errors.entries.joinToString(" · ") { "${it.key.label} ${it.value}" },
            style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.error)
        }
      }
    }
  }
}

@Composable
private fun DiagnosticsHint(modifier: Modifier, text: String) {
  Box(modifier.padding(24.dp), contentAlignment = Alignment.Center) {
    Text(text, color = MaterialTheme.colorScheme.onSurfaceVariant)
  }
}
