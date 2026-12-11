package app.infinity.mpvz.integration

import android.net.Uri
import android.os.Bundle
import android.view.View
import android.widget.FrameLayout
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.appcompat.app.AppCompatActivity
import androidx.compose.foundation.gestures.scrollBy
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.core.view.WindowCompat
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.ViewModelProvider
import app.infinity.mpvz.ui.reader.BookLibraryViewModel
import app.infinity.mpvz.ui.reader.PdfHandle
import app.infinity.mpvz.ui.reader.ReadingDocument
import com.mediaspace.prototype.ConnectedReaderPage
import com.mediaspace.prototype.ReaderFailureDialog
import java.io.File
import kotlin.math.roundToInt
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.debounce
import kotlinx.coroutines.flow.first
import org.json.JSONObject
import org.readium.r2.navigator.epub.EpubNavigatorFactory
import org.readium.r2.navigator.epub.EpubNavigatorFragment
import org.readium.r2.navigator.epub.EpubPreferences
import org.readium.r2.navigator.input.InputListener
import org.readium.r2.navigator.input.TapEvent
import org.readium.r2.navigator.preferences.Theme
import org.readium.r2.shared.publication.Layout
import org.readium.r2.shared.publication.Link
import org.readium.r2.shared.publication.Locator
import org.readium.r2.shared.publication.Publication
import org.readium.r2.shared.publication.services.isRestricted
import org.readium.r2.shared.publication.services.positions
import org.readium.r2.shared.util.asset.AssetRetriever
import org.readium.r2.shared.util.getOrElse
import org.readium.r2.shared.util.http.DefaultHttpClient
import org.readium.r2.streamer.PublicationOpener
import org.readium.r2.streamer.parser.DefaultPublicationParser

class ReadingActivity : AppCompatActivity() {
  override fun onCreate(state: Bundle?) {
    // A restored fragment needs the Publication factory that opened the book.
    super.onCreate(null)
    enableEdgeToEdge()
    val vm = ViewModelProvider(this)[BookLibraryViewModel::class.java]
    val bookId = intent.getStringExtra("book") ?: run { finish(); return }
    setContent { com.mediaspace.prototype.ProvideMprDesign { MaterialTheme { Reader(vm, bookId) } } }
  }

