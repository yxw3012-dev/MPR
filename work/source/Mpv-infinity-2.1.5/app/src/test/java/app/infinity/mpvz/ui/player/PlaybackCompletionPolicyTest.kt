/* SPDX-License-Identifier: AGPL-3.0-or-later */
package app.infinity.mpvz.ui.player

import org.junit.Assert.*
import org.junit.Test

class PlaybackCompletionPolicyTest {
  @Test fun visibleAudioKeepsActivityOwnershipWithNotificationServiceRunning() {
    assertEquals(PlaybackCompletionOwner.ACTIVITY, PlaybackCompletionPolicy.owner(
      activityForeground=true, surfaceAttached=true, isAudio=true, serviceReady=true, handingBackToActivity=true))
    assertEquals(PlaybackCompletionOwner.ACTIVITY, PlaybackCompletionPolicy.owner(
      activityForeground=true, surfaceAttached=false, isAudio=true, serviceReady=true))
  }

  @Test fun lockedAudioAdvancesEvenWhenAndroidRetainsTheVideoSurface() {
    assertEquals(PlaybackCompletionOwner.SERVICE, PlaybackCompletionPolicy.owner(
      activityForeground=false, surfaceAttached=true, isAudio=true, serviceReady=true))
    assertEquals(PlaybackCompletionOwner.SERVICE, PlaybackCompletionPolicy.owner(
      activityForeground=false, surfaceAttached=false, isAudio=true, serviceReady=true))
  }

  @Test fun videoAndHandoffSafetyGatesArePreserved() {
    assertEquals(PlaybackCompletionOwner.NONE, PlaybackCompletionPolicy.owner(false,true,false,true))
    assertEquals(PlaybackCompletionOwner.SERVICE, PlaybackCompletionPolicy.owner(false,false,false,true))
    assertEquals(PlaybackCompletionOwner.NONE, PlaybackCompletionPolicy.owner(false,false,true,false))
    assertEquals(PlaybackCompletionOwner.NONE, PlaybackCompletionPolicy.owner(false,false,true,true,true))
  }

  @Test fun musicUsesItsOwnAutoplaySwitchAcrossBothEngines() {
    assertTrue(PlaybackCompletionPolicy.autoplay(isAudio=true, audioEnabled=true, videoEnabled=false))
    assertFalse(PlaybackCompletionPolicy.autoplay(isAudio=true, audioEnabled=false, videoEnabled=true))
    assertTrue(PlaybackCompletionPolicy.autoplay(isAudio=false, audioEnabled=false, videoEnabled=true))
    assertFalse(PlaybackCompletionPolicy.autoplay(isAudio=false, audioEnabled=true, videoEnabled=false))
  }

  @Test fun duplicateEndSignalsAdvanceOnceAndRepeatOneCanFinishAgain() {
    val guard=PlaybackEndGuard()
    assertTrue(guard.claim(10)); assertFalse(guard.claim(10))
    assertTrue(guard.claim(11)); assertFalse(guard.claim(11))
    guard.reset() // repeat-one seeks back, without a new load generation
    assertTrue(guard.claim(11)); assertFalse(guard.claim(11))
  }

  @Test fun eofCanAdvanceWhenTheStreamHasNoReportedDuration() {
    assertTrue(PlaybackCompletionPolicy.acceptsEofPosition(null, 179.2))
    assertTrue(PlaybackCompletionPolicy.acceptsEofPosition(0.0, 179.2))
  }

  @Test fun knownDurationRejectsAnEarlyOrUnavailableEofPosition() {
    assertTrue(PlaybackCompletionPolicy.acceptsEofPosition(180.0, 179.2))
    assertFalse(PlaybackCompletionPolicy.acceptsEofPosition(180.0, 90.0))
    assertFalse(PlaybackCompletionPolicy.acceptsEofPosition(180.0, null))
  }
}
