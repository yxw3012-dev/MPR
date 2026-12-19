/* SPDX-License-Identifier: AGPL-3.0-or-later */
package app.infinity.mpvz.music

import kotlinx.coroutines.*
import org.junit.Assert.*
import org.junit.Test

class ProgressiveSearchBatchesTest {
    @Test fun firstRowsAreUsableBeforeSlowProviderAndSnapshotsNeverMutate() = runBlocking {
        withTimeout(5_000) {
            val fast = OnlineSong("tx", "1", "同名", "甲")
            val other = OnlineSong("wy", "1", "同名", "乙")
            val duplicate = fast.copy(title = "later metadata")
            val release = CompletableDeferred<Unit>()
            val first = CompletableDeferred<List<OnlineSong>>()
            val snapshots = mutableListOf<List<OnlineSong>>()
            val pending = async {
                collectSearchBatches(listOf("wy", "tx"), { rows -> snapshots.add(rows); first.complete(rows) }) {
                    if (it == "wy") { release.await(); Triple(listOf(duplicate, other), true, null) }
                    else Triple(listOf(fast, fast), false, null)
                }
            }
            val start = first.await()
            assertEquals(listOf(fast), start)
            assertFalse(pending.isCompleted)
            release.complete(Unit)
            val batches = pending.await()
            assertTrue(batches.any { it.second })
            assertEquals(listOf(listOf(fast), listOf(fast, other)), snapshots)
            assertEquals(listOf(fast), start)
        }
    }

    @Test fun unsuccessfulAndEmptyBatchesRemainDistinctWithoutPublishingEmptyFrames() = runBlocking {
        val snapshots = mutableListOf<List<OnlineSong>>()
        val out = collectSearchBatches(listOf("wy", "tx"), snapshots::add) { platform ->
            Triple(emptyList(), false, if (platform == "wy") "temporarily unavailable" else null)
        }
        assertEquals(2, out.size)
        assertEquals(listOf("temporarily unavailable"), out.mapNotNull { it.third })
        assertTrue(snapshots.isEmpty())
    }

    @Test fun backgroundResolutionOrPaginationKeepsConfiguredOrder() = runBlocking {
        withTimeout(5_000) {
            val completedFast = CompletableDeferred<Unit>()
            val result = collectSearchBatches(listOf("wy", "tx"), null) { platform ->
                if (platform == "wy") completedFast.await() else completedFast.complete(Unit)
                Triple(listOf(OnlineSong(platform, "1", "同名", "甲")), false, null)
            }
            assertEquals(listOf("wy", "tx"), result.map { it.first.single().platform })
        }
    }

    @Test fun cancellingAQueryCancelsEveryProviderWithoutAFinalPreview() = runBlocking {
        withTimeout(5_000) {
            val entered = List(2) { CompletableDeferred<Unit>() }
            val left = List(2) { CompletableDeferred<Unit>() }
            val snapshots = mutableListOf<List<OnlineSong>>()
            val sources = listOf("wy", "tx")
            val pending = launch {
                collectSearchBatches(sources, snapshots::add) { platform ->
                    val i = sources.indexOf(platform)
                    try { entered[i].complete(Unit); awaitCancellation() } finally { left[i].complete(Unit) }
                }
            }
            entered.awaitAll()
            pending.cancelAndJoin()
            assertTrue(left.all { it.isCompleted })
            assertTrue(snapshots.isEmpty())
        }
    }
}
