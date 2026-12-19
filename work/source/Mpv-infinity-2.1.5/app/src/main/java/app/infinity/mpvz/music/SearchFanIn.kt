/* SPDX-License-Identifier: AGPL-3.0-or-later */
package app.infinity.mpvz.music

import kotlinx.coroutines.*
import kotlinx.coroutines.channels.Channel

internal typealias SearchBatch = Triple<List<OnlineSong>, Boolean, String?>

/** Each worker sends one terminal batch. The parent is the sole writer. */
internal suspend fun collectSearchBatches(
    platforms: List<String>,
    firstPage: ((List<OnlineSong>) -> Unit)?,
    fetch: suspend (String) -> SearchBatch,
): List<SearchBatch> = coroutineScope {
    if (firstPage == null) return@coroutineScope platforms.map { async { fetch(it) } }.awaitAll()
    val inbox = Channel<SearchBatch>(platforms.size)
    platforms.forEach { platform ->
        launch {
            try {
                inbox.send(fetch(platform))
            } catch (e: CancellationException) {
                // A provider can cancel itself while the parent is still active.
                inbox.close(e)
                throw e
            }
        }
    }
    val batches = mutableListOf<SearchBatch>()
    val rows = linkedMapOf<String, OnlineSong>()
    fun accept(batch: SearchBatch) {
        batches.add(batch)
        for (song in batch.first) if (song.key !in rows) rows[song.key] = song
    }
    while (batches.size < platforms.size) {
        val before = rows.size
        accept(inbox.receive())
        while (true) accept(inbox.tryReceive().getOrNull() ?: break)
        ensureActive()
        if (rows.size != before) firstPage(rows.values.toList())
    }
    batches
}
