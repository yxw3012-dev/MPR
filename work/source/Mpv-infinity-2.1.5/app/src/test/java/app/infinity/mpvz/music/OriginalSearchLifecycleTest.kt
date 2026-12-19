/* SPDX-License-Identifier: AGPL-3.0-or-later */
package app.infinity.mpvz.music

import kotlinx.coroutines.*
import kotlinx.coroutines.flow.filterNotNull
import kotlinx.coroutines.flow.first
import org.junit.Assert.*
import org.junit.Test

class OriginalSearchLifecycleTest {
    private fun song(p: String, id: String, artist: String = "甲") = OnlineSong(p, id, "同名歌", artist)
    private val tx = song("tx", "a")
    private val wy = song("wy", "b")
    private val kg = song("kg", "c")
    private val cover = song("tx", "d", "乙")

    // Public methods run sequentially on the caller's event loop, like the VM on Main.
    // A separate cancellable Job prevents a failed assertion from leaving a resolver alive.
    private fun lifecycle(block: suspend CoroutineScope.(OriginalSearch) -> Unit) = runBlocking {
        val owner = CoroutineScope(coroutineContext + SupervisorJob())
        try { withTimeout(5_000) { block(owner, OriginalSearch(owner)) } }
        finally { owner.cancel() }
    }
    private suspend fun OriginalSearch.card() = ui.filterNotNull().first()
    private suspend fun CoroutineScope.drain() { coroutineContext.job.children.toList().joinAll() }

    @Test fun sourceDefaultMenuAndExplicitSelectionAreIndependentAndQueueOnlyRemovesExactVersions() = lifecycle { search ->
        val sameIdDifferentProvider = song("bili", tx.id, "乙")
        val rows = listOf(cover, kg, sameIdDifferentProvider, wy, tx)
        search.start("同名歌", "all", OriginalResolver { _, _ -> OriginalMatch(listOf(kg, tx, wy)) })
        val original = search.card()
        assertEquals(listOf(wy, tx, kg), original.sources)
        assertEquals(tx, original.current)
        assertEquals(listOf(tx, cover, sameIdDifferentProvider), original.queue(rows))
        search.choose(original.generation, "bili")
        assertEquals(tx, search.ui.value!!.current)
        search.choose(original.generation, "kg")
        assertEquals(listOf(kg, cover, sameIdDifferentProvider), search.ui.value!!.queue(rows))
        assertEquals(listOf(cover, kg, sameIdDifferentProvider, wy, tx), rows)
    }

    @Test fun singlePlatformAndMissingDefaultNeverSelectAnotherSource() = lifecycle { search ->
        val match = OriginalResolver { _, _ -> OriginalMatch(listOf(kg, wy)) }
        search.start("同名歌", "all", match)
        assertEquals(wy, search.card().current)
        search.start("同名歌", "kg", match)
        assertEquals(listOf(kg), search.card().sources)
        search.start("同名歌", "tx", match)
        drain()
        assertNull(search.ui.value)
    }

    @Test fun conflictingIdsForOnePlatformCannotHideAnyRow() = lifecycle { search ->
        search.start("同名歌", "all", OriginalResolver { _, _ -> OriginalMatch(listOf(tx, wy, cover)) })
        drain()
        assertNull(search.ui.value)
    }

    @Test fun nonSongsAndIncompleteOrUnconfiguredSourcesCannotBecomeCards() = lifecycle { search ->
        val invalid = listOf(tx.copy(kind = "mv"), wy.copy(id = ""), kg.copy(artist = ""), cover.copy(title = ""),
            song("other", "a"))
        search.start("同名歌","all", OriginalResolver { _, _ -> OriginalMatch(invalid) })
        drain()
        assertNull(search.ui.value)
    }

    @Test fun unsupportedScopeAndBlankQueryNeverStartNetwork() = lifecycle { search ->
        val called = CompletableDeferred<Unit>()
        val resolver = OriginalResolver { _, _ -> called.complete(Unit); OriginalMatch(listOf(wy)) }
        search.start("同名歌", "bili", resolver)
        search.start(" ", "all", resolver)
        drain()
        assertNull(search.ui.value)
        assertFalse(called.isCompleted)
    }

    @Test fun lateUncooperativeResultAndOldPickerCannotOverwriteNewGeneration() = lifecycle { search ->
        val entered = CompletableDeferred<Unit>()
        val release = CompletableDeferred<Unit>()
        search.start("旧查询", "all", OriginalResolver { _, _ ->
            entered.complete(Unit)
            withContext(NonCancellable) { release.await() }
            OriginalMatch(listOf(tx))
        })
        try {
            entered.await()
            search.start("新查询", "all", OriginalResolver { _, _ -> OriginalMatch(listOf(kg, wy)) })
            val fresh = search.card()
            release.complete(Unit)
            drain()
            search.choose(fresh.generation - 1, "kg")
            assertEquals("新查询", search.ui.value!!.query)
            assertEquals(wy, search.ui.value!!.current)
        } finally { release.complete(Unit) }
    }

    @Test fun clearingCancelsWorkAndProviderFailureLeavesCardHidden() = lifecycle { search ->
        val entered = CompletableDeferred<Unit>()
        val stopped = CompletableDeferred<Unit>()
        search.start("旧查询", "all", OriginalResolver { _, _ ->
            try { entered.complete(Unit); awaitCancellation() } finally { stopped.complete(Unit) }
        })
        entered.await()
        search.clear()
        stopped.await()
        assertNull(search.ui.value)
        search.start("新查询", "all", OriginalResolver { _, _ -> throw java.io.IOException("not available") })
        drain()
        assertNull(search.ui.value)
    }
}
