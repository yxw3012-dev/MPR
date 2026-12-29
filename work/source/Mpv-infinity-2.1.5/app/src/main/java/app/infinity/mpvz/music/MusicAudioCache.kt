/* SPDX-License-Identifier: AGPL-3.0-or-later */
package app.infinity.mpvz.music

import java.io.File
import java.io.FileOutputStream
import java.io.FilterInputStream
import java.io.IOException
import java.io.InputStream
import java.security.MessageDigest
import java.util.UUID
import java.util.concurrent.ConcurrentHashMap

internal fun validMusicDownload(file: File, expected: Long): Boolean {
  if (!file.isFile) return false
  val length = file.length()
  return length > 0 && (expected <= 0 || length == expected)
}

/** A complete transfer and confirmed playback can arrive in either order. */
internal class MusicCacheAdmission(
  private val publishIfCurrent: (() -> Unit) -> Boolean = { it(); true },
  private val dispatch: (() -> Unit) -> Unit = { it() },
) {
  internal val owner = Any()
  @Volatile private var decision: Boolean? = null
  internal val rejected get() = decision == false
  private var pending: ((Boolean) -> Unit)? = null

  // Re-check tickets/revisions at disk publication, even after deferred dispatch.
  internal fun publish(action: () -> Unit): Boolean = publishIfCurrent(action)

  fun finished(action: (Boolean) -> Unit) {
    val ready = synchronized(this) { decision.also { if (it == null) pending = action } }
    if (ready != null) action(ready)
  }

  fun decide(accepted: Boolean) {
    val action = synchronized(this) {
      if (decision != null) return
      decision = accepted
      pending.also { pending = null }
    }
    if (action != null) dispatch { action(accepted) }
  }
}

