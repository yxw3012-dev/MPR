/*
 * SPDX-License-Identifier: AGPL-3.0-or-later
 *
 * This program is free software: you can redistribute it and/or modify
 * it under the terms of the GNU Affero General Public License as published
 * by the Free Software Foundation, either version 3 of the License, or
 * (at your option) any later version.
 */

package app.infinity.mpvz.ui.player

import android.content.Context
import android.graphics.Bitmap
import android.net.Uri
import android.os.Handler
import android.os.Looper
import android.util.Log
import android.view.Surface
import app.infinity.mpvz.data.network.proxy.HlsStreamingProxy
import app.infinity.mpvz.data.network.proxy.NetworkStreamingProxy
import app.infinity.mpvz.domain.network.NetworkPlaybackUri
import app.infinity.mpvz.preferences.MpvConfigOverridePolicy
import app.infinity.mpvz.preferences.PlayerPreferences
import app.infinity.mpvz.music.MusicFailureKind
import app.infinity.mpvz.music.MusicGateway
import app.infinity.mpvz.music.MusicLayer
import app.infinity.mpvz.music.MusicPlaybackOutcome
import app.infinity.mpvz.music.MusicPlaybackRun
import app.infinity.mpvz.music.MusicTrigger
import app.infinity.mpvz.music.MusicPlaybackStage
import app.infinity.mpvz.music.MusicPlaybackRequests
import app.infinity.mpvz.music.MusicPlaybackTrace
import app.infinity.mpvz.music.MusicRecoveryPolicy
import app.infinity.mpvz.music.MusicResult
import app.infinity.mpvz.music.OnlineMusic
import `is`.xyz.mpv.MPVLib
import `is`.xyz.mpv.MPVNode
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.withTimeoutOrNull
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.CopyOnWriteArraySet
import java.util.concurrent.atomic.AtomicLong
import java.util.concurrent.locks.ReentrantLock
import kotlin.concurrent.withLock

data class PlaybackSessionState(
  val phase: PlaybackPhase = PlaybackPhase.UNINITIALIZED,
  val generation: Long = 0L,
  val activeGeneration: Long = 0L,
  val surfaceAttached: Boolean = false,
  val paused: Boolean = true,
  val currentItem: PlaybackItem? = null,
  val error: String? = null,
)

data class PlaybackPositionRestoreOverride(
  val positionSeconds: Double?,
  val paused: Boolean,
)

/** A native-backed property that remains safe to access before the libmpv core exists. */
class PlaybackProperty<T> internal constructor(
  internal val format: Int,
  private val reader: (String) -> T?,
) {
  private val states = ConcurrentHashMap<String, MutableStateFlow<T?>>()

  operator fun get(property: String): StateFlow<T?> {
    val candidate = MutableStateFlow<T?>(null)
    val existing = states.putIfAbsent(property, candidate)
    val state = existing ?: candidate
    if (existing == null) {
      PlaybackSession.observeProperty(property, format)
      state.value = reader(property)
    }
    return state.asStateFlow()
  }

  internal fun emit(
    property: String,
    value: T?,
  ) {
    states[property]?.value = value
  }

  internal fun reobserve() {
    states.forEach { (property, state) ->
      PlaybackSession.observeProperty(property, format)
      state.value = reader(property)
    }
  }
}

/**
 * The one process-wide owner of libmpv playback state.
 *
 * Android screens and the playback service may observe or control this object, but none of them
 * owns the native core. This makes rotation, PiP, background playback, and notification re-entry
 * attachment changes instead of competing create/destroy cycles.
 */
@Suppress("TooManyFunctions")
object PlaybackSession : MPVLib.EventObserver {
  private const val TAG = "PlaybackSession"
  private const val SEEK_AUDIO_RESTORE_DELAY_MS = 60L
  private const val SEEK_AUDIO_FALLBACK_RESTORE_MS = 750L
  private const val PLAYBACK_TRANSITION_AUDIO_RESTORE_DELAY_MS = 180L
  private const val AMBIENT_SHADER_PREFIX = "ambient_"
  private const val AMBIENT_SHADER_SUFFIX = ".glsl"
  private const val AMBIENT_SCALE_EPSILON = 0.000001
  private val TIMELINE_PROPERTIES =
    setOf(
      "time-pos",
      "duration",
      "playback-time",
      "playtime-remaining",
      "time-remaining",
      "percent-pos",
    )

  private enum class EndFileReason {
    EOF,
    STOP,
    QUIT,
    ERROR,
    REDIRECT,
    UNKNOWN,
  }

  private data class NetworkStreamRegistration(
    val proxy: NetworkStreamingProxy? = null,
    val hlsProxy: HlsStreamingProxy? = null,
    val streamId: String,
  )

  private data class ResolvedPlayable(
    val uri: String,
    val registration: NetworkStreamRegistration? = null,
  )

  /**
   * Video decoding is intentionally disabled while Android has no render surface. Keep the track
   * id process-wide so Activity recreation (for example notification re-entry) cannot lose it.
   */
  private data class SuspendedVideoTrack(
    val id: Int,
    val generation: Long,
  )

  private val nativeLock = ReentrantLock(true)
  private var music: MusicPlayerBridge? = null
  private val observers = CopyOnWriteArraySet<MPVLib.EventObserver>()
  private val _state = MutableStateFlow(PlaybackSessionState())
  private val _queue = MutableStateFlow(PlaybackQueueState())
  private val streamSequence = AtomicLong()
  private val observedProperties = mutableSetOf<Pair<String, Int>>()
  private val seekAudioGuardHandler = Handler(Looper.getMainLooper())
  private val playbackTransitionAudioGuardHandler = Handler(Looper.getMainLooper())
  private val musicFailureHandler = Handler(Looper.getMainLooper())
  private val musicFailures = MusicFailureRecovery()
  private var musicNativeEntryId: Long? = null

  val state: StateFlow<PlaybackSessionState> = _state.asStateFlow()
  val queue: StateFlow<PlaybackQueueState> = _queue.asStateFlow()

  @Volatile
  private var initialized = false
  private var nativeCoreReady = false
  private var applicationContext: Context? = null
  private var desiredVideoOutput = "gpu"
  private var activeCoreConfigurationKey: String? = null
  private var attachedSurfaceOwner: Any? = null
  private var activeNetworkStream: NetworkStreamRegistration? = null
  private val auxiliaryNetworkStreams = linkedMapOf<String, NetworkStreamRegistration>()
  private var suspendedVideoTrack: SuspendedVideoTrack? = null
  private var deferredVideoSelectionGeneration: Long? = null
  private var pendingStopClearQueue = false
  private var desiredPaused = true
  private var loadedGeneration = 0L
  private var loadedPlaybackItem: PlaybackItem? = null
  private var loadedAudiobookEnded = false
  private var loadedAudiobookDurationMs = 0L
  private var speedBeforeAudiobook: Float? = null
  private var defaultUserAgent: String? = null
  private var pendingPositionRestoreGeneration = 0L
  private var pendingPositionRestoreOverride: Pair<Long, PlaybackPositionRestoreOverride>? = null
  private var initialPositionGeneration = 0L
  private var seekAudioGuardToken = 0L
  private var seekAudioGuardPreviousMute: Boolean? = null
  private var playbackTransitionAudioGuardToken = 0L
  private var playbackTransitionAudioGuardPreviousMute: Boolean? = null
  private var playbackTransitionAudioGuardCanRestore = false
  private var mutedForTeardown = false
  private val activeAmbientShaderPaths = linkedSetOf<String>()
  private var desiredAmbientScaleX = 1.0
  private var desiredAmbientScaleY = 1.0

  val isInitialized: Boolean
    get() = initialized

  fun invalidateCoreConfiguration() {
    nativeLock.withLock { activeCoreConfigurationKey = null }
  }

  val propInt = PlaybackProperty(MPVLib.MpvFormat.MPV_FORMAT_INT64, ::getPropertyInt)
  val propLong = PlaybackProperty(MPVLib.MpvFormat.MPV_FORMAT_INT64) { property -> getPropertyInt(property)?.toLong() }
  val propBoolean = PlaybackProperty(MPVLib.MpvFormat.MPV_FORMAT_FLAG, ::getPropertyBoolean)
  val propDouble = PlaybackProperty(MPVLib.MpvFormat.MPV_FORMAT_DOUBLE, ::getPropertyDouble)
  val propFloat = PlaybackProperty(MPVLib.MpvFormat.MPV_FORMAT_DOUBLE, ::getPropertyFloat)
  val propString = PlaybackProperty(MPVLib.MpvFormat.MPV_FORMAT_STRING, ::getPropertyString)
  val propNode = PlaybackProperty(MPVLib.MpvFormat.MPV_FORMAT_NODE, ::getPropertyNode)

  /** Returns true when this call created the core, false when it was already alive. */
  fun initialize(
    context: Context,
    configDir: String,
    cacheDir: String,
    coreConfigurationKey: String,
    initOptions: () -> Unit,
    postInitOptions: () -> Unit,
    observeProperties: () -> Unit,
  ): Result<Boolean> =
    runCatching {
      nativeLock.withLock {
        if (initialized && activeCoreConfigurationKey == coreConfigurationKey) {
          return@withLock false
        }
        if (initialized) {
          Log.i(TAG, "Playback core configuration changed; recreating the libmpv core")
          destroyLocked()
        }

        applicationContext = context.applicationContext
        nativeCoreReady = false
        observedProperties.clear()
        suspendedVideoTrack = null
        deferredVideoSelectionGeneration = null
        pendingStopClearQueue = false
        desiredPaused = true
        loadedGeneration = 0L
        defaultUserAgent = null
        pendingPositionRestoreGeneration = 0L
        pendingPositionRestoreOverride = null
        initialPositionGeneration = 0L
        clearSeekAudioGuardLocked(restoreMute = false)
        clearPlaybackTransitionAudioGuardLocked(restoreMute = false)
        mutedForTeardown = false
        resetAmbientShaderTrackingLocked()
        updateState { it.copy(phase = PlaybackPhase.INITIALIZING, error = null) }
        try {
          MPVLib.create(context.applicationContext)
          MPVLib.setOptionString("config", "yes")
          MPVLib.setOptionString("config-dir", configDir)
          MPVLib.setOptionString("gpu-shader-cache-dir", cacheDir)
          MPVLib.setOptionString("icc-cache-dir", cacheDir)
          // Keep app defaults before initialization. libmpv then parses the native mpv.conf once
          // during init, preserving its profiles, includes and quoting without runtime replay.
          initOptions()
          MPVLib.init()
          // Runtime properties do not exist between MPVLib.create() and MPVLib.init(). Keep option
          // writes available in that window, but permit property reads only from this point on.
          nativeCoreReady = true
          // Preserve the effective default after mpv.conf has been parsed. Per-media request
          // headers may temporarily override it, but must not leak into the next item.
          defaultUserAgent = MPVLib.getPropertyString("user-agent")
          postInitOptions()
          MPVLib.setOptionString("force-window", "no")
          MPVLib.setOptionString("idle", "yes")
          MPVLib.addObserver(this)
          reobserveTrackedProperties()
          observeProperties()
          initialized = true
          activeCoreConfigurationKey = coreConfigurationKey
          updateState { it.copy(phase = PlaybackPhase.IDLE, paused = true, error = null) }
          true
        } catch (error: Throwable) {
          runCatching { MPVLib.removeObserver(this) }
          runCatching { MPVLib.destroy() }
          initialized = false
          nativeCoreReady = false
          activeCoreConfigurationKey = null
          suspendedVideoTrack = null
          deferredVideoSelectionGeneration = null
          pendingStopClearQueue = false
          desiredPaused = true
          loadedGeneration = 0L
          defaultUserAgent = null
          pendingPositionRestoreGeneration = 0L
          pendingPositionRestoreOverride = null
          initialPositionGeneration = 0L
          clearSeekAudioGuardLocked(restoreMute = false)
          clearPlaybackTransitionAudioGuardLocked(restoreMute = false)
          mutedForTeardown = false
          resetAmbientShaderTrackingLocked()
          updateState {
            it.copy(
              phase = PlaybackPhase.ERROR,
              error = error.message ?: error.javaClass.simpleName,
            )
          }
          throw error
        }
      }
    }

