/* SPDX-License-Identifier: AGPL-3.0-or-later */
package app.infinity.mpvz.integration

import com.mediaspace.prototype.*
import org.junit.Assert.*
import org.junit.Test

/** The P162 launcher is the mediaSpace build type, not the generic OnlineSearchContent. */
class ConnectedOriginalPresentationTest {
    private val query = OnlineSearchRequest("同名歌", -1, "song")
    private val wy = "online:wy:user-A:song:7"
    private val tx = "online:tx:user-A:song:7"
    private val kg = "online:kg:user-A:song:7"
    private val cover = "online:tx:user-A:song:8"
    private val otherOwner = "online:tx:user-B:song:7"
    private val card = OnlineOriginalData(query, 18, listOf(wy, tx, kg))
    private val tracks = listOf(wy to 0, tx to 1, kg to 2).associate { (id, platform) ->
        id to OnlineTrackData(id, platform, "同名歌", "歌手", 1000)
    }

    @Test fun menusAndFallbackDoNotDependOnArrivalOrder() {
        assertEquals(listOf(wy, tx, kg), card.ids)
        assertEquals(tx, card.selected(null, tracks))
        assertEquals(kg, card.selected(kg, tracks))
        assertEquals(tx, card.selected(otherOwner, tracks))
        assertEquals(wy, card.copy(ids=listOf(kg, wy)).selected(null, tracks))
        assertEquals(kg, card.copy(ids=listOf(kg)).selected(null, tracks))
    }

    @Test fun explicitSelectionBuildsExactOwnerScopedQueueWithoutMutatingOrdinaryResults() {
        val ids = listOf(cover, tx, otherOwner, wy, kg)
        assertEquals(listOf(kg, cover, otherOwner), card.playbackQueue(kg, ids))
        assertEquals(listOf(tx, cover, otherOwner), card.playbackQueue(tx, ids - tx))
        assertEquals(listOf(cover, tx, otherOwner, wy, kg), ids)
    }

    @Test fun metadataOnlySourceIsSelectableForExactLocalFavoriteButIsNeverInTheCardPlaybackQueue() {
        val partial=card.copy(ids=listOf(tx), metadataOnly=mapOf(wy to OnlineOriginalMetadataAccess.UNAVAILABLE))
        val rows=listOf(cover,wy,otherOwner,tx)
        assertEquals(setOf(tx,wy),partial.selectableIds.toSet())
        assertEquals(tx,partial.selected(null,tracks))
        assertEquals(wy,partial.selected(wy,tracks))
        assertEquals(tx,partial.selected(otherOwner,tracks))
        assertTrue(partial.canPlay(tx))
        assertFalse(partial.canPlay(wy))
        assertTrue(partial.hidesRow(tx,tx))
        assertFalse(partial.hidesRow(wy,tx))
        assertFalse(partial.hidesRow(tx,wy))
        assertEquals(listOf(tx,cover,otherOwner),partial.playbackQueue(tx,rows))
        assertEquals(rows,partial.playbackQueue(wy,rows))
    }

    @Test fun waitForFirstRealRowsOrFinishedEmptyPage() {
        assertFalse(card.admittedFor(query, OnlinePageData(loading=true)))
        assertTrue(card.admittedFor(query, OnlinePageData(loading=true, tracks=listOf(cover))))
        assertTrue(card.admittedFor(query, OnlinePageData(completedPages=1)))
    }

    @Test fun independentlyVerifiedOriginalSurvivesOrdinaryFailureWithoutAdmittingStaleCards() {
        val partial=OnlinePageData(tracks=listOf(cover), error="page 1 failed")
        assertTrue(card.admittedFor(query, partial))
        assertTrue(card.admittedFor(query, partial.copy(tracks=emptyList(), completedPages=0)))
        assertTrue(card.admittedFor(query, partial.copy(completedPages=1, error="page 2 failed")))
        assertTrue(card.admittedFor(query, partial.copy(completedPages=1, error=null, loading=true)))
        assertFalse(card.admittedFor(query.copy(query="新歌曲"), partial))
        assertFalse(card.admittedFor(query.copy(platform=1), partial))
        assertFalse(card.admittedFor(query, OnlinePageData(loading=true)))
    }

    @Test fun originalNoticesNeverActAsAPlayableSourceOrOutliveSearchContext() {
        val empty=OnlinePageData(completedPages=1)
        val notice=OnlineOriginalNotice(query, OnlineOriginalReason.NO_AVAILABLE_SOURCE, "我们俩", "郭顶")
        assertTrue(notice.appliesTo(query,empty))
        assertFalse(notice.appliesTo(query.copy(query="新歌曲"),empty))
        assertFalse(notice.appliesTo(query.copy(platform=1),empty))
        assertFalse(notice.appliesTo(query,empty.copy(loading=true)))
        assertFalse(notice.appliesTo(query,empty.copy(error="普通搜索失败")))
        assertTrue(OnlineSnapshot(originalNotice=notice).original==null)
    }

    @Test fun querySourceAndContentTypeMustStillMatch() {
        val page=OnlinePageData(tracks=listOf(cover))
        assertFalse(card.admittedFor(query.copy(query="旧查询"),page))
        assertFalse(card.admittedFor(query.copy(platform=1),page))
        for(type in listOf("artist","album","mv","other")) {
            val key=query.copy(type=type)
            assertFalse(card.admittedFor(key,page))
            assertFalse(card.copy(request=key).admittedFor(key,page))
        }
    }
}
