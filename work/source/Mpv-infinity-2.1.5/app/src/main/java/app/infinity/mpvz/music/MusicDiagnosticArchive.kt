/* SPDX-License-Identifier: AGPL-3.0-or-later */
package app.infinity.mpvz.music

internal sealed interface MusicDiagnosticClipboard {
  data object Empty : MusicDiagnosticClipboard
  data object TooLarge : MusicDiagnosticClipboard
  data class Complete(val text: String, val count: Int) : MusicDiagnosticClipboard
}

internal object MusicDiagnosticArchive {
  // Leave room for Android's UTF-16 parcel, metadata, and concurrent Binder transactions.
  const val CLIPBOARD_BYTES = 96 * 1024

  fun clipboard(reports: List<MusicDiagnosticReport>, maxUtf8Bytes: Int): MusicDiagnosticClipboard {
    if (reports.isEmpty()) return MusicDiagnosticClipboard.Empty
    if (maxUtf8Bytes < 2) return MusicDiagnosticClipboard.TooLarge
    val text = StringBuilder().append('[')
    var remaining = maxUtf8Bytes - 2 // Opening and closing brackets.
    reports.sortedByDescending { it.timeMillis }.forEachIndexed { index, report ->
      val json = MusicDiagnosticStore.copy(report)
      val comma = if (index == 0) 0 else 1
      val bytes = json.toByteArray(Charsets.UTF_8).size
      if (bytes > remaining - comma) return MusicDiagnosticClipboard.TooLarge
      if (comma != 0) text.append(',')
      remaining -= bytes + comma
      text.append(json)
    }
    return MusicDiagnosticClipboard.Complete(text.append(']').toString(), reports.size)
  }

  fun write(reports: List<MusicDiagnosticReport>, out: Appendable) {
    out.append('[')
    reports.sortedByDescending { it.timeMillis }.forEachIndexed { index, report ->
      if (index != 0) out.append(',')
      out.append(MusicDiagnosticStore.copy(report))
    }
    out.append(']')
  }
}

private val reportId = Regex("[a-fA-F0-9]{8}-(?:[a-fA-F0-9]{4}-){3}[a-fA-F0-9]{12}")
private val opaqueId = Regex("[a-f0-9]{12}")
private val scriptId = Regex("js\\.[a-f0-9]{12}")
private val diagnosticCode = Regex("-?[0-9]{1,12}")
private val frame = Regex("[A-Za-z0-9_@$<>.]{1,100}:-?[0-9]{1,10}")
private val sourceNames = setOf(
  "", "bilibili", "account.wy", "account.tx", "mv.wy", "mv.tx", "cache", "download", "library", "catalog", "local",
)
private val oldLocation = Regex("""(?im)(?:^|[\s"',;{])(?:location|redirect[-_ ]?(?:url|location|target))["']?\s*[:=][^\r\n]*""")
private val oldUri = Regex("""(?i)(?:(?:\b[a-z][a-z0-9+.-]{1,20}:)?//|\bwww\.)[^\s"'<>]+""")

private fun safeDiagnosticText(value: String, limit: Int): String {
  val bounded = value.take(2048)
  return MusicRedaction.clean(oldUri.replace(oldLocation.replace(bounded, " [地址已隐藏]"), "[地址已隐藏]"), limit)
}

private fun safePlatform(value: String) = value.takeIf { it == "other" || it in musicPlatforms }.orEmpty()
private fun safeSource(value: String) = value.takeIf { it in sourceNames || scriptId.matches(it) }.orEmpty()

/** Reapply export policy to legacy stored snapshots, and derive summaries from sanitized events. */
internal fun MusicDiagnosticReport.safeForDiagnosticExport(): MusicDiagnosticReport = copy(
  traceId = traceId.takeIf(reportId::matches).orEmpty(),
  platform = safePlatform(platform),
  title = safeDiagnosticText(title, 120),
  artist = safeDiagnosticText(artist, 100),
  song = song.takeIf(opaqueId::matches).orEmpty(),
  selected = safeSource(selected),
  selectedPlatform = safePlatform(selectedPlatform),
  selectedQuality = safeDiagnosticText(selectedQuality, 24),
  events = events.map { event ->
    event.copy(
      platform = safePlatform(event.platform),
      source = safeSource(event.source),
      quality = safeDiagnosticText(event.quality, 24),
      code = event.code?.takeIf(diagnosticCode::matches),
      detail = safeDiagnosticText(event.detail, 220),
      relatedTraceId = event.relatedTraceId?.takeIf(reportId::matches),
      error = event.error?.let { problem ->
        problem.copy(
          message = safeDiagnosticText(problem.message, 240),
          type = safeDiagnosticText(problem.type, 80),
          stack = problem.stack.filter(frame::matches),
        )
      },
    )
  },
  media = media?.copy(
    container = safeDiagnosticText(media.container, 48),
    codec = safeDiagnosticText(media.codec, 48),
    output = safeDiagnosticText(media.output, 48),
  ),
).indexed()
