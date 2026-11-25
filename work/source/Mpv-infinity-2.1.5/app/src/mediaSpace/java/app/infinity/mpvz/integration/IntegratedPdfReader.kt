/* SPDX-License-Identifier: AGPL-3.0-or-later */
package app.infinity.mpvz.integration

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.gestures.calculateCentroid
import androidx.compose.foundation.gestures.calculatePan
import androidx.compose.foundation.gestures.calculateZoom
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ColorFilter
import androidx.compose.ui.graphics.ColorMatrix
import androidx.compose.ui.graphics.FilterQuality
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.input.pointer.PointerEventPass
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.CustomAccessibilityAction
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.customActions
import androidx.compose.ui.semantics.onClick
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.IntRect
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.dp
import app.infinity.mpvz.ui.reader.PdfHandle
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.collectLatest
import kotlin.math.abs
import kotlin.math.ceil
import kotlin.math.floor
import kotlin.math.roundToInt

internal data class PdfReadingPosition(val page: Int, val offset: Float)

internal class IntegratedPdfReaderState(
  internal val handle: PdfHandle?,
  initialPosition: PdfReadingPosition,
  vertical: Boolean,
  fitWidth: Boolean,
) {
  val pageCount: Int get() = handle?.count ?: 0
  var position by mutableStateOf(
    initialPosition.copy(
      page = initialPosition.page.coerceIn(0, (pageCount - 1).coerceAtLeast(0)),
      offset = initialPosition.offset.takeIf(Float::isFinite)?.coerceIn(0f, 1f) ?: 0f,
    )
  )
    internal set
  internal var vertical by mutableStateOf(vertical)
  internal var fitWidth by mutableStateOf(fitWidth)
  internal var navigationVersion by mutableIntStateOf(0)
    private set
  private val aspects = mutableStateMapOf<Int, Float>()
  val canGoPrevious: Boolean get() = pageCount > 0 && position.page > 0
  val canGoNext: Boolean get() = position.page + 1 < pageCount

  fun goToPage(index: Int) {
    if (index !in 0 until pageCount) return
    if (index == position.page && position.offset == 0f) return
    position = PdfReadingPosition(index, 0f)
    navigationVersion++
  }

  internal fun cachedAspect(index: Int) = aspects[index] ?: DefaultPdfAspect

  internal suspend fun loadAspect(index: Int): Float {
    aspects[index]?.let { return it }
    val actual = try {
      handle?.pageAspectRatio(index) ?: DefaultPdfAspect
    } catch (error: CancellationException) {
      throw error
    } catch (_: Exception) {
      DefaultPdfAspect
    }
    aspects[index] = actual.takeIf { it.isFinite() && it > 0f } ?: DefaultPdfAspect
    return cachedAspect(index)
  }
}

@Composable
internal fun rememberIntegratedPdfReader(
  handle: PdfHandle?,
  initialPosition: PdfReadingPosition,
  vertical: Boolean,
  fitWidth: Boolean,
): IntegratedPdfReaderState {
  val state = remember(handle) { IntegratedPdfReaderState(handle, initialPosition, vertical, fitWidth) }
  SideEffect {
    state.vertical = vertical
    state.fitWidth = fitWidth
  }
  return state
}

private const val DefaultPdfAspect = .7071068f
private const val MaxPdfZoom = 4f

private data class PdfViewport(val size: Size, val fitWidth: Boolean) {
  fun paperSize(aspect: Float): Size {
    // Cap the baseline height so an unusually tall page remains measurable at maximum zoom.
    val heightLimit = if (fitWidth) 12_000f else minOf(12_000f, size.height)
    val width = minOf(size.width, heightLimit * aspect)
    return Size(width, width / aspect)
  }
}

private class PdfTransform {
  var zoom by mutableFloatStateOf(1f)
  var pan by mutableStateOf(Offset.Zero)
  var interacting by mutableStateOf(false)

