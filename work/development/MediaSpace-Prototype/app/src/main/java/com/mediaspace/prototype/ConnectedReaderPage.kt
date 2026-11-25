package com.mediaspace.prototype

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.input.pointer.PointerEventPass
import androidx.compose.ui.input.pointer.changedToUpIgnoreConsumed
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalSoftwareKeyboardController
import androidx.compose.ui.semantics.CustomAccessibilityAction
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.customActions
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.zIndex
import kotlin.math.abs
import kotlin.math.roundToInt

private val ReaderLight = lightColorScheme(
  primary = MusicVisual.ink,
  onPrimary = Color.White,
  background = Color.White,
  surface = Color.White,
  onSurface = MusicVisual.ink,
  surfaceVariant = MusicVisual.surface,
  onSurfaceVariant = MusicVisual.secondary,
  outline = Color(0xFF777777),
  outlineVariant = MusicVisual.divider,
)

private val ReaderDark = darkColorScheme(
  primary = Color(0xFFECE9E2),
  onPrimary = Color(0xFF191919),
  background = Color(0xFF191919),
  surface = Color(0xFF202020),
  onSurface = Color(0xFFECE9E2),
  surfaceVariant = Color(0xFF343434),
  onSurfaceVariant = Color(0xFFBEBBB5),
  outline = Color(0xFF8D8983),
  outlineVariant = Color(0xFF414141),
)

private enum class ReaderPanel { Chapters, PageJump, Settings }