  fun bindSurface(
    surface: Surface,
    width: Int? = null,
    height: Int? = null,
    owner: Any,
    ownerIsActive: () -> Boolean = { true },
  ): Boolean =
    withCore(default = false) {
      if (!ownerIsActive() || !surface.isValid) return@withCore false

      // Surface ownership is a renderer concern only. Full player, mini player, PiP and Activity
      // recreation all hand the same live media session between Android Surfaces. Never change
      // `vid` during that handoff or mpv can discard cached packets and refetch normal HTTP data.
      if (_state.value.surfaceAttached && attachedSurfaceOwner !== owner) {
        detachRendererSurfaceLocked()
      }
      MPVLib.attachSurface(surface)
      width?.takeIf { it > 0 }?.let { resolvedWidth ->
        height?.takeIf { it > 0 }?.let { resolvedHeight ->
          MPVLib.setPropertyString("android-surface-size", "${resolvedWidth}x$resolvedHeight")
        }
      }
      MPVLib.setOptionString("force-window", "yes")
      MPVLib.setPropertyString("vo", desiredVideoOutput)
      attachedSurfaceOwner = owner
      updateState { it.copy(surfaceAttached = true) }
      restoreSuspendedVideoTrackLocked()
      if (deferredVideoSelectionGeneration == _state.value.generation) {
        MPVLib.setPropertyString("vid", "auto")
        deferredVideoSelectionGeneration = null
      }
      true
    }

  fun resizeSurface(
    width: Int,
    height: Int,
    owner: Any,
  ): Boolean =
    withCore(default = false) {
      if (width <= 0 || height <= 0 || attachedSurfaceOwner !== owner || !_state.value.surfaceAttached) {
        return@withCore false
      }
      MPVLib.setPropertyString("android-surface-size", "${width}x$height")
      true
    }

  fun unbindSurface(owner: Any): Boolean =
    withCore(default = false) {
      if (attachedSurfaceOwner !== owner || !_state.value.surfaceAttached) return@withCore false
      if (_state.value.phase == PlaybackPhase.LOADING) {
        deferredVideoSelectionGeneration = _state.value.generation
        runCatching { MPVLib.setPropertyString("vid", "no") }
      } else {
        suspendVideoTrackForSurfaceLossLocked()
      }
      detachRendererSurfaceLocked()
      true
    }

  /**
   * Detaches only Android's renderer resources. Surface transitions are not media lifecycle events:
   * they must not change video-track selection or disturb the live demuxer/cache.
   */
  private fun detachRendererSurfaceLocked() {
    runCatching { MPVLib.setPropertyString("vo", "null") }
    runCatching { MPVLib.setOptionString("force-window", "no") }
    runCatching { MPVLib.detachSurface() }
    attachedSurfaceOwner = null
    updateState { it.copy(surfaceAttached = false) }
  }

  fun setVideoOutput(videoOutput: String) {
    desiredVideoOutput = videoOutput
    withCore(Unit, allowInitializing = true) {
      MPVLib.setOptionString("vo", videoOutput)
    }
  }

  fun markBackground() {
    updateState { current ->
      if (current.phase == PlaybackPhase.READY) current.copy(phase = PlaybackPhase.BACKGROUND) else current
    }
  }

  fun markForeground() {
    withCore(Unit) {
      updateState { current ->
        if (current.phase == PlaybackPhase.BACKGROUND) current.copy(phase = PlaybackPhase.READY) else current
      }
      restoreSuspendedVideoTrackLocked()
    }
  }

  /** Stop playback while keeping the app-scoped core ready for a later screen attachment. */
  fun stop(clearQueue: Boolean = true) {
    withCore(Unit) {
      musicFailures.invalidate()
      musicNativeEntryId = null
      val previousPhase = _state.value.phase
      if (previousPhase == PlaybackPhase.STOPPING) {
        pendingStopClearQueue = pendingStopClearQueue || clearQueue
        return@withCore
      }

      AudiobookPlayback.capture()
      loadedPlaybackItem = null

      cancelMusicLocked()
      val nextGeneration = _state.value.generation + 1L
      suspendedVideoTrack = null
      deferredVideoSelectionGeneration = null
      desiredPaused = true
      loadedGeneration = 0L
      pendingPositionRestoreGeneration = 0L
      pendingPositionRestoreOverride = null
      initialPositionGeneration = 0L

      // Ambient shaders contain dimensions and scale baked for one video. Never leave them attached
      // to the process-wide core after playback ends, even if the Activity/ViewModel that created
      // them has already gone away.
      clearAmbientShadersLocked(resetDesired = true)

      // Stop/quit must silence the native audio output before its decoder/output queues are torn
      // down. Restoring a seek guard's mute state before stop previously let a short buffered tail
      // escape after the Activity had already disappeared.
      beginPlaybackTransitionAudioGuardLocked(canRestore = false)
      clearSeekAudioGuardLocked(restoreMute = false)
      runCatching { MPVLib.setPropertyBoolean("pause", true) }
      pendingStopClearQueue = clearQueue
      updateState {
        it.copy(
          phase = PlaybackPhase.STOPPING,
          generation = nextGeneration,
          activeGeneration = nextGeneration,
          paused = true,
          error = null,
        )
      }
      propBoolean.emit("pause", true)
      clearTimelinePropertiesLocked()

      if (previousPhase !in setOf(PlaybackPhase.LOADING, PlaybackPhase.READY, PlaybackPhase.BACKGROUND)) {
        finalizeStopLocked()
      } else {
        runCatching { MPVLib.command("stop") }
          .onFailure { error ->
            Log.e(TAG, "Failed to stop libmpv playback", error)
            finalizeStopLocked()
          }
      }
    }
  }

  suspend fun awaitStopCompletion(timeoutMillis: Long = 3_000L): Boolean {
    if (_state.value.phase != PlaybackPhase.STOPPING) return true
    return withTimeoutOrNull(timeoutMillis) {
      state.first { it.phase != PlaybackPhase.STOPPING }
    } != null
  }

  private fun finalizeStopLocked() {
    if (pendingStopClearQueue) _queue.value = PlaybackQueueState()
    pendingStopClearQueue = false
    releaseActiveNetworkStreamLocked()
    releaseAuxiliaryNetworkStreamsLocked()
    updateState {
      it.copy(
        phase = PlaybackPhase.IDLE,
        activeGeneration = 0L,
        paused = true,
        currentItem = _queue.value.currentItem,
        error = null,
      )
    }
    propBoolean.emit("pause", true)
    clearTimelinePropertiesLocked()
  }


  /**
    * Destroys a core that must not be reused, including process shutdown and an unrecoverable
    * initialization reset. Normal Activity launches reuse the process-wide core.
   */
  fun destroy() {
    nativeLock.withLock {
      if (!initialized) return
      destroyLocked()
    }
  }

  /**
   * Silence the audio output immediately without pausing/stopping playback or altering the
   * playback position.
   *
   * The deferred [onDestroy]/[cleanupMPV] teardown ([stop]) already mutes via the playback
   * transition audio guard, but it only runs after the Android Activity is actually destroyed —
   * leaving a window where the native audio buffer keeps playing after the user closes the player.
   * Calling this the instant the user initiates a close mutes the output synchronously so no
   * buffered tail escapes. It does not change `time-pos`, so the resume position captured in
   * `onDestroy` stays accurate. The guard armed here is never restored on this teardown path
   * ([stop] does not schedule a restore, and SHUTDOWN clears it with `restoreMute = false`),
   * so the output remains muted through destruction.
   */
  fun muteForTeardown() {
    withCore(Unit) {
      beginPlaybackTransitionAudioGuardLocked(canRestore = false)
      mutedForTeardown = true
    }
  }

  private fun destroyLocked() {
    musicFailures.invalidate()
    musicNativeEntryId = null
    cancelMusicLocked()
    updateState { it.copy(phase = PlaybackPhase.STOPPING) }
    desiredPaused = true
    loadedGeneration = 0L
    defaultUserAgent = null
    pendingPositionRestoreGeneration = 0L
    pendingPositionRestoreOverride = null
    initialPositionGeneration = 0L
    suspendedVideoTrack = null
    deferredVideoSelectionGeneration = null
    pendingStopClearQueue = false
    clearSeekAudioGuardLocked(restoreMute = false)
    clearPlaybackTransitionAudioGuardLocked(restoreMute = false)
    runCatching { MPVLib.setPropertyBoolean("mute", true) }
    runCatching { MPVLib.setPropertyBoolean("pause", true) }
    runCatching { MPVLib.setPropertyString("vo", "null") }
    runCatching { MPVLib.detachSurface() }
    attachedSurfaceOwner = null
    runCatching { MPVLib.removeObserver(this) }
    runCatching { MPVLib.destroy() }
      .onFailure { error -> Log.e(TAG, "Failed to destroy libmpv", error) }
    releaseActiveNetworkStreamLocked()
    releaseAuxiliaryNetworkStreamsLocked()
    observers.clear()
    observedProperties.clear()
    resetAmbientShaderTrackingLocked()
    initialized = false
    nativeCoreReady = false
    activeCoreConfigurationKey = null
    clearTimelinePropertiesLocked()
    updateState { PlaybackSessionState(phase = PlaybackPhase.UNINITIALIZED) }
  }

  fun replaceQueue(
    items: List<PlaybackItem>,
    currentIndex: Int,
    isExplicitQueue: Boolean = false,
    isM3u: Boolean = false,
  ) {
    nativeLock.withLock {
      if (items.isNotEmpty() && _state.value.phase == PlaybackPhase.STOPPING) {
        // A newly accepted launch supersedes the old Activity's pending clear-queue request.
        pendingStopClearQueue = false
      }
      _queue.value = PlaybackQueueReducer.replace(_queue.value, items, currentIndex, isExplicitQueue, isM3u)
      updateState { it.copy(currentItem = _queue.value.currentItem) }
    }
  }

  fun clearQueue() {
    replaceQueue(emptyList(), -1)
  }

  internal fun updateQueueArtwork(artworkById: Map<String, String>) {
    if (artworkById.isEmpty()) return
    nativeLock.withLock {
      _queue.value = PlaybackQueueReducer.updateArtwork(_queue.value, artworkById)
    }
  }

  fun moveQueueItem(
    from: Int,
    to: Int,
  ): Boolean =
    nativeLock.withLock {
      val next = PlaybackQueueReducer.move(_queue.value, from, to) ?: return@withLock false
      _queue.value = next
      updateState { it.copy(currentItem = next.currentItem) }
      true
    }

  fun insertQueueItemsNext(items: List<PlaybackItem>): Boolean =
    nativeLock.withLock {
      val next = PlaybackQueueReducer.insertNext(_queue.value, items) ?: return@withLock false
      _queue.value = next
      updateState { it.copy(currentItem = next.currentItem) }
      true
    }

