/* SPDX-License-Identifier: AGPL-3.0-or-later */
package app.infinity.mpvz.music

import java.io.File
import java.nio.file.Files
import java.nio.file.StandardCopyOption
import java.security.MessageDigest
import java.util.UUID
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicLong
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.serialization.Serializable
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.*

object PlatformPlaylistCachePolicy {
  const val VALID_FOR_MS = 24L * 60 * 60 * 1000
  const val FAILURE_BACKOFF_MS = 60_000L
  const val MAX_DISK_BYTES = 64L * 1024 * 1024
  const val MAX_LIST_BYTES = 16L * 1024 * 1024
  const val MAX_LISTS = 48
  const val MAX_MEMORY_LISTS = 6
  const val MAX_PAGE_BYTES = 4L * 1024 * 1024
}

data class PlatformCacheKey(val platform: String, val owner: String, val section: String, val id: String) {
  init { require(platform in listOf("wy", "tx", "kg")); require(owner.isNotBlank()) }
  internal val relativePath get() = "$platform/${digest(owner)}/${digest("${section.length}:$section${id.length}:$id")}"
  companion object {
    private fun digest(value: String) = MessageDigest.getInstance("SHA-256").digest(value.toByteArray()).joinToString("") { "%02x".format(it) }
  }
}

@Serializable private data class ListIndex(val complete: String = "", val partial: String = "")
@Serializable private data class ListManifest(val pages: Int, val complete: Boolean, val updatedAt: Long)
data class PlatformCacheSnapshot(val pages: List<PlatformPage>, val complete: Boolean, val updatedAt: Long)

