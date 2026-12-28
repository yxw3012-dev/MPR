/*
 * SPDX-License-Identifier: AGPL-3.0-or-later
 *
 * This program is free software: you can redistribute it and/or modify
 * it under the terms of the GNU Affero General Public License as published
 * by the Free Software Foundation, either version 3 of the License, or
 * (at your option) any later version.
 */

package app.infinity.mpvz.presentation.crash

import android.content.Context
import android.content.Intent
import android.os.Process
import app.infinity.mpvz.BuildConfig
import kotlin.system.exitProcess

class GlobalExceptionHandler(
  private val context: Context,
  private val activity: Class<*>,
) : Thread.UncaughtExceptionHandler {
  @Synchronized
  override fun uncaughtException(
    t: Thread,
    e: Throwable,
  ) {
    try {
      val report =
        runCatching {
          CrashDiagnostics.describe(e, System.currentTimeMillis(), Process.myPid(), BuildConfig.VERSION_CODE)
        }.getOrNull()
      // The process can die before the crash Activity ever runs. Keep a local copy first.
      if (report != null) runCatching { CrashDiagnostics.save(context, report) }
      runCatching {
        val intent = Intent(context, activity)
        intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TASK)
        intent.putExtra("exception", report ?: "Uncaught exception (summary unavailable)")
        context.startActivity(intent)
      }
    } finally {
      exitProcess(0)
    }
  }
}
