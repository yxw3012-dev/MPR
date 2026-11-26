/* SPDX-License-Identifier: AGPL-3.0-or-later */
package app.infinity.mpvz.ui.player

internal enum class PlaybackCompletionOwner { ACTIVITY, SERVICE, NONE }

/** Notification-service existence and a retained audio Surface do not determine who owns EOF. */
internal object PlaybackCompletionPolicy {
  fun owner(
    activityForeground: Boolean,
    surfaceAttached: Boolean,
    isAudio: Boolean,
    serviceReady: Boolean = false,
    handingBackToActivity: Boolean = false,
  ): PlaybackCompletionOwner = when {
    activityForeground -> PlaybackCompletionOwner.ACTIVITY
    serviceReady && !handingBackToActivity && (isAudio || !surfaceAttached) -> PlaybackCompletionOwner.SERVICE
    else -> PlaybackCompletionOwner.NONE
  }

  fun autoplay(isAudio: Boolean, audioEnabled: Boolean, videoEnabled: Boolean): Boolean =
    if (isAudio) audioEnabled else videoEnabled

  /** A stream can report EOF early after a network failure. Some valid streams have no duration. */
  fun acceptsEofPosition(durationSeconds: Double?, positionSeconds: Double?): Boolean {
    val duration = durationSeconds?.takeIf { it.isFinite() && it > 0.0 } ?: return true
    val position = positionSeconds?.takeIf { it.isFinite() && it >= 0.0 } ?: return false
    return position >= duration - 2.0
  }
}

/** Main-thread guard for the property edge and natural END_FILE describing the same item. */
internal class PlaybackEndGuard {
  private var handledGeneration: Long? = null

  fun claim(generation: Long): Boolean {
    if (handledGeneration == generation) return false
    handledGeneration = generation
    return true
  }

  // Seeking away from EOF also rearms repeat-one, whose load generation does not change.
  fun reset() { handledGeneration = null }
}