  fun appendQueueItems(items: List<PlaybackItem>): Boolean =
    nativeLock.withLock {
      val next = PlaybackQueueReducer.append(_queue.value, items) ?: return@withLock false
      _queue.value = next
      updateState { it.copy(currentItem = next.currentItem) }
      true
    }

  fun selectQueueItem(index: Int): PlaybackItem? =
    nativeLock.withLock {
      val next = PlaybackQueueReducer.select(_queue.value, index) ?: return@withLock null
      _queue.value = next
      updateState { it.copy(currentItem = next.currentItem) }
      next.currentItem
    }

  fun setRepeatMode(repeatMode: RepeatMode) {
    nativeLock.withLock {
      _queue.value = PlaybackQueueReducer.setRepeatMode(
        _queue.value,
        if (_queue.value.currentItem?.audiobook != null) RepeatMode.OFF else repeatMode,
      )
    }
  }

  fun setShuffleEnabled(enabled: Boolean) {
    nativeLock.withLock {
      _queue.value = PlaybackQueueReducer.setShuffleEnabled(
        _queue.value,
        enabled && _queue.value.currentItem?.audiobook == null,
      )
    }
  }

  fun hasNext(): Boolean = nativeLock.withLock { PlaybackQueueReducer.hasNext(_queue.value) }

  fun hasPrevious(): Boolean = nativeLock.withLock { PlaybackQueueReducer.hasPrevious(_queue.value) }

  fun selectNext(): PlaybackItem? =
    nativeLock.withLock {
      val next = PlaybackQueueReducer.next(_queue.value) ?: return@withLock null
      _queue.value = next
      updateState { it.copy(currentItem = next.currentItem) }
      next.currentItem
    }

  fun selectPrevious(): PlaybackItem? =
    nativeLock.withLock {
      val next = PlaybackQueueReducer.previous(_queue.value) ?: return@withLock null
      _queue.value = next
      updateState { it.copy(currentItem = next.currentItem) }
      next.currentItem
    }

  internal fun seekAudiobookTrack(
    bookId: Long,
    trackId: Long,
    positionMs: Long,
    expectedGeneration: Long,
    resumePlayback: Boolean = false,
  ): Boolean =
    nativeLock.withLock {
      val current = _state.value
      if (current.generation != expectedGeneration || current.currentItem?.audiobook?.bookId != bookId ||
        current.phase !in setOf(PlaybackPhase.READY, PlaybackPhase.BACKGROUND)
      ) return@withLock false
      val index = _queue.value.items.indexOfFirst { it.audiobook == AudiobookPlaybackInfo(bookId, trackId) }
      if (index < 0) return@withLock false
      val paused = !resumePlayback && (MPVLib.getPropertyBoolean("pause") ?: current.paused)
      val item = selectQueueItem(index) ?: return@withLock false
      if (load(item, initialPositionSeconds = positionMs.coerceAtLeast(0) / 1000.0) < 0) return@withLock false
      setPropertyBoolean("pause", paused)
      true
    }

  fun playQueueItem(index: Int): PlaybackItem? =
    nativeLock.withLock {
      // Unresolved torrent episodes need the player screen's streaming engine; loading the raw
      // magnet/torrent source into mpv would fail and desync the queue.
      if (_queue.value.items.getOrNull(index)?.requiresTorrentResolution() == true) return@withLock null
      val item = selectQueueItem(index) ?: return@withLock null
      loadSelectedItem(item)
      item
    }

  fun playNext(): PlaybackItem? =
    nativeLock.withLock {
      if (PlaybackQueueReducer.peekNext(_queue.value)?.requiresTorrentResolution() == true) return@withLock null
      val item = selectNext() ?: return@withLock null
      loadSelectedItem(item)
      item
    }

  fun playPrevious(): PlaybackItem? =
    nativeLock.withLock {
      if (PlaybackQueueReducer.peekPrevious(_queue.value)?.requiresTorrentResolution() == true) return@withLock null
      val item = selectPrevious() ?: return@withLock null
      loadSelectedItem(item)
      item
    }

  fun load(
    item: PlaybackItem,
    restoreSavedPosition: Boolean = false,
    positionRestoreOverride: PlaybackPositionRestoreOverride? = null,
    initialPositionSeconds: Double? = null,
    flattenEditions: Boolean = false,
    initiallyPaused: Boolean = false,
    musicTrace: MusicPlaybackTrace? = null,
    commit: ((() -> Long) -> Long)? = null,
    musicFailureHistory: Set<String> = emptySet(),
  ): Long {
    // Selecting an online ticket cancels the previous stream. Only the winning UI commit may do it.
    val resolved = if (item.originalUri.startsWith("lxmusic://")) ResolvedPlayable(item.originalUri)
      else resolvePlayableUri(item)
    return try {
      var previous: NetworkStreamRegistration? = null
      var previousAuxiliary = emptyList<NetworkStreamRegistration>()
      val performCommit = {
        nativeLock.withLock {
          val generation =
            load(
              playableUri = resolved.uri,
              item = item,
              restoreSavedPosition = restoreSavedPosition,
              positionRestoreOverride = positionRestoreOverride,
              initialPositionSeconds = initialPositionSeconds,
              flattenEditions = flattenEditions,
              initiallyPaused = initiallyPaused,
              musicFailureHistory = musicFailureHistory,
              musicRun = musicTrace?.let { MusicPlaybackRun(it) },
            )
          if (generation >= 0L) {
            previous = activeNetworkStream
            activeNetworkStream = resolved.registration
            previousAuxiliary = auxiliaryNetworkStreams.values.toList()
            auxiliaryNetworkStreams.clear()
          }
          generation
        }
      }
      val generation = commit?.invoke(performCommit) ?: performCommit()
      if (generation < 0L) {
        resolved.registration?.let(::releaseNetworkStream)
        generation
      } else {
        val previousRegistration = previous
        if (previousRegistration != null && previousRegistration != resolved.registration) {
          releaseNetworkStream(previousRegistration)
        }
        previousAuxiliary.forEach(::releaseNetworkStream)
        generation
      }
    } catch (error: Throwable) {
      resolved.registration?.let(::releaseNetworkStream)
      throw error
    }
  }

  private fun load(
    playableUri: String,
    item: PlaybackItem? = null,
    restoreSavedPosition: Boolean = false,
    positionRestoreOverride: PlaybackPositionRestoreOverride? = null,
    initialPositionSeconds: Double? = null,
    flattenEditions: Boolean = false,
    initiallyPaused: Boolean = false,
    musicFailureHistory: Set<String> = emptySet(),
    musicRun: MusicPlaybackRun? = null,
  ): Long =
    withCore(default = -1L) {
      if (_state.value.phase == PlaybackPhase.STOPPING) return@withCore -1L
      AudiobookPlayback.capture()
      loadedPlaybackItem = null
      val resolvedItem = item ?: PlaybackItem.fromUri(playableUri)
      if (resolvedItem.audiobook != null) AudiobookPlayback.ensureStarted()
      if (resolvedItem.audiobook == null && speedBeforeAudiobook != null) {
        if (!MpvConfigOverridePolicy.isOwnedByMpvConf("speed")) {
          MPVLib.setPropertyDouble("speed", speedBeforeAudiobook!!.toDouble())
        }
        speedBeforeAudiobook = null
      }
      val videoSelection = resolvedItem.videoSelection(_state.value.surfaceAttached)
      // A preceding surface detach may have left the outgoing file at vid=no. Select video in the
      // load command only when Android has already attached a valid render Surface; otherwise
      // bindSurface() enables it after the native window exists.
      val selectVideoForNewFile = videoSelection == PlaybackVideoSelection.IMMEDIATE

      // An OUTPUT Ambient shader bakes the previous video's aspect ratio into its GLSL. Because the
      // libmpv core outlives PlayerActivity, a late/cancelled Ambient job can otherwise poison the
      // next file even when the UI preference is OFF. Start every replacement load from a clean,
      // identity-scaled shader state; an enabled Ambient mode will re-append after FILE_LOADED.
      clearAmbientShadersLocked(resetDesired = true)

      // A saved video-track id belongs to the outgoing file only. Never carry it into a new load.
      suspendedVideoTrack = null
      desiredPaused = positionRestoreOverride?.paused ?: initiallyPaused
      clearSeekAudioGuardLocked(restoreMute = true)
      // Activity teardown mutes the process-wide MPV core synchronously. The core is intentionally
      // reused by the next Activity, so do not let that terminal mute become the previous value of
      // the next transition guard; otherwise Native -> MPV handoff and the music player stay silent.
      if (mutedForTeardown) {
        clearPlaybackTransitionAudioGuardLocked(restoreMute = false)
        runCatching { MPVLib.setPropertyBoolean("mute", false) }
        mutedForTeardown = false
      }

      // Keep replacement/startup audio muted until mpv has restarted cleanly. FILE_LOADED can be
      // followed by saved-position and audio-track restoration; without this guard tiny fragments
      // from the pre-restore timeline can reach AudioTrack and sound like a glitch/warble.
      beginPlaybackTransitionAudioGuardLocked(canRestore = true)

      val generation = _state.value.generation + 1L
      val isOnline = resolvedItem.originalUri.startsWith("lxmusic://")
      // Online failures belong to the ticket bridge. This is only the local playlist guard.
      musicNativeEntryId = null
      if (!isOnline && resolvedItem.isMprMusic()) musicFailures.begin(generation, musicFailureHistory)
      else musicFailures.invalidate()
      val target = if (isOnline) {
        startMusicLocked(resolvedItem, generation, musicRun, initialPositionSeconds)
      } else {
        cancelMusicLocked()
        playableUri
      }
      val initialPosition = initialPositionSeconds?.takeIf { it.isFinite() && it > 0.0 }
      pendingPositionRestoreGeneration =
        generation.takeIf {
          positionRestoreOverride != null || (restoreSavedPosition && !resolvedItem.isDefinitelyAudioOnly())
        } ?: 0L
      pendingPositionRestoreOverride = positionRestoreOverride?.let { generation to it }
      initialPositionGeneration = generation.takeIf { initialPosition != null } ?: 0L
      val holdForPositionRestore = pendingPositionRestoreGeneration == generation
      deferredVideoSelectionGeneration = generation.takeIf { videoSelection == PlaybackVideoSelection.DEFERRED }
      updateState {
        it.copy(
          phase = PlaybackPhase.LOADING,
          generation = generation,
          paused = holdForPositionRestore || desiredPaused,
          currentItem = resolvedItem,
          error = null,
        )
      }
      clearTimelinePropertiesLocked()
      val userAgent = PlaybackHttpHeaders.userAgent(resolvedItem.headers)
      val headerFields = PlaybackHttpHeaders.toMpvHeaderFields(resolvedItem.headers)
      // URL-specific headers are request metadata, not a global mpv preference. Always apply the
      // media UA, then restore the post-mpv.conf default for a headerless item.
      MPVLib.setPropertyString("user-agent", userAgent ?: defaultUserAgent.orEmpty())
      MPVLib.setPropertyString("http-header-fields", headerFields)
      MPVLib.setPropertyString("force-media-title", "")

      // Disable the outgoing track only once this replacement request owns the native lock. Doing
      // it during asynchronous URI preparation can blank playback even when that work is cancelled.
      MPVLib.setPropertyString("vid", "no")

      val loadOptions =
        buildList {
          add("pause=yes")
          add(if (selectVideoForNewFile) "vid=auto" else "vid=no")
          if (resolvedItem.isDefinitelyAudioOnly()) add("aid=auto")
          initialPosition?.let { add("start=$it") }
          if (flattenEditions && !MpvConfigOverridePolicy.isOwnedByMpvConf("flatten-editions")) {
            add("flatten-editions=yes")
          }
        }.joinToString(",")
      try {
        MPVLib.command("loadfile", target, "replace", "-1", loadOptions)
        music?.submitted()
      } catch (e: Exception) {
        music?.ticket?.trace?.let { trace ->
          trace.error(MusicPlaybackStage.MPV_START, e, MusicLayer.PLAYER, MusicFailureKind.PLAYER)
          trace.publish(MusicResult.FAILED)
          cancelMusicLocked()
        }
        throw e
      }
      if (!isOnline && resolvedItem.isMprMusic()) {
        musicFailureHandler.postDelayed({
          reportLoadTimeout(generation, "Music load timed out")
        }, musicFailureTimeoutMillis(resolvedItem))
      }
      propBoolean.emit("pause", holdForPositionRestore || desiredPaused)
      generation
    }