@Composable
fun ConnectedReaderPage(
  title: String,
  location: String,
  progress: Float,
  busy: Boolean,
  font: Int,
  dark: Boolean,
  chapters: List<String>,
  onBack: () -> Unit,
  onPrevious: () -> Unit,
  onNext: () -> Unit,
  onSeek: (Float) -> Unit,
  onChapter: (Int) -> Unit,
  onFont: (Int) -> Unit,
  onDark: () -> Unit,
  readingMode: String = "horizontal",
  onReadingMode: (String) -> Unit = {},
  handleHorizontalSwipes: Boolean = false,
  bodyTapSignal: Int = 0,
  observeBodyTaps: Boolean = true,
  showFont: Boolean = true,
  showReadingMode: Boolean = true,
  pdfPage: Int? = null,
  pdfPageCount: Int = 0,
  pdfFit: String = "width",
  onPdfFit: (String) -> Unit = {},
  pdfPaperBrightness: Float = .72f,
  onPdfPaperBrightness: (Float) -> Unit = {},
  currentChapter: Int? = null,
  chapterLevels: List<Int> = emptyList(),
  canGoPrevious: Boolean = true,
  canGoNext: Boolean = true,
  seekPreview: ((Float) -> String)? = null,
  onPdfPage: ((Int) -> Unit)? = null,
  content: @Composable () -> Unit,
) {
  var chrome by rememberSaveable { mutableStateOf(true) }
  var handledTapSignal by remember { mutableIntStateOf(bodyTapSignal) }
  LaunchedEffect(bodyTapSignal) {
    if ((bodyTapSignal - handledTapSignal) % 2 != 0) chrome = !chrome
    handledTapSignal = bodyTapSignal
  }

  val previous by rememberUpdatedState(onPrevious)
  val next by rememberUpdatedState(onNext)
  val previousAvailable by rememberUpdatedState(canGoPrevious)
  val nextAvailable by rememberUpdatedState(canGoNext)
  var panel by remember { mutableStateOf<ReaderPanel?>(null) }
  val isPdf = pdfPage != null
  val colors = if (dark) ReaderDark else ReaderLight

  MaterialTheme(colorScheme = colors) {
    Box(Modifier.fillMaxSize().background(colors.background).safeDrawingPadding()) {
      Box(
        Modifier.fillMaxSize().semantics {
          customActions = listOf(
            CustomAccessibilityAction(
              if (chrome) "隐藏阅读工具栏" else "显示阅读工具栏",
            ) {
              chrome = !chrome
              true
            },
          )
        }.pointerInput(readingMode, handleHorizontalSwipes, observeBodyTaps, busy) {
          if (busy || (!observeBodyTaps && !handleHorizontalSwipes)) return@pointerInput
          awaitEachGesture {
            val first = awaitFirstDown(requireUnconsumed = false, pass = PointerEventPass.Initial)
            var last = first
            var multiple = false
            var maxDistance = 0f
            do {
              val event = awaitPointerEvent(PointerEventPass.Initial)
              multiple = multiple || event.changes.size > 1
              event.changes.firstOrNull { it.id == first.id }?.let {
                last = it
                maxDistance = maxOf(maxDistance, (it.position - first.position).getDistance())
              }
            } while (event.changes.any { it.pressed })

            if (!multiple && last.changedToUpIgnoreConsumed()) {
              val delta = last.position - first.position
              if (observeBodyTaps && maxDistance < viewConfiguration.touchSlop &&
                last.uptimeMillis - first.uptimeMillis < 350L
              ) {
                chrome = !chrome
              } else if (
                readingMode == "horizontal" && handleHorizontalSwipes &&
                abs(delta.x) > viewConfiguration.touchSlop * 2 && abs(delta.x) > abs(delta.y) * 1.5f
              ) {
                if (delta.x < 0 && nextAvailable) next()
                if (delta.x > 0 && previousAvailable) previous()
              }
            }
          }
        },
      ) {
        content()
        if (busy) {
          Surface(
            modifier = Modifier.align(Alignment.Center),
            color = colors.surface,
            shape = RoundedCornerShape(12.dp),
          ) {
            Row(
              Modifier.padding(horizontal = 16.dp, vertical = 12.dp),
              horizontalArrangement = Arrangement.spacedBy(12.dp),
              verticalAlignment = Alignment.CenterVertically,
            ) {
              CircularProgressIndicator(Modifier.size(16.dp), strokeWidth = 2.dp)
              MusicLabel("正在打开…", size = 13, line = 20, color = colors.onSurface)
            }
          }
        }
      }

      AnimatedVisibility(chrome, Modifier.align(Alignment.TopCenter), enter = fadeIn(), exit = fadeOut()) {
        Surface(color = colors.surface.copy(alpha = .97f)) {
          Column(Modifier.fillMaxWidth()) {
            Row(
              Modifier.heightIn(min = 48.dp).padding(start = 8.dp, end = 16.dp),
              horizontalArrangement = Arrangement.spacedBy(8.dp),
              verticalAlignment = Alignment.CenterVertically,
            ) {
              MusicAction(R.drawable.ms_back, "返回", visual = 20.dp, tint = colors.onSurface, onClick = onBack)
              MusicLabel(title, Modifier.weight(1f), size = 15, line = 22, color = colors.onSurface)
              if (location.isNotBlank()) {
                MusicLabel(location, size = 12, line = 18, color = colors.onSurfaceVariant, editorial = true)
              }
            }
            MusicRule(color = colors.outlineVariant)
          }
        }
      }

      AnimatedVisibility(chrome, Modifier.align(Alignment.BottomCenter), enter = fadeIn(), exit = fadeOut()) {
        Surface(color = colors.surface.copy(alpha = .97f)) {
          Column(Modifier.fillMaxWidth()) {
            MusicRule(color = colors.outlineVariant)
            Column(Modifier.fillMaxWidth().padding(start = 24.dp, end = 24.dp, bottom = 8.dp)) {
              Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                if (chapters.isNotEmpty()) {
                  ReaderTextAction("目录", enabled = !busy) { panel = ReaderPanel.Chapters }
                }
                if (isPdf) {
                  ReaderTextAction("跳页", enabled = !busy && pdfPageCount > 0) { panel = ReaderPanel.PageJump }
                }
                Spacer(Modifier.weight(1f))
                ReaderTextAction("阅读设置", enabled = !busy) { panel = ReaderPanel.Settings }
              }
              ReaderSeekBar(
                progress = progress,
                enabled = !busy && (!isPdf || pdfPageCount > 1),
                preview = seekPreview ?: { fraction ->
                  if (isPdf && pdfPageCount > 0) {
                    "第 ${(fraction * (pdfPageCount - 1)).roundToInt() + 1} 页"
                  } else {
                    "${(fraction * 100).roundToInt()}%"
                  }
                },
                onSeek = onSeek,
              )
              Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                ReaderAction("上一页", Modifier.weight(1f), enabled = canGoPrevious && !busy, onClick = onPrevious)
                ReaderAction("下一页", Modifier.weight(1f), enabled = canGoNext && !busy, onClick = onNext)
              }
            }
          }
        }
      }
    }

    val close: () -> Unit = { panel = null }
    when (panel) {
      ReaderPanel.Chapters -> ReaderChapters(chapters, currentChapter, chapterLevels, close, onChapter)
      ReaderPanel.PageJump -> if (pdfPage != null && pdfPageCount > 0) {
        ReaderPageJump(pdfPage, pdfPageCount, close) { index ->
          onPdfPage?.invoke(index) ?: onSeek(index.toFloat() / (pdfPageCount - 1).coerceAtLeast(1))
        }
      }
      ReaderPanel.Settings -> ReaderSettings(
        font, dark, isPdf, showFont, showReadingMode, readingMode, pdfFit, pdfPaperBrightness,
        onFont, onDark, onReadingMode, onPdfFit, onPdfPaperBrightness, close,
      )
      null -> Unit
    }
  }
}