/** App-private metadata only. Pages are journaled separately; the last complete generation survives a failed refresh. */
class PlatformPlaylistCache(private val root: File, private val json: Json = Json { ignoreUnknownKeys = true; encodeDefaults = true },
  internal val now: () -> Long = System::currentTimeMillis) {
  private val io = Mutex()
  private val epochs = ConcurrentHashMap<String, AtomicLong>()
  private val incarnations = ConcurrentHashMap<PlatformCacheKey, String>()
  private val sessions = LinkedHashMap<PlatformCacheKey, PlatformPageStore>(8, .75f, true)
  private fun epoch(platform: String) = epochs.getOrPut(platform) { AtomicLong() }.get()

  fun store(key: PlatformCacheKey, loader: suspend (Int) -> PlatformPage, errorText: (Throwable) -> String): PlatformPageStore = synchronized(sessions) {
    sessions[key] ?: run {
      val incarnation = UUID.randomUUID().toString()
      incarnations[key] = incarnation
      PlatformPageStore(loader, errorText, Slot(this, key, epoch(key.platform), incarnation))
    }.also {
      sessions[key] = it
      while (sessions.size > PlatformPlaylistCachePolicy.MAX_MEMORY_LISTS) sessions.remove(sessions.keys.first())
    }
  }

  class Slot internal constructor(private val cache: PlatformPlaylistCache, internal val key: PlatformCacheKey, private val epoch: Long, private val incarnation: String) {
    private var generation = ""
    fun valid() = cache.epoch(key.platform) == epoch && cache.incarnations[key] == incarnation
    fun now() = cache.now()
    suspend fun read() = cache.read(this)
    suspend fun write(page: Int, result: PlatformPage, complete: Boolean) {
      if (page == 1) generation = UUID.randomUUID().toString()
      check(generation.isNotBlank())
      cache.write(this, generation, page, result, complete)
    }
  }

  suspend fun invalidatePlatform(platform: String) {
    require(platform in listOf("wy", "tx", "kg"))
    epochs.getOrPut(platform) { AtomicLong() }.incrementAndGet()
    incarnations.keys.removeAll { it.platform == platform }
    synchronized(sessions) {
      sessions.filterKeys { it.platform == platform }.values.forEach { it.invalidate() }
      sessions.keys.removeAll { it.platform == platform }
    }
    withContext(Dispatchers.IO) { io.withLock {
      val directory = File(root, platform)
      require(directory.parentFile.canonicalFile == root.canonicalFile)
      directory.deleteRecursively()
    } }
  }
  suspend fun clear() { listOf("wy", "tx", "kg").forEach { invalidatePlatform(it) } }

  private suspend fun read(slot: Slot): PlatformCacheSnapshot? = withContext(Dispatchers.IO) { io.withLock {
    if (!slot.valid()) return@withLock null
    val directory = File(root, slot.key.relativePath)
    val index = decode<ListIndex>(File(directory, "index.json")) ?: return@withLock null
    // Prefer an intact complete snapshot; a partial refresh must not replace it.
    listOf(index.complete, index.partial).filter { it.matches(Regex("[a-f0-9-]{36}")) }.distinct().firstNotNullOfOrNull { generation ->
      runCatching {
        val folder = File(directory, generation)
        val manifest = requireNotNull(decode<ListManifest>(File(folder, "manifest.json")))
        require(manifest.pages in 1..4096)
        val pages = (1..manifest.pages).map { requireNotNull(decode<PlatformPage>(File(folder, "$it.json"), PlatformPlaylistCachePolicy.MAX_PAGE_BYTES)) }
        directory.setLastModified(now())
        PlatformCacheSnapshot(pages, manifest.complete, manifest.updatedAt)
      }.getOrNull()
    }
  } }

  private suspend fun write(slot: Slot, generation: String, page: Int, result: PlatformPage, complete: Boolean) = withContext(Dispatchers.IO) { io.withLock {
    check(slot.valid()) { "账号已切换，已停止保存旧歌单" }
    val directory = File(root, slot.key.relativePath).apply { mkdirs() }
    val previous = decode<ListIndex>(File(directory, "index.json")) ?: ListIndex()
    if (page > 1) check(previous.partial == generation) { "歌单同步已被替换" }
    val folder = File(directory, generation).apply { mkdirs() }
    val encoded = json.encodeToString(metadataPage(result)).toByteArray()
    check(encoded.size <= PlatformPlaylistCachePolicy.MAX_PAGE_BYTES) { "本页元数据超过缓存上限" }
    val used = folder.listFiles().orEmpty().sumOf { it.length() }
    check(used + encoded.size <= PlatformPlaylistCachePolicy.MAX_LIST_BYTES) { "歌单元数据超过缓存上限" }
    atomic(File(folder, "$page.json"), encoded)
    atomic(File(folder, "manifest.json"), json.encodeToString(ListManifest(page, complete, now())).toByteArray())
    check(slot.valid())
    val index = if (complete) ListIndex(complete = generation) else previous.copy(partial = generation)
    atomic(File(directory, "index.json"), json.encodeToString(index).toByteArray())
    directory.setLastModified(now())
    directory.listFiles().orEmpty().filter { it.isDirectory && it.name != index.complete && it.name != index.partial }.forEach { it.deleteRecursively() }
    trim(directory)
  } }

  private fun trim(protected: File) {
    val lists = root.listFiles().orEmpty().flatMap { it.listFiles().orEmpty().toList() }.flatMap { it.listFiles().orEmpty().toList() }
      .filter { it.isDirectory }.sortedBy { it.lastModified() }.toMutableList()
    fun size(file: File) = file.walkTopDown().filter { it.isFile }.sumOf { it.length() }
    var bytes = lists.sumOf(::size)
    while (lists.size > PlatformPlaylistCachePolicy.MAX_LISTS || bytes > PlatformPlaylistCachePolicy.MAX_DISK_BYTES) {
      val victim = lists.firstOrNull { it != protected } ?: break
      bytes -= size(victim); victim.deleteRecursively(); lists.remove(victim)
    }
  }
  private inline fun <reified T> decode(file: File, limit: Long = 8192): T? = runCatching {
    require(file.isFile && file.length() <= limit); json.decodeFromString<T>(file.readText())
  }.getOrNull()
  private fun atomic(file: File, bytes: ByteArray) {
    val temp = File(file.parentFile, ".${file.name}.${UUID.randomUUID()}.tmp")
    try {
      temp.outputStream().use { stream -> stream.write(bytes); stream.fd.sync() }
      try { Files.move(temp.toPath(), file.toPath(), StandardCopyOption.REPLACE_EXISTING, StandardCopyOption.ATOMIC_MOVE) }
      catch (_: java.nio.file.AtomicMoveNotSupportedException) { Files.move(temp.toPath(), file.toPath(), StandardCopyOption.REPLACE_EXISTING) }
    } finally { temp.delete() }
  }
  companion object {
    // Only playback metadata is retained. No resolved audio URLs or auth/response objects are persisted.
    private fun safe(value: JsonElement): JsonElement? = when (value) {
      is JsonObject -> JsonObject(value.mapNotNull { (key, item) ->
        val blocked = key.lowercase().replace("_", "").let { name -> name in setOf("url","mp3url","playurl","audiourl","purl","cookie","setcookie","authorization","headers","token","accesstoken","refreshtoken","vkey","credential","password","key","userid","uid","uin","account","creator") || name.contains("cookie") || name.contains("token") || name.contains("credential") || name.contains("password") || name.contains("secret") }
        if (blocked) null else safe(item)?.let { key to it }
      }.toMap())
      is JsonArray -> JsonArray(value.mapNotNull(::safe))
      is JsonPrimitive -> if (value.isString && ((value.content.startsWith("data:", true) || value.content.contains(Regex("(?i)https?://|cookie=|authorization[:=]|MUSIC_U=|KUGOU_API_TOKEN=|qqmusic_key=|qm_keyst="))))) null else value
    }
    fun metadataPage(page: PlatformPage) = page.copy(songs = page.songs.map { song ->
      song.copy(raw = safe(song.raw) as JsonObject)
    })
  }
}