  fun apply(viewport: PdfViewport, paper: Size, at: Offset, movement: Offset, factor: Float) {
    val next = (zoom * factor).coerceIn(1f, MaxPdfZoom)
    val relative = at - Offset(viewport.size.width / 2, viewport.size.height / 2)
    val moved = relative + (pan - relative) * (next / zoom) + movement
    zoom = next
    pan = limitPdfPan(viewport, paper, next, moved)
  }
}

private fun limitPdfPan(viewport: PdfViewport, paper: Size, zoom: Float, pan: Offset): Offset {
  val limitX = ((paper.width * zoom - viewport.size.width) / 2).coerceAtLeast(0f)
  val limitY = ((paper.height * zoom - viewport.size.height) / 2).coerceAtLeast(0f)
  return Offset(pan.x.coerceIn(-limitX, limitX), pan.y.coerceIn(-limitY, limitY))
}

@Composable
internal fun IntegratedPdfReader(
  state: IntegratedPdfReaderState,
  paperBrightness: Float = 1f,
  onTap: () -> Unit,
) {
  val handle = state.handle ?: return
  if (state.pageCount == 0) {
    Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
      Text("这个 PDF 没有可阅读的页面")
    }
    return
  }
  val filter = remember(paperBrightness) { pdfPaperFilter(paperBrightness) }
  BoxWithConstraints(Modifier.fillMaxSize().clipToBounds()) {
    if (constraints.maxWidth <= 0 || constraints.maxHeight <= 0) return@BoxWithConstraints
    val viewport = PdfViewport(
      Size(constraints.maxWidth.toFloat(), constraints.maxHeight.toFloat()),
      state.fitWidth,
    )
    val transform = remember(state, viewport, state.vertical, state.navigationVersion) { PdfTransform() }
    if (state.vertical) {
      ContinuousPdf(state, handle, viewport, transform, filter, onTap)
    } else {
      SinglePagePdf(state, handle, viewport, transform, filter, onTap)
    }
  }
}

@Composable
private fun ContinuousPdf(
  state: IntegratedPdfReaderState,
  handle: PdfHandle,
  viewport: PdfViewport,
  transform: PdfTransform,
  filter: ColorFilter?,
  onTap: () -> Unit,
) {
  val list = rememberLazyListState(initialFirstVisibleItemIndex = state.position.page)
  var ready by remember(state) { mutableStateOf(false) }
  val gap = 4.dp
  val navigationVersion = state.navigationVersion
  LaunchedEffect(state, viewport, transform) {
    val start = state.position
    val startPaper = viewport.paperSize(state.loadAspect(start.page))
    val offset = (start.offset * startPaper.height).roundToInt().coerceAtLeast(0)
    ready = true
    list.scrollToItem(start.page, offset)
    snapshotFlow {
      val first = list.layoutInfo.visibleItemsInfo.firstOrNull { it.index == list.firstVisibleItemIndex }
      if (first == null || transform.interacting) null
      else {
        val height = viewport.paperSize(state.cachedAspect(first.index)).height * transform.zoom
        PdfReadingPosition(first.index, (list.firstVisibleItemScrollOffset / height).coerceIn(0f, 1f))
      }
    }.collect { current ->
      if (current != null && navigationVersion == state.navigationVersion) state.position = current
    }
  }
  LaunchedEffect(state) { state.loadAspect(state.pageCount - 1) }
  fun adjust(at: Offset, movement: Offset, factor: Float) {
    val item = list.layoutInfo.visibleItemsInfo.minByOrNull { visible ->
      when {
        at.y < visible.offset -> visible.offset - at.y
        at.y > visible.offset + visible.size -> at.y - visible.offset - visible.size
        else -> 0f
      }
    } ?: return
    val paper = viewport.paperSize(state.cachedAspect(item.index))
    val oldZoom = transform.zoom
    transform.apply(viewport, paper, at, movement, factor)
    if (transform.zoom != oldZoom || movement.y != 0f) {
      val aboveFocus = at.y - item.offset
      val nextOffset = aboveFocus * (transform.zoom / oldZoom) - at.y - movement.y
      list.requestScrollToItem(item.index, nextOffset.roundToInt())
    }
  }
  val density = LocalDensity.current
  val lastHeight = viewport.paperSize(state.cachedAspect(state.pageCount - 1)).height * transform.zoom
  val bottomPadding = with(density) { (viewport.size.height - lastHeight - gap.toPx()).coerceAtLeast(0f).toDp() }
  Box(
    Modifier.fillMaxSize()
      .pdfGestures(
        transform,
        vertical = true,
        viewport = viewport.size,
        onTap = onTap,
        onTransform = ::adjust,
        onHorizontalSwipe = {},
      )
  ) {
    if (!ready) {
      CircularProgressIndicator(Modifier.align(Alignment.Center))
    } else {
      LazyColumn(
        state = list,
        modifier = Modifier.fillMaxSize(),
        contentPadding = PaddingValues(bottom = bottomPadding),
      ) {
        items(state.pageCount, key = { it }) { index ->
          LaunchedEffect(state, index) { state.loadAspect(index) }
          val paper = viewport.paperSize(state.cachedAspect(index))
          val height = with(density) { (paper.height * transform.zoom).toDp() }
          Box(Modifier.fillMaxWidth().height(height + gap)) {
            PdfPaper(
              handle = handle,
              index = index,
              modifier = Modifier.fillMaxWidth().height(height),
              base = paper,
              filter = filter,
              paperRect = {
                val zoomed = Size(paper.width * transform.zoom, paper.height * transform.zoom)
                val pan = limitPdfPan(viewport, paper, transform.zoom, transform.pan)
                val left = (viewport.size.width - zoomed.width) / 2 + pan.x
                Rect(Offset(left, 0f), zoomed)
              },
              visibleRect = { visiblePdfPage(list, index, viewport, transform) },
            )
          }
        }
      }
    }
  }
}