@Composable
private fun ReaderSeekBar(
  progress: Float,
  enabled: Boolean,
  preview: (Float) -> String,
  onSeek: (Float) -> Unit,
) {
  val colors = MaterialTheme.colorScheme
  var target by remember { mutableStateOf<Float?>(null) }
  BoxWithConstraints(Modifier.fillMaxWidth()) {
    Slider(
      value = target ?: progress.coerceIn(0f, 1f),
      onValueChange = { target = it },
      onValueChangeFinished = {
        target?.let(onSeek)
        target = null
      },
      enabled = enabled,
      modifier = Modifier.fillMaxWidth().semantics { contentDescription = "阅读进度" },
      colors = SliderDefaults.colors(inactiveTrackColor = colors.outlineVariant),
    )
    target?.let { fraction ->
      val previewWidth = minOf(160.dp, maxWidth)
      val thumb = maxWidth * fraction
      val x = (thumb - previewWidth / 2).coerceIn(0.dp, maxWidth - previewWidth)
      Box(
        Modifier.offset(x = x, y = (-24).dp).width(previewWidth).zIndex(1f),
        contentAlignment = Alignment.Center,
      ) {
        MusicLabel(
          preview(fraction),
          Modifier.background(colors.primary, RoundedCornerShape(8.dp)).padding(horizontal = 10.dp, vertical = 4.dp),
          size = 12,
          line = 18,
          color = colors.onPrimary,
        )
      }
    }
  }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun ReaderSheet(
  title: String,
  onDismiss: () -> Unit,
  content: @Composable ColumnScope.(close: () -> Unit) -> Unit,
) {
  val state = rememberModalBottomSheetState(skipPartiallyExpanded = true)
  val close = rememberSheetDismissMotion(state, onDismiss)
  val colors = MaterialTheme.colorScheme
  val lightSystemBars = colors.background == ReaderLight.background
  ModalBottomSheet(
    onDismissRequest = onDismiss,
    sheetState = state,
    containerColor = colors.surface,
    contentColor = colors.onSurface,
    shape = RoundedCornerShape(topStart = 24.dp, topEnd = 24.dp),
    scrimColor = Color.Black.copy(alpha = .32f),
    properties = ModalBottomSheetProperties(
      isAppearanceLightStatusBars = lightSystemBars,
      isAppearanceLightNavigationBars = lightSystemBars,
    ),
    dragHandle = {
      Box(Modifier.fillMaxWidth().height(24.dp), contentAlignment = Alignment.Center) {
        Spacer(Modifier.size(width = 32.dp, height = 4.dp).background(colors.outline, RoundedCornerShape(2.dp)))
      }
    },
  ) {
    Column(
      Modifier.fillMaxWidth().padding(start = 24.dp, end = 24.dp, bottom = 12.dp),
      verticalArrangement = Arrangement.spacedBy(12.dp),
    ) {
      Text(title, fontSize = 20.sp, lineHeight = 28.sp, fontWeight = FontWeight.SemiBold)
      content(close)
    }
  }
}

@Composable
private fun ReaderChapters(
  chapters: List<String>,
  currentChapter: Int?,
  chapterLevels: List<Int>,
  onDismiss: () -> Unit,
  onChoose: (Int) -> Unit,
) {
  ReaderSheet("目录", onDismiss) { close ->
    val colors = MaterialTheme.colorScheme
    val list = rememberLazyListState(
      initialFirstVisibleItemIndex = ((currentChapter ?: 0) - 1).coerceIn(0, chapters.lastIndex.coerceAtLeast(0)),
    )
    LazyColumn(
      Modifier.fillMaxWidth().heightIn(max = (LocalConfiguration.current.screenHeightDp * .50f).dp),
      state = list,
    ) {
      itemsIndexed(chapters) { index, name ->
        val selected = currentChapter == index
        val shape = RoundedCornerShape(8.dp)
        Row(
          Modifier.fillMaxWidth().heightIn(min = 48.dp).clip(shape)
            .background(if (selected) colors.surfaceVariant else Color.Transparent)
            .selectable(selected = selected, role = Role.Button, onClick = { onChoose(index); close() })
            .padding(start = (12 + (chapterLevels.getOrNull(index) ?: 0).coerceIn(0, 4) * 14).dp, end = 12.dp),
          horizontalArrangement = Arrangement.spacedBy(8.dp),
          verticalAlignment = Alignment.CenterVertically,
        ) {
          MusicLabel(name, Modifier.weight(1f).padding(vertical = 6.dp), size = 14, line = 22, color = colors.onSurface, maxLines = 3)
          if (selected) MusicLabel("当前", size = 12, line = 18, color = colors.onSurfaceVariant)
        }
      }
    }
    ReaderAction("关闭", Modifier.fillMaxWidth(), primary = true, onClick = close)
  }
}

@Composable
private fun ReaderPageJump(pageIndex: Int, pageCount: Int, onDismiss: () -> Unit, onJump: (Int) -> Unit) {
  ReaderSheet("跳页", onDismiss) { close ->
    var input by rememberSaveable { mutableStateOf("") }
    var tried by rememberSaveable { mutableStateOf(false) }
    val page = input.trim().toIntOrNull()?.takeIf { it in 1..pageCount }
    val invalid = tried && page == null
    val keyboard = LocalSoftwareKeyboardController.current
    val jump = {
      if (page != null) {
        keyboard?.hide()
        onJump(page - 1)
        close()
      } else {
        tried = true
      }
    }
    val colors = MaterialTheme.colorScheme
    MusicLabel("当前第 ${pageIndex + 1} 页，共 $pageCount 页", size = 14, line = 22, color = colors.onSurfaceVariant)
    OutlinedTextField(
      value = input,
      onValueChange = { input = it.take(12) },
      modifier = Modifier.fillMaxWidth(),
      label = { Text("输入页码") },
      keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number, imeAction = ImeAction.Go),
      keyboardActions = KeyboardActions(onGo = { jump() }),
      singleLine = true,
      isError = invalid,
      supportingText = { if (invalid) Text("请输入 1 到 $pageCount 之间的页码") },
    )
    ReaderAction("跳转", Modifier.fillMaxWidth(), primary = true, onClick = jump)
  }
}
@Composable
private fun ReaderSettings(
  font: Int,
  dark: Boolean,
  isPdf: Boolean,
  showFont: Boolean,
  showReadingMode: Boolean,
  readingMode: String,
  pdfFit: String,
  pdfPaperBrightness: Float,
  onFont: (Int) -> Unit,
  onDark: () -> Unit,
  onReadingMode: (String) -> Unit,
  onPdfFit: (String) -> Unit,
  onPdfPaperBrightness: (Float) -> Unit,
  onDismiss: () -> Unit,
) {
  ReaderSheet("阅读设置", onDismiss) { close ->
    val colors = MaterialTheme.colorScheme
    Column(
      Modifier.heightIn(max = (LocalConfiguration.current.screenHeightDp * .50f).dp)
        .verticalScroll(rememberScrollState()),
      verticalArrangement = Arrangement.spacedBy(12.dp),
    ) {
      if (showFont && !isPdf) {
        ReaderSetting("字号") {
          Row(
            Modifier.fillMaxWidth().background(colors.surfaceVariant, RoundedCornerShape(12.dp)),
            verticalAlignment = Alignment.CenterVertically,
          ) {
            ReaderTextAction("－", Modifier.weight(1f), enabled = font > 14, label = "减小字号") { onFont(font - 1) }
            MusicLabel(font.toString(), size = 16, line = 24, color = colors.onSurface, editorial = true)
            ReaderTextAction("＋", Modifier.weight(1f), enabled = font < 34, label = "增大字号") { onFont(font + 1) }
          }
        }
      }
      if (isPdf) {
        ReaderSetting("显示比例") {
          ReaderOptions("适合宽度", "适合整页", pdfFit == "width", { onPdfFit("width") }, { onPdfFit("page") })
        }
      }
      if (showReadingMode) {
        ReaderSetting("翻页方式") {
          ReaderOptions(
            "左右翻页", "上下滑动", readingMode == "horizontal",
            { onReadingMode("horizontal") }, { onReadingMode("vertical") },
          )
        }
      }
      ReaderSetting("阅读主题") {
        ReaderOptions("日间", "夜间", !dark, { if (dark) onDark() }, { if (!dark) onDark() })
      }
      if (isPdf && dark) {
        ReaderSetting("纸面亮度 · ${(pdfPaperBrightness * 100).roundToInt()}%") {
          Slider(
            value = pdfPaperBrightness.coerceIn(.5f, 1f),
            onValueChange = onPdfPaperBrightness,
            valueRange = .5f..1f,
            modifier = Modifier.fillMaxWidth().semantics { contentDescription = "纸面亮度" },
            colors = SliderDefaults.colors(inactiveTrackColor = colors.outlineVariant),
          )
        }
      }
    }
    ReaderAction("完成", Modifier.fillMaxWidth(), primary = true, onClick = close)
  }
}

