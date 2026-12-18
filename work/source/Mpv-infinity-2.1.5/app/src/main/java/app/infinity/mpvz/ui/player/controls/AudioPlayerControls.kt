/*
 * SPDX-License-Identifier: AGPL-3.0-or-later
 *
 * This program is free software: you can redistribute it and/or modify
 * it under the terms of the GNU Affero General Public License as published
 * by the Free Software Foundation, either version 3 of the License, or
 * (at your option) any later version.
 */

package app.infinity.mpvz.ui.player.controls

import app.infinity.mpvz.ui.player.PlaybackSession

import android.Manifest
import android.content.pm.PackageManager
import android.content.res.Configuration
import android.graphics.Bitmap
import android.graphics.Color as AndroidColor
import android.media.MediaMetadataRetriever
import android.net.Uri
import android.util.LruCache
import androidx.activity.compose.BackHandler
import androidx.activity.compose.LocalActivity
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.Spring
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.spring
import androidx.compose.animation.core.tween
import androidx.compose.animation.expandHorizontally
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.scaleIn
import androidx.compose.animation.scaleOut
import androidx.compose.animation.shrinkHorizontally
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.basicMarquee
import androidx.compose.foundation.clickable
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.gestures.detectHorizontalDragGestures
import androidx.compose.foundation.gestures.detectVerticalDragGestures
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsPressedAsState
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.WindowInsetsSides
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.only
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.ripple
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.produceState
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import kotlinx.coroutines.launch
import androidx.palette.graphics.Palette
import app.infinity.mpvz.database.repository.PlaylistRepository
import app.infinity.mpvz.preferences.AdvancedPreferences
import app.infinity.mpvz.repository.JellyfinRepository
import app.infinity.mpvz.domain.media.model.Video
import app.infinity.mpvz.ui.browser.dialogs.AddToPlaylistDialog
import app.infinity.mpvz.ui.player.resolveUri
import app.infinity.mpvz.ui.player.isDefinitelyAudioOnly
import app.infinity.mpvz.ui.player.controls.components.MiniAudioVisualizer
import app.infinity.mpvz.ui.player.controls.components.sheets.PlaylistItem
import sh.calvin.reorderable.ReorderableCollectionItemScope
import sh.calvin.reorderable.ReorderableItem
import sh.calvin.reorderable.rememberReorderableLazyListState
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.draw.drawWithCache
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.BlendMode
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.graphics.CompositingStrategy
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.graphics.TransformOrigin
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.foundation.layout.offset
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.IntRect
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.window.Popup
import androidx.compose.ui.window.PopupPositionProvider
import androidx.compose.ui.window.PopupProperties
import androidx.core.content.ContextCompat
import androidx.core.graphics.ColorUtils
import kotlin.math.abs
import kotlin.math.roundToInt
import app.infinity.mpvz.R
import app.infinity.mpvz.music.MusicUserActions
import app.infinity.mpvz.domain.thumbnail.EmbeddedArtworkResolver
import app.infinity.mpvz.presentation.components.RemoteImage
import app.infinity.mpvz.preferences.AppearancePreferences
import app.infinity.mpvz.preferences.AudioPreferences
import app.infinity.mpvz.preferences.AudioVisualizerStyle
import app.infinity.mpvz.preferences.GesturePreferences
import app.infinity.mpvz.preferences.PlayerPreferences
import app.infinity.mpvz.preferences.preference.collectAsState
import app.infinity.mpvz.ui.icons.Icon
import app.infinity.mpvz.ui.icons.Icons
import app.infinity.mpvz.ui.player.Panels
import app.infinity.mpvz.ui.player.AudiobookPlayback
import app.infinity.mpvz.ui.player.PlayerActivity
import app.infinity.mpvz.ui.player.NativePlaybackSnapshot
import app.infinity.mpvz.ui.player.PlayerViewModel
import app.infinity.mpvz.ui.player.RepeatMode
import app.infinity.mpvz.ui.player.Sheets
import app.infinity.mpvz.ui.player.controls.components.AbLoopIcon
import app.infinity.mpvz.ui.player.controls.components.SeekbarWithTimers
import app.infinity.mpvz.ui.player.visualizer.AudioFeatures
import app.infinity.mpvz.ui.player.visualizer.AudioSpectrumAnalyzer
import app.infinity.mpvz.ui.player.visualizer.BlobOverlay
import app.infinity.mpvz.ui.player.visualizer.CuboidOverlay
import app.infinity.mpvz.ui.player.visualizer.GalaxyOverlay
import app.infinity.mpvz.ui.player.visualizer.ParticleOverlay
import app.infinity.mpvz.ui.player.visualizer.VisualizerPalette
import app.infinity.mpvz.ui.player.visualizer.rememberAudioVisualizerFeatures
import app.infinity.mpvz.ui.theme.fontFamilyForText
import app.infinity.mpvz.ui.utils.isMpvOptionOwnedByConfig

import app.infinity.mpvz.utils.media.fileExtension
import kotlinx.collections.immutable.persistentListOf
import kotlinx.collections.immutable.toImmutableList
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.flatMapLatest
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.isActive
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import org.koin.compose.koinInject
import java.util.Locale
import java.util.concurrent.atomic.AtomicBoolean

@Composable
private fun AudioActionStrip(content: @Composable androidx.compose.foundation.layout.RowScope.() -> Unit) {
  androidx.compose.foundation.layout.BoxWithConstraints {
    val count = ((maxWidth.value - 20f) / 44f).toInt().coerceIn(1, 6)
    val width = (count * 44 + 20).dp.coerceAtMost(maxWidth)
    val scroll = rememberScrollState()
    val density = androidx.compose.ui.platform.LocalDensity.current
    val step = with(density) { 44.dp.roundToPx() }.coerceAtLeast(1)
    LaunchedEffect(scroll, step) {
      androidx.compose.runtime.snapshotFlow { scroll.isScrollInProgress }.collect { moving ->
        if(!moving) {
          val target = ((scroll.value.toFloat()/step).roundToInt()*step).coerceIn(0,scroll.maxValue)
          if(target != scroll.value) scroll.animateScrollTo(target)
        }
      }
    }
    Row(Modifier.width(width).clip(CircleShape)
      .background(MaterialTheme.colorScheme.surfaceContainerHigh.copy(alpha=.65f))
      .horizontalScroll(scroll).padding(horizontal=12.dp,vertical=4.dp),
      verticalAlignment=Alignment.CenterVertically,horizontalArrangement=Arrangement.spacedBy(4.dp),content=content)
  }
}

private data class AudioPresentationMetadata(
  val artwork: Bitmap?,
  val artist: String?,
)

/**
 * One bounded native-metadata pipeline for the current song, swipe previews, and queue rows.
 *
 * Previously each consumer created its own MediaMetadataRetriever (and the current track created a
 * second retriever just for artist fallback), so entering Now Playing could parse the same file
 * several times and hold several native retrievers concurrently. The cache is byte-sized by
 * artwork memory, metadata-only/missing-art entries still consume a small fixed weight, and the
 * mutex intentionally serializes cache misses to cap native decoder/retriever pressure.
 */
private object AudioPresentationMetadataCache {
  private const val MAX_CACHE_KB = 16 * 1024
  private const val METADATA_ONLY_WEIGHT_KB = 64
  private val loadMutex = Mutex()
  private val cache =
    object : LruCache<String, AudioPresentationMetadata>(MAX_CACHE_KB) {
      override fun sizeOf(
        key: String,
        value: AudioPresentationMetadata,
      ): Int =
        maxOf(
          METADATA_ONLY_WEIGHT_KB,
          (value.artwork?.byteCount ?: 0) / 1024,
        )
    }

  private fun cacheKey(
    pathOrUri: String,
    artworkUri: String?,
  ): String = "$pathOrUri\u0000${artworkUri.orEmpty()}"

  fun peek(
    pathOrUri: String?,
    artworkUri: String?,
  ): AudioPresentationMetadata? {
    if (pathOrUri.isNullOrBlank()) return null
    return synchronized(cache) { cache.get(cacheKey(pathOrUri, artworkUri)) }
  }

  suspend fun resolve(
    context: android.content.Context,
    pathOrUri: String,
    artworkUri: String?,
  ): AudioPresentationMetadata =
    withContext(Dispatchers.IO) {
      val key = cacheKey(pathOrUri, artworkUri)
      synchronized(cache) { cache.get(key) }?.takeIf{it.artwork!=null||!pathOrUri.startsWith("lxmusic://")}?.let { return@withContext it }

      loadMutex.withLock {
        synchronized(cache) { cache.get(key) }?.takeIf{it.artwork!=null||!pathOrUri.startsWith("lxmusic://")}?.let { return@withLock it }

        val cleanPath =
          when {
            pathOrUri.startsWith("file://") -> Uri.parse(pathOrUri).path ?: pathOrUri.removePrefix("file://")
            pathOrUri.startsWith("content://") -> {
              val uri = Uri.parse(pathOrUri)
              uri.resolveUri(context, allowFdFallback = false)
            }
            else -> pathOrUri
          }
        val explicitArtwork = (if(artworkUri?.startsWith("http") == true) {
          app.infinity.mpvz.music.MusicArtworkStore.resolve(context,artworkUri)?.let { app.infinity.mpvz.music.MusicArtworkStore.decodePlayerImage(it) }
        } else EmbeddedArtworkResolver.decodeArtworkUri(context, artworkUri)) ?: if(app.infinity.mpvz.BuildConfig.MEDIA_SPACE_INTEGRATION&&pathOrUri.startsWith("lxmusic://")) {
          val repository=app.infinity.mpvz.music.OnlineMusic.get(context)
          repository.find(pathOrUri)?.let{song->
            val cover=song.cover.ifBlank{repository.normalize(song.platform,song.raw)?.cover.orEmpty()}
            app.infinity.mpvz.music.MusicArtworkStore.resolve(context,cover)?.let{app.infinity.mpvz.music.MusicArtworkStore.decodePlayerImage(it)}
          }
        } else null
        val isNetworkStream = pathOrUri.startsWith("http://", ignoreCase = true) || pathOrUri.startsWith("https://", ignoreCase = true) || pathOrUri.startsWith("lxmusic://")
        val retriever = if (!isNetworkStream) MediaMetadataRetriever() else null
        val loaded =
          try {
            if (retriever != null) {
              if (cleanPath != null && java.io.File(cleanPath).canRead()) {
                retriever.setDataSource(cleanPath)
              } else if (pathOrUri.startsWith("content://")) {
                val uri = Uri.parse(pathOrUri)
                try {
                  context.contentResolver.openFileDescriptor(uri, "r")?.use { pfd ->
                    retriever.setDataSource(pfd.fileDescriptor)
                  }
                } catch (_: Exception) {
                  retriever.setDataSource(context, uri)
                }
              } else {
                retriever.setDataSource(context, Uri.parse(pathOrUri))
              }
            }

            AudioPresentationMetadata(
              artwork = explicitArtwork ?: retriever?.let { EmbeddedArtworkResolver.decodeEmbeddedArtwork(cleanPath ?: pathOrUri, it) },
              artist = retriever?.let {
                it.extractMetadata(MediaMetadataRetriever.METADATA_KEY_ARTIST)
                  ?: it.extractMetadata(MediaMetadataRetriever.METADATA_KEY_ALBUMARTIST)
                  ?: it.extractMetadata(MediaMetadataRetriever.METADATA_KEY_AUTHOR)
                  ?: it.extractMetadata(MediaMetadataRetriever.METADATA_KEY_COMPOSER)
              },
            )
          } catch (_: Exception) {
            val fallbackArtwork = explicitArtwork ?: if (cleanPath != null && !isNetworkStream) {
              EmbeddedArtworkResolver.decodeSidecar(cleanPath)
            } else null
            AudioPresentationMetadata(artwork = fallbackArtwork, artist = null)
          } finally {
            runCatching { retriever?.release() }
          }

        synchronized(cache) { cache.put(key, loaded) }
        loaded
      }
    }
}

@Composable
private fun rememberAudioPresentationMetadata(
  pathOrUri: String?,
  artworkUri: String? = null,
): AudioPresentationMetadata? {
  val context = LocalContext.current
  var metadata by remember(pathOrUri, artworkUri) {
    mutableStateOf(AudioPresentationMetadataCache.peek(pathOrUri, artworkUri))
  }
  LaunchedEffect(pathOrUri, artworkUri) {
    metadata =
      if (pathOrUri.isNullOrBlank()) {
        null
      } else {
        AudioPresentationMetadataCache.resolve(context, pathOrUri, artworkUri)
      }
  }
  return metadata
}

@Composable
private fun rememberAudioAlbumArt(
  pathOrUri: String?,
  artworkUri: String? = null,
): Bitmap? = rememberAudioPresentationMetadata(pathOrUri, artworkUri)?.artwork

