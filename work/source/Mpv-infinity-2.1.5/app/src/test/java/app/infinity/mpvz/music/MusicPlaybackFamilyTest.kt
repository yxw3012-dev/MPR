/* SPDX-License-Identifier: AGPL-3.0-or-later */
package app.infinity.mpvz.music

import kotlinx.coroutines.runBlocking
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import org.junit.Assert.*
import org.junit.Test

class MusicPlaybackFamilyTest {
  private val track = OnlineSong("wy","fixture","Fixture","Artist",duration=150)
  private val enabled = MusicSource("one","First","1",enabled=true,platforms=mapOf("wy" to listOf("320k")))
  private val installed = listOf(enabled,enabled.copy(id="two",enabled=false))
  private fun routes(settings:MusicOptions, capability:Boolean, song:OnlineSong=track, trace:MusicPlaybackTrace?=null) =
    MusicSourcePlan(MusicResolutionHealth(),MusicUpstreams(),allowBili=capability).routes(song,
      MusicResolutionSnapshot(1,settings,installed,1),setOf("wy"),true,trace)

  @Test fun independentlyFiltersEachProviderAcrossAllEightCombinations() {
    for (official in listOf(false,true)) for (scripts in listOf(false,true)) for (bili in listOf(false,true)) {
      val settings=MusicOptions(playbackFamilies=MusicPlaybackFamilies(official,scripts,bili))
      val plan=routes(settings,true)
      assertEquals(official,plan.any{it.provider==MusicProvider.ACCOUNT})
      assertEquals(scripts,plan.any{it.provider==MusicProvider.SCRIPT})
      assertEquals(bili,plan.any{it.provider==MusicProvider.BILIBILI})
      assertFalse(plan.any{it.source=="two"})
      assertEquals(bili,routes(settings,true,track.copy(platform="bili")).isNotEmpty())
      // Even explicit taps and a B-only preference cannot open the unverified production channel.
      assertFalse(routes(settings,false).any{it.provider==MusicProvider.BILIBILI})
      assertTrue(routes(settings,false,track.copy(platform="bili")).isEmpty())
    }
  }

  @Test fun independentVideoDoesNotDependOnScriptSettings() {
    val only = MusicOptions(autoSwitch=false,crossPlatform=false,lockedSource="one",
      playbackFamilies=MusicPlaybackFamilies(false,false,true))
    assertFalse(routes(only,true).single().fallback)
    assertEquals(MusicProvider.BILIBILI,routes(only,true).single().provider)
    assertTrue(routes(only,false).isEmpty())
    val all = only.copy(autoSwitch=true,playbackFamilies=MusicPlaybackFamilies(true,true,true))
    assertEquals(setOf("account.wy","one","bilibili"),routes(all,true).map { it.source }.toSet())
  }

  @Test fun closingScriptsSuspendsThePinWithoutDestroyingItsSelection() {
    val pinned=MusicOptions(lockedSource="one")
    assertEquals(setOf("account.wy","one"),routes(pinned,false).map{it.source}.toSet())
    val paused=MusicOptionsPatch(scriptPlayback=false).apply(pinned)
    assertEquals("one",paused.lockedSource)
    assertEquals(setOf("account.wy"),routes(paused,false).map{it.source}.toSet())
    assertEquals(pinned,MusicOptionsPatch(scriptPlayback=true).apply(paused))
    assertTrue(installed.first().enabled);assertFalse(installed.last().enabled)
  }

  @Test fun disabledFamiliesReportNoNetworkAttempts()=runBlocking {
    val settings=MusicOptions(playbackFamilies=MusicPlaybackFamilies(false,false,false))
    val trace=MusicPlaybackTrace()
    val plan=routes(settings,true,trace=trace)
    var calls=0
    val error=runCatching {
      MusicSourceScheduler(MusicResolutionHealth(),MusicRouteBackoff(),MusicUpstreams()).select<Unit>(
        plan,settings,trace,true,resolve={_,_,_->calls++},open={_,_->calls++})
    }.exceptionOrNull() as MusicResolutionException
    assertEquals(MusicFailureKind.NO_ROUTE,error.kind)
    assertTrue(error.message.orEmpty().contains("全部关闭"))
    assertEquals(0,calls)
    val report=trace.report(MusicResult.FAILED)
    val reasons=report.routePlans.single().excluded.filter{it.reason==MusicRouteDecision.PLAYBACK_FAMILY_OFF}
    assertEquals(setOf(MusicProvider.ACCOUNT,MusicProvider.SCRIPT,MusicProvider.BILIBILI),reasons.map{it.provider}.toSet())
    assertEquals(0,report.httpRequests)
  }

  @Test fun oldPreferencesMigrateAndUnrelatedPatchesDoNotResetTheChoices() {
    val old=Json.decodeFromString<MusicOptions>("""{"quality":"128k","autoSwitch":false}""")
    assertEquals(MusicPlaybackFamilies(true,true,false),old.playbackFamilies)
    val changed=MusicOptionsPatch(scriptPlayback=false,biliPlayback=true).apply(old)
    val restored=Json.decodeFromString<MusicOptions>(Json.encodeToString(changed))
    assertEquals(MusicPlaybackFamilies(true,false,true),restored.playbackFamilies)
    assertEquals(changed,restored)
    assertEquals(restored.playbackFamilies,MusicOptionsPatch(timeoutSeconds=20).apply(restored).playbackFamilies)
  }

  @Test fun completedAudioKeepsItsDiskKeyForAPureSwitchChangeNotForARevocation() {
    val old=MusicSourceConfigurationState(13,MusicOptions(),installed)
    val switched=old.copy(revision=14,options=MusicOptionsPatch(officialPlayback=false).apply(old.options))
    val switchedAgain=switched.copy(revision=15,options=MusicOptionsPatch(scriptPlayback=false).apply(switched.options))
    assertEquals(13L,switched.audioCacheRevisionAfter(old,13))
    assertEquals(13L,switchedAgain.audioCacheRevisionAfter(switched,13))
    val revoked=switchedAgain.copy(revision=16,sources=emptyList())
    assertEquals(16L,revoked.audioCacheRevisionAfter(switchedAgain,13))
    val changedQuality=switchedAgain.copy(revision=16,options=MusicOptionsPatch(quality="128k",officialPlayback=true).apply(switchedAgain.options))
    assertEquals(16L,changedQuality.audioCacheRevisionAfter(switchedAgain,13))
  }
}