@Composable
private fun ReaderSetting(label: String, content: @Composable () -> Unit) {
  Column(Modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(4.dp)) {
    MusicLabel(label, size = 13, line = 20, color = MaterialTheme.colorScheme.onSurfaceVariant)
    content()
  }
}

@Composable
private fun ReaderOptions(
  first: String,
  second: String,
  firstSelected: Boolean,
  onFirst: () -> Unit,
  onSecond: () -> Unit,
) {
  Row(Modifier.fillMaxWidth().selectableGroup(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
    ReaderOption(first, Modifier.weight(1f), firstSelected, onFirst)
    ReaderOption(second, Modifier.weight(1f), !firstSelected, onSecond)
  }
}

@Composable
private fun ReaderOption(label: String, modifier: Modifier, selected: Boolean, onClick: () -> Unit) {
  val colors = MaterialTheme.colorScheme
  val shape = RoundedCornerShape(12.dp)
  Box(
    modifier.heightIn(min = 48.dp).clip(shape)
      .background(if (selected) colors.primary else colors.surfaceVariant)
      .selectable(selected = selected, role = Role.RadioButton, onClick = onClick)
      .padding(horizontal = 8.dp, vertical = 8.dp),
    contentAlignment = Alignment.Center,
  ) {
    Text(
      label,
      fontSize = 14.sp,
      lineHeight = 20.sp,
      color = if (selected) colors.onPrimary else colors.onSurface,
      textAlign = TextAlign.Center,
    )
  }
}

@Composable
private fun ReaderTextAction(
  text: String,
  modifier: Modifier = Modifier,
  enabled: Boolean = true,
  label: String = text,
  onClick: () -> Unit,
) {
  val colors = MaterialTheme.colorScheme
  Box(
    modifier.sizeIn(minWidth = 48.dp, minHeight = 48.dp).clip(RoundedCornerShape(8.dp))
      .clickable(enabled = enabled, role = Role.Button, onClickLabel = label, onClick = onClick)
      .padding(horizontal = 8.dp, vertical = 4.dp),
    contentAlignment = Alignment.Center,
  ) {
    MusicLabel(text, size = 14, line = 20, color = colors.onSurface.copy(alpha = if (enabled) 1f else .38f))
  }
}

@Composable
private fun ReaderAction(
  text: String,
  modifier: Modifier,
  enabled: Boolean = true,
  primary: Boolean = false,
  onClick: () -> Unit,
) {
  val colors = MaterialTheme.colorScheme
  val background = if (primary) colors.primary else colors.surfaceVariant
  val foreground = if (primary) colors.onPrimary else colors.onSurface
  val shape = RoundedCornerShape(12.dp)
  Box(
    modifier.heightIn(min = 48.dp).clip(shape)
      .background(background.copy(alpha = if (enabled) 1f else .65f))
      .clickable(enabled = enabled, role = Role.Button, onClick = onClick)
      .padding(horizontal = 12.dp, vertical = 8.dp),
    contentAlignment = Alignment.Center,
  ) {
    Text(
      text,
      fontSize = 14.sp,
      lineHeight = 20.sp,
      color = foreground.copy(alpha = if (enabled) 1f else .38f),
      textAlign = TextAlign.Center,
    )
  }
}

@Composable
fun ReaderFailureDialog(message: String, dark: Boolean = false, onClose: () -> Unit) {
  MaterialTheme(colorScheme = if (dark) ReaderDark else ReaderLight) {
    AlertDialog(
      onDismissRequest = onClose,
      title = { Text("无法阅读") },
      text = { Text(message) },
      confirmButton = { TextButton(onClose) { Text("返回") } },
    )
  }
}