private fun ribbonPaletteFromAccent(
  materialPalette: VisualizerPalette,
  accentArgb: Int,
): VisualizerPalette {
  val hsv = FloatArray(3)
  AndroidColor.colorToHSV(accentArgb, hsv)
  val saturation = hsv[1].coerceAtLeast(0.24f)

  fun shade(
    saturationScale: Float,
    value: Float,
  ): Int =
    AndroidColor.HSVToColor(
      floatArrayOf(
        hsv[0],
        (saturation * saturationScale).coerceIn(0f, 1f),
        value.coerceIn(0f, 1f),
      ),
    )

  return materialPalette.copy(
    secondary =
      shade(
        saturationScale = 1.05f,
        value = (hsv[2] * 0.72f).coerceIn(0.24f, 0.68f),
      ),
    tertiary =
      shade(
        saturationScale = 0.88f,
        value = (hsv[2] + (1f - hsv[2]) * 0.18f).coerceIn(0.48f, 0.88f),
      ),
  )
}

private fun artworkVisualizerPalette(
  bitmap: Bitmap,
  materialPalette: VisualizerPalette,
): VisualizerPalette {
  val extracted = Palette.from(bitmap).maximumColorCount(20).generate()
  val maximumPopulation = extracted.swatches.maxOfOrNull { it.population }?.coerceAtLeast(1) ?: 1
  val accent =
    extracted.swatches
      .asSequence()
      .filter { swatch -> swatch.hsl[1] >= 0.18f && swatch.hsl[2] in 0.12f..0.88f }
      .maxByOrNull { swatch ->
        val population = swatch.population.toFloat() / maximumPopulation
        val centeredLightness = 1f - abs(swatch.hsl[2] - 0.52f)
        swatch.hsl[1] * 0.58f + population * 0.27f + centeredLightness * 0.15f
      }?.rgb
      ?: materialPalette.primary
  val artworkTones = ribbonPaletteFromAccent(materialPalette, accent)
  return VisualizerPalette(
    // Keep a restrained album-art tint behind the renderer so the visualizer blends with the
    // player instead of falling back to a black or flat grey surface.
    background = ColorUtils.blendARGB(materialPalette.background, accent, 0.20f),
    primary = ColorUtils.blendARGB(materialPalette.primary, accent, 0.48f),
    secondary = ColorUtils.blendARGB(materialPalette.secondary, artworkTones.secondary, 0.62f),
    tertiary = ColorUtils.blendARGB(materialPalette.tertiary, artworkTones.tertiary, 0.58f),
  )
}

@Composable
private fun AudioVisualizerViewport(
  style: AudioVisualizerStyle,
  palette: VisualizerPalette,
  isPlaying: Boolean,
  isSheetOpen: Boolean,
  volumeScale: Float,
  features: AudioFeatures,
  onClick: () -> Unit,
  onLongClick: () -> Unit,
  modifier: Modifier = Modifier,
) {
  BoxWithConstraints(
    modifier =
      modifier
        .combinedClickable(
          interactionSource = remember { MutableInteractionSource() },
          indication = null,
          onClick = onClick,
          onLongClick = onLongClick,
        ),
    contentAlignment = Alignment.Center,
  ) {
    val rendererModifier =
      Modifier
        .fillMaxSize()
        .graphicsLayer { compositingStrategy = CompositingStrategy.Offscreen }
        .drawWithCache {
          val bottomFade =
            Brush.verticalGradient(
              0f to Color.White,
              0.78f to Color.White,
              1f to Color.Transparent,
              startY = 0f,
              endY = size.height,
            )
          onDrawWithContent {
            drawContent()
            drawRect(brush = bottomFade, blendMode = BlendMode.DstIn)
          }
        }
        .graphicsLayer {
          scaleX = 1.03f
          scaleY = 1.03f
        }

    when (style) {
      AudioVisualizerStyle.Galaxy ->
        GalaxyOverlay(
          palette = palette,
          isSheetOpen = isSheetOpen,
          volumeScale = volumeScale,
          features = features,
          modifier = rendererModifier,
        )
      AudioVisualizerStyle.Blob ->
        BlobOverlay(
          palette = palette,
          isSheetOpen = isSheetOpen,
          volumeScale = volumeScale,
          features = features,
          modifier = rendererModifier,
        )
      AudioVisualizerStyle.Cuboid ->
        CuboidOverlay(
          isPlaying = isPlaying,
          palette = palette,
          isSheetOpen = isSheetOpen,
          volumeScale = volumeScale,
          features = features,
          modifier = rendererModifier,
        )
      AudioVisualizerStyle.Particle ->
        ParticleOverlay(
          palette = palette,
          isSheetOpen = isSheetOpen,
          volumeScale = volumeScale,
          features = features,
          modifier = rendererModifier,
        )
    }
  }
}

/** Compose Canvas visualizers need scoped spectrum capture outside VisualizerOverlay. */
@Composable
private fun CanvasSpectrumCaptureEffect(
  enabled: Boolean,
  features: AudioFeatures,
) {
  val context = LocalContext.current
  val scope = rememberCoroutineScope()
  val analyzerActive = remember(features) { AtomicBoolean(false) }
  var hasRecordPermission by remember {
    mutableStateOf(
      ContextCompat.checkSelfPermission(context, Manifest.permission.RECORD_AUDIO) ==
        PackageManager.PERMISSION_GRANTED,
    )
  }
  val recordPermissionLauncher =
    rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { granted ->
      hasRecordPermission = granted
    }

  LaunchedEffect(enabled, hasRecordPermission) {
    if (enabled && !hasRecordPermission) {
      recordPermissionLauncher.launch(Manifest.permission.RECORD_AUDIO)
    }
  }

  DisposableEffect(enabled, hasRecordPermission, features) {
    val analyzer = if (enabled && hasRecordPermission) AudioSpectrumAnalyzer(features) else null
    val job =
      scope.launch(Dispatchers.Default) {
        while (isActive && analyzer != null) {
          val captureFresh = features.active && features.hasRecentCapture(1_500_000_000L)
          if (!analyzerActive.get() || !captureFresh) {
            analyzerActive.set(analyzer.start(0).isSuccess)
          }
          kotlinx.coroutines.delay(if (analyzerActive.get()) 1_500L else 400L)
        }
      }
    onDispose {
      job.cancel()
      analyzerActive.set(false)
      analyzer?.stop(resetFeatures = false)
    }
  }
}

@Composable
private fun CoverArtCardImage(
  bitmap: Bitmap?,
  artworkUrl: String? = null,
) {
  val imageBitmap = remember(bitmap) { bitmap?.asImageBitmap() }
  if (imageBitmap != null) {
    Image(
      bitmap = imageBitmap,
      contentDescription = null,
      contentScale = ContentScale.Crop,
      modifier = Modifier.fillMaxSize(),
    )
  } else if (!artworkUrl.isNullOrBlank() && (artworkUrl.startsWith("http://", ignoreCase = true) || artworkUrl.startsWith("https://", ignoreCase = true))) {
    RemoteImage(
      url = artworkUrl,
      contentDescription = null,
      contentScale = ContentScale.Crop,
      modifier = Modifier.fillMaxSize(),
    )
  } else {
    Box(
      modifier = Modifier.fillMaxSize(),
      contentAlignment = Alignment.Center,
    ) {
      Icon(
        imageVector = Icons.RoundedFilled.Audiotrack,
        contentDescription = null,
        tint = MaterialTheme.colorScheme.onSurfaceVariant,
        modifier = Modifier.size(64.dp),
      )
    }
  }
}

private enum class CoverSwipeDirection {
  NEXT,
  PREV,
}

