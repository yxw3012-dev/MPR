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
    val ids = ExportIds()
    reports.sortedByDescending { it.timeMillis }.forEachIndexed { index, report ->
      val json = MusicDiagnosticStore.copy(report, ids)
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
    val ids = ExportIds()
    reports.sortedByDescending { it.timeMillis }.forEachIndexed { index, report ->
      if (index != 0) out.append(',')
      out.append(MusicDiagnosticStore.copy(report, ids))
    }
    out.append(']')
  }
}

private val reportId = Regex("[a-fA-F0-9]{8}-(?:[a-fA-F0-9]{4}-){3}[a-fA-F0-9]{12}")
private val scriptId = Regex("js\\.[a-f0-9]{12}")
private val diagnosticCode = Regex("-?[0-9]{1,12}")
private val exceptionNames = setOf(
  "MusicResolutionException", "IllegalStateException", "IllegalArgumentException", "NullPointerException",
  "UninitializedPropertyAccessException", "UnsupportedOperationException", "SecurityException",
  "IndexOutOfBoundsException", "ArrayIndexOutOfBoundsException", "ConcurrentModificationException",
  "ClassCastException", "NoSuchElementException", "IOException", "EOFException", "FileNotFoundException",
  "UnknownHostException", "ConnectException", "SocketException", "SocketTimeoutException", "ProtocolException",
  "SSLException", "SSLHandshakeException", "SSLPeerUnverifiedException", "TimeoutCancellationException",
  "SerializationException", "JsonDecodingException", "MissingFieldException", "JSONException",
)
private val diagnosticFrame = Regex("""([A-Za-z][A-Za-z0-9]*)(?:[$][A-Za-z0-9_]+)*\.[A-Za-z0-9_@$<>-]{1,80}:([1-9][0-9]{0,3})""")
private val diagnosticFiles = setOf(
  "BilibiliMusicApi", "LxRuntime", "MusicAudioCache", "MusicCatalogSearch", "MusicGateway", "MusicHttpTrace",
  "MusicMediaConnection", "MusicMediaProxy", "MusicPlatformPlayback", "MusicPlaybackRequests",
  "MusicPlaybackResolver", "MusicPlaybackTrace", "MusicPlayerBridge", "MusicResolutionFailure",
  "MusicScriptExecutionGate", "MusicSourcePlan", "MusicSourceScheduler", "OnlineMusicRepository",
  "PlatformMusicApi", "QqAccountPlaybackCodec",
)
private val proxyResponses = setOf("response=410", "response=416", "response=503")

internal fun diagnosticExceptionType(name: String): String? = name.takeIf(exceptionNames::contains)

private fun diagnosticLocation(rawFrame: String): String? {
  if (rawFrame.length > 100) return null
  val match = diagnosticFrame.matchEntire(rawFrame) ?: return null
  val declaringClass = match.groupValues[1].removeSuffix("Kt")
  val file = diagnosticFiles.firstOrNull { it == declaringClass } ?: return null
  // Project file symbol + numeric line only, never a path, method name or raw frame.
  return "$file.kt:${match.groupValues[2].toInt()}"
}

internal fun MusicProblem.safeDiagnosticSummary(): MusicProblem = copy(
  message = "",
  type = diagnosticExceptionType(type).orEmpty(),
  stack = stack.asSequence().take(16).mapNotNull(::diagnosticLocation).distinct().take(2).toList(),
)
private val sourceNames = setOf(
  "", "bilibili", "account.wy", "account.tx", "mv.wy", "mv.tx", "cache", "download", "library", "catalog", "local",
)
internal class ExportIds {
  private val ids = mutableMapOf<String, String>()
  private fun fresh(key: String) = ids.getOrPut(key) { java.util.UUID.randomUUID().toString() }
  fun trace(id: String) = id.takeIf(reportId::matches)?.let(::fresh)
  fun source(value: String) = when {
    value in sourceNames -> value
    scriptId.matches(value) -> "js." + fresh(value).replace("-", "").take(12)
    else -> ""
  }
}