private fun visiblePdfPage(
  list: LazyListState,
  index: Int,
  viewport: PdfViewport,
  transform: PdfTransform,
): Rect? {
  if (transform.interacting || list.isScrollInProgress) return null
  val item = list.layoutInfo.visibleItemsInfo.firstOrNull { it.index == index } ?: return null
  return Rect(Offset(0f, -item.offset.toFloat()), viewport.size)
}

@Composable
private fun SinglePagePdf(
  state: IntegratedPdfReaderState,
  handle: PdfHandle,
  viewport: PdfViewport,
  transform: PdfTransform,
  filter: ColorFilter?,
  onTap: () -> Unit,
) {
  val index = state.position.page
  val paper = viewport.paperSize(state.cachedAspect(index))
  LaunchedEffect(state, index, transform) {
    val aspect = state.loadAspect(index)
    val height = viewport.paperSize(aspect).height
    val topAtRest = (viewport.size.height - height) / 2
    transform.pan = limitPdfPan(
      viewport, viewport.paperSize(aspect), 1f, Offset(0f, -state.position.offset * height - topAtRest)
    )
  }
  fun adjust(at: Offset, movement: Offset, factor: Float) {
    val prior = state.position
    transform.apply(viewport, paper, at, movement, factor)
    if (paper.height * transform.zoom > viewport.size.height) {
      val top = (viewport.size.height - paper.height * transform.zoom) / 2 + transform.pan.y
      state.position = prior.copy(offset = (-top / (paper.height * transform.zoom)).coerceIn(0f, 1f))
    }
  }
  PdfPaper(
    handle = handle,
    index = index,
    modifier = Modifier.fillMaxSize().pdfGestures(
      transform,
      vertical = false,
      viewport = viewport.size,
      onTap = onTap,
      onTransform = ::adjust,
      onHorizontalSwipe = { state.goToPage(index + it) },
    ),
    base = paper,
    filter = filter,
    paperRect = {
      val zoomed = Size(paper.width * transform.zoom, paper.height * transform.zoom)
      Rect(
        Offset((viewport.size.width - zoomed.width) / 2, (viewport.size.height - zoomed.height) / 2) + transform.pan,
        zoomed,
      )
    },
    visibleRect = { if (transform.interacting) null else Rect(Offset.Zero, viewport.size) },
  )
}