  /** Cancel deferred failure recovery immediately when a new library selection starts preparing. */
  internal fun beginMusicSelection() {
    OnlineMusic.cancelPlayback()
    nativeLock.withLock {
      musicFailures.invalidate()
      music?.dispose()
      // Keep the disposed bridge until replacement so late EOF cannot advance the old queue.
    }
  }

  internal fun cancelMusicFailureRecovery() {
    nativeLock.withLock { musicFailures.invalidate() }
  }

  /** The library supplies the same queue ordering it used to preflight the initial candidate. */
  internal fun loadMusicQueue(
    queue: PlaybackQueueState,
    failed: Set<String>,
    initialPositionSeconds: Double,
    initiallyPaused: Boolean,
    musicTrace: MusicPlaybackTrace? = null,
  ): Long = nativeLock.withLock {
    val item = queue.currentItem ?: return@withLock -1L
    if (_state.value.phase == PlaybackPhase.STOPPING) return@withLock -1L
    _queue.value = queue
    loadSelectedItem(item, failed, initialPositionSeconds, initiallyPaused, musicTrace)
  }

  private fun loadSelectedItem(
    item: PlaybackItem,
    failed: Set<String> = emptySet(),
    initialPositionSeconds: Double? = null,
    initiallyPaused: Boolean = false,
    musicTrace: MusicPlaybackTrace? = null,
  ): Long {
    if (!item.isMprMusic()) return load(item, initialPositionSeconds = initialPositionSeconds, initiallyPaused = initiallyPaused)
    return try {
      load(item, initialPositionSeconds = initialPositionSeconds, initiallyPaused = initiallyPaused,
        musicTrace = musicTrace, musicFailureHistory = failed)
    } catch (error: java.util.concurrent.CancellationException) {
      throw error
    } catch (error: Exception) {
      // URI preparation or the synchronous native load command can fail before START_FILE.
      val generation = _state.value.generation + 1L
      musicNativeEntryId = null
      musicFailures.begin(generation, failed)
      desiredPaused = initiallyPaused
      updateState {
        it.copy(generation = generation, activeGeneration = 0L, currentItem = item, phase = PlaybackPhase.LOADING)
      }
      claimMusicFailureLocked(_state.value, "LOAD_${error.javaClass.simpleName}")
      runCatching { MPVLib.command("stop") }
      generation
    }
  }

  private fun nativePlaylistEntryId(data: MPVNode): Long? =
    (data["playlist_entry_id"] ?: data["playlist-entry-id"])?.asInt()?.toLong()

  private fun claimMusicFailureLocked(
    current: PlaybackSessionState,
    reason: String,
    code: Long? = null,
  ): Boolean {
    val item = current.currentItem ?: return false
    if (_queue.value.currentItem?.stableId != item.stableId ||
      !musicFailures.claim(current.generation, item.stableId)
    ) return false

    Log.w(TAG, "music_failure track=${musicFailureTrackKey(item.stableId)} generation=${current.generation} " +
      "queueIndex=${_queue.value.currentIndex} reason=$reason code=${code ?: "unknown"}")
    updateState { it.copy(phase = PlaybackPhase.ERROR, activeGeneration = 0L, paused = true, error = null) }
    propBoolean.emit("pause", true)
    clearTimelinePropertiesLocked()

    // Do not load from inside libmpv's observer. Recheck selection and generation on the main
    // thread after the native event has returned, so a user stop or replacement wins the race.
    musicFailureHandler.post {
      nativeLock.withLock {
        val latest = _state.value
        if (latest.generation != current.generation || latest.phase != PlaybackPhase.ERROR ||
          !musicFailures.isClaimed(current.generation) ||
          _queue.value.currentItem?.stableId != item.stableId
        ) return@withLock
        val previousFailures = musicFailures.history()
        val next = nextUntriedMusicQueue(_queue.value, previousFailures)
        if (next == null) {
          stop(clearQueue = false)
        } else {
          _queue.value = next
          val candidate = next.currentItem ?: return@withLock
          loadSelectedItem(candidate, previousFailures, initiallyPaused = desiredPaused)
        }
      }
    }
    return true
  }

  private fun cancelMusicLocked() {
    music?.dispose()
    music = null
    OnlineMusic.cancelPlayback()
  }

  private fun startMusicLocked(
    item: PlaybackItem, generation: Long, request: MusicPlaybackRun?, initialPosition: Double?,
  ): String {
    val context = requireNotNull(applicationContext)
    val repo = OnlineMusic.get(context)
    val run = request ?: MusicPlaybackRun(MusicPlaybackTrace(repo.diagnostics))
    if (request == null) run.trace.intent(MusicTrigger.QUEUE, generation)
    initialPosition?.takeIf { it.isFinite() && it > 0 }?.let { run.lastPosition = it }
    val queue = _queue.value
    run.trace.bind(generation, queue.currentIndex, queue.items.size,
      "repeat=${queue.repeatMode} shuffle=${queue.shuffleEnabled}", recovery = run.retry > 0)
    music?.dispose()
    music = null
    return try {
      val uri = MusicGateway.get(context).startPlayback(item.originalUri, run)
      music = MusicPlayerBridge(
        generation, uri, requireNotNull(repo.playbackRequests.current(run)), repo, nativeLock,
        desiredPaused = { desiredPaused }, failed = ::recoverMusicLocked,
      )
      uri
    } catch (e: Exception) {
      run.trace.error(MusicPlaybackStage.PROXY, e, MusicLayer.PROXY, MusicFailureKind.PROXY)
      run.trace.publish(MusicResult.FAILED)
      cancelMusicLocked()
      throw e
    }
  }

  /** Restart the current online item, never a historical diagnostic's potentially stale URI. */
  internal fun probeMusic(provider: app.infinity.mpvz.music.MusicProvider): String = nativeLock.withLock {
    val context = applicationContext ?: return@withLock "播放器还未初始化"
    val item = _state.value.currentItem?.takeIf { it.originalUri.startsWith("lxmusic://") }
      ?: return@withLock "请先点播一首在线歌曲"
    val repo = OnlineMusic.get(context)
    val enabled = repo.options.value.playbackFamilies
    val available = when (provider) {
      app.infinity.mpvz.music.MusicProvider.ACCOUNT -> enabled.official
      app.infinity.mpvz.music.MusicProvider.SCRIPT -> enabled.scripts
      app.infinity.mpvz.music.MusicProvider.BILIBILI -> enabled.bili
      app.infinity.mpvz.music.MusicProvider.CACHE -> false
    }
    if (!available) return@withLock "请先在音源管理中开启该音源"
    val run = MusicPlaybackRun(MusicPlaybackTrace(repo.diagnostics), probe = provider)
    if (load(item.originalUri, item, musicRun = run) < 0) "无法启动试播" else "正在独立试播当前歌曲"
  }

  internal fun selectVersion(ticket: MusicPlaybackRequests.Ticket, version: app.infinity.mpvz.music.OnlineSong?): Boolean =
    nativeLock.withLock {
      val item = _state.value.currentItem ?: return@withLock false
      if (music?.ticket !== ticket || item.originalUri != ticket.identity) return@withLock false
      val repo = OnlineMusic.get(applicationContext ?: return@withLock false)
      if (version != null && (!repo.options.value.playbackFamilies.bili || version.platform != "bili")) return@withLock false
      val run = MusicPlaybackRun(MusicPlaybackTrace(repo.diagnostics), ticket.run.skipped,
        probe = version?.let { app.infinity.mpvz.music.MusicProvider.BILIBILI }, audition = version)
      run.skipLocal = true
      load(item.originalUri, item, musicRun = run) >= 0
    }

  internal fun answerMusicVersion(question: app.infinity.mpvz.music.MusicQuestion, correct: Boolean) {
    nativeLock.withLock {
      val bridge = music ?: return
      val item = _state.value.currentItem ?: return
      val ticket = bridge.ticket
      if (ticket.id != question.ticket || bridge.generation != _state.value.generation ||
          item.originalUri != ticket.identity) return
      val repo = OnlineMusic.get(applicationContext ?: return)
      if (!repo.answerMusic(ticket, question, correct)) return
      app.infinity.mpvz.music.MusicFeedback.clear(ticket.id)
      if (!correct) {
        val next = MusicPlaybackRun(MusicPlaybackTrace(repo.diagnostics), ticket.run.skipped)
        next.skipLocal = true
        load(item.originalUri, item, initiallyPaused = desiredPaused, musicRun = next)
      }
    }
  }

  private fun recoverMusicLocked(owner: MusicPlayerBridge, kind: MusicFailureKind) {
    val state = _state.value
    val item = state.currentItem ?: return
    if (!initialized || owner !== music || owner.generation != state.generation || state.phase == PlaybackPhase.STOPPING) return
    recoverMusicItemLocked(item, owner.ticket, kind)
  }

