/* SPDX-License-Identifier: AGPL-3.0-or-later */
package app.infinity.mpvz.music

import org.junit.Assert.*
import org.junit.Test

class MusicPlaybackMemoryTest {
  private val song = OnlineSong("wy", "12", "Same name", "Artist")
  private val key = MusicPlaybackMemory.key("alice", song)
  private val part = VideoPart("BV123:456", 0.0, 130.0)
  private val source = PlayedRoute("wy", "first", "v1")

  @Test fun accountAndRemoteIdentitiesStaySeparate() {
    assertNotEquals(key, MusicPlaybackMemory.key("bob", song))
    assertNotEquals(key, MusicPlaybackMemory.key("alice", song.copy(id = "13")))
    assertNotEquals(key, MusicPlaybackMemory.key("alice", song.copy(platform = "tx")))
    assertEquals(key, MusicPlaybackMemory.key("alice", song.copy(cover = "changed")))
  }

  @Test fun feedbackSurvivesRestartAndTemporaryFallback() {
    val prefs = mutableMapOf<String,String>()
    fun open() = MusicPlaybackMemory({ prefs[it] }, { k, v -> prefs[k] = v })
    open().change(key) { it.feedback(part, true) }
    open().change(key) { it.stable(source) }
    val remembered = open().get(key)
    assertEquals(part, remembered.preferred)
    assertEquals(listOf(source), remembered.recent)
    assertTrue(prefs.values.none { it.contains("https://") })
    assertEquals(remembered, remembered.stable(PlayedRoute("bili","bilibili","")))
    prefs[key] = "{"
    assertEquals(SongRoutes(), open().get(key))
  }

  @Test fun rejectionIsPerSegmentAndReversible() {
    val other = part.copy(from = 130.0, until = 220.0)
    val state = SongRoutes().feedback(part,true).feedback(part,false).feedback(other,true)
    assertEquals(other,state.preferred)
    assertEquals(setOf(part),state.denied)
    assertTrue(state.feedback(part,true).denied.isEmpty())
    assertFalse(part.copy(until = -1.0).valid())
    assertFalse(part.copy(id = "https://example.org").valid())
  }

  @Test fun onlyReorderEligibleRoutesWithoutOverridingQualityOrDigest() {
    val script = MusicSource("first","script","1",digest="v1",
      platforms=mapOf("wy" to listOf("320k","128k")))
    fun routes(bili: Boolean) = MusicSourcePlan(MusicResolutionHealth(),MusicUpstreams(),allowBili=true)
      .routes(song, MusicResolutionSnapshot(1,MusicOptions(playbackFamilies=MusicPlaybackFamilies(bili=bili)),
        listOf(script),1),setOf("wy"),true,null).toMutableList()
    val memory = SongRoutes().stable(source).feedback(part,true)
    val all = routes(true)
    val keys = all.map { it.key }.toSet()
    memory.prioritize(all)
    assertEquals("bilibili",all.first().source)
    assertTrue(all.first().remembered)
    assertEquals(keys,all.map { it.key }.toSet())
    assertEquals(keys.size,all.size)
    val manual = SongRoutes().stable(source).bind(part)
    val enabled = routes(true)
    manual.prioritize(enabled)
    assertEquals("bilibili", enabled.first().source)
    val disabled = routes(false)
    manual.prioritize(disabled)
    assertFalse(disabled.any { it.provider == MusicProvider.BILIBILI })
    val filtered = routes(false)
    memory.prioritize(filtered)
    assertEquals("first",filtered.first().source)
    assertEquals("320k",filtered.first().quality)
    assertFalse(filtered.any { it.source == "bilibili" })
    val changed = routes(false)
    SongRoutes().stable(source.copy(digest="v2")).prioritize(changed)
    assertEquals("account.wy",changed.first().source)
  }

  @Test fun manualChoiceSurvivesFallbackAndDoesNotUndenyOtherChapters() {
    val second = part.copy(from=130.0,until=220.0)
    val prefs = mutableMapOf<String,String>()
    fun open() = MusicPlaybackMemory({prefs[it]}, {k,v->prefs[k]=v})
    open().change(key) { it.feedback(part,false).feedback(second,false).bind(part).stable(source) }
    val saved = open().get(key)
    assertEquals(part,saved.bound)
    assertEquals(setOf(second),saved.denied)
    assertEquals(part,saved.feedback(VideoPart("BVother:99"),true).bound)
    assertNull(saved.feedback(part,false).bound)
    assertEquals(SongRoutes(denied=setOf(second)),saved.resetChoices())
  }

  @Test fun pastedLinksOnlyExtractAnIdentifier() {
    assertEquals("BV1234567890",pastedBvid(" BV1234567890 "))
    assertEquals("BV1234567890",pastedBvid("分享 https://www.bilibili.com/video/BV1234567890/?p=2"))
    assertNull(pastedBvid("https://www.bilibili.com.example/video/BV1234567890"))
    assertNull(pastedBvid("https://other.example/BV1234567890"))
    assertNull(pastedBvid("BV1234567890x"))
  }

  @Test fun retiringTicketClearsPanelSelection() {
    val requests=MusicPlaybackRequests()
    val first=requests.select("first")
    assertSame(first,requests.selection.value)
    val next=requests.select("second")
    requests.cancel(first)
    assertSame(next,requests.selection.value)
    requests.cancelPending()
    assertNull(requests.selection.value)
  }

  @Test fun changingTracksRetiresTheQuestion() {
    val requests = MusicPlaybackRequests()
    val old = requests.select("old")
    val question = MusicQuestion(old.id,MusicRouteEvidence(key,source,part,"track","candidate"))
    MusicFeedback.pending.value = question
    val current = requests.select("new")
    assertNull(MusicFeedback.pending.value)
    assertFalse(requests.ifCurrent(old) { fail("retired") })
    MusicFeedback.pending.value = question.copy(ticket=current.id)
    MusicFeedback.clear(old.id)
    assertEquals(current.id,MusicFeedback.pending.value?.ticket)
    requests.cancelPending()
  }

  @Test fun globalBlocksAreDistinctFromOneMissingSong() {
    val off = MusicOptions(playbackFamilies=MusicPlaybackFamilies(false,false,false))
    val only = off.copy(playbackFamilies=MusicPlaybackFamilies(false,false,true))
    val plan = MusicSourcePlan(MusicResolutionHealth(),MusicUpstreams())
    assertTrue(plan.blockedReason(off)!!.contains("全部关闭"))
    assertTrue(plan.blockedReason(only)!!.contains("B 站"))
    assertNull(plan.blockedReason(MusicOptions()))
    assertNull(MusicSourcePlan(MusicResolutionHealth(),MusicUpstreams(),true).blockedReason(only))
  }
}
