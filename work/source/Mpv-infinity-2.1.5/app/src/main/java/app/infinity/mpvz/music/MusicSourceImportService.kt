/* SPDX-License-Identifier: AGPL-3.0-or-later */
package app.infinity.mpvz.music

import java.io.File
import java.io.InputStream
import java.nio.ByteBuffer
import java.nio.charset.CodingErrorAction
import java.security.MessageDigest
import java.util.UUID
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.*
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.serialization.json.*

data class MusicSourceCandidate(
  val id: String, val name: String, val version: String, val sizeBytes: Int, val sha256: String,
  val kind: String, val originalUrl: String = "", val finalUrl: String = "",
  val duplicateSourceIds: List<String> = emptyList(), val updateTargetId: String? = null,
  val installedDigestMatches: Boolean? = null,
  val targetGeneration: Long? = null,
  val targetDigest: String? = null, val targetVersionRevision: Long? = null,
  val retrievalUrls: List<String> = emptyList(),
) {
  val notice: String get() = "仅静态预览，未执行或验证兼容性。安装默认停用，授权与初始化需要另行确认。更新须再次确认内容、来源和权限后才能初始化与激活。"
}

internal data class MusicSourceImportLimits(
  val maxFileBytes: Int = MusicSourceStoragePolicy.FILE_BYTES, val maxCandidates: Int = MusicSourceStoragePolicy.CANDIDATES,
  val maxTotalBytes: Long = MusicSourceStoragePolicy.CANDIDATE_BYTES, val ttlMillis: Long = MusicSourceStoragePolicy.CANDIDATE_TTL,
)

internal data class MusicSourceRemoteContent(val bytes: ByteArray, val finalUrl: String,val retrievalUrls:List<String> = emptyList())