  private fun recoverMusicItemLocked(item: PlaybackItem, ticket: MusicPlaybackRequests.Ticket, kind: MusicFailureKind) {
    val run = ticket.run
    val trace = run.trace
    val queue = _queue.value
    val repo = OnlineMusic.get(requireNotNull(applicationContext))
    if (repo.playbackRequests.current(run) !== ticket) return
    try {
      if (MusicRecoveryPolicy.beginRetry(ticket, kind, System.nanoTime() / 1_000_000)) {
        if (load(item.originalUri, item, initialPositionSeconds = run.lastPosition,
            initiallyPaused = desiredPaused, musicRun = run) >= 0) return
      }
      if (run.retry > 0) trace.record(MusicPlaybackStage.RECOVERY, MusicPlaybackOutcome.ERROR, detail = "reason=$kind")
      val next = PlaybackQueueReducer.next(queue)
      val candidate = next?.currentItem
      val autoplay = queue.repeatMode == RepeatMode.ALL || runCatching {
        val preferences = org.koin.core.context.GlobalContext.get().get<PlayerPreferences>()
        if (item.declaredMediaKind() == DeclaredPlaybackMediaKind.VIDEO) preferences.autoplayNextVideo.get()
        else preferences.autoplayNextAudio.get()
      }.getOrDefault(false)
      if (autoplay && ticket.unavailableReason == null && run.probe == null && queue.currentItem?.originalUri == ticket.identity && kind != MusicFailureKind.AUDIO_OUTPUT &&
        candidate != null && MusicRecoveryPolicy.skip(ticket.identity, candidate.originalUri, run.skipped,
          desiredPaused, queue.repeatMode == RepeatMode.ONE)) {
        val nextRun = MusicPlaybackRun(MusicPlaybackTrace(repo.diagnostics), run.skipped + ticket.identity)
        nextRun.trace.intent(MusicTrigger.FAILURE_SKIP, ticket.id, trace)
        trace.record(MusicPlaybackStage.SKIP, MusicPlaybackOutcome.SKIPPED,
          detail = "reason=$kind next=${next.currentIndex}", relatedTraceId = nextRun.trace.id)
        trace.publish(MusicResult.SKIPPED)
        _queue.value = next
        if (load(candidate.originalUri, candidate, musicRun = nextRun) >= 0) return
      }
    } catch (e: Exception) {
      trace.error(MusicPlaybackStage.RECOVERY, e, MusicLayer.PLAYER, MusicFailureKind.PLAYER)
    }
    trace.record(MusicPlaybackStage.END, MusicPlaybackOutcome.ERROR, detail = "reason=$kind")
    trace.publish(MusicResult.FAILED)
    cancelMusicLocked()
    desiredPaused = true
    runCatching { MPVLib.setPropertyBoolean("pause", true) }
    val message = ticket.unavailableReason ?: when (kind) {
      MusicFailureKind.AUDIO_OUTPUT -> "播放失败，请检查音频输出设备"
      MusicFailureKind.TIMEOUT, MusicFailureKind.BUFFER_TIMEOUT -> "播放失败，音源连接或缓冲超时"
      else -> "播放失败，请查看音源诊断（${trace.id.take(8)}）"
    }
    repo.status.value = message
    updateState { it.copy(phase = PlaybackPhase.ERROR, activeGeneration = 0L, paused = true, error = message) }
    propBoolean.emit("pause", true)
    clearTimelinePropertiesLocked()
  }

  /** Publishes a terminal UI state when a load never produces a native completion event. */
  fun reportLoadTimeout(
    expectedGeneration: Long,
    message: String,
  ): Boolean =
    nativeLock.withLock {
      val current = _state.value
      if (!initialized || current.generation != expectedGeneration ||
        current.phase !in setOf(PlaybackPhase.LOADING, PlaybackPhase.ERROR)
      ) {
        return@withLock false
      }
      if (music != null) return@withLock false // The current online ticket has its own watchdog.
      if (current.currentItem?.isMprMusic() == true) {
        if (current.phase != PlaybackPhase.LOADING) return@withLock false
        if (!claimMusicFailureLocked(current, "TIMEOUT")) return@withLock false
        // A timed-out native request may still be opening. Cancel it before loading the next song.
        runCatching { MPVLib.command("stop") }
        return@withLock true
      }
      desiredPaused = true
      updateState { it.copy(phase = PlaybackPhase.ERROR, paused = true, error = message) }
      propBoolean.emit("pause", true)
      clearTimelinePropertiesLocked()
      true
    }

  fun isCurrentGeneration(generation: Long): Boolean = generation > 0L && _state.value.generation == generation

  internal fun isAtEndOfLoadedItem(expectedGeneration: Long): Boolean = withCore(false) {
    val current = _state.value
    current.generation == expectedGeneration && loadedGeneration == expectedGeneration &&
      current.phase in setOf(PlaybackPhase.READY, PlaybackPhase.BACKGROUND) &&
      MPVLib.getPropertyBoolean("eof-reached") == true &&
      PlaybackCompletionPolicy.acceptsEofPosition(
        durationSeconds = MPVLib.getPropertyDouble("duration"),
        positionSeconds = MPVLib.getPropertyDouble("time-pos"),
      )
  }

  internal fun audiobookProgress(reachedEnd: Boolean = false): AudiobookProgress? = withCore(null) {
    val book = loadedPlaybackItem?.audiobook ?: return@withCore null
    val current = _state.value
    if (loadedGeneration != current.generation || current.phase == PlaybackPhase.STOPPING) return@withCore null
    if (!reachedEnd && current.phase !in setOf(PlaybackPhase.READY, PlaybackPhase.BACKGROUND)) return@withCore null
    if (reachedEnd) loadedAudiobookEnded = true
    val position = if (reachedEnd) loadedAudiobookDurationMs else {
      val seconds = MPVLib.getPropertyDouble("time-pos")?.takeIf { it.isFinite() } ?: return@withCore null
      (seconds * 1000).toLong().coerceAtLeast(0)
    }
    AudiobookProgress(
      book,
      position,
      loadedAudiobookEnded || MPVLib.getPropertyBoolean("eof-reached") == true,
      android.os.SystemClock.elapsedRealtimeNanos(),
    )
  }

  internal fun applyAudiobookSpeed(generation: Long, speed: Float) = withCore(Unit) {
    if (_state.value.generation != generation || _state.value.currentItem?.audiobook == null ||
      MpvConfigOverridePolicy.isOwnedByMpvConf("speed")
    ) return@withCore
    if (speedBeforeAudiobook == null) speedBeforeAudiobook = MPVLib.getPropertyDouble("speed")?.toFloat() ?: 1f
    MPVLib.setPropertyDouble("speed", speed.coerceIn(0.1f, 4f).toDouble())
  }

  fun isPositionRestorePending(generation: Long): Boolean =
    nativeLock.withLock {
      generation > 0L && pendingPositionRestoreGeneration == generation
    }

  fun positionRestoreOverride(generation: Long): PlaybackPositionRestoreOverride? =
    nativeLock.withLock {
      pendingPositionRestoreOverride?.takeIf { it.first == generation }?.second
    }

  fun wasInitialPositionApplied(generation: Long): Boolean =
    nativeLock.withLock {
      generation > 0L && initialPositionGeneration == generation
    }

  fun completePositionRestore(generation: Long) {
    nativeLock.withLock {
      if (pendingPositionRestoreGeneration != generation) return@withLock
      pendingPositionRestoreGeneration = 0L
      if (pendingPositionRestoreOverride?.first == generation) pendingPositionRestoreOverride = null
      if (initialPositionGeneration == generation) initialPositionGeneration = 0L
      val current = _state.value
      if (current.generation != generation || loadedGeneration != generation || current.phase != PlaybackPhase.LOADING) {
        return@withLock
      }

      MPVLib.setPropertyBoolean("pause", desiredPaused)
      updateState {
        it.copy(
          phase = if (it.phase == PlaybackPhase.BACKGROUND) PlaybackPhase.BACKGROUND else PlaybackPhase.READY,
          paused = desiredPaused,
          error = null,
        )
      }
      publishTimelinePropertiesLocked()
      propBoolean.emit("pause", desiredPaused)
    }
  }

  fun addObserver(observer: MPVLib.EventObserver) {
    observers += observer
  }

  fun removeObserver(observer: MPVLib.EventObserver) {
    observers -= observer
  }

  fun command(vararg command: String) {
    if (MpvConfigOverridePolicy.shouldSuppress(command)) return
    withCore(Unit) {
      if (command.firstOrNull() == "seek") {
        loadedAudiobookEnded = false
        beginSeekAudioGuardLocked()
      }
      if (handleAmbientShaderCommandLocked(command)) return@withCore
      MPVLib.command(*command)
    }
  }

  /** Executes a media-specific command only while its load generation is still current. */
  fun commandForGeneration(
    expectedGeneration: Long,
    vararg command: String,
  ): Boolean =
    nativeLock.withLock {
      if (!initialized || _state.value.generation != expectedGeneration) return@withLock false
      if (MpvConfigOverridePolicy.shouldSuppress(command)) return@withLock true
      if (command.firstOrNull() == "seek") beginSeekAudioGuardLocked()
      if (!handleAmbientShaderCommandLocked(command)) MPVLib.command(*command)
      true
    }

  fun commandNode(vararg command: String): MPVNode? = withCore(null) { MPVLib.commandNode(*command) }

  fun observeProperty(
    property: String,
    format: Int,
  ) {
    withCore(Unit, allowInitializing = true) {
      if (observedProperties.add(property to format)) MPVLib.observeProperty(property, format)
    }
  }

  fun setOptionString(
    name: String,
    value: String,
  ): Int {
    if (MpvConfigOverridePolicy.isOwnedByMpvConf(name)) return 0
    return withCore(-1, allowInitializing = true) { MPVLib.setOptionString(name, value) }
  }

  /**
   * Applies an app-owned integration prerequisite even when a broad mpv.conf ownership group is
   * selected. Use this only for infrastructure required to connect a bundled component to libmpv,
   * never for a user-facing playback preference.
   */
  fun setIntegrationOptionString(
    name: String,
    value: String,
  ): Int = withCore(-1, allowInitializing = true) { MPVLib.setOptionString(name, value) }

  fun getPropertyInt(property: String): Int? = withReadyCore(null) { MPVLib.getPropertyInt(property) }

  fun setPropertyInt(
    property: String,
    value: Int,
  ) {
    if (MpvConfigOverridePolicy.isOwnedByMpvConf(property)) return
    withCore(Unit) {
      MPVLib.setPropertyInt(property, value)
      if (property == "vid" && value > 0) {
        suspendedVideoTrack = null
        deferredVideoSelectionGeneration = null
      }
    }
  }

  fun getPropertyDouble(property: String): Double? = withReadyCore(null) { MPVLib.getPropertyDouble(property) }

  fun setPropertyDouble(
    property: String,
    value: Double,
  ) {
    if (MpvConfigOverridePolicy.isOwnedByMpvConf(property)) return
    withCore(Unit) {
      when (property) {
        "video-scale-x" -> {
          desiredAmbientScaleX = value
          MPVLib.setPropertyDouble(property, value)
        }
        "video-scale-y" -> {
          desiredAmbientScaleY = value
          MPVLib.setPropertyDouble(property, value)
        }
        else -> MPVLib.setPropertyDouble(property, value)
      }
    }
  }

  fun getPropertyFloat(property: String): Float? = withReadyCore(null) { MPVLib.getPropertyFloat(property) }

  fun setPropertyFloat(
    property: String,
    value: Float,
  ) {
    if (MpvConfigOverridePolicy.isOwnedByMpvConf(property)) return
    withCore(Unit) { MPVLib.setPropertyFloat(property, value) }
  }

  fun getPropertyBoolean(property: String): Boolean? = withReadyCore(null) { MPVLib.getPropertyBoolean(property) }

  fun setPropertyBoolean(
    property: String,
    value: Boolean,
  ) {
    if (MpvConfigOverridePolicy.isOwnedByMpvConf(property)) return
    withCore(Unit) {
      if (property == "pause") {
        AudiobookPlayback.onPauseRequested(value)
        desiredPaused = value
        // Loading may include an asynchronous saved-position restore. Record user/service intent
        // now, then apply it once the load owner publishes READY.
        if (_state.value.phase != PlaybackPhase.LOADING) {
          MPVLib.setPropertyBoolean(property, value)
        }
        updateState { it.copy(paused = value) }
        propBoolean.emit(property, value)
      } else if (
        property == "mute" &&
        (playbackTransitionAudioGuardPreviousMute != null || seekAudioGuardPreviousMute != null)
      ) {
        if (!value) {
          // An explicit unmute from the active engine/handoff is authoritative. Keeping the
          // temporary transition guard armed here leaves AudioTrack receiving zero samples even
          // though MPV reports audio=playing and volume is 1.0.
          clearSeekAudioGuardLocked(restoreMute = false)
          clearPlaybackTransitionAudioGuardLocked(restoreMute = false)
          MPVLib.setPropertyBoolean("mute", false)
          return@withCore
        }
        // A user mute/unmute action while either audio guard is active should update the value that
        // will be restored, but must not open a guard and leak seek/transition audio immediately.
        if (playbackTransitionAudioGuardPreviousMute != null) {
          playbackTransitionAudioGuardPreviousMute = value
        }
        if (seekAudioGuardPreviousMute != null) {
          seekAudioGuardPreviousMute = value
        }
        MPVLib.setPropertyBoolean("mute", true)
      } else {
        MPVLib.setPropertyBoolean(property, value)
      }
    }
  }

