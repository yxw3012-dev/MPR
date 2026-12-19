/* SPDX-License-Identifier: AGPL-3.0-or-later */
package app.infinity.mpvz.music

import kotlinx.coroutines.*
import kotlinx.coroutines.flow.*

internal val menuOrder = listOf("wy","tx","kg")
private val playOrder = listOf("tx","wy","kg")

internal const val ORIGINAL_LOOKUP_TIMEOUT_MS = 20_000L

/** Explicit "all platforms" scopes the query itself; the playback fallback switch does not. */
internal fun originalLookupAllowed(platform: String, crossPlatformPlayback: Boolean): Boolean =
    platform == "all" || crossPlatformPlayback && platform in setOf("wy", "tx")

internal data class OriginalRecording(val title: String, val artist: String)

internal enum class OriginalAvailability(val label: String) {
    PLAYABLE(""), UNAVAILABLE("暂不可播放"), UNVERIFIED("播放资格待核实"),
}

internal data class OriginalSource(val song: OnlineSong, val availability: OriginalAvailability)

/** A known identity can stay in the picker without authorizing playback or replacing ordinary results. */
internal fun originalMetadataOptions(
    metadataOnly: List<OriginalSource>, playable: List<OnlineSong>, platform: String,
): List<OriginalSource> = metadataOnly
    .filter { candidate ->
        val song = candidate.song
        candidate.availability != OriginalAvailability.PLAYABLE && song.kind == "song" &&
            song.platform in menuOrder && (platform == "all" || song.platform == platform) &&
            song.id.isNotBlank() && song.title.isNotBlank() && song.artist.isNotBlank() &&
            playable.none { it.platform == song.platform }
    }
    .groupBy { it.song.platform }.values.mapNotNull { it.distinct().singleOrNull() }
    .sortedBy { menuOrder.indexOf(it.song.platform) }

/** The resolver must return only verified, equivalent tracks with complete native raw data. */
internal data class OriginalMatch(
    val songs: List<OnlineSong>,
    val portrait: String = "",
    // Identity evidence is independent from the anonymous catalog's playback grant flags.
    val recording: OriginalRecording? = null,
    val metadataOnly: List<OriginalSource> = emptyList(),
)

internal fun interface OriginalResolver {
    suspend fun resolve(query: String, platform: String): OriginalMatch?
}

internal data class OriginalUi(
    val generation: Long, val query: String, val platform: String,
    val sources: List<OnlineSong>, val portrait: String, val chosen: String? = null,
    val metadataOnly: List<OriginalSource> = emptyList(),
) {
    init { require(sources.isNotEmpty()) { "An original card needs at least one playable source" } }

    val sourceOptions = (sources.map { OriginalSource(it, OriginalAvailability.PLAYABLE) } +
        originalMetadataOptions(metadataOnly, sources, platform))
        .sortedBy { menuOrder.indexOf(it.song.platform) }
    val selectedSource: OriginalSource get() = sourceOptions.firstOrNull { it.song.platform == chosen }
        ?: sourceOptions.filter { it.availability == OriginalAvailability.PLAYABLE }
            .minBy { playOrder.indexOf(it.song.platform) }
    val current: OnlineSong get() = selectedSource.song
    val canPlayCurrent: Boolean get() = selectedSource.availability == OriginalAvailability.PLAYABLE
    val keys: Set<String> get() = if (canPlayCurrent) sources.mapTo(hashSetOf()) { it.key } else emptySet()
    /** Prefer the exact ordinary row payload without ever upgrading metadata-only playability. */
    fun withNativeRows(rows: List<OnlineSong>): OriginalUi {
        val confirmedKeys = sourceOptions.mapTo(hashSetOf()) { it.song.key }
        val matches = rows.asSequence().filter { it.kind == "song" && it.key in confirmedKeys }.associateBy { it.key }
        if (matches.isEmpty()) return this
        return copy(sources = sources.map { matches[it.key] ?: it },
            metadataOnly = metadataOnly.map { it.copy(song = matches[it.song.key] ?: it.song) })
    }
    fun queue(rows: List<OnlineSong>): List<OnlineSong> {
        if (!canPlayCurrent) return rows
        val cardKeys = sourceOptions.mapTo(hashSetOf()) { it.song.key }
        return listOf(rows.firstOrNull { it.kind == "song" && it.key == current.key } ?: current) +
            rows.filterNot { it.key in cardKeys }
    }
}