/** The production management pipeline has IO capabilities only; it has no JS executor or install writer. */
internal class MusicSourceImportService(
  private val directory: File,
  private val openUri: suspend (String) -> InputStream,
  private val fetch: suspend (String) -> MusicSourceRemoteContent,
  private val installed: () -> List<MusicSource>,
  private val readInstalled: suspend (MusicSource) -> ByteArray,
  private val limits: MusicSourceImportLimits = MusicSourceImportLimits(),
  private val now: () -> Long = { System.nanoTime() / 1_000_000 },
  private val isCurrentTarget:(MusicSourceCandidate)->Boolean={true},
  private val deleteFile:(File)->Boolean={it.delete()},
) {
  private data class Record(val created: Long, val preview: MusicSourceCandidate? = null,val invalid:Boolean=false)
  private val records = linkedMapOf<String, Record>()
  private val mutex = Mutex()
  private val json = Json { ignoreUnknownKeys = true }
  private val mutableStorage=MutableStateFlow(MusicSourceCandidateStorageState())
  val storageState:StateFlow<MusicSourceCandidateStorageState> = mutableStorage.asStateFlow()

  suspend fun prepareImportUri(uri: String): MusicSourceCandidate = prepare("本地文件") {
    val bytes = openUri(uri).use { readMusicSourceBytes(it, limits.maxFileBytes) }
    Input(bytes)
  }
  suspend fun prepareImportUrl(url: String): MusicSourceCandidate = prepare("链接文件") {
    val original = validateMusicSourceUrl(url)
    val result = fetch(original)
    Input(result.bytes, original, result.finalUrl,urls=result.retrievalUrls.ifEmpty{listOf(original,result.finalUrl)})
  }
  suspend fun checkSource(id: String): MusicSourceCandidate = prepare("已安装文件静态检查") {
    val source = currentSource(id)
    Input(readInstalled(source), target = source)
  }
  suspend fun prepareUpdateUri(id:String,uri:String):MusicSourceCandidate=prepare("更新候选") {
    val source=currentSource(id)
    Input(openUri(uri).use{readMusicSourceBytes(it,limits.maxFileBytes)},target=source)
  }
  suspend fun prepareUpdate(id: String, explicitUrl:String?=null): MusicSourceCandidate = prepare("更新候选") {
    val source = currentSource(id)
    val original = validateMusicSourceUrl((explicitUrl ?: source.confirmedUpdateUrl.ifBlank { source.origin }).also {
      require(it.isNotBlank()) { "本地音源没有更新链接，请选择新文件生成候选" }
    })
    val response = fetch(original)
    val firstUrls=response.retrievalUrls.ifEmpty{listOf(original,response.finalUrl)}
    val text = strictMusicSourceText(response.bytes, limits.maxFileBytes).trimStart()
    if (!text.startsWith("{")) Input(response.bytes, original, response.finalUrl, source, firstUrls)
    else {
      checkMusicSourceJsonDepth(text)
      val data = json.parseToJsonElement(text) as? JsonObject ?: error("更新清单格式不支持")
      val payload = (data["data"] as? JsonObject) ?: data
      val inline = listOf("script", "code").firstNotNullOfOrNull { key ->
        (payload[key] as? JsonPrimitive)?.takeIf { it.isString }?.contentOrNull?.takeIf { it.isNotBlank() }
      }
      if (inline != null) Input(inline.toByteArray(Charsets.UTF_8), original, response.finalUrl, source,firstUrls)
      else {
        val next = listOf("downloadUrl", "download_url", "scriptUrl", "url").firstNotNullOfOrNull { key ->
          (payload[key] as? JsonPrimitive)?.takeIf { it.isString }?.contentOrNull?.takeIf { it.isNotBlank() }
        } ?: error("更新清单没有脚本或下载地址")
        val script = fetch(validateMusicSourceUrl(next))
        Input(script.bytes, original, script.finalUrl, source,firstUrls+script.retrievalUrls.ifEmpty{listOf(next,script.finalUrl)})
      }
    }
  }

  suspend fun previewCandidate(id: String): MusicSourceCandidate = musicSourceStaticOperation {
    withContext(Dispatchers.IO) {
      mutex.withLock {
        cleanupLocked()
        val record = records[id]?.takeUnless{it.invalid}?.preview ?: error("候选已过期或不存在，请重新选择文件")
        val file = candidateFile(id)
        val bytes = file.inputStream().use { readMusicSourceBytes(it, limits.maxFileBytes) }
        if (musicSourceDigest(bytes) != record.sha256) {
          removeLocked(id); error("候选内容已变化，请重新预览")
        }
        record.copy(duplicateSourceIds = duplicates(bytes))
      }
    }
  }
  /** Installation consumes only revalidated bytes, never a script-supplied path or runtime metadata. */
  suspend fun installationInput(id: String, expectedDigest: String): Pair<MusicSourceCandidate, ByteArray> = musicSourceStaticOperation {
    withContext(Dispatchers.IO) { mutex.withLock {
      cleanupLocked()
      val record = records[id]?.takeUnless{it.invalid}?.preview ?: error("候选已过期或不存在")
      require(record.sha256 == expectedDigest) { "预览摘要已变化，请重新确认" }
      val bytes = candidateFile(id).inputStream().use { readMusicSourceBytes(it, limits.maxFileBytes) }
      require(musicSourceDigest(bytes) == expectedDigest) { "候选内容已变化，请重新预览" }
      strictMusicSourceText(bytes, limits.maxFileBytes).also(::staticMusicSourceMetadata)
      record.copy(duplicateSourceIds = duplicates(bytes)) to bytes
    } }
  }
  suspend fun cancelCandidate(id: String) = musicSourceStaticOperation {
    withContext(Dispatchers.IO) { mutex.withLock { cleanupLocked(); check(removeLocked(id)){"候选已失效，但临时文件清理失败，请重试"} } }
  }
  suspend fun cleanupExpired():MusicSourceCandidateStorageState = musicSourceStaticOperation {
    withContext(Dispatchers.IO) { mutex.withLock { cleanupLocked();storageSnapshot() } }
  }
  suspend fun bindTarget(id:String,sourceId:String,generation:Long):MusicSourceCandidate=musicSourceStaticOperation {
    withContext(Dispatchers.IO){mutex.withLock{
      cleanupLocked();val record=records[id] ?: error("候选已过期")
      require(!record.invalid){"候选已取消或失效"}
      val preview=record.preview ?: error("候选尚未完成")
      require(preview.updateTargetId==sourceId){"候选目标不一致"}
      preview.copy(targetGeneration=generation).also{records[id]=record.copy(preview=it)}
    }}
  }
  suspend fun invalidateTarget(sourceId:String,currentGeneration:Long)=musicSourceStaticOperation {
    withContext(Dispatchers.IO){mutex.withLock{
      cleanupLocked()
      // Unbound drafts may belong to a newly started preview. Its task validates generation before publication.
      records.filterValues{it.preview?.let{p->p.updateTargetId==sourceId && p.targetGeneration!=null && p.targetGeneration!=currentGeneration}==true}
        .keys.toList().forEach(::removeLocked)
    }}
  }

  private data class Input(val bytes: ByteArray, val original: String = "", val final: String = "", val target: MusicSource? = null, val urls:List<String> = emptyList())
  private suspend fun prepare(kind: String, load: suspend () -> Input): MusicSourceCandidate = musicSourceStaticOperation {
    val id = UUID.randomUUID().toString()
    try {
      withContext(Dispatchers.IO) {
        mutex.withLock {
          cleanupLocked()
          require(storageSnapshot().candidates < limits.maxCandidates) { "候选数量已满，请先关闭旧预览" }
          records[id] = Record(now());storageSnapshot()
        }
        val input = load()
        val text = strictMusicSourceText(input.bytes, limits.maxFileBytes)
        val metadata = staticMusicSourceMetadata(text)
        val digest = musicSourceDigest(input.bytes)
        val preview = MusicSourceCandidate(id, metadata.first, metadata.second, input.bytes.size, digest, kind,
          input.original, input.final, duplicates(input.bytes), input.target?.id,
          input.target?.digest?.takeIf { kind == "已安装文件静态检查" && it.isNotBlank() }?.let { it == musicSourceDigest(text.removePrefix("\uFEFF").toByteArray(Charsets.UTF_8)) },
          targetDigest=input.target?.digest,targetVersionRevision=input.target?.versionRevision,
          retrievalUrls=input.urls.ifEmpty{listOf(input.original,input.final).filter(String::isNotBlank)})
        mutex.withLock {
          cleanupLocked()
          check(records[id]?.invalid==false) { "候选准备已过期或取消，请重试" }
          val state=storageSnapshot();require(state.blockedEntries==0){"候选目录含无法安全处理的条目"}
          val occupied=state.managedBytes
          require(occupied + input.bytes.size <= limits.maxTotalBytes) { "候选临时文件容量已满，请先关闭旧预览" }
          currentCoroutineContext().ensureActive()
          val part = musicSourceSafePath(directory,File(directory, "$id.part"))
          part.outputStream().use { out ->
            var offset = 0
            while (offset < input.bytes.size) {
              currentCoroutineContext().ensureActive()
              val count = minOf(16 * 1024, input.bytes.size - offset)
              out.write(input.bytes, offset, count); offset += count
            }
          }
          check(part.renameTo(candidateFile(id))) { "无法保存候选临时文件" }
          records[id] = records.getValue(id).copy(preview = preview)
          storageSnapshot();preview
        }
      }
    } catch (error: Throwable) {
      withContext(NonCancellable + Dispatchers.IO) { mutex.withLock { removeLocked(id) } }
      throw error
    }
  }
  private fun currentSource(id: String): MusicSource = installed().firstOrNull { it.id == id } ?: error("音源已移除")
  private suspend fun duplicates(bytes: ByteArray): List<String> {
    val digest = musicSourceDigest(strictMusicSourceText(bytes, limits.maxFileBytes).removePrefix("\uFEFF").toByteArray(Charsets.UTF_8))
    return installed().filter { source ->
      if (source.digest.isNotBlank()) source.digest == digest
      else musicSourceDigest(strictMusicSourceText(readInstalled(source), limits.maxFileBytes).removePrefix("\uFEFF").toByteArray(Charsets.UTF_8)) == digest
    }.map { it.id }
  }
  private fun candidateFile(id: String): File {
    require(UUID.fromString(id).toString() == id) { "候选标识无效" }
    return musicSourceSafePath(directory,File(directory, "$id.js"))
  }
  private fun managedFile(file:File):Boolean {
    if(!Regex("[0-9a-f-]{36}\\.(js|part)").matches(file.name))return false
    return runCatching{requireMusicSourceId(file.name.substringBefore('.'));musicSourceSafePath(directory,file);file.isFile}.getOrDefault(false)
  }
  private fun files():List<File> {
    musicSourceSafePath(directory,directory)
    return if(!directory.exists())emptyList() else directory.listFiles()?.toList() ?: error("无法读取候选目录")
  }
  private fun storageSnapshot():MusicSourceCandidateStorageState {
    val files=files();val managed=files.filter(::managedFile)
    val ids=managed.map{it.name.substringBefore('.')}.toSet()+records.keys
    return MusicSourceCandidateStorageState(ids.size,managed.sumOf{it.length()},
      managed.count{records[it.name.substringBefore('.')]?.let{record->record.invalid} ?: true},files.size-managed.size)
      .also{mutableStorage.value=it}
  }
  private fun cleanupLocked() {
    musicSourceSafePath(directory,directory)
    check(directory.isDirectory || directory.mkdirs()) { "无法创建候选临时目录" }
    records.filterValues { it.invalid || now()-it.created>=limits.ttlMillis ||
      it.preview?.let{preview->!isCurrentTarget(preview)}==true }.keys.toList().forEach(::removeLocked)
    // The files themselves are the durable retry inventory, including failed cancellations from an earlier process.
    files().filter{managedFile(it)&&it.name.substringBefore('.') !in records}.forEach{runCatching{deleteFile(it)}}
    storageSnapshot()
  }
  private fun removeLocked(id:String):Boolean {
    requireMusicSourceId(id)
    records[id]?.let{records[id]=it.copy(invalid=true)}
    val paths=listOf(candidateFile(id),musicSourceSafePath(directory,File(directory,"$id.part")))
    var removed=true
    for(file in paths)if(file.exists() && !runCatching{deleteFile(file)||!file.exists()}.getOrDefault(false))removed=false
    if(removed)records.remove(id)
    storageSnapshot();return removed
  }

}