  /** Atomically toggles pause so rapid UI/media-button taps cannot race separate reads and writes. */
  fun togglePause(): Boolean? =
    withCore(default = null) {
      val currentPaused =
        if (_state.value.phase == PlaybackPhase.LOADING) {
          desiredPaused
        } else {
          MPVLib.getPropertyBoolean("pause") ?: desiredPaused
      }
      val nextPaused = !currentPaused
      AudiobookPlayback.onPauseRequested(nextPaused)
      desiredPaused = nextPaused
      if (_state.value.phase != PlaybackPhase.LOADING) {
        MPVLib.setPropertyBoolean("pause", nextPaused)
      }
      updateState { it.copy(paused = nextPaused) }
      propBoolean.emit("pause", nextPaused)
      nextPaused
    }

  fun getPropertyString(property: String): String? = withReadyCore(null) { MPVLib.getPropertyString(property) }

  fun getPropertyNode(property: String): MPVNode? = withReadyCore(null) { MPVLib.getPropertyNode(property) }

  fun setPropertyString(
    property: String,
    value: String,
  ) {
    if (MpvConfigOverridePolicy.isOwnedByMpvConf(property)) return
    withCore(Unit) {
      if (property == "vid") {
        if (value == "no" && _state.value.phase in setOf(PlaybackPhase.READY, PlaybackPhase.BACKGROUND)) {
          val activeVid = MPVLib.getPropertyInt("vid") ?: -1
          if (activeVid > 0) {
            suspendedVideoTrack = SuspendedVideoTrack(activeVid, _state.value.generation)
          }
        } else if (value != "no") {
          suspendedVideoTrack = null
          deferredVideoSelectionGeneration = null
        }
      }

      // Some shader-stack managers replace the whole list instead of using change-list/remove.
      // If that replacement drops Ambient, restore the base video scale before the next frame.
      if (property == "glsl-shaders" && activeAmbientShaderPaths.isNotEmpty() && !value.contains(AMBIENT_SHADER_PREFIX)) {
        resetActiveAmbientScaleLocked()
        activeAmbientShaderPaths.clear()
      }
      MPVLib.setPropertyString(property, value)
    }
  }

  fun grabThumbnail(dimension: Int): Bitmap? = withCore(null) { MPVLib.grabThumbnail(dimension) }

  fun grabThumbnailFast(
    path: String,
    position: Double = 0.0,
    dimension: Int,
    useHwDec: Boolean = true,
  ): Bitmap? {
    // Fast thumbnails use their own native player. Holding nativeLock while they decode a
    // network/keyframe-heavy source blocks every command sent to the active player, including
    // seek, pause and surface updates. Only snapshot core availability under the lock.
    if (!nativeLock.withLock { initialized }) return null
    return MPVLib.grabThumbnailFast(path, position, dimension, useHwDec)
  }

  fun setThumbnailJavaVM(context: Context) {
    withCore(Unit) { MPVLib.setThumbnailJavaVM(context.applicationContext) }
  }

  /**
   * Registers a network sidecar (for example an external subtitle) under this media generation.
   * Sidecars are released automatically on the next load, stop, shutdown, or core destruction.
   */
  fun registerAuxiliaryNetworkStream(
    connectionId: Long,
    filePath: String,
    fileSize: Long = -1L,
    mimeType: String = "application/octet-stream",
    expectedGeneration: Long? = null,
  ): String? =
    nativeLock.withLock {
      if (!initialized || (expectedGeneration != null && _state.value.generation != expectedGeneration)) {
        return@withLock null
      }

      val proxy = NetworkStreamingProxy.getInstance()
      val streamId = "sidecar-${streamSequence.incrementAndGet()}"
      val uri =
        proxy.registerStream(
          streamId = streamId,
          connectionId = connectionId,
          filePath = filePath,
          fileSize = fileSize,
          mimeType = mimeType,
        )
      auxiliaryNetworkStreams[uri] = NetworkStreamRegistration(proxy = proxy, streamId = streamId)
      uri
    }

  fun unregisterAuxiliaryNetworkStream(uri: String) {
    val registration = nativeLock.withLock { auxiliaryNetworkStreams.remove(uri) }
    registration?.let(::releaseNetworkStream)
  }

  override fun eventProperty(property: String) {
    propBoolean.emit(property, null)
    propString.emit(property, null)
    propDouble.emit(property, null)
    propFloat.emit(property, null)
    propLong.emit(property, null)
    propInt.emit(property, null)
    propNode.emit(property, null)
    observerSnapshot().forEach { observer -> runCatching { observer.eventProperty(property) } }
  }

  override fun eventProperty(
    property: String,
    value: Long,
  ) {
    if (shouldSuppressTimelineUpdate(property)) {
      propLong.emit(property, null)
      propInt.emit(property, null)
      return
    }
    propLong.emit(property, value)
    propInt.emit(property, value.toInt())
    observerSnapshot().forEach { observer -> runCatching { observer.eventProperty(property, value) } }
  }

  override fun eventProperty(
    property: String,
    value: Boolean,
  ) {
    if (property == "eof-reached" && nativeLock.withLock { music?.eof(value) == false }) return
    val effectiveValue =
      if (property == "pause" && _state.value.phase == PlaybackPhase.LOADING) _state.value.paused else value
    if (property == "pause") updateState { it.copy(paused = effectiveValue) }
    propBoolean.emit(property, effectiveValue)
    observerSnapshot().forEach { observer -> runCatching { observer.eventProperty(property, effectiveValue) } }
  }

  override fun eventProperty(
    property: String,
    value: String,
  ) {
    propString.emit(property, value)
    observerSnapshot().forEach { observer -> runCatching { observer.eventProperty(property, value) } }
  }

  override fun eventProperty(
    property: String,
    value: Double,
  ) {
    if (shouldSuppressTimelineUpdate(property)) {
      propDouble.emit(property, null)
      propFloat.emit(property, null)
      return
    }
    if (property == "time-pos" && value >= 1.0) {
      nativeLock.withLock {
        val current = _state.value
        if (music == null && current.currentItem?.isMprMusic() == true && loadedGeneration == current.generation &&
          current.phase in setOf(PlaybackPhase.READY, PlaybackPhase.BACKGROUND)
        ) musicFailures.succeeded(current.generation)
      }
    }
    propDouble.emit(property, value)
    propFloat.emit(property, value.toFloat())
    observerSnapshot().forEach { observer -> runCatching { observer.eventProperty(property, value) } }
  }

  override fun eventProperty(
    property: String,
    value: MPVNode,
  ) {
    propNode.emit(property, value)
    observerSnapshot().forEach { observer -> runCatching { observer.eventProperty(property, value) } }
  }

  override fun event(
    eventId: Int,
    data: MPVNode,
  ) {
    val shouldForward =
      nativeLock.withLock {
        when (eventId) {
          MPVLib.MpvEvent.MPV_EVENT_START_FILE -> {
            if (music?.started(data) == false) return@withLock false
            // loadfile 'replace' commands can coalesce inside one mpv dispatch batch, in which case
            // mpv only ever starts the newest target and emits a single START_FILE for it. Any
            // per-load FIFO desyncs permanently on that skip, so the started file is always
            // attributed to the latest requested generation.
            if (_state.value.phase != PlaybackPhase.STOPPING) {
              if (music == null && _state.value.currentItem?.isMprMusic() == true) {
                if (_state.value.phase != PlaybackPhase.LOADING || musicFailures.isClaimed(_state.value.generation)) return@withLock false
                musicNativeEntryId = nativePlaylistEntryId(data)
              }
              updateState { it.copy(phase = PlaybackPhase.LOADING, activeGeneration = it.generation) }
            }
            true
          }
          MPVLib.MpvEvent.MPV_EVENT_FILE_LOADED -> {
            val current = _state.value
            if (current.phase == PlaybackPhase.STOPPING) {
              runCatching { MPVLib.command("stop") }
              return@withLock true
            }
            if (music == null && current.currentItem?.isMprMusic() == true) {
              if (current.activeGeneration != current.generation ||
                current.phase != PlaybackPhase.LOADING || musicFailures.isClaimed(current.generation)
              ) return@withLock false
            }
            if (music?.loaded() == false) return@withLock false
            loadedGeneration = current.generation
            loadedPlaybackItem = current.currentItem
            loadedAudiobookEnded = false
            loadedAudiobookDurationMs = ((MPVLib.getPropertyDouble("duration") ?: 0.0) * 1000).toLong().coerceAtLeast(0)
            current.currentItem?.let { AudiobookPlayback.onFileLoaded(it, current.generation) }
            val restoringPosition = pendingPositionRestoreGeneration == current.generation
            val appliedPaused = restoringPosition || desiredPaused
            // Track/decoder replacement is now complete. Apply the latest user/service intent
            // once instead of allowing pause writes to race the load operation. Saved-position
            // loads stay paused until PlayerActivity finishes the database lookup and seek.
            MPVLib.setPropertyBoolean("pause", appliedPaused)
            // Surface ownership is the source of truth at this boundary. Activity observers can
            // detach during recreation, and deferred-generation bookkeeping only covers loads that
            // started without video. Repair a disabled selection before exposing READY so an
            // attached player cannot remain on a black frame with audio.
            if (current.surfaceAttached && current.currentItem?.isDefinitelyAudioOnly() != true) {
              val selectedVideoTrack = MPVLib.getPropertyInt("vid")
              if (selectedVideoTrack == null || selectedVideoTrack <= 0) {
                MPVLib.setPropertyString("vid", "auto")
              }
              if (deferredVideoSelectionGeneration == current.generation) {
                deferredVideoSelectionGeneration = null
              }
            }
            updateState {
              it.copy(
                phase =
                  if (restoringPosition) {
                    PlaybackPhase.LOADING
                  } else if (it.phase == PlaybackPhase.BACKGROUND) {
                    PlaybackPhase.BACKGROUND
                  } else {
                    PlaybackPhase.READY
                  },
                activeGeneration = it.generation,
                paused = appliedPaused,
                error = null,
              )
            }
            propBoolean.emit("pause", appliedPaused)
            restoreSuspendedVideoTrackLocked()
            // Some audio-only demuxers do not emit PLAYBACK_RESTART reliably. Keep the normal
            // restart restoration, but also provide a delayed FILE_LOADED fallback so the
            // transition guard cannot leave the first music item permanently muted.
            schedulePlaybackTransitionAudioGuardRestoreLocked(750L)
            true
          }
          MPVLib.MpvEvent.MPV_EVENT_PLAYBACK_RESTART -> {
            music?.restart()
            scheduleSeekAudioGuardRestoreLocked(SEEK_AUDIO_RESTORE_DELAY_MS)
            if (_state.value.phase != PlaybackPhase.STOPPING) {
              schedulePlaybackTransitionAudioGuardRestoreLocked(PLAYBACK_TRANSITION_AUDIO_RESTORE_DELAY_MS)
            }
            true
          }
          MPVLib.MpvEvent.MPV_EVENT_END_FILE -> {
            val current = _state.value
            if (current.phase == PlaybackPhase.STOPPING) {
              if (parseEndFileReason(data) == EndFileReason.REDIRECT) {
                runCatching { MPVLib.command("stop") }
              } else {
                finalizeStopLocked()
              }
              return@withLock true
            }
            if (music == null && current.currentItem?.isMprMusic() == true) {
              val entryId = nativePlaylistEntryId(data)
              if (!matchesMusicEndEvent(current.generation, current.activeGeneration, musicNativeEntryId, entryId)) return@withLock false
            }
            if (music != null && current.activeGeneration != current.generation) return@withLock false
            if (current.activeGeneration == current.generation) {
              val reason = parseEndFileReason(data)
              if (reason != EndFileReason.REDIRECT && music?.consumeEnd(
                  data, reason == EndFileReason.EOF, reason == EndFileReason.STOP || reason == EndFileReason.QUIT,
                  parseEndFileError(data),
                ) == true) return@withLock false
              if (reason == EndFileReason.EOF) {
                AudiobookPlayback.capture(reachedEnd = true)
                if (music == null && loadedGeneration == current.generation) musicFailures.succeeded(current.generation)
              }
              if (reason == EndFileReason.REDIRECT && loadedGeneration != current.generation) {
                // Redirects emit END_FILE before mpv starts the resolved target. Preserve LOADING;
                // the following START_FILE belongs to the same app-level generation.
                updateState { it.copy(activeGeneration = 0L) }
              } else {
                val failedBeforeReady = loadedGeneration != current.generation
                val isFailure =
                  reason == EndFileReason.ERROR ||
                    (failedBeforeReady && reason !in setOf(EndFileReason.STOP, EndFileReason.QUIT))
                if (isFailure && music == null && current.currentItem?.isMprMusic() == true) {
                  val code = sequenceOf(data["error"], data["file_error"])
                    .mapNotNull { it?.asInt()?.toLong() ?: it?.asString()?.toLongOrNull() }
                    .firstOrNull { it != 0L }
                  if (claimMusicFailureLocked(current, reason.name, code)) return@withLock false
                  // Superseded selections and duplicate callbacks must not drive auto-advance.
                  return@withLock false
                }
                val error =
                  if (isFailure) {
                    parseEndFileError(data)
                      ?: "Playback ended before the media became ready (${reason.name.lowercase()})"
                  } else {
                    null
                  }
                if (isFailure) {
                  Log.w(
                    TAG,
                    "Load generation ${current.generation} failed (${reason.name})",
                  )
                }
                updateState {
                  it.copy(
                    phase = if (isFailure) PlaybackPhase.ERROR else PlaybackPhase.IDLE,
                    activeGeneration = 0L,
                    paused = true,
                    error = error,
                  )
                }
                propBoolean.emit("pause", true)
                clearTimelinePropertiesLocked()
              }
            }
            true
          }
          MPVLib.MpvEvent.MPV_EVENT_SHUTDOWN -> {
            musicFailures.invalidate()
            musicNativeEntryId = null
            cancelMusicLocked()
            loadedPlaybackItem = null
            loadedAudiobookEnded = false
            loadedAudiobookDurationMs = 0L
            releaseActiveNetworkStream()
            releaseAuxiliaryNetworkStreams()
            suspendedVideoTrack = null
            deferredVideoSelectionGeneration = null
            desiredPaused = true
            loadedGeneration = 0L
            defaultUserAgent = null
            pendingPositionRestoreGeneration = 0L
            pendingPositionRestoreOverride = null
            initialPositionGeneration = 0L
            pendingStopClearQueue = false
            clearSeekAudioGuardLocked(restoreMute = false)
            clearPlaybackTransitionAudioGuardLocked(restoreMute = false)
            resetAmbientShaderTrackingLocked()
            initialized = false
            nativeCoreReady = false
            clearTimelinePropertiesLocked()
            updateState { it.copy(phase = PlaybackPhase.UNINITIALIZED, surfaceAttached = false, paused = true) }
            true
          }
          else -> true
        }
      }

    if (shouldForward) {
      observerSnapshot().forEach { observer -> runCatching { observer.event(eventId, data) } }
    }
  }