/** Disposable, versioned audio only. Neither clear nor invalidation touches user downloads. */
class MusicAudioCache(
  private val directory: File,
  private val clock: () -> Long = System::currentTimeMillis,
  private val capacity: () -> Long,
) {
  // Only live writes and pending evictions have an owner. Replacement, clearing and even a
  // delayed dispatcher callback can no longer commit or remove a different recording generation.
  private class Operation(val deleting: Boolean)
  private val active = ConcurrentHashMap<String, Operation>()
  private class Recording(
    val identity: String, val owner: Any, val length: Long, var file: File, var writing: Operation?,
    val lifetime: MusicMediaLifetime,
  )
  // Only the current ticket can request a seek into its complete transfer before admission.
  // No extra bytes or descriptors are retained. Open under the same lock as promote and evict.
  private var recording: Recording? = null

  @Synchronized internal fun <T : Any> reuse(admission: MusicCacheAdmission, open: (File) -> T): T? {
    val current = recording ?: return null
    if (!current.lifetime.valid(clock()) || admission.rejected ||
      current.owner !== admission.owner || current.length > capacity() ||
      active[current.identity] !== current.writing || current.file.length() != current.length) return null
    return try { open(current.file) } catch (_: IOException) { null }
  }

  private fun key(identity: String) = MessageDigest.getInstance("SHA-256")
    .digest(identity.toByteArray()).joinToString("") { "%02x".format(it) }

  // One cache instance owns this directory. Consult the disk again after system cache eviction.
  private val index by lazy(LazyThreadSafetyMode.NONE) {
    directory.listFiles().orEmpty().filter { it.extension == "audio" }
      .associateByTo(mutableMapOf()) { it.name.substringBefore('.') }
  }

  private fun remove(identity: String) {
    index.remove(key(identity))?.delete()
  }

  private fun intact(file: File, now: Long) = file.isFile &&
    file.name.count { it == '.' } == 4 && MusicMediaLifetime.read(file)?.valid(now) == true

  internal fun available(file: File) = intact(file, clock())

  internal fun find(
    scope: MusicAudioCacheScope, identity: String, expectedSeconds: Int = 0, onExpired: (() -> Unit)? = null,
  ): File? = scope.fileKey(identity)?.let { find(it, expectedSeconds, onExpired) }

  @Synchronized fun find(identity: String, expectedSeconds: Int = 0, onExpired: (() -> Unit)? = null): File? {
    if (capacity() <= 0 || active[identity]?.deleting == true) return null
    val hash = key(identity)
    val file = index[hash] ?: return null
    if (!available(file)) {
      index.remove(hash)
      if (file.exists()) {
        file.delete()
        onExpired?.invoke()
      }
      return null
    }
    val invalid = try {
      file.inputStream().use { MusicAudioContentCheck.reject(MusicAudioContentCheck.readPrefix(it), expectedSeconds) }
    } catch (_: IOException) { true }
    if (invalid) {
      index.remove(hash)
      file.delete()
      return null
    }
    file.setLastModified(clock())
    return file
  }

  fun invalidate(identity: String, dispatch: (() -> Unit) -> Unit = { it() }) {
    val op = Operation(deleting = true)
    active[identity] = op
    dispatch {
      synchronized(this) {
        if (active.remove(identity, op)) {
          if (recording?.identity == identity) recording = null
          remove(identity)
        }
      }
    }
  }

  @Synchronized fun clear() {
    active.clear()
    index.clear()
    recording = null
    directory.listFiles().orEmpty().filter { it.extension in setOf("audio", "part") }.forEach { it.delete() }
  }

  @Synchronized fun trim() {
    val maximum = capacity().coerceAtLeast(0)
    val files = directory.listFiles().orEmpty()
    val audio = files.filter { it.extension == "audio" }.sortedBy { it.lastModified() }
    var total = audio.sumOf { it.length() }
    val now = clock()
    // Evict stale entries before sacrificing valid LRU files. Legacy names are not reused.
    fun evict(file: File) {
      val size = file.length()
      if (file.delete()) {
        total -= size
        index.remove(file.name.substringBefore('.'), file)
      }
    }
    val (valid, expired) = audio.partition { intact(it, now) }
    expired.forEach(::evict)
    for (file in valid) {
      if (total <= maximum) break
      evict(file)
    }
    files.filter { it.extension == "part" && System.currentTimeMillis() - it.lastModified() > 10 * 60_000 }
      .forEach { it.delete() }
  }

  internal fun accepts(expectedLength: Long) = expectedLength in 1..capacity()

  internal fun capture(
    identity: String, input: InputStream, expectedLength: Long, admission: MusicCacheAdmission,
    lifetime: MusicMediaLifetime = MusicMediaLifetime.local(clock()),
  ): InputStream {
    // An EOF on a chunked radio/aborted response does not prove a complete recording.
    if (!accepts(expectedLength) || !lifetime.valid(clock())) return input
    val op = Operation(deleting = false)
    val stage = File(directory, "${UUID.randomUUID()}.part")
    val output = synchronized(this) {
      if (!directory.isDirectory && !directory.mkdirs() && !directory.isDirectory) return input
      val stream = try { FileOutputStream(stage) } catch (_: IOException) { return input }
      if (recording?.identity == identity) recording = null
      if (active.put(identity, op)?.deleting == true) remove(identity)
      stream
    }
    return object : FilterInputStream(input) {
      private var count = 0L
      private var caching = true
      private var closed = false

      private fun stopCaching() {
        caching = false
        active.remove(identity, op)
        runCatching { output.close() }
        stage.delete()
      }

      override fun read(): Int {
        val one = ByteArray(1)
        return if (read(one, 0, 1) == -1) -1 else one[0].toInt() and 255
      }
      override fun read(b: ByteArray, off: Int, len: Int): Int {
        val n = `in`.read(b, off, len)
        if (n > 0 && caching) {
          count += n
          try {
            if (count > expectedLength || count > capacity()) stopCaching() else output.write(b, off, n)
          } catch (_: IOException) { stopCaching() }
        }
        return n
      }
      override fun close() {
        if (closed) return
        closed = true
        try { super.close() } finally {
          try { output.close() } catch (_: IOException) { caching = false }
          if (!caching || count != expectedLength || stage.length() != count) {
            active.remove(identity, op)
            stage.delete()
          } else {
            val ready = Recording(identity, admission.owner, count, stage, op, lifetime)
            synchronized(this@MusicAudioCache) {
              if (active[identity] === op && !admission.rejected) recording = ready
            }
            admission.finished { accepted ->
              try {
                if (accepted) admission.publish {
                  // Ticket/configuration locks precede the cache lock, never the reverse.
                  synchronized(this@MusicAudioCache) {
                    if (active.remove(identity, op) && capacity() >= count && lifetime.valid(clock())) {
                      val hash = key(identity)
                      val target = lifetime.file(directory, hash, count)
                      val existing = index[hash]
                      if ((existing == null || !available(existing)) && stage.renameTo(target)) {
                        if (existing != null && existing != target) existing.delete()
                        index[hash] = target
                        ready.file = target
                        ready.writing = null
                      }
                      trim()
                    }
                  }
                }
              } finally {
                synchronized(this@MusicAudioCache) {
                  active.remove(identity, op)
                  if (recording === ready && ready.writing != null) recording = null
                  stage.delete()
                }
              }
            }
          }
        }
      }
    }
  }
}
