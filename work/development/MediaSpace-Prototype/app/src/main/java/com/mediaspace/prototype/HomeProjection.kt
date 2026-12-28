package com.mediaspace.prototype

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive

/** Keep the order (including repeated IDs) used by the player. */
fun <T : Any> projectHomeQueue(ids: List<String>, tracks: Map<String,T>): List<T> =
    ids.mapNotNull(tracks::get)

fun needsLibraryRows(route: String): Boolean = route != "home" && route != "online"

/** maxByOrNull keeps the first item on a tie, like stable descending sort. */
fun mostRecentStarted(ids: List<Int>, started: (Int) -> Boolean, time: (Int) -> Long): Int? =
    ids.asSequence().filter(started).maxByOrNull(time)

private val dateDigits = Regex("\\d+")

internal fun photoDate(id: Int, text: String): DatedPhoto {
    val fields = dateDigits.findAll(text).iterator()
    fun next() = if (fields.hasNext()) fields.next().value.toIntOrNull() ?: 0 else 0
    return DatedPhoto(id, next(), next(), next())
}

internal val photoOrder = compareByDescending<DatedPhoto> { it.year }
    .thenByDescending { it.month }.thenByDescending { it.day }

/** The viewer needs the complete order, even when the mosaic only draws 60. */
fun orderedPhotoIds(ids: List<Int>, date: (Int) -> String?): List<Int> =
    ids.mapNotNull { id -> date(id)?.let { photoDate(id, it) } }
        .sortedWith(photoOrder).map { it.id }

/** A collapsing row and its replacement can briefly refer to the same track.
 * Keep the first position for lazy keys. Playback still receives the unmodified queue.
 */
fun uniqueLibraryRows(ids: List<String>): List<String> = ids.distinct()

/** CoverFlow only previews the adjacent pair. Match its preference for slot 1
 * on repeated IDs, without formatting every intervening song on pointer down. */
fun coverWindow(queue: List<LocalAudioTrack>, currentId: String?): List<Int> {
    if (currentId == null || queue.size < 2) return emptyList()
    val center = if (queue[1].id == currentId) 1 else queue.indexOfFirst { it.id == currentId }
    if (center < 0) return emptyList()
    return listOf(if (center == 0) queue.lastIndex else center - 1, center, (center + 1) % queue.size)
}

suspend fun <T> optionalArtwork(load: suspend () -> T?): T? =
  try { load() }
  catch (cancelled: CancellationException) { throw cancelled }
  catch (_: Exception) { currentCoroutineContext().ensureActive(); null }

/** An allocation failure is not a cache miss. Do not immediately recover and decode again. */
suspend fun <T> loadArtworkPreview(
  decode: suspend () -> T?,
  recover: suspend () -> T?,
  releaseCache: () -> Unit,
): T? = try {
  optionalArtwork(decode) ?: optionalArtwork(recover)
} catch (_: OutOfMemoryError) {
  releaseCache()
  currentCoroutineContext().ensureActive()
  null
}