  private fun shouldSuppressTimelineUpdate(property: String): Boolean =
    property in TIMELINE_PROPERTIES && _state.value.phase == PlaybackPhase.LOADING

  private fun clearTimelinePropertiesLocked() {
    TIMELINE_PROPERTIES.forEach { property ->
      propInt.emit(property, null)
      propLong.emit(property, null)
      propDouble.emit(property, null)
      propFloat.emit(property, null)
    }
  }

  private fun publishTimelinePropertiesLocked() {
    TIMELINE_PROPERTIES.forEach { property ->
      val value = MPVLib.getPropertyDouble(property)
      propInt.emit(property, value?.toInt())
      propLong.emit(property, value?.toLong())
      propDouble.emit(property, value)
      propFloat.emit(property, value?.toFloat())
      observerSnapshot().forEach { observer ->
        runCatching {
          if (value == null) observer.eventProperty(property) else observer.eventProperty(property, value)
        }
      }
    }
  }

  private fun parseEndFileReason(data: MPVNode): EndFileReason {
    val reasonNode = data["reason"]
    return reasonNode?.asString()?.lowercase()?.let { reason ->
      when (reason) {
        "eof" -> EndFileReason.EOF
        "stop" -> EndFileReason.STOP
        "quit" -> EndFileReason.QUIT
        "error" -> EndFileReason.ERROR
        "redirect" -> EndFileReason.REDIRECT
        else -> EndFileReason.UNKNOWN
      }
    } ?: when (reasonNode?.asInt()?.toInt()) {
      0 -> EndFileReason.EOF
      2 -> EndFileReason.STOP
      3 -> EndFileReason.QUIT
      4 -> EndFileReason.ERROR
      5 -> EndFileReason.REDIRECT
      else -> EndFileReason.UNKNOWN
    }
  }

  /** Only a matching END_FILE reason=eof may drive repeat, queue advance, or close-after-end. */
  internal fun isNaturalEndFile(data: MPVNode): Boolean = parseEndFileReason(data) == EndFileReason.EOF

  private fun parseEndFileError(data: MPVNode): String? =
    sequenceOf(data["error"], data["file_error"])
      .mapNotNull { node -> node?.asString() ?: node?.asInt()?.toString() }
      .firstOrNull { value -> value.isNotBlank() && value != "0" }

  /**
   * Rapid keyframe/exact seeks can expose tiny decoded audio fragments between decoder flushes,
   * which sounds like echo/warble while scrubbing. Temporarily mute only the active seek window;
   * the user's original mute state is restored after mpv reports playback restart.
   */
  private fun beginSeekAudioGuardLocked() {
    if (_state.value.paused || _state.value.phase !in setOf(PlaybackPhase.READY, PlaybackPhase.BACKGROUND)) return

    if (seekAudioGuardPreviousMute == null) {
      val wasMuted = MPVLib.getPropertyBoolean("mute") ?: false
      seekAudioGuardPreviousMute = wasMuted
      if (!wasMuted) runCatching { MPVLib.setPropertyBoolean("mute", true) }
    }

    seekAudioGuardToken++
    scheduleSeekAudioGuardRestoreLocked(SEEK_AUDIO_FALLBACK_RESTORE_MS)
  }

  private fun scheduleSeekAudioGuardRestoreLocked(delayMs: Long) {
    if (seekAudioGuardPreviousMute == null) return
    val token = seekAudioGuardToken
    seekAudioGuardHandler.postDelayed(
      {
        nativeLock.withLock {
          if (!initialized || token != seekAudioGuardToken) return@withLock
          clearSeekAudioGuardLocked(restoreMute = true)
        }
      },
      delayMs,
    )
  }

  private fun clearSeekAudioGuardLocked(restoreMute: Boolean) {
    val previousMute = seekAudioGuardPreviousMute
    seekAudioGuardPreviousMute = null
    seekAudioGuardToken++
    if (restoreMute && initialized && previousMute != null) {
      runCatching { MPVLib.setPropertyBoolean("mute", previousMute) }
    }
  }

  /**
   * Mutes only decoder/output transitions. Unlike the seek guard this can span stop -> next load,
   * which guarantees that an Android AudioTrack cannot drain a stale tail after quit and that the
   * first audible samples of a new file are from its settled timeline/track state.
   */
  private fun beginPlaybackTransitionAudioGuardLocked(canRestore: Boolean) {
    val guardAlreadyActive = playbackTransitionAudioGuardPreviousMute != null
    if (!guardAlreadyActive) {
      // Closing or replacing media can overlap the short seek guard. In that window mpv reports
      // mute=true even when the user was unmuted. Preserve the pre-seek value so a later load does
      // not restore the temporary guard mute and remain permanently silent.
      playbackTransitionAudioGuardPreviousMute =
        if (canRestore) {
          // A recoverable replacement load must not sample MPV's current mute property: it may
          // still be the temporary mute from the outgoing handoff. Only an active seek guard can
          // represent a user-visible mute state here; otherwise the incoming item must restore
          // audible playback.
          seekAudioGuardPreviousMute ?: false
        } else {
          seekAudioGuardPreviousMute ?: (MPVLib.getPropertyBoolean("mute") ?: false)
        }
    }
    // A replacement load can arrive before the previous guard's delayed restore. Its true value
    // is the guard's temporary mute, not a user selection; carrying it into the new generation
    // makes every subsequent item restore mute=true and leaves video playing without audio.
    if (canRestore && guardAlreadyActive && playbackTransitionAudioGuardPreviousMute == true) {
      playbackTransitionAudioGuardPreviousMute = false
    }
    runCatching { MPVLib.setPropertyBoolean("mute", true) }
    playbackTransitionAudioGuardCanRestore = canRestore
    playbackTransitionAudioGuardToken++
  }

  private fun schedulePlaybackTransitionAudioGuardRestoreLocked(delayMs: Long) {
    if (playbackTransitionAudioGuardPreviousMute == null || !playbackTransitionAudioGuardCanRestore) return
    val token = ++playbackTransitionAudioGuardToken
    playbackTransitionAudioGuardHandler.postDelayed(
      {
        nativeLock.withLock {
          if (!initialized || token != playbackTransitionAudioGuardToken) return@withLock
          clearPlaybackTransitionAudioGuardLocked(restoreMute = true)
        }
      },
      delayMs,
    )
  }

  private fun clearPlaybackTransitionAudioGuardLocked(restoreMute: Boolean) {
    val previousMute = playbackTransitionAudioGuardPreviousMute
    playbackTransitionAudioGuardPreviousMute = null
    playbackTransitionAudioGuardCanRestore = false
    playbackTransitionAudioGuardToken++
    if (restoreMute && initialized && previousMute != null) {
      runCatching { MPVLib.setPropertyBoolean("mute", previousMute) }
    }
  }

