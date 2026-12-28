package app.infinity.mpvz.integration

import androidx.compose.ui.unit.dp
import app.infinity.mpvz.ui.reader.RefreshRequests
import app.infinity.mpvz.ui.reader.ScannedShelf
import com.mediaspace.prototype.*
import java.io.IOException
import kotlinx.coroutines.*
import org.junit.Assert.*
import org.junit.Test

class HomePerformanceTest {
    @Test fun failedCoverAllocationReleasesCacheWithoutStartingRecovery() = runBlocking {
        var evictions = 0
        var retries = 0
        val result = loadArtworkPreview<String>(
            decode = { throw OutOfMemoryError("synthetic bitmap failure") },
            recover = { retries++; "retry" },
            releaseCache = { evictions++ },
        )
        assertNull(result)
        assertEquals(0, retries)
        assertEquals(1, evictions)
        assertNull(loadArtworkPreview<String>({ null }, { throw OutOfMemoryError() }, { evictions++ }))
        assertEquals(2, evictions)
        assertEquals("ok", loadArtworkPreview({ null }, { "ok" }, { fail() }))
        try {
            loadArtworkPreview<String>({ throw CancellationException() }, { fail(); null }, { fail() })
            fail("cancellation swallowed")
        } catch (_: CancellationException) { }
    }

    @Test fun originalHomePlayerUsesFixedSlotsAndKeepsControlsBelowTime() {
        val home = mprPlayerGeometry(24.dp, 16.dp, 16.dp)
        assertEquals(216.dp, home.height)
        assertEquals(80.dp, home.seekTop)
        assertEquals(160.dp, home.controlTop)
        val scaled = mprPlayerGeometry(48.dp, 32.dp, 32.dp)
        assertTrue(scaled.controlTop >= scaled.seekTop + 48.dp + scaled.time)
    }

    @Test fun artworkRecoveryFailureKeepsPlaceholderButCancellationPropagates() = runBlocking {
        assertNull(optionalArtwork<String> { throw IOException("missing artwork") })
        assertNull(optionalArtwork<String> { throw SecurityException("permission revoked") })
        assertEquals("next", optionalArtwork { "next" })
        try {
            optionalArtwork<String> { throw CancellationException("leaving home") }
            fail("cancellation swallowed")
        } catch (_: CancellationException) { }
    }

    @Test fun dragResolvesOnlyAdjacentCoversWithWrapAndDuplicateIds() {
        val tracks = List(20000) { LocalAudioTrack("local:$it", "", "", "", 0L) }
        assertEquals(listOf(19999,0,1), coverWindow(tracks, "local:0"))
        assertEquals(listOf(19998,19999,0), coverWindow(tracks, "local:19999"))
        assertEquals(listOf(0,1,2), coverWindow(listOf(tracks[0],tracks[0],tracks[1]), "local:0"))
        assertEquals(listOf(1,0,1), coverWindow(tracks.take(2), "local:0"))
        assertTrue(coverWindow(tracks, "missing").isEmpty())
        assertTrue(coverWindow(emptyList(), null).isEmpty())
    }

    @Test fun lazyRowsHaveUniqueKeysWithoutChangingQueueOrder() {
        val ids = List(20000) { "local:${it % 10000}" }
        assertEquals(ids.take(10000), uniqueLibraryRows(ids))
        assertEquals(ids, projectHomeQueue(ids, ids.associateWith { it }))
        assertTrue(uniqueLibraryRows(emptyList()).isEmpty())
    }

    @Test fun coldShelfWaitsForRealResultEvenWhenEmpty() = runBlocking {
        withTimeout(5000) {
            for (rows in listOf(emptyList(), List(10000) { it })) {
                val shelf = ScannedShelf<Int>()
                val reader = async(start = CoroutineStart.UNDISPATCHED) {
                    shelf.awaitFirstScan()
                    shelf.books.value
                }
                assertFalse(reader.isCompleted)
                shelf.publish(rows)
                assertEquals(rows, reader.await())
                shelf.publish(listOf(42))
                shelf.awaitFirstScan()
                assertEquals(listOf(42), shelf.books.value)
            }
        }
        Unit
    }