internal suspend fun readMusicSourceBytes(input: InputStream, maxBytes: Int = MusicSourceStoragePolicy.FILE_BYTES): ByteArray =
  withMusicRequestCancellation(input::close) {
    withContext(Dispatchers.IO) {
      val out = java.io.ByteArrayOutputStream()
      val buffer = ByteArray(16 * 1024)
      while (true) {
        currentCoroutineContext().ensureActive()
        val count = input.read(buffer)
        if (count < 0) break
        if (count == 0) { yield(); continue }
        require(out.size().toLong() + count <= maxBytes) { "音源文件最大支持 2 MiB" }
        out.write(buffer, 0, count)
      }
      out.toByteArray()
    }
  }

internal fun strictMusicSourceText(bytes: ByteArray, maxBytes: Int = MusicSourceStoragePolicy.FILE_BYTES): String {
  require(bytes.isNotEmpty() && bytes.size <= maxBytes) { "音源文件为空或超过 2 MiB" }
  return try {
    Charsets.UTF_8.newDecoder().onMalformedInput(CodingErrorAction.REPORT).onUnmappableCharacter(CodingErrorAction.REPORT)
      .decode(ByteBuffer.wrap(bytes)).toString()
  } catch (_: java.nio.charset.CharacterCodingException) { error("音源文件必须为有效 UTF-8 编码") }
}
internal fun musicSourceDigest(bytes: ByteArray) = MessageDigest.getInstance("SHA-256").digest(bytes).joinToString("") { "%02x".format(it) }

