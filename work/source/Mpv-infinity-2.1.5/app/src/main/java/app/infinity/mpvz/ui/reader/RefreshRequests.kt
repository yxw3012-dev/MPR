package app.infinity.mpvz.ui.reader

import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.launch

/** One owner, one running scan, at most one follow-up for changes during a scan. */
internal class RefreshRequests(
    scope: CoroutineScope,
    dispatcher: CoroutineDispatcher,
    scan: suspend () -> Unit,
) {
    private val requests = Channel<Unit>(Channel.CONFLATED)
    init {
        scope.launch(dispatcher) {
            for (request in requests) scan()
        }.invokeOnCompletion { requests.close() }
    }
    fun request() { requests.trySend(Unit) }
}

/** The initial empty StateFlow value is not a scan result. An actual empty scan
 * must wake collectors too, even though StateFlow suppresses equal emissions. */
internal class ScannedShelf<T> {
    val books = kotlinx.coroutines.flow.MutableStateFlow<List<T>>(emptyList())
    private val firstScan = kotlinx.coroutines.CompletableDeferred<Unit>()

    fun publish(rows: List<T>) {
        books.value = rows
        firstScan.complete(Unit)
    }

    suspend fun awaitFirstScan() = firstScan.await()
}