/** Called on Main; a separate lifetime from page requests and playback jobs. */
internal class OriginalSearch(private val scope: CoroutineScope) {
    private val state = MutableStateFlow<OriginalUi?>(null)
    val ui = state.asStateFlow()
    private var job: Job? = null
    private var epoch = 0L
    fun clear() {
        epoch++
        job?.cancel()
        job = null
        state.value = null
    }
    fun choose(generation: Long, platform: String) {
        val old = state.value ?: return
        if (generation==epoch && old.sourceOptions.any { it.song.platform==platform })
            state.value = old.copy(chosen=platform)
    }
    fun start(q: String, platform: String, resolver: OriginalResolver?) {
        clear()
        if (resolver==null || q.isBlank() || platform !in listOf("all","tx","wy","kg")) return
        val id = epoch
        job = scope.launch {
            val match = try {
                withTimeoutOrNull(ORIGINAL_LOOKUP_TIMEOUT_MS) {
                    withContext(Dispatchers.IO) { resolver.resolve(q,platform) }
                }
            } catch (e: CancellationException) { throw e }
              catch (_: Exception) { null } ?: return@launch
            ensureActive()
            if (epoch!=id) return@launch
            val candidates = match.songs.filter {
                it.kind=="song" && it.platform in menuOrder && (platform=="all" || platform==it.platform)
                  && it.id.isNotBlank() && it.title.isNotBlank() && it.artist.isNotBlank()
            }.distinctBy { it.key }
            if (candidates.isEmpty() || candidates.distinctBy { it.platform }.size != candidates.size) return@launch
            val sorted = candidates.sortedBy { menuOrder.indexOf(it.platform) }
            state.value = OriginalUi(id,q,platform,sorted,match.portrait,metadataOnly=match.metadataOnly)
        }
    }
}

/** Public metadata only; no user identifiers, media URLs, lyrics or cookies in keys. */
internal data class OriginalCacheKey(
    val title: String, val platform: String, val accountRevision: Long, val configRevision: Long,
    val locale: String, val rules: Int = 4,
)

/** Identical callers share the request; the last waiter to leave cancels the underlying HTTP work. */
internal class OriginalLookupCache(
    private val scope: CoroutineScope,
    private val nowMs: ()->Long = { System.nanoTime() / 1_000_000L },
) {
    private data class CacheValue(val untilMs: Long, val match: OriginalMatch?)
    private class Flight(val task: Deferred<OriginalMatch?>, var waiters: Int=0, var stored:Boolean=false)
    private val lock = Any()
    private val values = object : LinkedHashMap<OriginalCacheKey,CacheValue>(100,.75f,true) {
        override fun removeEldestEntry(eldest: MutableMap.MutableEntry<OriginalCacheKey,CacheValue>?): Boolean = size > 100
    }
    private val flights = mutableMapOf<OriginalCacheKey,Flight>()

    suspend fun get(key: OriginalCacheKey, fetch: suspend ()->OriginalMatch?): OriginalMatch? {
        currentCoroutineContext().ensureActive()
        val flight = synchronized(lock) {
            val entry = values[key]
            if (entry!=null && nowMs()<entry.untilMs) return entry.match
            if (entry!=null) values.remove(key)
            val shared = flights.getOrPut(key) { Flight(scope.async(start=CoroutineStart.LAZY) { fetch() }) }
            shared.waiters++
            shared
        }
        try {
            val match = flight.task.await() // provider failures and cancellation never enter the cache
            currentCoroutineContext().ensureActive()
            synchronized(lock) {
                if (flights[key] === flight && !flight.stored) {
                    val ttlMs = if (match==null || match.songs.isEmpty()) 60_000L else 30L*60_000L
                    values[key] = CacheValue(nowMs()+ttlMs, match)
                    flight.stored = true
                }
            }
            return match
        } finally {
            val abandoned = synchronized(lock) {
                flight.waiters--
                if (flight.waiters==0 && flights[key] === flight) {
                    flights.remove(key)
                    !flight.task.isCompleted
                } else false
            }
            if (abandoned) flight.task.cancel()
        }
    }
}