@Composable
private fun Modifier.pdfGestures(
  transform: PdfTransform,
  vertical: Boolean,
  viewport: Size,
  onTap: () -> Unit,
  onTransform: (Offset, Offset, Float) -> Unit,
  onHorizontalSwipe: (Int) -> Unit,
): Modifier {
  val tap by rememberUpdatedState(onTap)
  val adjust by rememberUpdatedState(onTransform)
  val turn by rememberUpdatedState(onHorizontalSwipe)
  fun toggleZoom(center: Offset) {
    val target = if (transform.zoom > 1.01f) 1f else 2.2f
    adjust(center, Offset.Zero, target / transform.zoom)
  }
  return this
    .semantics {
      onClick(label = "显示或隐藏阅读工具") { tap(); true }
      customActions = listOf(
        CustomAccessibilityAction(if (transform.zoom > 1.01f) "还原比例" else "放大页面") {
          toggleZoom(Offset(viewport.width / 2, viewport.height / 2))
          true
        }
      )
    }
    .pointerInput(transform, vertical) {
      val swipeThreshold = 48.dp.toPx()
      awaitEachGesture {
        val down = awaitFirstDown(requireUnconsumed = false, pass = PointerEventPass.Initial)
        var pinched = false
        var dragging = false
        var horizontal = false
        var total = Offset.Zero
        try {
          do {
            val event = awaitPointerEvent(PointerEventPass.Initial)
            val moved = event.changes.firstOrNull { it.id == down.id && it.pressed && it.previousPressed }
            val pressed = event.changes.count { it.pressed }
            if (pressed >= 2) {
              pinched = true
              transform.interacting = true
              val center = event.calculateCentroid(useCurrent = false)
              val zoom = event.calculateZoom()
              if (center != Offset.Unspecified && zoom.isFinite()) {
                adjust(center, event.calculatePan(), zoom)
              }
              event.changes.forEach { it.consume() }
            } else if (pressed == 1 && !pinched && moved != null) {
              val delta = moved.position - moved.previousPosition
              total += delta
              if (!dragging && total.getDistance() > viewConfiguration.touchSlop) {
                dragging = true
                horizontal = abs(total.x) > abs(total.y)
              }
              if (dragging && (!vertical || horizontal && transform.zoom > 1.01f)) {
                transform.interacting = true
                val movement = if (vertical) Offset(delta.x, 0f) else delta
                adjust(moved.previousPosition, movement, 1f)
                moved.consume()
              }
            } else if (pinched) {
              event.changes.forEach { it.consume() }
            }
          } while (event.changes.any { it.pressed })
          if (!vertical && !pinched && horizontal && abs(total.x) > swipeThreshold && transform.zoom <= 1.01f) {
            turn(if (total.x < 0f) 1 else -1)
          }
        } finally {
          transform.interacting = false
        }
      }
    }
    .pointerInput(transform) {
      detectTapGestures(
        onTap = { tap() },
        onDoubleTap = { toggleZoom(it) },
      )
    }
}

private data class PdfTileRequest(val fullSize: IntSize, val source: IntRect)
private data class PdfTile(val request: PdfTileRequest, val bitmap: ImageBitmap)