  @OptIn(FlowPreview::class)
  @Composable
  private fun Reader(vm: BookLibraryViewModel, id: String) {
    val books by vm.books.collectAsState()
    val book = books.firstOrNull { it.id == id }
    val document by vm.document.collectAsState()
    val readingBusy by vm.readingBusy.collectAsState()
    val font by vm.fontSize.collectAsState()
    val dark by vm.dark.collectAsState()
    val message by vm.message.collectAsState()
    val scope = rememberCoroutineScope()
    val prefs = remember { getSharedPreferences("text_reader_v1", MODE_PRIVATE) }
    val systemBars = remember { WindowCompat.getInsetsController(window, window.decorView) }
    SideEffect {
      systemBars.isAppearanceLightStatusBars = !dark
      systemBars.isAppearanceLightNavigationBars = !dark
    }

    var opening by remember { mutableStateOf(true) }
    var failure by remember { mutableStateOf<String?>(null) }
    var publication by remember { mutableStateOf<Publication?>(null) }
    var navigator by remember { mutableStateOf<EpubNavigatorFragment?>(null) }
    var epubPositions by remember { mutableStateOf(emptyList<Locator>()) }
    var epubLocation by remember { mutableStateOf<Locator?>(null) }
    var selectedEpubChapter by remember { mutableStateOf<Int?>(null) }
    var pdf by remember { mutableStateOf<PdfHandle?>(null) }
    var pdfToc by remember { mutableStateOf(emptyList<PdfOutlineEntry>()) }
    val isPdf = book?.format == "PDF"
    val isEpub = book?.format == "EPUB"
    val fixedEpub = publication?.metadata?.layout == Layout.FIXED
    var readingMode by remember { mutableStateOf(prefs.getString("readingMode", "horizontal") ?: "horizontal") }
    var pdfFit by remember { mutableStateOf(prefs.getString("pdfFit", null)) }
    var paperBrightness by remember { mutableFloatStateOf(prefs.getFloat("pdfPaperBrightness", .72f).coerceIn(.5f, 1f)) }
    val effectivePdfFit = pdfFit ?: if (readingMode == "vertical") "width" else "page"
    val initialPdfPosition = remember(id) {
      PdfReadingPosition(prefs.getInt("$id.pdfPage", 0), prefs.getFloat("$id.pdfFractionalOffset", 0f))
    }
    val pdfReader = rememberIntegratedPdfReader(pdf, initialPdfPosition, readingMode == "vertical", effectivePdfFit == "width")
    val textList = rememberLazyListState()
    var textRestored by remember { mutableStateOf<ReadingDocument?>(null) }
    var requestedTextPosition by remember { mutableStateOf<Pair<Int, Float>?>(null) }
    var bodyTapSignal by remember { mutableIntStateOf(0) }

    DisposableEffect(navigator) {
      val current = navigator
      val listener = object : InputListener {
        override fun onTap(event: TapEvent): Boolean {
          bodyTapSignal++
          return true
        }
      }
      current?.addInputListener(listener)
      onDispose { current?.removeInputListener(listener) }
    }
    LaunchedEffect(book?.id) {
      val currentBook = book ?: return@LaunchedEffect
      try {
        when (currentBook.format) {
          "EPUB" -> {
            val file = File(vm.originalUri(currentBook).path!!)
            withContext(Dispatchers.IO) { validateEpubArchive(file) }
            val http = DefaultHttpClient()
            val assets = AssetRetriever(contentResolver, http)
            val asset = assets.retrieve(file).getOrElse { error("无法打开 EPUB 文件") }
            val opened = PublicationOpener(DefaultPublicationParser(this@ReadingActivity, assetRetriever = assets, httpClient = http, pdfFactory = null))
              .open(asset, allowUserInteraction = false).getOrElse { error("EPUB 解析失败") }
            if (opened.isRestricted) {
              opened.close()
              error("这本书受保护，无法直接打开")
            }
            publication = opened
          }
          "PDF" -> pdf = withContext(Dispatchers.IO) { PdfHandle(File(vm.originalUri(currentBook).path!!)) }
          else -> vm.openBook(id)
        }
      } catch (e: CancellationException) {
        throw e
      } catch (e: Exception) {
        failure = e.message ?: "书籍打开失败"
      } finally {
        opening = false
      }
    }
    LaunchedEffect(publication) {
      val current = publication ?: return@LaunchedEffect
      epubPositions = try {
        withContext(Dispatchers.Default) { current.positions() }
      } catch (e: CancellationException) {
        throw e
      } catch (_: Exception) {
        emptyList()
      }
    }
    LaunchedEffect(pdf) {
      val opened = pdf ?: return@LaunchedEffect
      val currentBook = book ?: return@LaunchedEffect
      pdfToc = withContext(Dispatchers.IO) {
        readPdfOutline(File(vm.originalUri(currentBook).path!!), opened.count)
      }
    }
    LaunchedEffect(message) { message?.let { failure = it } }
    LaunchedEffect(id) {
      if (withTimeoutOrNull(15_000) { vm.books.first { rows -> rows.any { it.id == id } } } == null) {
        failure = "未找到这本书，请返回书架重新导入"
        opening = false
      }
    }
    DisposableEffect(publication) {
      val opened = publication
      onDispose { opened?.close() }
    }
    DisposableEffect(pdf) {
      val opened = pdf
      onDispose {
        // PdfHandle serializes closing with any in-flight page render.
        opened?.let { CoroutineScope(Dispatchers.IO).launch { it.release() } }
      }
    }

    val epubToc = remember(publication) { publication?.let(::buildEpubToc).orEmpty() }
    val epubReadingOrder = remember(publication) {
      publication?.readingOrder.orEmpty().map { resourcePath(it.url().toString()) }
    }
    val epubChapter = findEpubChapter(epubLocation, epubToc, epubReadingOrder, selectedEpubChapter)
    LaunchedEffect(navigator, epubToc, epubReadingOrder) {
      navigator?.currentLocator?.collect { locator ->
        val chapter = findEpubChapter(locator, epubToc, epubReadingOrder, selectedEpubChapter)
        epubLocation = locator
        val legacyChapter = prefs.getInt("$id.chapter", 0)
        val editor = prefs.edit()
        if (prefs.contains("$id.chapter") && !prefs.contains("$id.legacyProgressBackup")) {
          val legacy = JSONObject()
            .put("chapter", legacyChapter)
            .put("index", prefs.getInt("$id.index", 0))
            .put("offset", prefs.getInt("$id.offset", 0))
            .put("fraction", prefs.getFloat("$id.fraction", 0f))
          editor.putString("$id.legacyProgressBackup", legacy.toString())
        }
        val progress = (locator.locations.totalProgression ?: 0.0).toFloat().coerceIn(0f, 1f)
        editor.putString("$id.locator", locator.toJSON().toString())
          .putString("$id.chapterTitle", chapter?.let { epubToc[it].title } ?: locator.title)
          .putFloat("$id.epubFraction", progress)
          .putFloat("$id.fraction", progress)
          .putInt("$id.chapter", locator.locations.position ?: 0)
          .putLong("$id.readAt", System.currentTimeMillis())
          .apply()
      }
    }
    fun epubPreferences() = EpubPreferences(
      scroll = if (fixedEpub) null else readingMode == "vertical",
      fontSize = if (fixedEpub) null else font / 20.0,
      theme = if (dark) Theme.DARK else Theme.LIGHT,
    )
    LaunchedEffect(navigator, font, dark, readingMode, fixedEpub) {
      navigator?.submitPreferences(epubPreferences())
    }

    fun savePdf(position: PdfReadingPosition) {
      prefs.edit().putInt("$id.pdfPage", position.page)
        .putFloat("$id.pdfFractionalOffset", position.offset)
        .putLong("$id.readAt", System.currentTimeMillis())
        .apply()
    }
    LaunchedEffect(pdf, pdfReader) {
      if (pdf != null) snapshotFlow { pdfReader.position }.debounce(160).collect(::savePdf)
    }
    LaunchedEffect(document) {
      val current = document ?: return@LaunchedEffect
      val target = requestedTextPosition?.takeIf { it.first == current.chapter }
      if (target == null) textList.scrollToItem(current.restoreIndex, current.restoreOffset)
      else {
        textList.scrollToItem(textSeekIndex(target.second, current))
        requestedTextPosition = null
      }
      textRestored = current
    }
    LaunchedEffect(textRestored) {
      val current = textRestored ?: return@LaunchedEffect
      snapshotFlow { textList.firstVisibleItemIndex to textList.firstVisibleItemScrollOffset }
        .debounce(350).collect { if (document === current) saveTextPosition(vm, current, textList) }
    }
    val flushProgress by rememberUpdatedState<() -> Unit>({
      if (pdf != null) savePdf(pdfReader.position)
      textRestored?.takeIf { it === document }?.let { saveTextPosition(vm, it, textList) }
    })
    DisposableEffect(lifecycle) {
      val observer = LifecycleEventObserver { _, event ->
        if (event == Lifecycle.Event.ON_STOP) flushProgress()
      }
      lifecycle.addObserver(observer)
      onDispose { lifecycle.removeObserver(observer) }
    }

    val pageCount = pdf?.count ?: 0
    val pdfPage = pdfReader.position.page.coerceIn(0, (pageCount - 1).coerceAtLeast(0))
    val textChapter = document?.chapter ?: 0
    val textChapters = book?.chapters.orEmpty()
    val epubProgress = epubLocation?.locations?.totalProgression?.toFloat()
      ?: prefs.getFloat("$id.epubFraction", 0f)
    val progress = when {
      isPdf -> pdfPage.toFloat() / (pageCount - 1).coerceAtLeast(1)
      isEpub -> epubProgress
      else -> document?.let { current ->
        if (current === textRestored) textProgress(current, textList)
        else book?.let(vm::readingProgress) ?: 0f
      } ?: 0f
    }.coerceIn(0f, 1f)
    val location = when {
      isPdf && pageCount > 0 -> "${pdfPage + 1} / $pageCount"
      isEpub -> "${(progress * 100).roundToInt()}%"
      !isPdf && document != null -> "${(progress * 100).roundToInt()}%"
      else -> ""
    }
    fun navigateText(chapter: Int, fraction: Float) {
      val current = document ?: return
      if (chapter == current.chapter) {
        scope.launch { textList.scrollToItem(textSeekIndex(fraction, current)) }
      } else {
        saveTextPosition(vm, current, textList)
        requestedTextPosition = chapter to fraction
        vm.changeChapter(chapter)
      }
    }
    fun movePage(direction: Int) {
      when {
        isPdf -> pdfReader.goToPage(pdfPage + direction)
        isEpub -> if (direction > 0) navigator?.goForward() else navigator?.goBackward()
        else -> {
          val canScroll = if (direction > 0) textList.canScrollForward else textList.canScrollBackward
          if (canScroll) {
            scope.launch { textList.scrollBy(direction * textList.layoutInfo.viewportSize.height.toFloat()) }
          } else if (textChapter + direction in textChapters.indices) {
            navigateText(textChapter + direction, if (direction > 0) 0f else 1f)
          }
        }
      }
    }
    fun epubTarget(fraction: Float) = epubPositions.getOrNull(
      (fraction * (epubPositions.size - 1)).roundToInt().coerceAtLeast(0)
    )
    fun textTarget(fraction: Float): Pair<Int, Float> {
      val acrossChapters = fraction * textChapters.size
      val chapter = acrossChapters.toInt().coerceIn(0, (textChapters.size - 1).coerceAtLeast(0))
      return chapter to (acrossChapters - chapter).coerceIn(0f, 1f)
    }

    ConnectedReaderPage(
      title = book?.title ?: "阅读",
      location = location,
      progress = progress,
      busy = opening || readingBusy || isEpub && navigator == null && failure == null,
      font = font,
      dark = dark,
      chapters = when {
        isPdf -> pdfToc.map { it.title }
        isEpub -> epubToc.map { it.title }
        else -> textChapters.map { it.title }
      },
      onBack = { flushProgress(); finish() },
      onPrevious = { movePage(-1) },
      onNext = { movePage(1) },
      onSeek = { fraction ->
        when {
          isPdf -> pdfReader.goToPage((fraction * (pageCount - 1)).roundToInt())
          isEpub -> epubTarget(fraction)?.let { navigator?.go(it) }
          else -> textTarget(fraction).let { (chapter, offset) -> navigateText(chapter, offset) }
        }
      },
      onChapter = { index ->
        when {
          isPdf -> pdfToc.getOrNull(index)?.let { pdfReader.goToPage(it.page) }
          isEpub -> epubToc.getOrNull(index)?.let { entry ->
            selectedEpubChapter = index
            navigator?.go(entry.link)
          }
          else -> navigateText(index, 0f)
        }
      },
      onFont = vm::setFont,
      onDark = vm::toggleDark,
      readingMode = if (fixedEpub) "horizontal" else readingMode,
      onReadingMode = {
        readingMode = it
        prefs.edit().putString("readingMode", it).apply()
      },
      handleHorizontalSwipes = !isPdf && !isEpub,
      bodyTapSignal = bodyTapSignal,
      observeBodyTaps = !isEpub && !isPdf,
      showFont = !isPdf && !fixedEpub,
      showReadingMode = !fixedEpub,
      pdfPage = pdfPage.takeIf { isPdf },
      pdfPageCount = pageCount,
      pdfFit = effectivePdfFit,
      onPdfFit = {
        pdfFit = it
        prefs.edit().putString("pdfFit", it).apply()
      },
      pdfPaperBrightness = paperBrightness,
      onPdfPaperBrightness = {
        paperBrightness = it
        prefs.edit().putFloat("pdfPaperBrightness", it).apply()
      },
      onPdfPage = pdfReader::goToPage,
      currentChapter = when {
        isPdf -> pdfToc.indices.filter { pdfToc[it].page <= pdfPage }.maxByOrNull { pdfToc[it].page }
        isEpub -> epubChapter
        else -> textChapter
      },
      chapterLevels = if (isPdf) pdfToc.map { it.depth } else epubToc.map { it.depth },
      canGoPrevious = when {
        opening || readingBusy -> false
        isPdf -> pdfPage > 0
        isEpub -> epubLocation != null && (epubProgress > 0f || (epubLocation?.locations?.position ?: 1) > 1)
        else -> textList.canScrollBackward || textChapter > 0
      },
      canGoNext = when {
        opening || readingBusy -> false
        isPdf -> pdfPage + 1 < pageCount
        isEpub -> epubLocation != null && epubProgress < 1f
        else -> textList.canScrollForward || textChapter < textChapters.lastIndex
      },
      seekPreview = { fraction ->
        when {
          isPdf -> "第 ${(fraction * (pageCount - 1).coerceAtLeast(0)).roundToInt() + 1} 页"
          isEpub -> {
            val target = epubTarget(fraction)
            val chapter = findEpubChapter(target, epubToc, epubReadingOrder)
            chapter?.let { epubToc[it].title } ?: target?.title ?: "${(fraction * 100).roundToInt()}%"
          }
          else -> textChapters.getOrNull(textTarget(fraction).first)?.title ?: "${(fraction * 100).roundToInt()}%"
        }
      },
    ) {
      when {
        isEpub -> publication?.let { opened ->
          AndroidView(
            factory = { context ->
              FrameLayout(context).apply {
                this.id = View.generateViewId()
                post {
                  if (!isAttachedToWindow || isFinishing || isDestroyed || supportFragmentManager.isDestroyed) return@post
                  val storedLocator = runCatching {
                    prefs.getString("$id.locator", null)?.let { Locator.fromJSON(JSONObject(it)) }
                  }.getOrNull()
                  val oldChapter = prefs.getInt("$id.chapter", 0)
                  val oldPath = textChapters.getOrNull(oldChapter)?.path
                  val restored = if (storedLocator == null && prefs.contains("$id.chapter")) {
                    val link = opened.readingOrder.firstOrNull { resourcePath(it.url().toString()) == oldPath }
                    link?.let(opened::locatorFromLink)?.let { locator ->
                      val fraction = (prefs.getFloat("$id.fraction", 0f) * textChapters.size - oldChapter).coerceIn(0f, 1f)
                      locator.copy(locations = locator.locations.copy(progression = fraction.toDouble()))
                    }
                  } else storedLocator
                  val factory = EpubNavigatorFactory(opened).createFragmentFactory(restored)
                  val fragment = factory.instantiate(classLoader, EpubNavigatorFragment::class.java.name) as EpubNavigatorFragment
                  supportFragmentManager.beginTransaction().add(this.id, fragment, "reading-epub").commitNowAllowingStateLoss()
                  navigator = fragment
                }
              }
            },
            modifier = Modifier.fillMaxSize(),
          )
        }
        isPdf -> IntegratedPdfReader(pdfReader, if (dark) paperBrightness else 1f) { bodyTapSignal++ }
        else -> LazyColumn(
          state = textList,
          userScrollEnabled = readingMode == "vertical",
          modifier = Modifier.fillMaxSize(),
          contentPadding = PaddingValues(horizontal = 24.dp, vertical = 24.dp),
        ) {
          items(document?.paragraphs.orEmpty()) { paragraph ->
            Text(
              paragraph,
              fontSize = font.sp,
              lineHeight = (font * 1.75).sp,
              color = if (dark) Color(0xFFE5E2DA) else Color.Black,
              modifier = Modifier.padding(bottom = 20.dp),
            )
          }
        }
      }
    }
    failure?.let { ReaderFailureDialog(it, dark) { finish() } }
  }
}