    @Test fun cancelledHostDoesNotCancelTheNextShelfReader() = runBlocking {
        val shelf = ScannedShelf<Int>()
        repeat(100) {
            launch(start = CoroutineStart.UNDISPATCHED) { shelf.awaitFirstScan() }.cancelAndJoin()
        }
        shelf.publish(listOf(1))
        withTimeout(5000) { shelf.awaitFirstScan() }
        assertEquals(listOf(1), shelf.books.value)
    }

    @Test fun homeAndOnlineDoNotRequestLibraryRows() {
        assertFalse(needsLibraryRows("home"))
        assertFalse(needsLibraryRows("online"))
        for (page in listOf("liked","recent","songlist","import")) assertTrue(needsLibraryRows(page))
    }

    @Test fun longQueueSurvivesMissingRowsReorderingAndRepeatIds() {
        val ids = List(10000) { it.toString() }
        val tracks = ids.associateWith { it.toInt() }
        assertEquals((0..9999).toList(), projectHomeQueue(ids, tracks))
        assertEquals(listOf(2,1,2), projectHomeQueue(listOf("2","gone","1","2"), tracks))
        assertEquals(listOf(1), projectHomeQueue(listOf("2","1"), tracks - "2"))
    }

    @Test fun largePhotoOrderKeepsDayTiesAndViewerTail() {
        val ids = List(10000) { it }
        val photos = orderedPhotoIds(ids) { if(it%5==0) null else "2026年2月${it%28+1}日" }
        val expected = ids.filter { it%5!=0 }.sortedByDescending { it%28 }
        assertEquals(expected.take(60), photos.take(60))
        assertEquals(expected,photos)
        assertEquals(listOf(3,2),orderedPhotoIds(listOf(1,2,3)){
            when(it){1->null;2->"2025年12月31日";else->"2026年1月1日"}
        })
    }

    @Test fun manyAlbumsUseOnePassAndPreserveTies() {
        val nodes = List(10000) { it }
        val visible = nodes.filterNot { it%7==0 }.toSet()
        var visits = 0
        val groups = groupVisibleMedia(nodes,visible,{it},{visits++;it%100},{(it%13).toLong()})
        assertEquals(nodes.size,visits)
        for(i in 0 until 100) assertEquals(
            nodes.filter { it in visible && it%100==i }.sortedByDescending { it%13 }, groups[i])
    }

    @Test fun shelfChoosesFirstStartedBookOnTie() {
        val ids=List(5000){it}
        assertEquals(1,mostRecentStarted(ids,{it>0},{42L}))
        assertEquals(4999,mostRecentStarted(ids,{true},{it.toLong()}))
        assertNull(mostRecentStarted(ids,{false},{0L}))
        assertEquals(3,mostRecentStarted(listOf(2,3),{true},{if(it==3) 2L else 1L}))
    }

    @Test fun oneBadCoverDoesNotPoisonNextBookOrSwallowCancellation() = runBlocking {
        assertNull(optionalBookArtwork<String> { throw IOException("broken cache") })
        assertEquals("next",optionalBookArtwork { "next" })
        try {
            optionalBookArtwork<String> { throw CancellationException("leaving") }
            fail("cancellation swallowed")
        } catch (_: CancellationException) { }
    }

    @Test fun rapidSwitchesConflateButKeepTrailingRefresh() = runBlocking {
        val owner=SupervisorJob()
        val resume=CompletableDeferred<Unit>()
        var calls=0
        val requests=RefreshRequests(CoroutineScope(owner),Dispatchers.Unconfined){
            calls++
            if(calls==1) resume.await()
        }
        try {
            requests.request()
            repeat(500){requests.request()}
            assertEquals(1,calls)
            resume.complete(Unit)
            assertEquals(2,calls)
        } finally { owner.cancelAndJoin() }
        requests.request()
        assertEquals(2,calls)
    }
}
