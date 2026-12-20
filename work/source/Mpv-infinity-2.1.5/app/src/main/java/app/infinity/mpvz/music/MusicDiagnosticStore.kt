/* SPDX-License-Identifier: AGPL-3.0-or-later */
package app.infinity.mpvz.music

import java.io.File
import java.io.IOException
import java.io.Writer
import java.util.concurrent.atomic.AtomicInteger
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json

/** One atomically replaced report per trace. The caller never performs file IO or JSON encoding. */
internal class MusicDiagnosticStore(
  private val directory: File,
  scope: CoroutineScope = CoroutineScope(SupervisorJob() + Dispatchers.IO),
  private val maxFiles: Int = 64,
  private val maxBytes: Long = 4L * 1024 * 1024,
  private val now: () -> Long = System::currentTimeMillis,
) : MusicReportSink {
  private val revision = MutableStateFlow(0L)
  val changes = revision.asStateFlow()
  val dropped = AtomicInteger()
  val merged = AtomicInteger()
  private val reports = Channel<Unit>(Channel.CONFLATED)
  private val pending = linkedMapOf<String, MusicDiagnosticReport>()
  private fun MusicDiagnosticReport.transient() = result in setOf(MusicResult.READY, MusicResult.PLAYING, MusicResult.RECOVERED)
  private val writer = scope.launch {
    for (signal in reports) while (true) {
      val report = synchronized(pending) { pending.keys.firstOrNull()?.let(pending::remove) } ?: break
      try {
        save(report.indexed())
      } catch (_: IOException) {
        dropped.incrementAndGet()
      } catch (_: SecurityException) {
        dropped.incrementAndGet()
      } catch (_: IllegalArgumentException) {
        dropped.incrementAndGet()
      }
      revision.value++
    }
  }

  override fun submit(report: MusicDiagnosticReport) {
    synchronized(pending) {
      val old = pending[report.traceId]
      if (old != null) {
        merged.incrementAndGet()
        if (!old.transient() && report.transient()) return
      } else if (pending.size >= 32) {
        dropped.incrementAndGet()
        val victim = pending.values.firstOrNull { it.transient() }?.traceId
          ?: if (report.transient()) return else pending.keys.first()
        pending.remove(victim)
      }
      pending[report.traceId] = report
      if (!reports.trySend(Unit).isSuccess) {
        pending.remove(report.traceId)
        dropped.incrementAndGet()
      }
    }
  }

  private fun files(): List<File> = directory.listFiles().orEmpty()
    .filter { it.isFile && it.extension == "json" }.sortedByDescending { it.lastModified() }

  @Synchronized private fun save(report: MusicDiagnosticReport) {
    require(report.traceId.matches(Regex("[a-fA-F0-9-]{36}")))
    if (!directory.isDirectory && !directory.mkdirs()) throw IOException("诊断目录不可用")
    val target = File(directory, report.traceId + ".json")
    val stage = File(directory, "current.tmp")
    try {
      stage.writeText(codec.encodeToString(report))
      val size = stage.length()
      if (maxFiles < 1 || size > minOf(maxBytes, MAX_REPORT_BYTES)) throw IOException("诊断报告超过容量")
      // Reserve the replacement before exposing it. Do not evict a live trace twice when
      // its startup snapshot is replaced by the final result.
      trim(target, size)
      if (!stage.renameTo(target)) throw IOException("无法提交诊断报告")
    } finally {
      stage.delete()
    }
  }

  private fun trim(replaced: File? = null, incoming: Long = 0): List<File> {
    var count = if (replaced == null) 0 else 1
    var total = incoming
    val cutoff = now() - 7L * 24 * 60 * 60 * 1000
    return files().filter { file ->
      if (file == replaced) return@filter false
      val length = file.length()
      val keep = count < maxFiles && length <= maxBytes - total && file.lastModified() >= cutoff
      if (keep) {
        total += length
        count++
      } else file.delete()
      keep
    }
  }

  @Synchronized fun read(): List<MusicDiagnosticReport> {
    // Only one writer per app. With this lock held a temp file can only belong to an interrupted write.
    File(directory, "current.tmp").delete()
    return trim().mapNotNull { file ->
      if (file.length() > MAX_REPORT_BYTES) return@mapNotNull null
      try {
        codec.decodeFromString<MusicDiagnosticReport>(file.readText()).takeIf { it.schema in 1..2 }
      } catch (_: IllegalArgumentException) { null }
        catch (_: IOException) { null }
    }.sortedByDescending { it.timeMillis }
  }

  /** Take an unfiltered snapshot of the retained on-device reports. */
  fun copyAll(maxUtf8Bytes: Int = MusicDiagnosticArchive.CLIPBOARD_BYTES): MusicDiagnosticClipboard =
    MusicDiagnosticArchive.clipboard(read(), maxUtf8Bytes)

  /** The Android picker must supply the writer. Do not open it if nothing is retained. */
  fun exportAll(openWriter: () -> Writer): Int {
    val retained = read()
    if (retained.isNotEmpty()) openWriter().use { MusicDiagnosticArchive.write(retained, it) }
    return retained.size
  }

  internal suspend fun close() {
    reports.close()
    writer.join()
  }

  companion object {
    private const val MAX_REPORT_BYTES = 768L * 1024
    private val codec = Json { ignoreUnknownKeys = true }
    private val printable = Json { prettyPrint = true; encodeDefaults = true }
    fun export(report: MusicDiagnosticReport): String = printable.encodeToString(report.safeForDiagnosticExport())
    fun copy(report: MusicDiagnosticReport, ids: ExportIds = ExportIds()): String = codec.encodeToString(report.safeForDiagnosticExport(ids))
  }
}