private data class EpubChapter(val link: Link, val title: String, val depth: Int, val href: String)

private fun buildEpubToc(publication: Publication): List<EpubChapter> = buildList {
  val pending = ArrayDeque(publication.tableOfContents.ifEmpty { publication.readingOrder }.map { it to 0 })
  while (pending.isNotEmpty()) {
    val (link, depth) = pending.removeFirst()
    add(EpubChapter(link, link.title?.takeIf(String::isNotBlank) ?: "第${size + 1}节", depth, Uri.decode(link.url().toString())))
    link.children.asReversed().forEach { pending.addFirst(it to depth + 1) }
  }
}

private fun resourcePath(href: String) = Uri.decode(href).substringBefore('#').removePrefix("/")

private fun findEpubChapter(
  locator: Locator?,
  toc: List<EpubChapter>,
  order: List<String>,
  selected: Int? = null,
): Int? {
  locator ?: return null
  val href = Uri.decode(locator.href.toString())
  val path = resourcePath(href)
  val fragments = locator.locations.fragments.map(Uri::decode)
  val exact = toc.indexOfLast {
    resourcePath(it.href) == path &&
      (it.href == href || it.href.substringAfter('#', "") in fragments)
  }
  val anchored = toc.getOrNull(exact)?.href?.contains('#') == true
  if (anchored) return exact
  if (selected != null && toc.getOrNull(selected)?.let { resourcePath(it.href) == path } == true) return selected
  if (exact >= 0) return exact
  val onResource = toc.indexOfFirst { resourcePath(it.href) == path }
  if (onResource >= 0) return onResource
  val orderIndex = order.indexOf(path)
  return toc.indexOfLast { order.indexOf(resourcePath(it.href)) in 0..orderIndex }.takeIf { it >= 0 }
}

private fun textProgress(document: ReadingDocument, list: LazyListState): Float {
  val within = textChapterProgress(document, list)
  return (document.chapter + within) / document.book.chapters.size.coerceAtLeast(1)
}

private fun textChapterProgress(document: ReadingDocument, list: LazyListState): Float {
  val item = list.layoutInfo.visibleItemsInfo.firstOrNull { it.index == list.firstVisibleItemIndex } ?: return 0f
  if (!list.canScrollForward) return 1f
  val fraction = list.firstVisibleItemScrollOffset.toFloat() / item.size.coerceAtLeast(1)
  return (list.firstVisibleItemIndex + fraction) / document.paragraphs.size.coerceAtLeast(1)
}

private fun saveTextPosition(vm: BookLibraryViewModel, document: ReadingDocument, list: LazyListState) {
  if (list.layoutInfo.visibleItemsInfo.isEmpty()) return
  vm.saveProgress(document, list.firstVisibleItemIndex, list.firstVisibleItemScrollOffset, textChapterProgress(document, list))
}

private fun textSeekIndex(fraction: Float, document: ReadingDocument) =
  (fraction * (document.paragraphs.size - 1).coerceAtLeast(0)).roundToInt()