@OptIn(ExperimentalMaterial3Api::class, ExperimentalCoroutinesApi::class)
@Composable
fun AudioPlayerControls(
  viewModel: PlayerViewModel,
  mediaTitle: String?,
  onBackPress: () -> Unit,
  onOpenSheet: (Sheets) -> Unit,
  onOpenPanel: (Panels) -> Unit,
  modifier: Modifier = Modifier,
) {
  val speedConfigOwned = isMpvOptionOwnedByConfig("speed")
  val audioFiltersConfigOwned = isMpvOptionOwnedByConfig("af")
  val advancedPreferences = koinInject<AdvancedPreferences>()
  val gesturePreferences = koinInject<GesturePreferences>()
  val audioSeekDuration by gesturePreferences.doubleTapToSeekDuration.collectAsState()
  val paused by PlaybackSession.propBoolean["pause"].collectAsState()
  val playerActivity = LocalActivity.current as? PlayerActivity
  val nativePlaybackSnapshot by playerActivity?.nativePlaybackSnapshot?.collectAsState()
    ?: remember { mutableStateOf(NativePlaybackSnapshot()) }
  val nativeEngineActive = playerActivity?.isNativeEngineActive() == true
  var optimisticIsPlaying by remember { mutableStateOf<Boolean?>(null) }
  LaunchedEffect(paused) {
    if (paused != null) optimisticIsPlaying = null
  }
  val duration by PlaybackSession.propInt["duration"].collectAsState()
  val preciseDuration by viewModel.preciseDuration.collectAsState()
  val playbackState by PlaybackSession.state.collectAsStateWithLifecycle()
  val queueState by PlaybackSession.queue.collectAsStateWithLifecycle()
  val currentItem = playbackState.currentItem ?: queueState.currentItem
  val currentTrackForFeedback by rememberUpdatedState(currentItem?.stableId)
  var playerNotice by remember { mutableStateOf<PlayerControlNotice?>(null) }
  var noticeSerial by remember { mutableLongStateOf(0L) }
  var preparingDownload by remember { mutableStateOf(false) }
  fun showPlayerNotice(anchor:PlayerControlAnchor,text:String,trackBound:Boolean=false,expectedTrack:String?=currentTrackForFeedback) {
    if(trackBound&&expectedTrack!=currentTrackForFeedback)return
    playerNotice=PlayerControlNotice(anchor,text,++noticeSerial,trackBound,expectedTrack)
  }
  fun playerNoticeFor(anchor:PlayerControlAnchor):String? =
    playerNotice?.takeIf{it.anchor==anchor&&(!it.trackBound||it.trackId==currentItem?.stableId)}?.text
  LaunchedEffect(playerNotice?.serial) {
    val shown=playerNotice?:return@LaunchedEffect
    kotlinx.coroutines.delay(1600L)
    if(playerNotice?.serial==shown.serial)playerNotice=null
  }
  LaunchedEffect(currentItem?.stableId) {
    if(playerNotice?.let{it.trackBound&&it.trackId!=currentItem?.stableId}==true)playerNotice=null
  }
  val activeBook by AudiobookPlayback.book.collectAsStateWithLifecycle()
  val audiobookChapters by AudiobookPlayback.chapters.collectAsStateWithLifecycle()
  val audiobook = activeBook?.takeIf { it.book.id == currentItem?.audiobook?.bookId }
  val isAudiobook = currentItem?.audiobook != null
  fun isTransientTransportTitle(value: String?): Boolean {
    val normalized = value?.trim()?.uppercase(Locale.ROOT).orEmpty()
    return normalized.isBlank() || normalized.contains("/API/") || normalized.contains("/ITEMS/") ||
      normalized.contains("/FILE/") || normalized.startsWith("DEV/") || normalized.contains("AUDIOBOOKSHELF") && normalized.contains("HTTP")
  }
  LaunchedEffect(currentItem?.stableId, currentItem?.isDefinitelyAudioOnly()) {
    if (currentItem?.isDefinitelyAudioOnly() == true && advancedPreferences.enabledStatisticsPage.get() in 1..5) {
      PlaybackSession.command("script-binding", "stats/display-stats-toggle")
    }
  }
  val playlistItems by viewModel.playlistItems.collectAsState()
  val filteredPlaylist =
    remember(playlistItems) {
      playlistItems.filter { it.isAudio }
    }

  var showInPlaceLyrics by rememberSaveable { mutableStateOf(false) }
  var wasLyricsActiveBeforeLandscape by rememberSaveable { mutableStateOf(false) }
  var isStandbyActive by remember { mutableStateOf(false) }
  var lastUserInteractionTime by remember { mutableLongStateOf(System.currentTimeMillis()) }

  val resetInactivityTimer = {
    lastUserInteractionTime = System.currentTimeMillis()
    isStandbyActive = false
  }

  BackHandler(enabled = isStandbyActive) {
    resetInactivityTimer()
  }

  val currentPath by PlaybackSession.propString["path"].collectAsState()
  val currentStreamFilename by PlaybackSession.propString["stream-open-filename"].collectAsState()
  val mediaPath = currentPath?.takeIf { it.isNotBlank() } ?: currentStreamFilename
  val currentMediaSource =
    currentItem?.originalUri?.takeIf { it.isNotBlank() }
      ?: currentItem?.playableUri?.takeIf { it.isNotBlank() }
      ?: mediaPath

  val playbackSpeed by PlaybackSession.propFloat["speed"].collectAsState()

  val currentArtworkUri =
    audiobook?.book?.coverUri?.takeIf { it.isNotBlank() }
      ?: currentItem?.artworkUri?.takeIf { it.isNotBlank() }
      ?: filteredPlaylist.firstOrNull { it.isPlaying || it.path == mediaPath || it.uri.toString() == mediaPath }?.tvgLogo?.takeIf { it.isNotBlank() }

  val currentAudioPresentation =
    rememberAudioPresentationMetadata(
      pathOrUri = currentMediaSource?.takeIf { isAudiobook } ?: mediaPath?.takeIf { it.isNotBlank() } ?: currentMediaSource,
      artworkUri = currentArtworkUri,
    )
  val albumArtBitmap = currentAudioPresentation?.artwork

  fun cleanSongTitle(
    title: String,
    artist: String?,
  ): String {
    val titleWithoutExt = title.stripAudioExtension()
    if (!artist.isNullOrBlank() && artist != "未知歌手") {
      val prefixes = listOf("$artist - ", "$artist – ", "$artist — ", "$artist- ", "$artist : ")
      for (prefix in prefixes) {
        if (titleWithoutExt.startsWith(prefix, ignoreCase = true)) {
          return titleWithoutExt.substring(prefix.length).trim()
        }
      }
      val suffixes = listOf(" - $artist", " – $artist", " — $artist", " -$artist")
      for (suffix in suffixes) {
        if (titleWithoutExt.endsWith(suffix, ignoreCase = true)) {
          return titleWithoutExt.substring(0, titleWithoutExt.length - suffix.length).trim()
        }
      }
    }
    return titleWithoutExt
  }

  var lastValidTitle by remember {
    mutableStateOf(
      currentItem?.title?.takeIf { it.isNotBlank() }?.stripAudioExtension()
        ?: mediaTitle?.takeIf { it.isNotBlank() }?.stripAudioExtension()
        ?: "Audio Track",
    )
  }
  LaunchedEffect(currentItem?.stableId, currentItem?.title, mediaTitle) {
    val updatedTitle = if (currentItem?.audiobook != null) {
      currentItem.title?.takeUnless(::isTransientTransportTitle)
    } else {
      currentItem?.title?.takeUnless(::isTransientTransportTitle)
        ?: mediaTitle?.takeUnless(::isTransientTransportTitle)
    }
    if (!updatedTitle.isNullOrBlank()) {
      lastValidTitle = updatedTitle.stripAudioExtension()
    }
  }

  val context = LocalContext.current
  val rawArtist by PlaybackSession.propString["metadata/by-key/Artist"].collectAsState()
  val rawArtistAlt by PlaybackSession.propString["metadata/artist"].collectAsState()
  val rawAlbumArtist by PlaybackSession.propString["metadata/by-key/album_artist"].collectAsState()
  val rawPerformer by PlaybackSession.propString["metadata/by-key/PERFORMER"].collectAsState()
  val retrievedArtist = currentAudioPresentation?.artist

  val displayArtist =
    remember(audiobook?.book?.author, currentItem?.artist, rawArtist, rawArtistAlt, rawAlbumArtist, rawPerformer, retrievedArtist) {
      sequenceOf(audiobook?.book?.author, currentItem?.artist, rawArtist, rawArtistAlt, rawAlbumArtist, rawPerformer, retrievedArtist)
        .filterNotNull()
        .firstOrNull { it.isNotBlank() } ?: "未知歌手"
    }

  val audioPreferences = koinInject<AudioPreferences>()
  val appearancePreferences = koinInject<AppearancePreferences>()
  val audioVisualizerStyle by audioPreferences.audioVisualizerStyle.collectAsState()
  val audioWavySeekbar by audioPreferences.audioWavySeekbar.collectAsState()
  val audioPaletteBackground by audioPreferences.audioPaletteBackground.collectAsState()
  val audioStandbyMode = false
  val backgroundPlaybackEnabled by audioPreferences.audioBackgroundPlayback.collectAsState()
  val playerControlsTheme by appearancePreferences.playerControlsTheme.collectAsState()
  val showSeekbarOuterContainer by appearancePreferences.showSeekbarOuterContainer.collectAsState()
  val liquidGlassSurfaces by appearancePreferences.liquidGlassSurfaces.collectAsState()
  val customThemes by appearancePreferences.customThemes.collectAsState()
  val activeCustomThemeId by appearancePreferences.activeCustomThemeId.collectAsState()
  val colorScheme = MaterialTheme.colorScheme
  val typography = MaterialTheme.typography
  val shapes = MaterialTheme.shapes
  fun contrastRatio(foreground: Color, background: Color): Float {
    val lighter = maxOf(foreground.luminance(), background.luminance())
    val darker = minOf(foreground.luminance(), background.luminance())
    return (lighter + 0.05f) / (darker + 0.05f)
  }
  val musicPlayerColorScheme =
    if (customThemes.any { it.id == activeCustomThemeId } &&
      contrastRatio(colorScheme.primary, colorScheme.inverseSurface) >= 4.5f
    ) {
      colorScheme.copy(
        onSurface = colorScheme.primary,
        onSurfaceVariant = colorScheme.primary,
      )
    } else {
      colorScheme
    }
  val palette =
    remember(colorScheme) {
      VisualizerPalette(
        background = colorScheme.surface.toArgb(),
        primary = colorScheme.primary.toArgb(),
        secondary = colorScheme.secondary.toArgb(),
        tertiary = colorScheme.tertiary.toArgb(),
      )
    }
  val visualizerPalette by produceState(
    initialValue = palette,
    key1 = albumArtBitmap,
    key2 = palette,
  ) {
    val artwork = albumArtBitmap
    value =
      if (artwork == null) {
        palette
      } else {
        withContext(Dispatchers.Default) {
          runCatching { artworkVisualizerPalette(artwork, palette) }.getOrDefault(palette)
        }
      }
  }

   // MPV's pause property is not authoritative after a native Media3 handoff. Use the native
   // snapshot while that engine owns the item, otherwise fall back to MPV's transport state.
   val isPlaying = if (nativeEngineActive) nativePlaybackSnapshot.isPlaying else optimisticIsPlaying ?: (paused == false)
   // An audiobook is one logical item. MPV still switches its source file at chapter
   // boundaries, but the seekbar must represent the complete book rather than the active file.
   val currentDurSec = if (isAudiobook && audiobook != null) {
     (audiobook.durationMs / 1000f).takeIf { it > 0f } ?: preciseDuration.takeIf { it > 0f } ?: duration?.toFloat() ?: 0f
   } else if (preciseDuration > 0f) preciseDuration else duration?.toFloat() ?: 0f
   val currentVolumePercent by viewModel.currentVolumePercent.collectAsState()
   val volumeScale = currentVolumePercent / 100f
   val visualizerFeatures = rememberAudioVisualizerFeatures(isPlaying, volumeScale)

  // Hardware buttons, Bluetooth devices and system panels can change STREAM_MUSIC without
  // going through the player's volume callbacks. Keep the visualizer's gain synchronized.
  LaunchedEffect(viewModel, isPlaying) {
    viewModel.syncCurrentVolumeState()
    while (isPlaying && isActive) {
      kotlinx.coroutines.delay(200L)
      viewModel.syncCurrentVolumeState()
    }
  }

  LaunchedEffect(viewModel){viewModel.normalizeAudioPlaybackMode()}
  val repeatMode by viewModel.repeatMode.collectAsState()
  val shuffleEnabled by viewModel.shuffleEnabled.collectAsState()
  val playlistModeEnabled = viewModel.hasPlaylistSupport()
  val showVisualizer by viewModel.showVisualizerInAudioPlayer.collectAsState()
  val sheetShown by viewModel.sheetShown.collectAsState()
  val isSheetOpen = sheetShown != Sheets.None

  CanvasSpectrumCaptureEffect(
    enabled =
      showVisualizer &&
        !showInPlaceLyrics &&
        !isSheetOpen &&
        audioVisualizerStyle == AudioVisualizerStyle.Cuboid,
    features = visualizerFeatures,
  )

  val abLoop by viewModel.abLoopState.collectAsState()
  val abLoopA = abLoop.a
  val abLoopB = abLoop.b

  var addToPlaylistDialogOpen by rememberSaveable { mutableStateOf(false) }

  val playerPreferences = koinInject<PlayerPreferences>()
  val playlistRepository = koinInject<PlaylistRepository>()
  val jellyfinRepository = koinInject<JellyfinRepository>()
  val jellyfinServers by jellyfinRepository.allServers.collectAsState(initial = emptyList())
  val coroutineScope = rememberCoroutineScope()
  val favoriteMediaPath = if(app.infinity.mpvz.BuildConfig.MEDIA_SPACE_INTEGRATION&&currentItem?.stableId?.startsWith("online:")==true)currentItem.stableId else currentItem?.originalUri?.takeIf { app.infinity.mpvz.BuildConfig.MEDIA_SPACE_INTEGRATION || it.startsWith("lxmusic://") } ?: mediaPath?.takeIf { it.isNotBlank() } ?: currentMediaSource
  val activeTrackPath = favoriteMediaPath

  val jellyfinInfo = remember(activeTrackPath, mediaPath) {
    val path = mediaPath?.takeIf { it.isNotBlank() } ?: activeTrackPath
    if (path.isNullOrBlank()) null
    else {
      val uri = runCatching { Uri.parse(path) }.getOrNull()
      if (uri == null) null
      else {
        val pathSegments = uri.pathSegments
        val mediaIndex = pathSegments.indexOfFirst {
          it.equals("Videos", ignoreCase = true) ||
            it.equals("Audio", ignoreCase = true) ||
            it.equals("Items", ignoreCase = true)
        }
        if (mediaIndex != -1 && mediaIndex + 1 < pathSegments.size) {
          val itemId = pathSegments[mediaIndex + 1]
          val apiKey = uri.getQueryParameter("api_key") ?: uri.getQueryParameter("ApiKey")
          val scheme = uri.scheme ?: "http"
          val authority = uri.encodedAuthority
          val subPathSegments = pathSegments.subList(0, mediaIndex)
          val baseUrl = if (authority != null) {
            if (subPathSegments.isEmpty()) "$scheme://$authority"
            else "$scheme://$authority/" + subPathSegments.joinToString("/")
          } else null
          if (itemId.isNotBlank() && baseUrl != null) {
            Triple(baseUrl, itemId, apiKey)
          } else null
        } else null
      }
    }
  }

  val activeJellyfinServer = remember(jellyfinServers, jellyfinInfo) {
    if (jellyfinInfo == null) null
    else {
      jellyfinServers.firstOrNull { s ->
        s.serverUrl.contains(runCatching { Uri.parse(jellyfinInfo.first).host.orEmpty() }.getOrDefault("")) ||
          (!jellyfinInfo.third.isNullOrBlank() && s.accessToken == jellyfinInfo.third)
      } ?: jellyfinServers.firstOrNull()
    }
  }

  var jellyfinFavoriteOverride by remember(activeTrackPath, mediaPath) { mutableStateOf<Boolean?>(null) }

  LaunchedEffect(activeJellyfinServer, jellyfinInfo?.second) {
    val server = activeJellyfinServer
    val itemId = jellyfinInfo?.second
    if (server != null && !itemId.isNullOrBlank()) {
      val item = withContext(Dispatchers.IO) {
        jellyfinRepository.getItem(server, itemId).getOrNull()
      }
      if (item != null) {
        jellyfinFavoriteOverride = item.isFavorite
      }
    }
  }

  val useMusicFavorite = app.infinity.mpvz.BuildConfig.MEDIA_SPACE_INTEGRATION &&
    !isAudiobook && activeJellyfinServer == null
  val favoriteSource = currentItem?.originalUri?.takeIf(String::isNotBlank)
    ?: mediaPath?.takeIf(String::isNotBlank) ?: currentMediaSource
  val favoriteStableId = currentItem?.stableId
  val isCurrentTrackFavoriteLocal by remember(useMusicFavorite, favoriteStableId, favoriteSource, favoriteMediaPath) {
    if (useMusicFavorite) {
      MusicUserActions.observeFavoritePath(context, favoriteStableId, favoriteSource).flatMapLatest { path ->
        if (path == null) flowOf(false) else playlistRepository.observeMusicFavorite(path)
      }
    } else {
      playlistRepository.observeIsFavorite(favoriteMediaPath.orEmpty(), isAudio = true)
    }
  }.collectAsState(initial = false)

  val isCurrentTrackFavorite = jellyfinFavoriteOverride ?: isCurrentTrackFavoriteLocal

  val seekbarStyle by appearancePreferences.seekbarStyle.collectAsState()
  val invertDuration by playerPreferences.invertDuration.collectAsState()
  val showChapterIndicators by playerPreferences.showChapterIndicators.collectAsState()
  val chapters by viewModel.chapters.collectAsState()
  val seekbarChapters =
    remember(chapters, showChapterIndicators) {
      if (showChapterIndicators) chapters.toImmutableList() else persistentListOf()
    }

  LaunchedEffect(Unit) {
    viewModel.refreshPlaylistItems()
  }

  val isAudioOnly by viewModel.isAudioOnly.collectAsState()

  val configuration = LocalConfiguration.current
  val isPortrait = configuration.orientation == Configuration.ORIENTATION_PORTRAIT
  val isTablet = configuration.smallestScreenWidthDp >= 600
  val isTabletLandscape = !isPortrait && isTablet
  val isTabletPortrait = isPortrait && isTablet
  val audioStandbyDelaySeconds by audioPreferences.audioStandbyDelaySeconds.collectAsState()

  // Audio controls remain visible while listening; no automatic standby screen.

  val ambientModeEnabled by audioPreferences.audioAmbientMode.collectAsState()

  val ambientColors by produceState<Pair<Color, Color>?>(
    initialValue = null,
    key1 = albumArtBitmap,
    key2 = listOf(ambientModeEnabled, audioPaletteBackground, showVisualizer, showInPlaceLyrics),
  ) {
    if (!audioPaletteBackground || !ambientModeEnabled || albumArtBitmap == null) {
      value = null
      return@produceState
    }
    withContext(Dispatchers.Default) {
      runCatching {
        val palette = Palette.from(albumArtBitmap).maximumColorCount(16).generate()
        val dominant = palette.getDominantColor(0)
        val muted = palette.getMutedColor(0)
        val darkMuted = palette.getDarkMutedColor(0)
        val vibrant = palette.getVibrantColor(0)
        val darkVibrant = palette.getDarkVibrantColor(0)
        val base = vibrant.takeIf { it != 0 } ?: dominant.takeIf { it != 0 } ?: muted
        val accent = darkVibrant.takeIf { it != 0 }
          ?: muted.takeIf { it != 0 }
          ?: darkMuted.takeIf { it != 0 }
          ?: base
        if (base == 0 && accent == 0) return@runCatching null

        // Keep the extracted colors visibly present over the surface while retaining enough
        // transparency for foreground controls and artwork to remain readable.
        val topColor = Color(if (base != 0) base else accent).copy(alpha = 0.62f)
        val bottomColor = Color(if (accent != 0) accent else base).copy(alpha = 0.46f)
        Pair(topColor, bottomColor)
      }.onSuccess { colors ->
        value = colors
      }.onFailure {
        value = null
      }
    }
  }

  val targetTopColor = ambientColors?.first ?: Color.Transparent
  val targetBottomColor = ambientColors?.second ?: Color.Transparent

  val animatedAmbientTop: Color by animateColorAsState(
    targetValue = targetTopColor,
    animationSpec = tween(durationMillis = 800),
    label = "ambient_top_color",
  )

  val animatedAmbientBottom: Color by animateColorAsState(
    targetValue = targetBottomColor,
    animationSpec = tween(durationMillis = 800),
    label = "ambient_bottom_color",
  )
  val edgeToEdgeVisualizer = isPortrait && showVisualizer && !showInPlaceLyrics && !isStandbyActive
  val standbyVisualizerBoundary = isStandbyActive && isPortrait && showVisualizer
  val visualizerUsesFullTopAndSides = edgeToEdgeVisualizer || standbyVisualizerBoundary
  val controlsSidePadding = if (edgeToEdgeVisualizer) 16.dp else 0.dp
  Box(
    modifier =
      modifier
        .fillMaxSize()
        .background(MaterialTheme.colorScheme.surface)
        .drawWithCache {
          if (audioPaletteBackground && ambientModeEnabled &&
            (animatedAmbientTop != Color.Transparent || animatedAmbientBottom != Color.Transparent)) {
            val topColor = animatedAmbientTop
            val bottomColor = animatedAmbientBottom
            val radialGradient = Brush.radialGradient(
              colors = listOf(
                topColor,
                bottomColor,
                Color.Transparent,
              ),
              center = Offset(size.width * 0.5f, size.height * 0.25f),
              radius = size.width * 1.3f,
            )
            val linearGradient = Brush.verticalGradient(
              colors = listOf(
                topColor.copy(alpha = topColor.alpha * 0.82f),
                bottomColor.copy(alpha = bottomColor.alpha * 0.62f),
                Color.Transparent,
              ),
              startY = 0f,
              endY = size.height * 0.80f,
            )
            onDrawBehind {
              drawRect(radialGradient)
              drawRect(linearGradient)
            }
          } else {
            onDrawBehind {}
          }
        }
        .windowInsetsPadding(
          if (visualizerUsesFullTopAndSides) {
            WindowInsets.safeDrawing.only(WindowInsetsSides.Horizontal + WindowInsetsSides.Bottom)
          } else {
            WindowInsets.safeDrawing
          },
        )
        .padding(horizontal = if (visualizerUsesFullTopAndSides) 0.dp else 16.dp)
        .padding(top = if (visualizerUsesFullTopAndSides) 0.dp else 6.dp, bottom = 12.dp)
        .pointerInput(Unit) {
          var totalDrag = 0f
          detectVerticalDragGestures(
            onDragStart = { totalDrag = 0f },
            onVerticalDrag = { _, dragAmount -> totalDrag += dragAmount },
            onDragEnd = {
              if (totalDrag > 160f) onBackPress()
            },
          )
        },
  ) {
    val headerBar = @Composable {
      Box(modifier = Modifier.fillMaxWidth()) {
        ReactiveIconButton(
          onClick = onBackPress,
          modifier = Modifier.align(Alignment.CenterStart),
        ) {
          Icon(
            imageVector = Icons.RoundedFilled.ExpandMore,
            contentDescription = stringResource(R.string.ui_close),
            tint = MaterialTheme.colorScheme.onSurface,
            modifier = Modifier.size(32.dp),
          )
        }

        Text(
          text = stringResource(R.string.ui_now_playing),
          style = MaterialTheme.typography.labelSmall,
          color = MaterialTheme.colorScheme.onSurfaceVariant,
          letterSpacing = 2.sp,
          modifier = Modifier.align(Alignment.Center),
        )

        Row(
          modifier = Modifier.align(Alignment.CenterEnd),
          verticalAlignment = Alignment.CenterVertically,
        ) {
          ReactiveIconButton(onClick = { onOpenSheet(Sheets.AudioProperties) }) {
            Icon(
              imageVector = Icons.RoundedFilled.Info,
              contentDescription = stringResource(R.string.player_sheets_more_title),
              tint = MaterialTheme.colorScheme.onSurface,
              modifier = Modifier.size(28.dp),
            )
          }
        }
      }
    }

    val animatableOffsetX = remember { Animatable(0f) }
    val coroutineScope = rememberCoroutineScope()
    val haptic = LocalHapticFeedback.current
    var activeCoverOverride by remember { mutableStateOf<Bitmap?>(null) }

    LaunchedEffect(currentItem?.stableId, mediaPath, currentArtworkUri, albumArtBitmap) {
      activeCoverOverride = null
    }

    val nextItem = remember(filteredPlaylist, mediaPath) {
      val idx = filteredPlaylist.indexOfFirst { it.isPlaying || it.path == mediaPath || it.uri.toString() == mediaPath }
      if (idx in 0 until filteredPlaylist.lastIndex) filteredPlaylist[idx + 1] else null
    }

    val prevItem = remember(filteredPlaylist, mediaPath) {
      val idx = filteredPlaylist.indexOfFirst { it.isPlaying || it.path == mediaPath || it.uri.toString() == mediaPath }
      if (idx > 0) filteredPlaylist[idx - 1] else null
    }

    val nextCoverBitmap =
      rememberAudioAlbumArt(
        pathOrUri = nextItem?.let { it.path.ifBlank { it.uri.toString() } },
        artworkUri = nextItem?.tvgLogo,
      )
    val prevCoverBitmap =
      rememberAudioAlbumArt(
        pathOrUri = prevItem?.let { it.path.ifBlank { it.uri.toString() } },
        artworkUri = prevItem?.tvgLogo,
      )

    @OptIn(ExperimentalFoundationApi::class)
    val centerVisualizerView: @Composable (Modifier, Boolean) -> Unit = { visualizerModifier, forceArtwork ->
      BoxWithConstraints(
        modifier =
          visualizerModifier
            .then(if (visualizerUsesFullTopAndSides) Modifier else Modifier.clipToBounds())
            .then(
              if (showVisualizer || showInPlaceLyrics) {
                Modifier
              } else {
                Modifier.combinedClickable(
                  interactionSource = remember { MutableInteractionSource() },
                  indication = null,
                  onClick = { viewModel.toggleAudioVisualizer(); showPlayerNotice(PlayerControlAnchor.Cover,"已开启可视化") },
                  onLongClick = { onOpenSheet(Sheets.VisualizerStyle) },
                )
              },
            ),
        contentAlignment = Alignment.Center,
      ) {
        playerNoticeFor(PlayerControlAnchor.Cover)?.let { PlayerControlBubble(it) }
        val containerWidthPx = constraints.maxWidth.toFloat()
        val currentOffset = animatableOffsetX.value

        if (showInPlaceLyrics && !forceArtwork) {
          app.infinity.mpvz.ui.player.controls.components.LyricsView(
            viewModel = viewModel,
            modifier = Modifier.fillMaxSize(),
            isLyricsFullscreen = isStandbyActive,
            onTap = resetInactivityTimer,
          )
        } else {
          AnimatedContent(
            targetState = showVisualizer && !forceArtwork,
            transitionSpec = {
              if (targetState) {
                (fadeIn(animationSpec = tween(350, easing = FastOutSlowInEasing)) +
                  scaleIn(animationSpec = tween(350, easing = FastOutSlowInEasing), initialScale = 0.90f))
                  .togetherWith(
                    fadeOut(animationSpec = tween(280)) +
                      scaleOut(animationSpec = tween(280), targetScale = 1.06f),
                  )
              } else {
                (fadeIn(animationSpec = tween(350, easing = FastOutSlowInEasing)) +
                  scaleIn(animationSpec = spring(dampingRatio = 0.72f, stiffness = 400f), initialScale = 0.88f))
                  .togetherWith(
                    fadeOut(animationSpec = tween(280)) +
                      scaleOut(animationSpec = tween(280), targetScale = 1.06f),
                  )
              }
            },
            label = "visualizer_toggle",
            modifier = Modifier.fillMaxHeight().fillMaxWidth(if (isTabletPortrait) 0.65f else 1.0f),
          ) { isVisualizerActive ->
          if (isVisualizerActive) {
            AudioVisualizerViewport(
              style = audioVisualizerStyle,
              palette = visualizerPalette,
              isPlaying = isPlaying,
              isSheetOpen = isSheetOpen,
              volumeScale = volumeScale,
              features = visualizerFeatures,
              onClick = viewModel::toggleAudioVisualizer,
              onLongClick = { onOpenSheet(Sheets.VisualizerStyle) },
              modifier = Modifier.fillMaxSize(),
            )
          } else {
            val coverShape = RoundedCornerShape(32.dp)
            val density = LocalDensity.current
            val gap = with(density) { 24.dp.toPx() }
            val stride = containerWidthPx + gap

            Box(
              modifier = Modifier
                .fillMaxSize()
                .pointerInput(showVisualizer, containerWidthPx) {
                  if (showVisualizer || containerWidthPx <= 0f) return@pointerInput
                  detectHorizontalDragGestures(
                    onDragStart = {
                      coroutineScope.launch { animatableOffsetX.snapTo(0f) }
                    },
                    onDragEnd = {
                      val threshold = containerWidthPx * 0.25f
                      val dragVal = animatableOffsetX.value
                      coroutineScope.launch {
                        if (dragVal < -threshold) {
                          haptic.performHapticFeedback(HapticFeedbackType.LongPress)
                          animatableOffsetX.animateTo(
                            targetValue = -stride,
                            animationSpec = spring(stiffness = Spring.StiffnessMediumLow, dampingRatio = 0.85f),
                          )
                          activeCoverOverride = nextCoverBitmap ?: albumArtBitmap
                          animatableOffsetX.snapTo(0f)
                          if (viewModel.hasPlaylistSupport()) {
                            viewModel.playNext()
                          } else {
                            runCatching { PlaybackSession.command("playlist-next") }
                          }
                        } else if (dragVal > threshold) {
                          haptic.performHapticFeedback(HapticFeedbackType.LongPress)
                          animatableOffsetX.animateTo(
                            targetValue = stride,
                            animationSpec = spring(stiffness = Spring.StiffnessMediumLow, dampingRatio = 0.85f),
                          )
                          activeCoverOverride = prevCoverBitmap ?: albumArtBitmap
                          animatableOffsetX.snapTo(0f)
                          if (viewModel.hasPlaylistSupport()) {
                            viewModel.playPrevious()
                          } else {
                            runCatching { PlaybackSession.command("playlist-prev") }
                          }
                        } else {
                          animatableOffsetX.animateTo(
                            targetValue = 0f,
                            animationSpec = spring(stiffness = Spring.StiffnessMediumLow, dampingRatio = 0.85f),
                          )
                        }
                      }
                    },
                    onDragCancel = {
                      coroutineScope.launch {
                        animatableOffsetX.animateTo(0f, spring(stiffness = Spring.StiffnessMediumLow, dampingRatio = 0.85f))
                      }
                    },
                    onHorizontalDrag = { change, dragAmount ->
                      change.consume()
                      coroutineScope.launch {
                        animatableOffsetX.snapTo(animatableOffsetX.value + dragAmount)
                      }
                    }
                  )
                },
              contentAlignment = Alignment.Center,
            ) {
              // 1. Previous Cover Art Card (Visible when dragging right -> currentOffset > 0)
              if (currentOffset > 0f) {
                Surface(
                  modifier = Modifier
                    .aspectRatio(1f)
                    .offset { IntOffset((-stride + currentOffset).roundToInt(), 0) }
                    .clip(coverShape),
                  shape = coverShape,
                  color = Color.Transparent,
                ) {
                  CoverArtCardImage(bitmap = prevCoverBitmap, artworkUrl = prevItem?.tvgLogo?.takeIf { it.isNotBlank() })
                }
              }

              // 2. Next Cover Art Card (Visible when dragging left -> currentOffset < 0)
              if (currentOffset < 0f) {
                Surface(
                  modifier = Modifier
                    .aspectRatio(1f)
                    .offset { IntOffset((stride + currentOffset).roundToInt(), 0) }
                    .clip(coverShape),
                  shape = coverShape,
                  color = Color.Transparent,
                ) {
                  CoverArtCardImage(bitmap = nextCoverBitmap, artworkUrl = nextItem?.tvgLogo?.takeIf { it.isNotBlank() })
                }
              }

              // 3. Current Cover Art Card
              Surface(
                modifier = Modifier
                  .aspectRatio(1f)
                  .offset { IntOffset(currentOffset.roundToInt(), 0) }
                  .clip(coverShape),
                shape = coverShape,
                color = Color.Transparent,
              ) {
                CoverArtCardImage(bitmap = activeCoverOverride ?: albumArtBitmap, artworkUrl = currentArtworkUri)
              }
            }
          }
        }
      }
    }
    }

    val lyricsPanel = @Composable { panelModifier: Modifier ->
      app.infinity.mpvz.ui.player.controls.components.LyricsView(
        viewModel = viewModel,
        modifier = panelModifier.padding(12.dp),
        showTitleHeader = false,
        isLyricsFullscreen = !isPortrait,
        onTap = resetInactivityTimer,
      )
    }

    val trackMetadataView = @Composable {
      Column(
        modifier = Modifier.fillMaxWidth(),
        horizontalAlignment = Alignment.Start,
      ) {
        val displayTitle =
          if (isAudiobook) audiobook?.book?.title?.takeUnless(::isTransientTransportTitle).orEmpty()
          else cleanSongTitle(lastValidTitle, displayArtist).takeUnless { title ->
            title.contains("/API/", ignoreCase = true) || title.contains("/ITEMS/", ignoreCase = true) || title.contains("/FILE/", ignoreCase = true)
          }.orEmpty()

        // 1. Song Title Only
        Text(
          text = displayTitle,
          style = MaterialTheme.typography.headlineMedium.copy(fontWeight = FontWeight.ExtraBold),
          fontFamily = fontFamilyForText(displayTitle),
          color = MaterialTheme.colorScheme.onSurface,
          maxLines = 1,
          overflow = TextOverflow.Ellipsis,
          modifier = Modifier.basicMarquee(iterations = Int.MAX_VALUE),
        )
        Spacer(modifier = Modifier.height(2.dp))

        // 2. Singer / Artist Name
        Text(
          text = displayArtist,
          style = MaterialTheme.typography.titleMedium.copy(fontWeight = FontWeight.Medium),
          fontFamily = fontFamilyForText(displayArtist),
          color = MaterialTheme.colorScheme.onSurfaceVariant,
          maxLines = 1,
          overflow = TextOverflow.Ellipsis,
          modifier = Modifier.basicMarquee(iterations = Int.MAX_VALUE),
        )
        Spacer(modifier = Modifier.height(2.dp))

        // 3. Track Info | A-B Loop Control
        val playlistInfo = viewModel.getPlaylistInfo()
        val audiobookChapter = if (isAudiobook) AudiobookPlayback.currentChapter() else null
        val audiobookChapterNumber = audiobookChapter?.let { chapter ->
          audiobookChapters.indexOf(chapter).takeIf { it >= 0 }?.plus(1)
        }
        val trackText = when {
          audiobookChapterNumber != null -> "Chapter $audiobookChapterNumber/${audiobookChapters.size}"
          isAudiobook -> "Audiobook"
          playlistInfo != null -> "第 $playlistInfo 首"
          else -> "音频"
        }

        Row(
          modifier = Modifier.fillMaxWidth(),
          verticalAlignment = Alignment.CenterVertically,
          horizontalArrangement = Arrangement.SpaceBetween,
        ) {
          Row(
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(8.dp),
          ) {
            Text(
              text = trackText,
              style = MaterialTheme.typography.labelLarge,
              color = MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.75f),
              maxLines = 1,
              overflow = TextOverflow.Ellipsis,
              modifier = Modifier.clickable(
                enabled = isAudiobook && audiobookChapterNumber != null,
                onClick = { onOpenSheet(Sheets.Chapters) },
              ),
            )
            Text(
              text = "|",
              style = MaterialTheme.typography.labelLarge,
              color = MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.5f),
            )

            // 4. Playback Speed (left of A-B Loop)
            Surface(
              shape = CircleShape,
              color = Color.Transparent,
              modifier =
                Modifier
                  .height(30.dp)
                  .clip(CircleShape)
                  .clickable(enabled = !speedConfigOwned, onClick = { onOpenSheet(Sheets.PlaybackSpeed) }),
            ) {
              Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(4.dp),
                modifier = Modifier.padding(horizontal = 10.dp),
              ) {
                Icon(
                  imageVector = Icons.RoundedFilled.Speed,
                  contentDescription = stringResource(R.string.ui_playback_speed),
                  tint = MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = if (speedConfigOwned) 0.38f else 1f),
                  modifier = Modifier.size(16.dp),
                )
                Text(
                  text = String.format("%.2fx", playbackSpeed ?: 1f),
                  style = MaterialTheme.typography.titleSmall.copy(fontWeight = FontWeight.Bold),
                  color = MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = if (speedConfigOwned) 0.38f else 1f),
                )
              }
            }

            AnimatedContent(
              targetState = abLoop.isExpanded,
              transitionSpec = {
                (fadeIn(animationSpec = tween(200)) + expandHorizontally(animationSpec = tween(250)))
                  .togetherWith(fadeOut(animationSpec = tween(200)) + shrinkHorizontally(animationSpec = tween(250)))
              },
              label = "AudioABLoopExpand",
            ) { expanded ->
              if (expanded) {
                Row(
                  horizontalArrangement = Arrangement.spacedBy(6.dp),
                  verticalAlignment = Alignment.CenterVertically,
                ) {
                  Surface(
                    shape = CircleShape,
                    color =
                      if (abLoopA !=
                        null
                      ) {
                        MaterialTheme.colorScheme.primaryContainer
                      } else {
                        MaterialTheme.colorScheme.surfaceVariant
                      },
                    modifier = Modifier.height(30.dp).clip(CircleShape).clickable(onClick = { viewModel.setLoopA() }),
                  ) {
                    Box(contentAlignment = Alignment.Center, modifier = Modifier.padding(horizontal = 10.dp)) {
                      Text(
                        text = if (abLoopA != null) formatSec(abLoopA.toLong()) else "A",
                        style = MaterialTheme.typography.titleSmall.copy(fontWeight = FontWeight.Bold),
                        color =
                          if (abLoopA !=
                            null
                          ) {
                            MaterialTheme.colorScheme.onPrimaryContainer
                          } else {
                            MaterialTheme.colorScheme.onSurfaceVariant
                          },
                      )
                    }
                  }
                  Surface(
                    shape = CircleShape,
                    color = MaterialTheme.colorScheme.surfaceVariant,
                    modifier =
                      Modifier.size(30.dp).clip(CircleShape).clickable(onClick = {
                        viewModel.clearABLoop()
                        viewModel.toggleABLoopExpanded()
                      }),
                  ) {
                    Box(contentAlignment = Alignment.Center) {
                      Icon(
                        imageVector = Icons.RoundedFilled.Close,
                        contentDescription = "清除 A-B 循环",
                        tint = MaterialTheme.colorScheme.onSurfaceVariant,
                        modifier = Modifier.size(16.dp),
                      )
                    }
                  }
                  Surface(
                    shape = CircleShape,
                    color =
                      if (abLoopB !=
                        null
                      ) {
                        MaterialTheme.colorScheme.primaryContainer
                      } else {
                        MaterialTheme.colorScheme.surfaceVariant
                      },
                    modifier = Modifier.height(30.dp).clip(CircleShape).clickable(onClick = { viewModel.setLoopB() }),
                  ) {
                    Box(contentAlignment = Alignment.Center, modifier = Modifier.padding(horizontal = 10.dp)) {
                      Text(
                        text = if (abLoopB != null) formatSec(abLoopB.toLong()) else "B",
                        style = MaterialTheme.typography.titleSmall.copy(fontWeight = FontWeight.Bold),
                        color =
                          if (abLoopB !=
                            null
                          ) {
                            MaterialTheme.colorScheme.onPrimaryContainer
                          } else {
                            MaterialTheme.colorScheme.onSurfaceVariant
                          },
                      )
                    }
                  }
                }
              } else {
                Surface(
                  shape = CircleShape,
                  color = Color.Transparent,
                  modifier = Modifier.clip(CircleShape).clickable(onClick = viewModel::toggleABLoopExpanded),
                ) {
                  AbLoopIcon(
                    modifier = Modifier.size(30.dp),
                    tint =
                      if (abLoopA != null ||
                        abLoopB != null
                      ) {
                        MaterialTheme.colorScheme.primary
                      } else {
                        MaterialTheme.colorScheme.onSurfaceVariant
                      },
                    isASet = abLoopA != null,
                    isBSet = abLoopB != null,
                  )
                }
              }
            }
          }

          Row(
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(4.dp),
          ) {
            // Favorite Button (right before Add to Playlist)
            ReactiveIconButton(
              onClick = {
                val path = if (useMusicFavorite) MusicUserActions.favoritePath(context, favoriteStableId, favoriteSource)
                else favoriteMediaPath
                if (path.isNullOrBlank()) {
                  if (useMusicFavorite) {
                    showPlayerNotice(PlayerControlAnchor.Favorite,"歌曲或账号已变化，请从音乐页重新打开",trackBound=true,expectedTrack=favoriteStableId)
                  }
                  return@ReactiveIconButton
                }
                val server = activeJellyfinServer
                val itemId = jellyfinInfo?.second
                val newFavState = !isCurrentTrackFavorite

                coroutineScope.launch {
                  val track = currentItem?.stableId
                  val saved = try {
                    if (useMusicFavorite) {
                      withContext(Dispatchers.IO) {
                        check(path == MusicUserActions.favoritePath(context, favoriteStableId, favoriteSource))
                        playlistRepository.changeMusicFavorite(path, displayTitle, desired = newFavState)
                      }
                    } else {
                      playlistRepository.toggleFavorite(filePath = path, fileName = displayTitle, isAudio = true)
                    }
                  } catch(e:kotlinx.coroutines.CancellationException) {
                    throw e
                  } catch(_:Exception) {
                    showPlayerNotice(PlayerControlAnchor.Favorite,"收藏更新失败，请重试",trackBound=true,expectedTrack=track)
                    return@launch
                  }
                  showPlayerNotice(PlayerControlAnchor.Favorite,if(saved) "已加入我喜欢" else "已取消喜欢",trackBound=true,expectedTrack=track)
                  // Toggle Jellyfin server favorite status via API if playing from Jellyfin
                  if (server != null && !itemId.isNullOrBlank()) {
                    jellyfinFavoriteOverride = newFavState
                    withContext(Dispatchers.IO) {
                      jellyfinRepository.toggleFavorite(server = server, itemId = itemId, isFavorite = newFavState)
                    }
                  }
                }
              },
              modifier = Modifier.size(40.dp),
              feedback = playerNoticeFor(PlayerControlAnchor.Favorite),
            ) {
              Icon(
                imageVector = if (isCurrentTrackFavorite) Icons.RoundedFilled.Favorite else Icons.RoundedFilled.FavoriteBorder,
                contentDescription = if (isCurrentTrackFavorite) "Remove from Favorites" else "Add to Favorites",
                tint = if (isCurrentTrackFavorite) Color.White else MaterialTheme.colorScheme.onSurface,
                modifier = Modifier.size(30.dp),
              )
            }

            ReactiveIconButton(
              onClick = { addToPlaylistDialogOpen = true },
              modifier = Modifier.size(40.dp),
            ) {
              Icon(
                imageVector = Icons.RoundedFilled.PlaylistAdd,
                contentDescription = stringResource(R.string.ui_add_to_playlist),
                tint = MaterialTheme.colorScheme.onSurface,
                modifier = Modifier.size(32.dp),
              )
            }
          }
        }
      }
    }

    val seekbarView = @Composable {
      val position by PlaybackSession.propInt["time-pos"].collectAsStateWithLifecycle()
      val remaining  by PlaybackSession.propFloat["playtime-remaining"].collectAsState()
      val precisePosition by viewModel.precisePosition.collectAsStateWithLifecycle()
      val chapterPositionSec = if (precisePosition > 0f) precisePosition else position?.toFloat() ?: 0f
      val currentPosSec = if (isAudiobook && audiobook != null) {
        currentItem?.audiobook?.trackId?.let { trackId ->
          audiobook.positionInBook(trackId, (chapterPositionSec * 1000f).toLong()) / 1000f
        } ?: chapterPositionSec
      } else chapterPositionSec
      val bookOffset = audiobook?.let { book ->
        currentItem?.audiobook?.let { info -> book.positionInBook(info.trackId, 0) }
      }?.div(1000f) ?: 0f
      val timelinePosition = if (audiobook != null) {
        (bookOffset + chapterPositionSec).coerceIn(0f, audiobook.durationMs / 1000f)
      } else currentPosSec
      val timelineDuration = audiobook?.durationMs?.div(1000f) ?: currentDurSec
      val effectiveRemaining = if (audiobook != null) {
        (timelineDuration - timelinePosition).coerceAtLeast(0f) / (playbackSpeed ?: 1f).coerceAtLeast(0.1f)
      } else {
        (remaining ?: 0f).takeIf { it > 0f } ?: (currentDurSec - currentPosSec).coerceAtLeast(0f)
      }
      val isPaused = paused ?: false

      Box(
        contentAlignment = Alignment.Center,
        modifier = Modifier.fillMaxWidth(),
      ) {
      SeekbarWithTimers(
        position = timelinePosition,
        committedPosition = timelinePosition,
        duration = timelineDuration.coerceAtLeast(1f),
        remaining = effectiveRemaining,
        onValueChange = { value -> if (!isAudiobook) viewModel.seekPreviewTo(value) },
        onValueChangeFinished = viewModel::seekAudioTo,
        timersInverted = Pair(false, invertDuration),
        durationTimerOnCLick = { playerPreferences.invertDuration.set(!invertDuration) },
        positionTimerOnClick = {},
        chapters = seekbarChapters,
        skipSegments = persistentListOf(),
        paused = isPaused,
        seekbarStyle = seekbarStyle,
        showWavyVisualizer = audioWavySeekbar,
        waveFeatures = if (audioWavySeekbar) visualizerFeatures else null,
        wavePalette = visualizerPalette,
        waveVolumeScale = volumeScale,
        waveSheetOpen = isSheetOpen,
        loopStart = abLoopA?.toFloat(),
        loopEnd = abLoopB?.toFloat(),
        isPortrait = isPortrait,
        applyHorizontalPadding = false,
        modifier = Modifier.fillMaxWidth(),
      )
      }
    }

    val playbackControlsRow = @Composable {
      Row(
        modifier = Modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.SpaceEvenly,
        verticalAlignment = Alignment.CenterVertically,
      ) {
        ReactiveIconButton(
          onClick = { if (isAudiobook) viewModel.stepPlaybackChapter(-1) else viewModel.playPrevious() },
          enabled = if (isAudiobook) AudiobookPlayback.currentChapter() != null else playlistModeEnabled,
        ) {
          Icon(
            imageVector = Icons.RoundedFilled.SkipPrevious,
            contentDescription = null,
            tint =
              if (playlistModeEnabled) {
                MaterialTheme.colorScheme.onSurface
              } else {
                MaterialTheme.colorScheme.onSurface
                  .copy(
                    alpha = 0.38f,
                  )
              },
            modifier = Modifier.size(28.dp),
          )
        }
        ReactiveIconButton(onClick = { viewModel.seekBy(if (isAudiobook) -30 else -audioSeekDuration) }) {
          Icon(
            imageVector = Icons.RoundedFilled.FastRewind,
            contentDescription = null,
            tint = MaterialTheme.colorScheme.onSurface,
            modifier = Modifier.size(34.dp),
          )
        }
        ReactiveSurfaceButton(
          onClick = {
            optimisticIsPlaying = !isPlaying
            viewModel.pauseUnpause()
          },
          shape = CircleShape,
          color = MaterialTheme.colorScheme.primary,
          modifier = Modifier.size(if (isPortrait) 76.dp else 64.dp),
          shadowElevation = 8.dp,
        ) {
          Box(contentAlignment = Alignment.Center, modifier = Modifier.fillMaxSize()) {
            Icon(
              imageVector = if (isPlaying) Icons.RoundedFilled.Pause else Icons.RoundedFilled.PlayArrow,
              contentDescription = null,
              tint = MaterialTheme.colorScheme.onPrimary,
              modifier = Modifier.size(if (isPortrait) 44.dp else 36.dp),
            )
          }
        }
        ReactiveIconButton(onClick = { viewModel.seekBy(if (isAudiobook) 30 else audioSeekDuration) }) {
          Icon(
            imageVector = Icons.RoundedFilled.FastForward,
            contentDescription = null,
            tint = MaterialTheme.colorScheme.onSurface,
            modifier = Modifier.size(34.dp),
          )
        }
        ReactiveIconButton(
          onClick = { if (isAudiobook) viewModel.stepPlaybackChapter(1) else viewModel.playNext() },
          enabled = if (isAudiobook) true else playlistModeEnabled,
        ) {
          Icon(
            imageVector = Icons.RoundedFilled.SkipNext,
            contentDescription = null,
            tint =
              if (isAudiobook || playlistModeEnabled) {
                MaterialTheme.colorScheme.onSurface
              } else {
                MaterialTheme.colorScheme.onSurface
                  .copy(
                    alpha = 0.38f,
                  )
              },
            modifier = Modifier.size(28.dp),
          )
        }
      }
    }

    val audiobookModeButtons = @Composable {
      ReactiveIconButton(
        onClick = { onOpenSheet(Sheets.AudiobookSleepTimer) },
        modifier = Modifier.size(40.dp),
      ) {
        Icon(
          imageVector = Icons.RoundedFilled.Timer,
          contentDescription = stringResource(R.string.audiobook_sleep_timer),
          tint = MaterialTheme.colorScheme.onSurfaceVariant,
        )
      }
      ReactiveIconButton(
        onClick = { onOpenSheet(Sheets.Chapters) },
        modifier = Modifier.size(40.dp),
      ) {
        Icon(
          imageVector = Icons.RoundedFilled.MenuBook,
          contentDescription = stringResource(R.string.audiobook_chapters),
          tint = MaterialTheme.colorScheme.onSurfaceVariant,
        )
      }
    }

    val downloadCurrentSong: () -> Unit = download@{
      if(preparingDownload)return@download
      val item=currentItem
      val track=item?.stableId
      preparingDownload=true
      showPlayerNotice(PlayerControlAnchor.Download,"正在准备下载…",trackBound=true,expectedTrack=track)
      val downloadNotice=noticeSerial
      coroutineScope.launch {
        try {
          val result=app.infinity.mpvz.music.MusicUserActions.downloadCurrent(context,item?.originalUri,track)
          if(noticeSerial==downloadNotice)showPlayerNotice(PlayerControlAnchor.Download,result,trackBound=true,expectedTrack=track)
        } catch(e:kotlinx.coroutines.CancellationException) {
          if(playerNotice?.anchor==PlayerControlAnchor.Download&&playerNotice?.trackId==track)playerNotice=null
          throw e
        } catch(e:Exception) {
          if(noticeSerial==downloadNotice)showPlayerNotice(
            PlayerControlAnchor.Download,app.infinity.mpvz.music.OnlineMusicRepository.safeMessage(e),trackBound=true,expectedTrack=track,
          )
        } finally {
          preparingDownload=false
        }
      }
    }

    val bottomActionRow = @Composable {
      Row(
        modifier = Modifier.fillMaxWidth(),
        verticalAlignment = Alignment.CenterVertically,
      ) {
        ReactiveIconButton(
          onClick = { onOpenSheet(Sheets.Equalizer) },
          enabled = !audioFiltersConfigOwned,
          modifier =
            Modifier
              .clip(
                CircleShape,
              ).background(MaterialTheme.colorScheme.surfaceContainerHigh.copy(alpha = 0.65f))
              .size(48.dp),
        ) {
          Box(contentAlignment = Alignment.Center, modifier = Modifier.fillMaxSize()) {
            Icon(
              imageVector = Icons.RoundedFilled.Equalizer,
              contentDescription = "均衡器",
              tint = MaterialTheme.colorScheme.onSurface.copy(alpha = if (audioFiltersConfigOwned) 0.38f else 1f),
              modifier = Modifier.size(24.dp),
            )
          }
        }
        if (isTabletLandscape) {
          Box(
            modifier = Modifier.weight(1f),
            contentAlignment = Alignment.CenterEnd,
          ) {
            AudioActionStrip {
              if (isAudiobook) audiobookModeButtons() else {
                ReactiveIconButton(
                  onClick = { showPlayerNotice(PlayerControlAnchor.Mode,viewModel.cycleAudioPlaybackModeForControl()) },
                  modifier = Modifier.size(40.dp), feedback = playerNoticeFor(PlayerControlAnchor.Mode),
                ) {
                  Icon(imageVector = when {
                    shuffleEnabled -> Icons.RoundedFilled.Shuffle
                    repeatMode == RepeatMode.ONE -> Icons.RoundedFilled.RepeatOne
                    else -> Icons.RoundedFilled.PlaylistPlay
                  }, contentDescription = when {
                    shuffleEnabled -> "随机播放"
                    repeatMode == RepeatMode.ONE -> "单曲循环"
                    else -> "顺序播放"
                  }, tint = if(shuffleEnabled || repeatMode == RepeatMode.ONE) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurfaceVariant)
                }

              }
              ReactiveIconButton(
                onClick = { viewModel.toggleAudioVisualizer(); showPlayerNotice(PlayerControlAnchor.Visualizer,if(showVisualizer) "已关闭可视化" else "已开启可视化") },
                feedback = playerNoticeFor(PlayerControlAnchor.Visualizer),
                onLongClick = { onOpenSheet(Sheets.VisualizerStyle) },
                modifier = Modifier.size(40.dp),
              ) {
                Icon(
                  imageVector = if (showVisualizer) Icons.RoundedFilled.AutoAwesome else Icons.RoundedFilled.Audiotrack,
                  contentDescription = null,
                  tint = if (showVisualizer) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurfaceVariant,
                )
              }
              ReactiveIconButton(onClick=downloadCurrentSong,modifier=Modifier.size(40.dp),
                feedback=playerNoticeFor(PlayerControlAnchor.Download)) {
                Icon(Icons.RoundedFilled.Download, contentDescription="下载歌曲", tint=MaterialTheme.colorScheme.onSurfaceVariant)
              }
              ReactiveIconButton(
                onClick = {
                  val act = context as? PlayerActivity
                  if (act != null) {
                    act.toggleAudioBackgroundPlayback()
                  } else {
                    audioPreferences.audioBackgroundPlayback.set(!backgroundPlaybackEnabled)
                  }
                  showPlayerNotice(PlayerControlAnchor.Background,if(backgroundPlaybackEnabled) "已关闭后台播放" else "已开启后台播放")
                },
                modifier = Modifier.size(40.dp),
                feedback = playerNoticeFor(PlayerControlAnchor.Background),
              ) {
                Icon(
                  imageVector = Icons.RoundedFilled.Headset,
                  contentDescription = stringResource(R.string.btn_label_background_playback),
                  tint = if (backgroundPlaybackEnabled) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurfaceVariant,
                )
              }
            }
          }
        } else {
          Spacer(modifier = Modifier.width(12.dp))
          Box(
            modifier = Modifier.weight(1f),
            contentAlignment = Alignment.Center,
          ) {
            AudioActionStrip {
              if (isAudiobook) audiobookModeButtons() else {
                ReactiveIconButton(
                  onClick = { showPlayerNotice(PlayerControlAnchor.Mode,viewModel.cycleAudioPlaybackModeForControl()) },
                  modifier = Modifier.size(40.dp), feedback = playerNoticeFor(PlayerControlAnchor.Mode),
                ) {
                  Icon(imageVector = when {
                    shuffleEnabled -> Icons.RoundedFilled.Shuffle
                    repeatMode == RepeatMode.ONE -> Icons.RoundedFilled.RepeatOne
                    else -> Icons.RoundedFilled.PlaylistPlay
                  }, contentDescription = when {
                    shuffleEnabled -> "随机播放"
                    repeatMode == RepeatMode.ONE -> "单曲循环"
                    else -> "顺序播放"
                  }, tint = if(shuffleEnabled || repeatMode == RepeatMode.ONE) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurfaceVariant)
                }

              }
              ReactiveIconButton(
                onClick = { viewModel.toggleAudioVisualizer(); showPlayerNotice(PlayerControlAnchor.Visualizer,if(showVisualizer) "已关闭可视化" else "已开启可视化") },
                feedback = playerNoticeFor(PlayerControlAnchor.Visualizer),
                onLongClick = { onOpenSheet(Sheets.VisualizerStyle) },
                modifier = Modifier.size(40.dp),
              ) {
                Icon(
                  imageVector = if (showVisualizer) Icons.RoundedFilled.AutoAwesome else Icons.RoundedFilled.Audiotrack,
                  contentDescription = null,
                  tint = if (showVisualizer) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurfaceVariant,
                )
              }
              ReactiveIconButton(
                onClick = { showInPlaceLyrics = !showInPlaceLyrics; showPlayerNotice(PlayerControlAnchor.Lyrics,if(showInPlaceLyrics) "已显示歌词" else "已隐藏歌词") },
                feedback = playerNoticeFor(PlayerControlAnchor.Lyrics),
                modifier = Modifier.size(40.dp),
              ) {
                Icon(
                  imageVector = Icons.RoundedFilled.Lyrics,
                  contentDescription = "歌词",
                  tint = if (showInPlaceLyrics) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurfaceVariant,
                )
              }
              ReactiveIconButton(onClick=downloadCurrentSong,modifier=Modifier.size(40.dp),
                feedback=playerNoticeFor(PlayerControlAnchor.Download)) {
                Icon(Icons.RoundedFilled.Download, contentDescription="下载歌曲", tint=MaterialTheme.colorScheme.onSurfaceVariant)
              }
              ReactiveIconButton(
                onClick = {
                  val act = context as? PlayerActivity
                  if (act != null) {
                    act.toggleAudioBackgroundPlayback()
                  } else {
                    audioPreferences.audioBackgroundPlayback.set(!backgroundPlaybackEnabled)
                  }
                  showPlayerNotice(PlayerControlAnchor.Background,if(backgroundPlaybackEnabled) "已关闭后台播放" else "已开启后台播放")
                },
                modifier = Modifier.size(40.dp),
                feedback = playerNoticeFor(PlayerControlAnchor.Background),
              ) {
                Icon(
                  imageVector = Icons.RoundedFilled.Headset,
                  contentDescription = stringResource(R.string.btn_label_background_playback),
                  tint = if (backgroundPlaybackEnabled) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurfaceVariant,
                )
              }
            }
          }
          Spacer(modifier = Modifier.width(12.dp))
          ReactiveIconButton(
            onClick = { onOpenSheet(if(isAudiobook) Sheets.Chapters else Sheets.Playlist) },
            modifier =
              Modifier
                .clip(
                  CircleShape,
                ).background(MaterialTheme.colorScheme.surfaceContainerHigh.copy(alpha = 0.65f))
                .size(48.dp),
          ) {
            Box(contentAlignment = Alignment.Center, modifier = Modifier.fillMaxSize()) {
              Icon(
                imageVector = Icons.RoundedFilled.QueueMusic,
                contentDescription = if (isAudiobook) stringResource(R.string.audiobook_chapters) else "播放列表",
                tint = MaterialTheme.colorScheme.onSurface,
                modifier = Modifier.size(24.dp),
              )
            }
          }
        }
      }
    }

    val isTabletPortrait = isPortrait && (isTablet || configuration.screenWidthDp >= 600)

    MaterialTheme(
      colorScheme = musicPlayerColorScheme,
      typography = typography,
      shapes = shapes,
    ) {
    if (isPortrait) {
      Column(
        modifier = Modifier
          .fillMaxSize()
          .clickable(
            enabled = showInPlaceLyrics,
            interactionSource = remember { MutableInteractionSource() },
            indication = null,
          ) { resetInactivityTimer() },
        horizontalAlignment = Alignment.CenterHorizontally,
      ) {
        if (edgeToEdgeVisualizer) {
          Box(modifier = Modifier.weight(1f).fillMaxWidth()) {
            centerVisualizerView(
              Modifier
                .fillMaxSize()
                .graphicsLayer {
                  scaleY = 1.12f
                  transformOrigin = TransformOrigin(0.5f, 0f)
                },
              false,
            )
            Column(
              modifier =
                Modifier
                  .fillMaxWidth()
                  .windowInsetsPadding(WindowInsets.safeDrawing.only(WindowInsetsSides.Top))
                  .padding(horizontal = controlsSidePadding)
                  .padding(top = 6.dp),
              horizontalAlignment = Alignment.CenterHorizontally,
            ) {
              headerBar()
            }
          }
        } else {
          androidx.compose.animation.AnimatedVisibility(
            visible = !isStandbyActive,
            enter = fadeIn(animationSpec = tween(300)) + androidx.compose.animation.expandVertically(animationSpec = tween(300)),
            exit = fadeOut(animationSpec = tween(300)) + androidx.compose.animation.shrinkVertically(animationSpec = tween(300)),
          ) {
            Column(horizontalAlignment = Alignment.CenterHorizontally) {
              headerBar()
              Spacer(modifier = Modifier.height(16.dp))
            }
          }
          centerVisualizerView(Modifier.weight(1f).fillMaxWidth(), false)
        }
        if (isStandbyActive) {
          seekbarView()
        }

        androidx.compose.animation.AnimatedVisibility(
          visible = !isStandbyActive,
          enter = fadeIn(animationSpec = tween(300)) + androidx.compose.animation.expandVertically(animationSpec = tween(300)),
          exit = fadeOut(animationSpec = tween(300)) + androidx.compose.animation.shrinkVertically(animationSpec = tween(300)),
        ) {
          Column(
            modifier = Modifier.padding(horizontal = controlsSidePadding),
            horizontalAlignment = Alignment.CenterHorizontally,
          ) {
            Spacer(modifier = Modifier.height(16.dp))
            trackMetadataView()
            Spacer(modifier = Modifier.height(16.dp))
            seekbarView()
            Spacer(modifier = Modifier.height(16.dp))
            playbackControlsRow()
            Spacer(modifier = Modifier.height(10.dp))
            bottomActionRow()
          }
        }
      }
    } else if (false && isTabletLandscape) {
      Row(
        modifier = Modifier.fillMaxSize(),
        horizontalArrangement = Arrangement.spacedBy(20.dp),
        verticalAlignment = Alignment.CenterVertically,
      ) {
        Column(
          modifier = Modifier
            .weight(1f)
            .fillMaxHeight(),
          verticalArrangement = Arrangement.SpaceBetween,
          horizontalAlignment = Alignment.CenterHorizontally,
        ) {
          headerBar()
          Spacer(modifier = Modifier.height(4.dp))
          Spacer(modifier = Modifier.height(6.dp))
          centerVisualizerView(
            Modifier
              .weight(1f)
              .fillMaxWidth()
              .padding(vertical = 12.dp, horizontal = 24.dp),
            false,
          )
          Spacer(modifier = Modifier.height(6.dp))
          trackMetadataView()
          Spacer(modifier = Modifier.height(8.dp))
          seekbarView()
          Spacer(modifier = Modifier.height(8.dp))
          playbackControlsRow()
          Spacer(modifier = Modifier.height(12.dp))
          bottomActionRow()
        }

        if (showInPlaceLyrics || wasLyricsActiveBeforeLandscape) {
          lyricsPanel(Modifier.weight(1.1f).fillMaxHeight())
        } else {
          Surface(
            modifier = Modifier.weight(1.1f).fillMaxHeight().clip(RoundedCornerShape(24.dp)),
            color = MaterialTheme.colorScheme.surfaceContainerLow,
            shape = RoundedCornerShape(24.dp),
          ) {
            DualPaneSidePanel(viewModel = viewModel, playlist = filteredPlaylist)
          }
        }
      }
    } else {
      Column(
        modifier = Modifier.fillMaxSize(),
        verticalArrangement = Arrangement.spacedBy(10.dp),
      ) {
        Row(
          modifier = Modifier.weight(1f).fillMaxWidth(),
          horizontalArrangement = Arrangement.spacedBy(20.dp),
          verticalAlignment = Alignment.CenterVertically,
        ) {
          Box(
            modifier = Modifier.weight(1f).fillMaxHeight(),
            contentAlignment = Alignment.Center,
          ) {
            centerVisualizerView(
              Modifier.fillMaxSize().padding(horizontal = 12.dp, vertical = 8.dp),
              true,
            )
          }
          Column(
            modifier = Modifier.weight(1f).fillMaxHeight(),
            verticalArrangement = Arrangement.spacedBy(6.dp),
            horizontalAlignment = Alignment.CenterHorizontally,
          ) {
            if (showInPlaceLyrics) {
              lyricsPanel(Modifier.weight(1f, fill = true).fillMaxWidth())
            } else {
              if (!isStandbyActive) headerBar()
              if (!isStandbyActive) trackMetadataView()
              Spacer(modifier = Modifier.weight(1f))
            }
            seekbarView()
            if (!showInPlaceLyrics && !isStandbyActive) {
              playbackControlsRow()
              bottomActionRow()
            }
          }
        }
      }
    }
    if (addToPlaylistDialogOpen && !favoriteMediaPath.isNullOrBlank()) {
      val mediaPath = favoriteMediaPath
      val displayTitle = remember(lastValidTitle, displayArtist) {
        cleanSongTitle(lastValidTitle, displayArtist)
      }
      val videoForPlaylist =
        remember(mediaPath, displayTitle) {
          Video(
            id = mediaPath.hashCode().toLong(),
            title = displayTitle,
            displayName = displayTitle,
            path = mediaPath,
            uri = Uri.parse(mediaPath),
            duration = duration?.toLong() ?: 0L,
            durationFormatted = "",
            size = 0L,
            sizeFormatted = "",
            dateModified = 0L,
            dateAdded = 0L,
            mimeType = "audio/*",
            bucketId = "",
            bucketDisplayName = "",
            width = 0,
            height = 0,
            fps = 0f,
            resolution = "",
            isAudio = true,
          )
        }

      val isJellyfinMedia = remember(mediaPath) {
        !mediaPath.isNullOrBlank() &&
          (mediaPath.contains("api_key=", ignoreCase = true) ||
            mediaPath.contains("/Items/", ignoreCase = true) ||
            mediaPath.contains("/Audio/", ignoreCase = true) ||
            mediaPath.contains("jellyfin", ignoreCase = true))
      }

      AddToPlaylistDialog(
        isOpen = true,
        videos = listOf(videoForPlaylist),
        onDismiss = { addToPlaylistDialogOpen = false },
        onSuccess = { addToPlaylistDialogOpen = false },
        isJellyfin = isJellyfinMedia,
      )
    }
    }
  }
}