@Composable
private fun PdfPaper(
  handle: PdfHandle,
  index: Int,
  modifier: Modifier,
  base: Size,
  filter: ColorFilter?,
  paperRect: () -> Rect,
  visibleRect: () -> Rect?,
) {
  val currentPaperRect by rememberUpdatedState(paperRect)
  val currentVisibleRect by rememberUpdatedState(visibleRect)
  var baseImage by remember(handle, index) { mutableStateOf<ImageBitmap?>(null) }
  var detail by remember(handle, index) { mutableStateOf<PdfTile?>(null) }
  var failed by remember(handle, index) { mutableStateOf(false) }
  val scale = minOf(1f, 1100f / base.width, 1500f / base.height)
  val baseSize = IntSize((base.width * scale).roundToInt().coerceAtLeast(1), (base.height * scale).roundToInt().coerceAtLeast(1))
  LaunchedEffect(handle, index, baseSize) {
    try {
      baseImage = handle.renderRegion(index, baseSize.width, baseSize.height, 0, 0, baseSize.width, baseSize.height).asImageBitmap()
      failed = false
    } catch (error: CancellationException) {
      throw error
    } catch (_: Exception) {
      failed = true
    }
  }
  LaunchedEffect(handle, index, baseSize) {
    snapshotFlow {
      val paper = currentPaperRect()
      val visible = currentVisibleRect()
      if (visible == null || paper.width <= baseSize.width * 1.15f && paper.height <= baseSize.height * 1.15f) null
      else pdfDetailTile(paper, visible)
    }.collectLatest { request ->
      if (request == null) {
        // Keep the last detail visible while dragging a short distance.
        if (currentVisibleRect() != null) detail = null
        return@collectLatest
      }
      if (request == detail?.request) return@collectLatest
      delay(140)
      val region = request.source
      try {
        val bitmap = handle.renderRegion(
          index, request.fullSize.width, request.fullSize.height,
          region.left, region.top, region.width, region.height,
        ).asImageBitmap()
        detail = PdfTile(request, bitmap)
      } catch (error: CancellationException) {
        throw error
      } catch (_: Exception) {
        detail = null
      }
    }
  }
  Box(modifier.clipToBounds()) {
    Canvas(Modifier.fillMaxSize().semantics { contentDescription = "第 ${index + 1} 页" }) {
      val paper = paperRect()
      drawRect(if (filter == null) Color.White else Color(0xFF999999), paper.topLeft, paper.size)
      baseImage?.let { drawPdfImage(it, paper, filter) }
      detail?.let { tile ->
        val (fullSize, source) = tile.request
        val x = paper.width / fullSize.width
        val y = paper.height / fullSize.height
        val target = Rect(
          paper.left + source.left * x, paper.top + source.top * y,
          paper.left + source.right * x, paper.top + source.bottom * y,
        )
        drawPdfImage(tile.bitmap, target, filter)
      }
    }
    if (failed && baseImage == null) {
      Text("第 ${index + 1} 页读取失败", Modifier.align(Alignment.Center), color = Color.Black)
    } else if (baseImage == null) {
      CircularProgressIndicator(Modifier.align(Alignment.Center))
    }
  }
}

private fun pdfDetailTile(paper: Rect, viewport: Rect): PdfTileRequest? {
  val visible = paper.intersect(viewport.inflate(48f))
  if (visible.width < 2f || visible.height < 2f) return null
  val scale = minOf(1f, 1440f / visible.width, 1600f / visible.height)
  val full = IntSize(
    (paper.width * scale).roundToInt().coerceAtLeast(1),
    (paper.height * scale).roundToInt().coerceAtLeast(1),
  )
  val x = full.width / paper.width
  val y = full.height / paper.height
  val left = floor((visible.left - paper.left) * x).toInt().coerceIn(0, full.width - 1)
  val top = floor((visible.top - paper.top) * y).toInt().coerceIn(0, full.height - 1)
  val right = ceil((visible.right - paper.left) * x).toInt().coerceIn(left + 1, full.width)
  val bottom = ceil((visible.bottom - paper.top) * y).toInt().coerceIn(top + 1, full.height)
  return PdfTileRequest(full, IntRect(left, top, right, bottom))
}

private fun DrawScope.drawPdfImage(image: ImageBitmap, rect: Rect, filter: ColorFilter?) {
  val left = rect.left.roundToInt()
  val top = rect.top.roundToInt()
  drawImage(
    image,
    dstOffset = IntOffset(left, top),
    dstSize = IntSize((rect.right.roundToInt() - left).coerceAtLeast(1), (rect.bottom.roundToInt() - top).coerceAtLeast(1)),
    colorFilter = filter,
    filterQuality = FilterQuality.Medium,
  )
}

private fun pdfPaperFilter(paperBrightness: Float): ColorFilter? {
  val brightness = paperBrightness.coerceIn(.35f, 1f)
  if (brightness == 1f) return null
  return ColorFilter.colorMatrix(ColorMatrix().apply { setToScale(brightness, brightness, brightness, 1f) })
}
