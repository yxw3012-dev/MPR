/* SPDX-License-Identifier: AGPL-3.0-or-later */
package app.infinity.mpvz.music

import java.io.ByteArrayInputStream
import java.io.EOFException
import java.io.InputStream
import okhttp3.OkHttpClient
import okhttp3.Protocol
import okhttp3.Request
import okhttp3.Response
import okhttp3.ResponseBody.Companion.toResponseBody
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class MusicMediaIntegrityTest {
  @get:Rule val folder = TemporaryFolder()
  private val data = ByteArray(100) { it.toByte() }
  private val http = OkHttpClient()

  private fun media(
    value: ByteArray = data, range: String? = null, tag: String? = null, directive: String? = null,
    length: Long = value.size.toLong(),
  ): MusicMedia {
    val request = Request.Builder().url("https://example.org/music").build()
    val response = Response.Builder().request(request).code(if (range == null) 200 else 206)
      .protocol(Protocol.HTTP_1_1).message("fixture").body(value.toResponseBody()).apply {
        range?.let { header("Content-Range", it) }
        tag?.let { header("ETag", it) }
        directive?.let { header("Cache-Control", it) }
      }.build()
    return MusicMedia(response, http.newCall(request), range == null, length, "audio/ogg")
  }

  @Test fun diskRequiresAnExplicitFreshnessGrant() {
    media().use {
      assertTrue(it.allowsCaching)
      assertFalse(it.allowsPersistentCache)
    }
    for (directive in listOf("no-store", "no-cache", "max-age=0", "no-store, max-age=120"))
      media(directive = directive).use { assertFalse(it.allowsPersistentCache) }
    media(directive = "max-age=120").use { assertTrue(it.allowsPersistentCache) }
  }

  private fun MusicRangeWindow.consume(value: MusicMedia, bytes: ByteArray = data) {
    capture(value, bytes.inputStream()).use { input ->
      val scratch = ByteArray(13)
      while (input.read(scratch, 2, 7) > 0) { /* deliberately unaligned */ }
    }
  }

  @Test fun httpFreshnessIsBoundedByOriginAgeAndConditionalAccess() {
    val time = 1_700_000_000_000L
    fun deadline(vararg headers: Pair<String, String>): Long {
      val builder = media().response.newBuilder().receivedResponseAtMillis(time).sentRequestAtMillis(time - 100)
      for ((key, value) in headers) builder.header(key, value)
      return MusicMediaLifetime.from(builder.build(), time).expires
    }
    val maxAge = "Cache-Control" to "private, max-age=60"
    assertEquals(time + 39_900, deadline(maxAge, "Age" to "20"))
    assertEquals(time + 50_000, deadline(maxAge, "Date" to "Tue, 14 Nov 2023 22:13:10 GMT"))
    assertEquals(time + 19_900, deadline("Expires" to "Tue, 14 Nov 2023 22:13:40 GMT"))
    assertEquals(time, deadline("Expires" to "0"))
    assertEquals(time, deadline("Cache-Control" to "must-revalidate"))
    assertEquals(time, deadline(maxAge, "Age" to "60"))
    assertEquals(time, deadline(maxAge, "Age" to "unknown"))
    assertEquals(time, deadline("Cache-Control" to "max-age=3600, no-store"))
    assertEquals(time + 86_400_000, deadline("Cache-Control" to "max-age=604800"))
  }

  @Test fun freshlyReadBytesNeverRenewTheirAbsoluteExpiryEvenAfterRestart() {
    val directory = folder.newFolder()
    var now = 1_700_000_000_000L
    fun cache() = MusicAudioCache(directory, clock = { now }) { 10_000 }
    val first = cache()
    val ticket = MusicCacheAdmission().apply { decide(true) }
    val lifetime = MusicMediaLifetime.local(now).limitedBy(now + 1_000)
    first.capture("id", data.inputStream(), data.size.toLong(), ticket, lifetime).use { it.readBytes() }
    now += 999
    val cached = requireNotNull(first.find("id"))
    assertTrue(first.available(cached))
    val restarted = cache()
    assertArrayEquals(data, restarted.find("id")!!.readBytes())
    assertArrayEquals(data, first.reuse(ticket) { it.readBytes() })
    now++
    var expired = false
    assertNull(restarted.find("id") { expired = true })
    assertTrue(expired)
    assertFalse(first.available(cached))
    assertNull(first.reuse(ticket) { it })
    assertFalse(cached.exists())
  }

  @Test fun expiredBeforeAdmissionAndClockRollbackDoNotPublishOrReplayMedia() {
    val directory = folder.newFolder()
    var now = 1_700_000_000_000L
    val cache = MusicAudioCache(directory, clock = { now }) { 10_000 }
    val pending = MusicCacheAdmission()
    val lifetime = MusicMediaLifetime(now, now + 500)
    cache.capture("id", data.inputStream(), data.size.toLong(), pending, lifetime).use { it.readBytes() }
    now += 500
    assertNull(cache.reuse(pending) { it })
    pending.decide(true)
    assertNull(cache.find("id"))
    assertTrue(directory.listFiles()!!.isEmpty())
    val granted = MusicCacheAdmission().apply { decide(true) }
    cache.capture("id", data.inputStream(), data.size.toLong(), granted).use { it.readBytes() }
    now--
    assertNull(cache.find("id"))
    val expired = cache.capture("stale", data.inputStream(), data.size.toLong(), granted, MusicMediaLifetime(now, now))
    assertArrayEquals(data, expired.use { it.readBytes() })
    assertNull(cache.find("stale"))
  }

  @Test fun ticketMemoryAndDelayedWindowWritersCannotServeExpiredGrants() {
    var now = 1_700_000_000_000L
    val expires = MusicMediaLifetime(now, now + 100)
    val window = MusicRangeWindow(64, clock = { now })
    window.capture(media(), data.inputStream(), lifetime = expires).use { it.readBytes() }
    assertNotNull(window.slice("bytes=90-"))
    val pending = MusicRangeWindow(64, clock = { now })
    val writer = pending.capture(media(), data.inputStream(), lifetime = expires)
    now += 100
    writer.use { it.readBytes() }
    assertNull(pending.slice("bytes=90-"))
    assertNull(window.slice("bytes=90-"))
    now--
    assertNull(window.slice("bytes=90-"))
  }

  @Test fun wholeWindowIsOnlyForAuthorizedSmallFilesDuringIndexProbes() {
    val window = MusicRangeWindow(28) { 100 }
    val value = media()
    window.capture(value, data.inputStream(), allowFull = true).use { it.readBytes() }
    assertArrayEquals(data.copyOfRange(20, 100), window.slice("bytes=20-")!!.input.readBytes())
    assertArrayEquals(data, window.slice("bytes=0-")!!.input.readBytes())
    window.started()
    assertNull(window.slice("bytes=0-"))
    window.capture(value, data.inputStream(), allowFull = true).use { it.readBytes() }
    assertNull(window.slice("bytes=0-"))
    assertNotNull(window.slice("bytes=72-"))
    for (sample in listOf(media(directive = "no-store"), media(directive = "no-cache"),
      value.copy(mime = "audio/flac"))) {
      val blocked = MusicRangeWindow(28) { 100 }
      blocked.capture(sample, data.inputStream(), allowFull = true).use { it.readBytes() }
      assertNull(blocked.slice("bytes=0-"))
    }
    val low = MusicRangeWindow(28) { 99 }
    low.capture(value, data.inputStream(), allowFull = true).use { it.readBytes() }
    assertNull(low.slice("bytes=0-"))
    assertNotNull(low.slice("bytes=72-"))
    val late = MusicRangeWindow(28) { 100 }
    late.capture(value, data.inputStream(), allowFull = true).use {
      it.read()
      late.started()
      it.readBytes()
    }
    assertNull(late.slice("bytes=0-"))
  }

  @Test fun boundedSuffixCanOnlyServeCompletelyReceivedByteRanges() {
    val window = MusicRangeWindow(28)
    window.consume(media(), data.copyOf(99))
    assertNull(window.slice("bytes=-5"))
    window.consume(media(data.copyOf(50), "bytes 0-49/100"), data.copyOf(50))
    assertNull(window.slice("bytes=0-8"))
    window.consume(media())
    assertNull(window.slice("bytes=71-"))
    assertNull(window.slice("bytes=1-4,99-"))
    assertArrayEquals(data.copyOfRange(72, 100), window.slice("bytes=-28")!!.input.readBytes())
    assertArrayEquals(data.copyOfRange(74, 81), window.slice("bytes=74-80")!!.input.readBytes())
    val concurrent = window.slice("bytes=90-")!!
    window.close()
    assertNull(window.slice("bytes=90-"))
    assertArrayEquals(data.copyOfRange(90, 100), concurrent.input.readBytes())
  }

  @Test fun onlyOneWriterAndNoLatePublicationAfterClose() {
    val window = MusicRangeWindow()
    val open = window.capture(media(), data.inputStream())
    assertEquals(0, open.read())
    window.consume(media())
    assertNull(window.slice("bytes=0-"))
    window.close()
    open.use { it.readBytes() }
    assertNull(window.slice("bytes=0-"))
  }

  @Test fun changedMediaOrCacheRestrictionsInvalidateExistingSuffix() {
    for (changed in listOf(media(tag = "different"), media(length = 99))) {
      val window = MusicRangeWindow()
      window.consume(media(tag = "v1"))
      assertNotNull(window.slice("bytes=95-"))
      val failure = assertThrows(MusicResolutionException::class.java) { window.consume(changed) }
      assertEquals(MusicFailureKind.EXPIRED, failure.kind)
      assertNull(window.slice("bytes=95-"))
    }
    for (directive in listOf("no-store", "no-cache", "private, max-age=0")) {
      val window = MusicRangeWindow()
      window.consume(media())
      window.consume(media(directive = directive))
      assertNull(window.slice("bytes=10-"))
    }
  }

  @Test fun aSinglePartialResponseCanPrimeTheTailWithoutInventingThePrefix() {
    val window = MusicRangeWindow()
    val tail = data.copyOfRange(90, 100)
    window.consume(media(tail, "bytes 90-99/100"), tail)
    assertNull(window.slice("bytes=89-"))
    assertEquals(100L, window.slice("bytes=90-")!!.total)
    assertArrayEquals(tail, window.slice("bytes=-10")!!.input.readBytes())
  }

  @Test fun boundedAndUnknownSizeRangeResponsesAreValidatedBeforeSelection() {
    assertEquals(true to true, validateMusicRange("bytes=0-", 200, null, 100))
    assertEquals(true to true, validateMusicRange("bytes=0-100", 200, null, 100))
    assertEquals(false to false, validateMusicRange("bytes=-10", 206, "bytes 90-99/100", 10))
    assertEquals(false to false, validateMusicRange("bytes=2-6", 206, "bytes 2-6/*", -1))
    assertEquals(true to true, validateMusicRange("bytes=0-", 206, "bytes 0-99/100", 100))
    listOf<() -> Unit>(
      { validateMusicRange("bytes=0-8", 200, null, 100) },
      { validateMusicRange("bytes=0-8", 206, "bytes 0-9/*", 10) },
      { validateMusicRange("bytes=-9", 206, "bytes 1-9/*", 9) },
      { validateMusicRange(null, 206, "bytes 0-8/100", 9) },
      { validateMusicRange("bytes=1-10", 206, "bytes 1-9/10", 10) },
      { validateMusicRange("bytes=0-100", 206, "bytes 0-100/100", 101) },
      { validateMusicRange("bytes=28-", 206, "bytes 0-71/100", 72) },
      { validateMusicRange("bytes=0-", 206, "bytes 0-9223372036854775807/*", -1) },
    ).forEach { check ->
      assertEquals(MusicFailureKind.RANGE, assertThrows(MusicResolutionException::class.java) { check() }.kind)
    }
  }

  @Test fun truncatedStreamKeepsTransportEvidenceAndConsumerCloseIsNotAFailure() {
    val trace = MusicPlaybackTrace()
    var interrupted = 0
    var released = 0
    fun stream(): InputStream = media(length = 200).stream(trace, { released++ }) { interrupted++ }
    assertThrows(EOFException::class.java) { stream().use { it.readBytes() } }
    stream().use { it.read() }
    assertEquals(1, interrupted)
    assertEquals(2, released)
    val events = trace.report(MusicResult.FAILED).events
    assertEquals(MusicFailureKind.STREAM_INTERRUPTED, events.first().error?.kind)
    assertTrue(events.first().detail.contains("read=100 expected=200"))
    assertEquals(MusicPlaybackOutcome.SKIPPED, events.last().outcome)
  }

  @Test fun reusableCompleteFileCannotSurviveSupersessionOrInvalidation() {
    val cache = MusicAudioCache(folder.newFolder()) { 10_000L }
    val first = MusicCacheAdmission()
    val other = MusicCacheAdmission()
    cache.capture("A", data.inputStream(), 100, first).use { it.readBytes() }
    assertArrayEquals(data, cache.reuse(first) { it.readBytes() })
    assertNull(cache.reuse(other) { it })
    cache.capture("A", data.inputStream(), 100, other).use { it.readBytes() }
    first.decide(true)
    assertNull(cache.reuse(first) { it })
    assertNull(cache.find("A"))
    other.decide(true)
    assertArrayEquals(data, cache.reuse(other) { it.readBytes() })
    cache.invalidate("A")
    assertNull(cache.reuse(other) { it })
    var deferred: (() -> Unit)? = null
    val failed = MusicCacheAdmission { deferred = it }
    cache.capture("B", data.inputStream(), 100, failed).use { it.readBytes() }
    failed.decide(false)
    assertNull(cache.reuse(failed) { it })
    requireNotNull(deferred).invoke()
    assertNull(cache.find("B"))
  }

  @Test fun admissionRequiresContentAndPlaybackInEitherOrder() {
    val cache = MusicAudioCache(folder.newFolder()) { 200 }
    val first = MusicCacheAdmission()
    cache.capture("A", data.inputStream(), 100, first).use { it.readBytes() }
    assertNull(cache.find("A"))
    first.decide(true)
    assertArrayEquals(data, cache.find("A")!!.readBytes())
    val other = MusicCacheAdmission()
    other.decide(true)
    cache.capture("B", data.inputStream(), 100, other).use { it.readBytes() }
    assertNotNull(cache.find("B"))
    val failure = MusicCacheAdmission()
    cache.capture("C", data.inputStream(), 100, failure).use { it.readBytes() }
    failure.decide(false)
    failure.decide(true)
    assertNull(cache.find("C"))
    cache.invalidate("B")
    assertNull(cache.find("B"))
    assertNotNull(cache.find("A"))
  }

  @Test fun partialOversizeChunkedAndExpiredWritesCanNeverResurrectAClearedCache() {
    var bytes = 100L
    val directory = folder.newFolder()
    val cache = MusicAudioCache(directory) { bytes }
    val granted = MusicCacheAdmission().apply { decide(true) }
    for (length in listOf(-1L, 0L, 10L, 101L)) {
      cache.capture("A", ByteArrayInputStream(data), length, granted).use { it.readBytes() }
      assertNull(cache.find("A"))
    }
    cache.capture("partial", data.inputStream(), 100, granted).use { it.read() }
    assertNull(cache.find("partial"))
    val pending = MusicCacheAdmission()
    cache.capture("A", data.inputStream(), 100, pending).use { it.readBytes() }
    cache.clear()
    pending.decide(true)
    assertNull(cache.find("A"))
    cache.capture("other", data.inputStream(), 100, granted).use { it.readBytes() }
    bytes = 0
    cache.trim()
    assertTrue(directory.listFiles()!!.isEmpty())
  }

  @Test fun oldEvictionAndDeferredAdmissionCannotOverwriteOrRemoveNewBytes() {
    val directory = folder.newFolder()
    val cache = MusicAudioCache(directory) { 1024 }
    val actions = mutableListOf<() -> Unit>()
    val pending = MusicCacheAdmission { actions += it }
    cache.capture("same", data.inputStream(), 100, pending).use { it.readBytes() }
    pending.decide(true)
    cache.invalidate("same") { actions += it }
    assertNull(cache.find("same"))
    val newer = data.copyOf().also { it[it.lastIndex] = 42 }
    val allowed = MusicCacheAdmission().apply { decide(true) }
    cache.capture("same", newer.inputStream(), 100, allowed).use { it.readBytes() }
    assertEquals(2, actions.size)
    actions.reversed().forEach { it() }
    assertArrayEquals(newer, cache.find("same")!!.readBytes())
    cache.invalidate("same") { actions += it }
    assertNull(cache.find("same"))
    // A refresh may start while the failed local file is still awaiting deletion.
    cache.capture("same", data.inputStream(), 100, allowed).use { it.readBytes() }
    actions.last()()
    assertArrayEquals(data, cache.find("same")!!.readBytes())
    assertEquals(1, directory.listFiles()!!.size)
  }

  @Test fun failureRevokesACompleteTransferWhoseCommitWasQueued() {
    val cache = MusicAudioCache(folder.newFolder()) { 1024 }
    var save: (() -> Unit)? = null
    val granted = MusicCacheAdmission { save = it }
    cache.capture("key", data.inputStream(), 100, granted).use { it.readBytes() }
    granted.decide(true)
    cache.invalidate("key")
    requireNotNull(save)()
    assertNull(cache.find("key"))
  }
}