@Composable
private fun DualPaneSidePanel(
  viewModel: PlayerViewModel,
  playlist: List<PlaylistItem>,
  initialLyricsActive: Boolean = false,
) {
  var selectedTab by remember(initialLyricsActive) { mutableIntStateOf(if (initialLyricsActive) 1 else 0) }

  Column(
    modifier = Modifier
      .fillMaxSize()
      .padding(16.dp),
  ) {
    Row(
      modifier = Modifier
        .fillMaxWidth()
        .padding(bottom = 12.dp),
      horizontalArrangement = Arrangement.spacedBy(8.dp),
      verticalAlignment = Alignment.CenterVertically,
    ) {
      androidx.compose.material3.FilterChip(
        selected = selectedTab == 0,
        onClick = { selectedTab = 0 },
        label = { Text(stringResource(R.string.player_up_next_title), fontWeight = FontWeight.Bold) },
        colors = androidx.compose.material3.FilterChipDefaults.filterChipColors(
          selectedContainerColor = MaterialTheme.colorScheme.primaryContainer,
          selectedLabelColor = MaterialTheme.colorScheme.onPrimaryContainer,
        ),
      )
      androidx.compose.material3.FilterChip(
        selected = selectedTab == 1,
        onClick = { selectedTab = 1 },
        label = { Text(stringResource(R.string.player_lyrics_title), fontWeight = FontWeight.Bold) },
        colors = androidx.compose.material3.FilterChipDefaults.filterChipColors(
          selectedContainerColor = MaterialTheme.colorScheme.primaryContainer,
          selectedLabelColor = MaterialTheme.colorScheme.onPrimaryContainer,
        ),
      )
    }

    Box(modifier = Modifier.weight(1f).fillMaxWidth()) {
      if (selectedTab == 0) {
        UpNextPlaylistContent(
          viewModel = viewModel,
          playlist = playlist,
        )
      } else {
        app.infinity.mpvz.ui.player.controls.components.LyricsView(
          viewModel = viewModel,
          showTitleHeader = false,
        )
      }
    }
  }
}

