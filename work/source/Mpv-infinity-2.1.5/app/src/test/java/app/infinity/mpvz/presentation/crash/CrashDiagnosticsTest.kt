/*
 * SPDX-License-Identifier: AGPL-3.0-or-later
 *
 * This program is free software: you can redistribute it and/or modify
 * it under the terms of the GNU Affero General Public License as published
 * by the Free Software Foundation, either version 3 of the License, or
 * (at your option) any later version.
 */

package app.infinity.mpvz.presentation.crash

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class CrashDiagnosticsTest {
  @get:Rule val temp = TemporaryFolder()

  @Test
  fun preservesCodeLocationsWithoutUserData() {
    val cause = IllegalArgumentException("https://example.invalid/?token=private").apply {
      stackTrace = arrayOf(StackTraceElement("app.Home", "open", "/private/file", 42))
    }
    val error = IllegalStateException("private title", cause).apply {
      stackTrace = arrayOf(StackTraceElement("malformed\nprivate", "open", "private", 1))
      addSuppressed(RuntimeException("private cookie"))
    }
    val report = CrashDiagnostics.describe(error, 123, 456, 789)
    assertTrue(report.contains("timeMs=123 pid=456 versionCode=789"))
    assertTrue(report.contains("Caused by java.lang.IllegalArgumentException"))
    assertTrue(report.contains("app.Home.open:42"))
    assertFalse(report.contains("private"))
    val file = temp.newFile().apply { writeText(report) }
    assertEquals(report, file.inputStream().use(CrashDiagnostics::readSaved))
  }

  @Test
  fun capsDeepStacksAndCyclicCauses() {
    val first = RuntimeException()
    val second = IllegalStateException(first)
    first.initCause(second)
    val frame = StackTraceElement("a".repeat(218), "start", null, Int.MIN_VALUE)
    first.stackTrace = Array(5000) { frame }
    second.stackTrace = first.stackTrace
    val report = CrashDiagnostics.describe(first, 123, 456, 789)
    assertTrue(report.toByteArray().size <= 16 * 1024)
    assertEquals(56, report.lineSequence().count { it.startsWith("  at ") })
    val file = temp.newFile().apply { writeText(report) }
    assertEquals(report, file.inputStream().use(CrashDiagnostics::readSaved))
  }

  @Test
  fun ignoresEmptyMalformedOrOversizedFiles() {
    val file = temp.newFile()
    for (body in listOf("", "timeMs=1 pid=2 versionCode=3\nCookie: private\n", "a".repeat(17 * 1024))) {
      file.writeText(body)
      assertEquals("", file.inputStream().use(CrashDiagnostics::readSaved))
    }
  }
}