  private fun handleAmbientShaderCommandLocked(command: Array<out String>): Boolean {
    if (command.size < 3 || command[0] != "change-list" || command[1] != "glsl-shaders") return false

    val action = command[2]
    if (action == "clr") {
      if (activeAmbientShaderPaths.isNotEmpty()) resetActiveAmbientScaleLocked()
      activeAmbientShaderPaths.clear()
      MPVLib.command(*command)
      return true
    }

    val path = command.getOrNull(3) ?: return false
    val isAmbient = isAmbientShaderPath(path)

    if (action == "set" && !isAmbient && activeAmbientShaderPaths.isNotEmpty()) {
      resetActiveAmbientScaleLocked()
      activeAmbientShaderPaths.clear()
      MPVLib.command(*command)
      return true
    }
    if (!isAmbient) return false

    when (action) {
      "remove" -> {
        // Reset first so there is never a rendered frame with Ambient's expanded source quad but
        // without the remapping shader that restores the original picture in the centre.
        resetActiveAmbientScaleLocked()
        activeAmbientShaderPaths.remove(path)
        MPVLib.command(*command)
      }
      "append", "add", "pre", "set" -> {
        // A cancelled/debounced Ambient coroutine may finish its file write after Ambient was turned
        // off. Identity scale is the process-wide teardown state, so never let that late shader
        // resurrect itself. This is especially important for Flow because SCALE_X/Y are baked into
        // the GLSL and can crop the centre picture even after the real video scale was reset.
        if (ambientScaleIsIdentityLocked()) {
          activeAmbientShaderPaths.remove(path)
          resetActiveAmbientScaleLocked()
          Log.w(TAG, "Ignored stale Ambient shader install while scale is identity: $path")
          return true
        }

        // Install the shader first. Only then expose the staged scale values to the renderer.
        MPVLib.command(*command)
        if (action == "set") activeAmbientShaderPaths.clear()
        activeAmbientShaderPaths += path
        applyDesiredAmbientScaleLocked()
      }
      else -> return false
    }
    return true
  }

  private fun isAmbientShaderPath(path: String): Boolean {
    val fileName = path.substringAfterLast('/').substringAfterLast('\\')
    return fileName.startsWith(AMBIENT_SHADER_PREFIX) && fileName.endsWith(AMBIENT_SHADER_SUFFIX)
  }

  private fun ambientScaleIsIdentityLocked(): Boolean =
    kotlin.math.abs(desiredAmbientScaleX - 1.0) <= AMBIENT_SCALE_EPSILON &&
      kotlin.math.abs(desiredAmbientScaleY - 1.0) <= AMBIENT_SCALE_EPSILON

  private fun clearAmbientShadersLocked(resetDesired: Boolean) {
    // Reset the real video quad before removing OUTPUT remappers. This avoids exposing a single
    // expanded/cropped frame during teardown.
    resetActiveAmbientScaleLocked()

    val stalePaths = activeAmbientShaderPaths.toList()
    activeAmbientShaderPaths.clear()
    if (!MpvConfigOverridePolicy.isOwnedByMpvConf("glsl-shaders")) {
      stalePaths.forEach { path ->
        runCatching { MPVLib.command("change-list", "glsl-shaders", "remove", path) }
          .onFailure { error -> Log.w(TAG, "Failed to remove stale Ambient shader $path", error) }
      }
    }

    if (resetDesired) {
      desiredAmbientScaleX = 1.0
      desiredAmbientScaleY = 1.0
    }
  }

  private fun applyDesiredAmbientScaleLocked() {
    // Bypass the interceptor — we already hold the staged values and need them applied
    // to the renderer immediately after the ambient shader has been installed.
    if (!MpvConfigOverridePolicy.isOwnedByMpvConf("video-scale-x")) {
      MPVLib.setPropertyDouble("video-scale-x", desiredAmbientScaleX)
    }
    if (!MpvConfigOverridePolicy.isOwnedByMpvConf("video-scale-y")) {
      MPVLib.setPropertyDouble("video-scale-y", desiredAmbientScaleY)
    }
  }

  private fun resetActiveAmbientScaleLocked() {
    if (!MpvConfigOverridePolicy.isOwnedByMpvConf("video-scale-x")) {
      runCatching { MPVLib.setPropertyDouble("video-scale-x", 1.0) }
    }
    if (!MpvConfigOverridePolicy.isOwnedByMpvConf("video-scale-y")) {
      runCatching { MPVLib.setPropertyDouble("video-scale-y", 1.0) }
    }
  }

  private fun resetAmbientShaderTrackingLocked() {
    activeAmbientShaderPaths.clear()
    desiredAmbientScaleX = 1.0
    desiredAmbientScaleY = 1.0
  }

  private fun suspendVideoTrackForSurfaceLossLocked() {
    val current = _state.value
    if (current.phase !in setOf(PlaybackPhase.READY, PlaybackPhase.BACKGROUND)) return
    val activeHardwareDecoder = MPVLib.getPropertyString("hwdec-current").orEmpty()
    if (!activeHardwareDecoder.contains("mediacodec", ignoreCase = true)) return
    val activeVid = MPVLib.getPropertyInt("vid") ?: -1
    if (activeVid > 0) {
      suspendedVideoTrack = SuspendedVideoTrack(activeVid, current.generation)
      // Stop video decoding before the ANativeWindow disappears. Audio remains active.
      runCatching { MPVLib.setPropertyString("vid", "no") }
    }
  }

  private fun restoreSuspendedVideoTrackLocked() {
    val suspended = suspendedVideoTrack ?: return
    val current = _state.value
    if (suspended.generation != current.generation) {
      suspendedVideoTrack = null
      return
    }
    if (!current.surfaceAttached || current.phase !in setOf(PlaybackPhase.READY, PlaybackPhase.BACKGROUND)) return

    runCatching { MPVLib.setPropertyInt("vid", suspended.id) }
      .onSuccess {
        suspendedVideoTrack = null
        Log.d(TAG, "Restored video track ${suspended.id} after Surface reattachment")
      }.onFailure { error ->
        Log.w(TAG, "Failed to restore video track ${suspended.id} after Surface reattachment", error)
      }
  }

  /**
   * Resolves a queued item for Native Media3 as well as MPV. Network-browser items use the
   * credential-free custom URI and must be registered with the app proxy before Media3 can open
   * them; the registration is retained as the active stream until the next playback transition.
   */
  fun resolvePlayableUriForNative(item: PlaybackItem): String {
    releaseActiveNetworkStream()
    // Music owns a ticket and progress observer in the selected renderer. Opening it here would
    // produce a second unobserved ticket and leak its loopback URI into Media3's generic cache.
    if (item.originalUri.startsWith("lxmusic://")) return item.originalUri
    // Keep MediaStore content URIs for Media3. ContentDataSource can obtain the provider's
    // descriptor directly; converting this back to file:// reintroduces the slow FUSE path.
    if (item.playableUri.startsWith("content://")) return item.playableUri
    if (item.originalUri.startsWith("content://")) return item.originalUri
    val resolved = resolvePlayableUri(item)
    nativeLock.withLock { activeNetworkStream = resolved.registration }
    return resolved.uri
  }

  private fun resolvePlayableUri(item: PlaybackItem): ResolvedPlayable {
    val reference =
      NetworkPlaybackUri.parse(item.playableUri)
        ?: item.networkSource?.let { source ->
          NetworkPlaybackUri.parse(NetworkPlaybackUri.create(source.connectionId, source.relativePath))
        }
    if (reference != null) {
      val proxy = NetworkStreamingProxy.getInstance()
      val streamId = "playback-${streamSequence.incrementAndGet()}"
      val uri =
        proxy.registerStream(
          streamId = streamId,
          connectionId = reference.connectionId,
          filePath = reference.path.value,
          mimeType = item.mimeType ?: "application/octet-stream",
        )
      return ResolvedPlayable(uri, NetworkStreamRegistration(proxy = proxy, streamId = streamId))
    }

    if (M3uPlaybackPolicy.shouldProxyHls(item.playableUri, item.mimeType)) {
      val hlsProxy = HlsStreamingProxy.getInstance()
      val streamId = "hls-${streamSequence.incrementAndGet()}"
      val userAgent = PlaybackHttpHeaders.userAgent(item.headers)
      val uri =
        hlsProxy.registerStream(
          streamId = streamId,
          sourceUrl = item.playableUri,
          headers = item.headers,
          userAgent = userAgent,
        )
      Log.d(TAG, "Routing HLS stream through HlsStreamingProxy: $uri")
      return ResolvedPlayable(uri, NetworkStreamRegistration(hlsProxy = hlsProxy, streamId = streamId))
    }

    // fd:// descriptors are single-use: mpv consumes and closes them on their first load. Replays
    // of queue items or persisted sessions must re-open a fresh descriptor from the content URI.
    if (item.playableUri.startsWith("fd://") && item.originalUri.startsWith("content://")) {
      val context = applicationContext ?: error("Application context is unavailable for content URI playback")
      val refreshedUri =
        Uri.parse(NetworkPlaybackUri.normalize(item.originalUri)).openContentFd(context)
          ?: error("Unable to reopen content URI for playback")
      return ResolvedPlayable(refreshedUri)
    }

    // Resolve a local path for native integrations that cannot consume content:// directly.
    // Native Media3 uses resolvePlayableUriForNative above and deliberately retains content://.
    val context = applicationContext
    if (context != null) {
      val localPath = sequenceOf(item.playableUri, item.originalUri)
        .mapNotNull { candidate ->
          if (!candidate.startsWith("content://")) return@mapNotNull null
          Uri.parse(candidate).resolveLocalPath(context)
        }
        .firstOrNull()
      if (localPath != null) {
        Log.d(TAG, "Using direct local path for Native Media3: $localPath")
        return ResolvedPlayable(localPath)
      }
    }
    if (item.playableUri.startsWith("content://")) return ResolvedPlayable(item.playableUri)
    if (item.originalUri.startsWith("content://")) return ResolvedPlayable(item.originalUri)
    return ResolvedPlayable(item.playableUri)
  }

  private fun releaseActiveNetworkStream() {
    val registration = nativeLock.withLock { activeNetworkStream.also { activeNetworkStream = null } }
    registration?.let(::releaseNetworkStream)
  }

  private fun releaseActiveNetworkStreamLocked() {
    val registration = activeNetworkStream
    activeNetworkStream = null
    registration?.let(::releaseNetworkStream)
  }

  private fun releaseAuxiliaryNetworkStreams() {
    val registrations =
      nativeLock.withLock {
        auxiliaryNetworkStreams.values.toList().also { auxiliaryNetworkStreams.clear() }
      }
    registrations.forEach(::releaseNetworkStream)
  }

  private fun releaseAuxiliaryNetworkStreamsLocked() {
    val registrations = auxiliaryNetworkStreams.values.toList()
    auxiliaryNetworkStreams.clear()
    registrations.forEach(::releaseNetworkStream)
  }

  private fun releaseNetworkStream(registration: NetworkStreamRegistration) {
    runCatching {
      registration.proxy?.unregisterStream(registration.streamId)
      registration.hlsProxy?.unregisterStream(registration.streamId)
    }.onFailure { error -> Log.w(TAG, "Failed to release network stream", error) }
  }

  private fun observerSnapshot(): List<MPVLib.EventObserver> = observers.toList()

  /** Re-register property flows when a previously destroyed native core is recreated. */
  private fun reobserveTrackedProperties() {
    propBoolean.reobserve()
    propString.reobserve()
    propDouble.reobserve()
    propFloat.reobserve()
    propLong.reobserve()
    propInt.reobserve()
    propNode.reobserve()
  }

  private inline fun <T> withCore(
    default: T,
    allowInitializing: Boolean = true,
    block: () -> T,
  ): T =
    nativeLock.withLock {
      if (!initialized && !(allowInitializing && _state.value.phase == PlaybackPhase.INITIALIZING)) {
        return@withLock default
      }
      block()
    }

  private inline fun <T> withReadyCore(
    default: T,
    block: () -> T,
  ): T =
    nativeLock.withLock {
      if (!nativeCoreReady) return@withLock default
      block()
    }

  private inline fun updateState(transform: (PlaybackSessionState) -> PlaybackSessionState) {
    _state.update(transform)
  }
}