@Composable
private fun UpNextPlaylistContent(
  viewModel: PlayerViewModel,
  playlist: List<PlaylistItem>,
) {
  val lazyListState = rememberLazyListState()
  val isM3U = viewModel.isPlaylistM3U()

  var displayPlaylist by remember(playlist) { mutableStateOf(playlist) }
  LaunchedEffect(playlist) {
    displayPlaylist = playlist
  }

  val showDragHandle = !isM3U && displayPlaylist.size > 1

  val playingItemIndex by remember(displayPlaylist) {
    derivedStateOf { displayPlaylist.indexOfFirst { it.isPlaying } }
  }

  LaunchedEffect(playingItemIndex) {
    if (playingItemIndex >= 0) {
      lazyListState.animateScrollToItem(playingItemIndex)
    }
  }

  var dragStartIndex by remember { mutableIntStateOf(-1) }
  var dragEndIndex by remember { mutableIntStateOf(-1) }

  val reorderableLazyListState = rememberReorderableLazyListState(lazyListState) { from, to ->
    if (showDragHandle) {
      if (dragStartIndex == -1) {
        dragStartIndex = from.index
      }
      dragEndIndex = to.index
      displayPlaylist = displayPlaylist.toMutableList().apply {
        add(to.index, removeAt(from.index))
      }
    }
  }

  Column(modifier = Modifier.fillMaxSize()) {
    Row(
      modifier = Modifier
        .fillMaxWidth()
        .padding(bottom = 12.dp, start = 4.dp, end = 4.dp),
      verticalAlignment = Alignment.CenterVertically,
      horizontalArrangement = Arrangement.SpaceBetween,
    ) {
      Text(
        text = "接下来播放",
        style = MaterialTheme.typography.titleMedium,
        fontWeight = FontWeight.Bold,
        color = MaterialTheme.colorScheme.onSurface,
      )
      Surface(
        shape = RoundedCornerShape(50),
        color = MaterialTheme.colorScheme.secondaryContainer.copy(alpha = 0.7f),
      ) {
        Text(
          text = "${displayPlaylist.size} 首歌曲",
          style = MaterialTheme.typography.labelSmall,
          fontWeight = FontWeight.SemiBold,
          color = MaterialTheme.colorScheme.onSecondaryContainer,
          modifier = Modifier.padding(horizontal = 10.dp, vertical = 4.dp),
        )
      }
    }

    if (displayPlaylist.isEmpty()) {
      Box(
        modifier = Modifier.fillMaxSize(),
        contentAlignment = Alignment.Center,
      ) {
        Text(
          text = "播放队列为空",
          style = MaterialTheme.typography.bodyMedium,
          color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
      }
    } else {
      LazyColumn(
        state = lazyListState,
        modifier = Modifier.fillMaxSize(),
        verticalArrangement = Arrangement.spacedBy(8.dp),
      ) {
        // A queue can contain the same URI more than once.
        items(displayPlaylist.size, key = { index -> displayPlaylist[index].index }) { index ->
          val item = displayPlaylist[index]
          if (showDragHandle) {
            ReorderableItem(reorderableLazyListState, key = item.index) { isDragging ->
              val isDraggingPrev = remember { mutableStateOf(false) }
              LaunchedEffect(isDragging) {
                if (isDraggingPrev.value && !isDragging) {
                  if (dragStartIndex != -1 && dragEndIndex != -1 && dragStartIndex != dragEndIndex) {
                    viewModel.reorderPlaylistItem(dragStartIndex, dragEndIndex)
                  }
                  dragStartIndex = -1
                  dragEndIndex = -1
                }
                isDraggingPrev.value = isDragging
              }

              UpNextPlaylistItemRow(
                item = item,
                isPlaying = item.isPlaying,
                onClick = { viewModel.playPlaylistItem(item.index) },
                scope = this,
              )
            }
          } else {
            UpNextPlaylistItemRow(
              item = item,
              isPlaying = item.isPlaying,
              onClick = { viewModel.playPlaylistItem(item.index) },
              scope = null,
            )
          }
        }
      }
    }
  }
}

@Composable
private fun UpNextPlaylistItemRow(
  item: PlaylistItem,
  isPlaying: Boolean,
  onClick: () -> Unit,
  scope: ReorderableCollectionItemScope?,
) {
  val bgColor = if (isPlaying) {
    MaterialTheme.colorScheme.primaryContainer.copy(alpha = 0.45f)
  } else {
    MaterialTheme.colorScheme.surfaceContainer
  }

  val itemCoverArt =
    rememberAudioAlbumArt(
      pathOrUri = item.path.ifBlank { item.uri.toString() },
      artworkUri = item.tvgLogo,
    )

  Surface(
    modifier = Modifier
      .fillMaxWidth()
      .clip(RoundedCornerShape(16.dp))
      .clickable(onClick = onClick),
    shape = RoundedCornerShape(16.dp),
    color = bgColor,
  ) {
    Row(
      modifier = Modifier
        .fillMaxWidth()
        .padding(horizontal = 12.dp, vertical = 10.dp),
      verticalAlignment = Alignment.CenterVertically,
    ) {
      if (scope != null) {
        Icon(
          imageVector = Icons.RoundedFilled.DragHandle,
          contentDescription = "调整顺序",
          tint = MaterialTheme.colorScheme.onSurfaceVariant,
          modifier = with(scope) {
            Modifier
              .size(24.dp)
              .draggableHandle()
          },
        )
        Spacer(modifier = Modifier.width(8.dp))
      }

      Surface(
        modifier = Modifier.size(44.dp),
        shape = RoundedCornerShape(10.dp),
        color = if (isPlaying) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.surfaceVariant,
      ) {
        val itemImageBitmap = remember(itemCoverArt) { itemCoverArt?.asImageBitmap() }
        val hasRemoteImage = item.tvgLogo.isNotBlank() && (item.tvgLogo.startsWith("http://", ignoreCase = true) || item.tvgLogo.startsWith("https://", ignoreCase = true))
        if (itemImageBitmap != null || hasRemoteImage) {
          if (itemImageBitmap != null) {
            Image(
              bitmap = itemImageBitmap,
              contentDescription = null,
              contentScale = ContentScale.Crop,
              modifier = Modifier.fillMaxSize(),
            )
          } else {
            RemoteImage(
              url = item.tvgLogo,
              contentDescription = null,
              contentScale = ContentScale.Crop,
              modifier = Modifier.fillMaxSize(),
            )
          }
          if (isPlaying) {
            val paused by PlaybackSession.propBoolean["pause"].collectAsState()
            val isPlaybackActive = paused != true
            Box(
              modifier = Modifier
                .fillMaxSize()
                .background(Color.Black.copy(alpha = 0.45f)),
              contentAlignment = Alignment.Center,
            ) {
              MiniAudioVisualizer(
                isPlaying = isPlaybackActive,
                color = MaterialTheme.colorScheme.primary,
                modifier = Modifier.size(width = 18.dp, height = 16.dp),
              )
            }
          }
        } else {
          if (isPlaying) {
            val paused by PlaybackSession.propBoolean["pause"].collectAsState()
            val isPlaybackActive = paused != true
            Box(
              modifier = Modifier.fillMaxSize(),
              contentAlignment = Alignment.Center,
            ) {
              MiniAudioVisualizer(
                isPlaying = isPlaybackActive,
                color = MaterialTheme.colorScheme.onPrimary,
                modifier = Modifier.size(width = 18.dp, height = 16.dp),
              )
            }
          } else {
            Icon(
              imageVector = Icons.RoundedFilled.Audiotrack,
              contentDescription = null,
              tint = MaterialTheme.colorScheme.onSurfaceVariant,
              modifier = Modifier.size(20.dp),
            )
          }
        }
      }

      Spacer(modifier = Modifier.width(12.dp))

      Column(modifier = Modifier.weight(1f)) {
        Text(
          text = item.title.stripAudioExtension(),
          style = MaterialTheme.typography.bodyMedium,
          fontWeight = if (isPlaying) FontWeight.Bold else FontWeight.SemiBold,
          color = if (isPlaying) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurface,
          maxLines = 1,
          overflow = TextOverflow.Ellipsis,
        )
        if (item.duration.isNotBlank()) {
          Text(
            text = item.duration,
            style = MaterialTheme.typography.labelSmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
          )
        }
      }
    }
  }
}



private fun formatSec(totalSeconds: Long): String {
  val secs = totalSeconds.coerceAtLeast(0L)
  val hours = secs / 3600
  val minutes = (secs % 3600) / 60
  val remainingSecs = secs % 60
  return if (hours > 0) {
    String.format(Locale.US, "%d:%02d:%02d", hours, minutes, remainingSecs)
  } else {
    String.format(Locale.US, "%d:%02d", minutes, remainingSecs)
  }
}

private enum class PlayerControlAnchor { Cover, Favorite, Mode, Visualizer, Lyrics, Download, Background }

private data class PlayerControlNotice(
  val anchor:PlayerControlAnchor,
  val text:String,
  val serial:Long,
  val trackBound:Boolean,
  val trackId:String?,
)

internal fun playerControlBubblePosition(anchor:IntRect,window:IntSize,content:IntSize,margin:Int,gap:Int):IntOffset {
  val maxX=(window.width-content.width).coerceAtLeast(0)
  val maxY=(window.height-content.height).coerceAtLeast(0)
  val xInset=margin.coerceAtMost(maxX/2)
  val yInset=margin.coerceAtMost(maxY/2)
  val x=(anchor.left+(anchor.width-content.width)/2).coerceIn(xInset,maxX-xInset)
  val above=anchor.top-content.height-gap
  val y=(if(above>=yInset)above else anchor.bottom+gap).coerceIn(yInset,maxY-yInset)
  return IntOffset(x,y)
}

@Composable
private fun PlayerControlBubble(text:String){
  val density=LocalDensity.current
  val margin=with(density){8.dp.roundToPx()}
  val gap=with(density){6.dp.roundToPx()}
  val position=remember(margin,gap){
    object:PopupPositionProvider{
      override fun calculatePosition(anchorBounds:IntRect,windowSize:IntSize,layoutDirection:LayoutDirection,popupContentSize:IntSize):IntOffset =
        playerControlBubblePosition(anchorBounds,windowSize,popupContentSize,margin,gap)
    }
  }
  Popup(
    popupPositionProvider=position,
    properties=PopupProperties(focusable=false,dismissOnBackPress=false,dismissOnClickOutside=false),
  ){
    val appearance=remember{Animatable(0f)}
    LaunchedEffect(Unit){appearance.animateTo(1f,tween(150))}
    Surface(
      shape=RoundedCornerShape(12.dp),
      color=Color.Black,
      contentColor=Color.White,
      shadowElevation=3.dp,
      modifier=Modifier.widthIn(max=240.dp).graphicsLayer{
        alpha=appearance.value
        translationY=(1f-appearance.value)*4.dp.toPx()
      }.semantics{liveRegion=LiveRegionMode.Polite},
    ){
      Text(text=text,style=MaterialTheme.typography.labelMedium,maxLines=3,overflow=TextOverflow.Ellipsis,
        modifier=Modifier.padding(horizontal=12.dp,vertical=8.dp))
    }
  }
}

@OptIn(ExperimentalFoundationApi::class)
@Composable
private fun ReactiveIconButton(
  onClick: () -> Unit,
  modifier: Modifier = Modifier,
  onLongClick: (() -> Unit)? = null,
  enabled: Boolean = true,
  feedback: String? = null,
  content: @Composable () -> Unit,
) {
  val interactionSource = remember { MutableInteractionSource() }
  val isPressed by interactionSource.collectIsPressedAsState()
  val haptic = LocalHapticFeedback.current

  val scale by animateFloatAsState(
    targetValue = if (isPressed) 0.82f else 1f,
    animationSpec = spring(dampingRatio = 0.55f, stiffness = 900f),
    label = "reactive_icon_button_scale",
  )

  if (onLongClick != null) {
    Box(
      modifier =
        modifier
          .graphicsLayer {
            scaleX = scale
            scaleY = scale
          }
          .clip(CircleShape)
          .combinedClickable(
            interactionSource = interactionSource,
            indication = ripple(bounded = false, radius = 24.dp),
            enabled = enabled,
            onClick = {
              haptic.performHapticFeedback(HapticFeedbackType.TextHandleMove)
              onClick()
            },
            onLongClick = {
              haptic.performHapticFeedback(HapticFeedbackType.LongPress)
              onLongClick()
            },
          )
          .padding(8.dp),
      contentAlignment = Alignment.Center,
    ) {
      content()
      feedback?.let { PlayerControlBubble(it) }
    }
  } else {
    IconButton(
      onClick = {
        haptic.performHapticFeedback(HapticFeedbackType.TextHandleMove)
        onClick()
      },
      enabled = enabled,
      interactionSource = interactionSource,
      modifier =
        modifier.graphicsLayer {
          scaleX = scale
          scaleY = scale
        },
    ) {
      content()
      feedback?.let { PlayerControlBubble(it) }
    }
  }
}

@Composable
private fun ReactiveSurfaceButton(
  onClick: () -> Unit,
  modifier: Modifier = Modifier,
  shape: Shape = CircleShape,
  color: Color = MaterialTheme.colorScheme.primary,
  shadowElevation: Dp = 0.dp,
  enabled: Boolean = true,
  content: @Composable () -> Unit,
) {
  val interactionSource = remember { MutableInteractionSource() }
  val isPressed by interactionSource.collectIsPressedAsState()
  val haptic = LocalHapticFeedback.current

  val scale by animateFloatAsState(
    targetValue = if (isPressed) 0.88f else 1f,
    animationSpec = spring(dampingRatio = 0.55f, stiffness = 900f),
    label = "reactive_surface_button_scale",
  )

  Surface(
    onClick = {
      haptic.performHapticFeedback(HapticFeedbackType.TextHandleMove)
      onClick()
    },
    shape = shape,
    color = color,
    shadowElevation = shadowElevation,
    enabled = enabled,
    interactionSource = interactionSource,
    modifier =
      modifier.graphicsLayer {
        scaleX = scale
        scaleY = scale
      },
  ) {
    content()
  }
}

private fun String.stripAudioExtension(): String {
  val dotIndex = lastIndexOf('.')
  if (dotIndex <= 0) return this
  val ext = substring(dotIndex + 1)
  return if (ext.length in 2..5 && ext.none { it.isWhitespace() }) substring(0, dotIndex) else this
}