/** Only leading comments supply labels. This is neither a JS parser nor a safety/compatibility proof. */
internal fun staticMusicSourceMetadata(text: String): Pair<String, String> {
  require(text.none { it.code < 32 && it !in "\r\n\t\u000C" }) { "不支持二进制或含控制字符的内容" }
  val script = text.removePrefix("\uFEFF").trimStart()
  var offset = 0
  val comments = StringBuilder()
  while (script.startsWith("//", offset) || script.startsWith("/*", offset)) {
    val end = if (script.startsWith("//", offset)) script.indexOf('\n', offset).let { if (it < 0) script.length else it + 1 }
      else script.indexOf("*/", offset + 2).also { require(it >= 0) { "脚本头部注释未闭合" } } + 2
    if (comments.length < 8192) comments.append(script, offset, minOf(end, offset + 8192 - comments.length)).append('\n')
    offset = end
    while (offset < script.length && script[offset].isWhitespace()) offset++
  }
  val body = script.substring(offset)
  require(body.isNotBlank() && !body.startsWith("<")) { "不支持空脚本或 HTML/XML 错误页" }
  if (body.startsWith("{") || body.startsWith("[")) {
    checkMusicSourceJsonDepth(body)
    require(runCatching { Json.parseToJsonElement(body) }.isFailure) { "不支持把 JSON 数据作为音源脚本" }
  }
  require(Regex("\\b(const|let|var|function|class|throw|if|try|import|export)\\b|=>|[A-Za-z_$][\\w$]{0,127}\\s{0,32}\\(").containsMatchIn(body.take(65_536))) { "未识别为支持的 JavaScript 内容" }
  fun tag(name: String): String = Regex("(?m)^\\s*(?://|/\\*+|\\*)?\\s*@${name}\\s+([^\\r\\n]+)")
    .find(comments.toString())?.groupValues?.get(1)?.trim()?.removeSuffix("*/")?.trim()?.take(100)?.ifBlank { null } ?: "未声明"
  // Labels only: do not evaluate CommonJS exports during static preview.
  fun literal(key:String)=Regex("""\b$key\s*:\s*['"]([^'"\r\n]{1,100})['"]""").find(body.take(65_536))?.groupValues?.get(1)
  val name=tag("name").let{if(it=="未声明")literal("platform")?:it else it}
  val version=tag("version").let{if(it=="未声明")literal("version")?:it else it}
  return name to version
}

internal fun validateMusicSourceUrl(raw: String): String = raw.trim().also {
  require(it.startsWith("https://") || it.startsWith("http://")) { "请输入完整音源网址" }
  require(it.length <= 16_384) { "音源地址过长" }
}

/** Bound nesting before handing untrusted JSON to the general parser. */
internal fun checkMusicSourceJsonDepth(text: String) {
  var depth=0;var quoted=false;var escaped=false
  for(char in text) {
    if(quoted) {
      if(escaped)escaped=false else if(char=='\\')escaped=true else if(char=='"')quoted=false
    } else when(char) {
      '"' -> quoted=true
      '{','[' -> { depth++;require(depth<=64){"不支持过度嵌套的内容"} }
      '}',']' -> depth--
    }
  }
}
