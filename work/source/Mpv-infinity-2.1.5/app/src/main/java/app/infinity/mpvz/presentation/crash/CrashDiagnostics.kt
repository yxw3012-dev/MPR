/*
 * SPDX-License-Identifier: AGPL-3.0-or-later
 *
 * This program is free software: you can redistribute it and/or modify
 * it under the terms of the GNU Affero General Public License as published
 * by the Free Software Foundation, either version 3 of the License, or
 * (at your option) any later version.
 */

package app.infinity.mpvz.presentation.crash

import android.app.ActivityManager
import android.app.ApplicationExitInfo
import android.content.Context
import android.os.Build
import android.util.AtomicFile
import androidx.core.util.writeText
import java.io.DataInputStream
import java.io.File
import java.io.FileInputStream

internal object CrashDiagnostics {
  private const val MAX_BYTES = 16 * 1024

  // Only code identifiers and numbers. Throwable messages, file names, thread names, suppressed
  // exceptions and Android exit descriptions can contain private paths, URLs or credentials.
  private fun symbol(raw: String): String =
    if (raw.length in 1..224 &&
      raw.all { it in 'A'..'Z' || it in 'a'..'z' || it in '0'..'9' || it in "_$.<>-" }
    ) raw else "?"

  fun describe(error: Throwable, timeMs: Long, pid: Int, versionCode: Int): String =
    buildString {
      appendLine("timeMs=$timeMs pid=$pid versionCode=$versionCode")
      var next: Throwable? = error
      repeat(4) { depth ->
        val cause = next ?: return@buildString
        if (depth > 0) append("Caused by ")
        appendLine(symbol(cause.javaClass.name))
        val frames = runCatching { cause.stackTrace }.getOrNull() ?: return@buildString
        for (i in 0 until minOf(frames.size, 14)) {
          val frame = frames[i]
          val name = symbol("${frame.className}.${frame.methodName}")
          appendLine("  at $name:${frame.lineNumber}")
        }
        next = runCatching { cause.cause }.getOrNull()
      }
    }

  private fun file(context: Context) = AtomicFile(File(context.noBackupFilesDir, "mpr-last-crash-v1.txt"))

  fun save(context: Context, report: String) {
    require(report.toByteArray().size <= MAX_BYTES)
    file(context).writeText(report)
  }

  // Read only on explicit export. Reject oversized or malformed private records.
  internal fun readSaved(input: FileInputStream): String {
    val size = input.channel.size()
    if (size !in 1L..MAX_BYTES.toLong()) return ""
    val bytes = ByteArray(size.toInt())
    DataInputStream(input).readFully(bytes)
    val report = bytes.toString(Charsets.UTF_8)
    val lines = report.lines()
    if (lines.size !in 3..62 || lines.last().isNotEmpty()) return ""
    if (!lines.first().matches(Regex("timeMs=[0-9]+ pid=[0-9]+ versionCode=[0-9]+"))) return ""
    val name = "[A-Za-z0-9_$.<>?-]{1,224}"
    val line = Regex("(Caused by )?$name|  at $name:-?[0-9]{1,10}")
    return if (lines.subList(1, lines.lastIndex).all { it.matches(line) }) report else ""
  }

  fun forExport(context: Context): String = buildString {
    val saved = runCatching { file(context).openRead().use(::readSaved) }.getOrDefault("")
    if (saved.isNotEmpty()) {
      appendLine("Last recorded uncaught exception (may predate the latest exit)")
      appendLine(saved)
    }
    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
      // A JVM exception handled with exitProcess(0) can look like EXIT_SELF. An ANR, native
      // crash or system kill can bypass the JVM handler. Keep the two sources independent.
      runCatching {
        val manager = context.getSystemService(ActivityManager::class.java) ?: return@runCatching
        val exits = manager.getHistoricalProcessExitReasons(context.packageName, 0, 5)
        appendLine("Recent Android exits (main process)")
        for (exit in exits) {
          if (exit.processName != context.applicationInfo.processName) continue
          val reason = when (exit.reason) {
            ApplicationExitInfo.REASON_CRASH -> "CRASH"
            ApplicationExitInfo.REASON_CRASH_NATIVE -> "CRASH_NATIVE"
            ApplicationExitInfo.REASON_ANR -> "ANR"
            ApplicationExitInfo.REASON_LOW_MEMORY -> "LOW_MEMORY"
            ApplicationExitInfo.REASON_SIGNALED -> "SIGNALED"
            ApplicationExitInfo.REASON_EXIT_SELF -> "EXIT_SELF"
            ApplicationExitInfo.REASON_USER_REQUESTED -> "USER_REQUESTED"
            ApplicationExitInfo.REASON_INITIALIZATION_FAILURE -> "INITIALIZATION_FAILURE"
            else -> exit.reason.toString()
          }
          appendLine("timeMs=${exit.timestamp} pid=${exit.pid} reason=$reason status=${exit.status}")
        }
      }
    }
  }
}