private fun quality(value: String) =
  value.takeIf { it in setOf("128k", "320k", "flac", "flac24bit", "hires", "audio", "dash", "platform") }.orEmpty()

private fun safePlatform(value: String) = value.takeIf { it == "other" || it in musicPlatforms }.orEmpty()
/** Reapply export policy to legacy stored snapshots, and derive summaries from sanitized events. */
internal fun diagnosticEntry(value: String) = value.takeIf {
  it in setOf("ACCOUNT_PAGE","SEARCH","LIBRARY","HISTORY","FAVORITES","PLAYLIST","WEB_LOGIN","SMS_LOGIN")
}.orEmpty()

internal fun diagnosticSongId(platform: String, value: String) = value.takeIf {
  when (platform) {
    "kg" -> it.matches(Regex("(?:[a-fA-F0-9]{32}|[0-9]{1,24})"))
    "wy" -> it.matches(Regex("[0-9]{1,24}"))
    "tx" -> it != "search" && it.matches(Regex("[a-zA-Z0-9]{1,64}"))
    else -> false
  }
}.orEmpty()

internal fun MusicDiagnosticReport.safeForDiagnosticExport(ids: ExportIds = ExportIds()): MusicDiagnosticReport = copy(
  traceId = ids.trace(traceId).orEmpty(),
  parent = parent?.let(ids::trace),
  chain = chain?.let(ids::trace),
  buildSha = buildSha.takeIf { it.matches(Regex("[a-fA-F0-9]{7,40}")) }.orEmpty(),
  platform = safePlatform(platform),
  entry = diagnosticEntry(entry),
  loginStage = loginStage.takeIf { it in setOf("SESSION","PROFILE","SAVE","VERIFIED","SUBMIT") }.orEmpty(),
  catalogId = diagnosticSongId(platform,catalogId),
  mediaMid = if (platform == "tx") diagnosticSongId("tx",mediaMid) else "",
  title = if (diagnosticSongId(platform,catalogId).isNotEmpty()) MusicRedaction.clean(title,120) else "",
  artist = if (diagnosticSongId(platform,catalogId).isNotEmpty()) MusicRedaction.clean(artist,100) else "",
  song = "", queueIndex = if (diagnosticSongId(platform,catalogId).isNotEmpty()) queueIndex else -1,
  selected = ids.source(selected),
  selectedPlatform = safePlatform(selectedPlatform),
  selectedQuality = quality(selectedQuality),
  routePlans = routePlans.take(MUSIC_ROUTE_PLAN_LIMIT).map { it.bounded() },
  routePlansOmitted = routePlansOmitted.coerceIn(0, MUSIC_ROUTE_COUNT_LIMIT),
  routesNotStarted = routesNotStarted.boundedRouteDecisions(),
  events = events.map { event ->
    event.copy(
      platform = safePlatform(event.platform),
      source = ids.source(event.source),
      quality = quality(event.quality),
      code = event.code?.takeIf(diagnosticCode::matches),
      // The proxy writes this local response separately from the upstream event.status.
      detail = when (event.stage) {
        MusicPlaybackStage.PROXY -> event.detail.takeIf { it in proxyResponses }
        MusicPlaybackStage.MATCH -> event.detail.substringBefore(' ').takeIf { it in setOf(
          "family", "family-duration", "preview-duration", "preview-artist", "version", "title", "title-boundary",
          "artist", "duration", "duration-missing", "insufficient-evidence", "title+artists+version", "shortlist") }
        MusicPlaybackStage.SEARCH -> event.detail.takeIf { it in setOf("title-artist","title-only","alias","collection","next-page") }
        else -> null
      }.orEmpty(),
      relatedTraceId = event.relatedTraceId?.let(ids::trace),
      error = event.error?.safeDiagnosticSummary(),
    )
  },
  media = media?.copy(
    container = "", output = "",
    codec = media.codec.takeIf { it in setOf("aac", "vorbis", "mp3", "flac", "opus", "alac") }.orEmpty(),
  ),
).indexed()
