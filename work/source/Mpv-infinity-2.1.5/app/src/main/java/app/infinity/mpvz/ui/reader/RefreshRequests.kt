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
