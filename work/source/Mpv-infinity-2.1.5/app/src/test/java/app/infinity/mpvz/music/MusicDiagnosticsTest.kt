/* SPDX-License-Identifier: AGPL-3.0-or-later */
package app.infinity.mpvz.music

import java.net.ConnectException
import java.net.SocketTimeoutException
import java.net.UnknownHostException
import javax.net.ssl.SSLHandshakeException
import kotlinx.coroutines.*
import kotlinx.serialization.json.Json
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class MusicDiagnosticsTest {
  @get:Rule val folder = TemporaryFolder()
  private val song = OnlineSong("tx", "raw-id", "灯塔", "样本", "专辑", duration = 182)

  @Test fun layersShareOneCauseButIndependentEqualCodesStaySeparate() {
    val trace = MusicPlaybackTrace()
    val upstream = musicHttpError(502)
    trace.error(MusicPlaybackStage.HTTP_HEADERS, upstream)
    trace.error(MusicPlaybackStage.ROUTE, IllegalStateException("wrapper", upstream))
    trace.error(MusicPlaybackStage.HTTP_HEADERS, musicHttpError(502))
    val causes = trace.report(MusicResult.FAILED).safeForDiagnosticExport().events.map { it.error?.causeId }
    assertEquals(3, causes.size)
    assertNotNull(causes[0])
    assertEquals(causes[0], causes[1])
    assertNotEquals(causes[0], causes[2])
  }

  @Test fun nativeObservationRetainsTheActualUpstreamStatusInItsSummary() {
    val root = MusicPlaybackTrace()
    val route = root.operation("tx", "320k", "account.tx")
    route.record(MusicPlaybackStage.ROUTE, MusicPlaybackOutcome.START)
    route.error(MusicPlaybackStage.PROXY, musicHttpError(503))
    route.error(MusicPlaybackStage.INTERRUPT, MusicResolutionException(MusicFailureKind.SERVER, "mpv"))
    val result = root.report(MusicResult.FAILED).indexed().attempts.single()
    assertEquals(MusicPlaybackStage.INTERRUPT, result.stage)
    assertEquals(503, result.httpStatus)
  }

  @Test fun noisyMatchResultsDoNotDisplaceTheFailureOrItsRoutingDecision() {
    val root = MusicPlaybackTrace()
    root.identify(song)
    val route = root.operation("tx", "128k", "account")
    route.record(MusicPlaybackStage.ROUTE, MusicPlaybackOutcome.START, score = 12)
    route.error(MusicPlaybackStage.ACCOUNT, musicHttpError(502))
    route.error(MusicPlaybackStage.ROUTE, musicHttpError(502))
    repeat(500) {
      root.record(MusicPlaybackStage.MATCH, MusicPlaybackOutcome.REJECTED, detail = "candidate $it")
    }
    root.record(MusicPlaybackStage.END, MusicPlaybackOutcome.ERROR)
    val summary = root.report(MusicResult.FAILED).indexed()
    assertTrue(summary.suppressed > 0)
    assertEquals(12, summary.attempts.single().priority)
    assertEquals(MusicPlaybackStage.ACCOUNT, summary.attempts.single().stage)
    assertEquals(502, summary.attempts.single().httpStatus)
    assertEquals(MusicPlaybackStage.END, summary.events.last().stage)
  }

  @Test fun credentialsAreRemovedBeforeAnyWriterOrClipboardReceivesData() {
    val secrets = listOf(
      "Cookie: MUSIC_U=fixturePrivate; uid=other", "SET-cookie: secret=fixturePrivate",
      "Authorization: Bearer fixturePrivate", "proxy-authorization: Basic fixturePrivate",
      "X-Api-Key: fixturePrivate", "https://cdn.invalid/a?sign=fixturePrivate",
      "https%3A%2F%2Fcdn.invalid%2Fa%3Fkey%3DfixturePrivate", "http:\\/\\/cdn.invalid\\/fixturePrivate",
      "http://127.0.0.1:4888/fixturePrivate/play/9/c29uZw", "Token=fixturePrivate",
      """{"refresh_token":"fixturePrivate","user":"fixturePrivate"}""",
      "QQmusic_key=fixturePrivate", "vkey: fixturePrivate", "signature%3DfixturePrivate",
      "accessToken=fixturePrivate", "sessionid=fixturePrivate", "basic fixturePrivate",
      "lxmusic://tx/fixturePrivate", "foo?wsSecret=fixturePrivate", "uid=fixturePrivate",
      "Cookie:\r\n  fixturePrivate", "X-Access-Token: fixturePrivate",
      "https%253A%252F%252Fcdn.invalid%252FfixturePrivate",
      "request /0123456789_ab-cdefghijklmno/play/9/fixturePrivate",
      "request /0123456789_ab-cdefghijklmno/download/fixturePrivate",
      "user_id=fixturePrivate", "session_id=fixturePrivate", "account-id=fixturePrivate",
      "sign%3DfixturePrivate", "expiry=fixturePrivate", "x-authorization: fixturePrivate",
    )
    for (text in secrets) {
      val trace = MusicPlaybackTrace()
      trace.identify(song.copy(title = text, artist = text))
      val child = trace.operation("mg", "320k", "fixturePrivate")
      child.record(MusicPlaybackStage.SOURCE, MusicPlaybackOutcome.START, detail = "context $text", code = "fixturePrivate")
      child.error(MusicPlaybackStage.JS_RESULT, IllegalArgumentException(text), MusicLayer.SCRIPT)
      val report = trace.report(MusicResult.FAILED)
      for (result in listOf(MusicDiagnosticStore.copy(report), MusicDiagnosticStore.export(report))) {
        assertFalse("leak in $text", "fixturePrivate" in result)
        assertFalse("raw-id" in result)
        assertTrue(report.events.last().source.startsWith("js."))
      }
    }
  }

  @Test fun foldedCredentialsAreStrippedFromBothCrashAndParsedLogcatLines() {
    val exception = MusicRedaction.lines("Login error\nCookie:\r\n  fixturePrivate\n  continuationPrivate\n   end\nDone")
    assertFalse(exception.contains("Private"))
    assertTrue(exception.endsWith("Done"))
    val log = app.infinity.mpvz.presentation.crash.DebugLogReader.parseForTesting(listOf(
      "I/Network( 1234): Authorization:",
      "I/Network( 1234): fixturePrivate",
      "I/Network( 1234):    continuationPrivate",
      "D/Cookie( 1234): valuePrivate",
      "I/Network( 1234): HTTP 502",
    ))
    assertEquals(5, log.size)
    assertTrue(log.none { "Private" in it.message })
    assertEquals("HTTP 502", log.last().message)
  }

  @Test fun typedFaultsAndEvidenceKeepTransportAndScriptSeparate() {
    val errors = listOf(
      UnknownHostException("unresolved") to MusicFailureKind.DNS, ConnectException() to MusicFailureKind.TCP,
      SSLHandshakeException("handshake") to MusicFailureKind.TLS, SocketTimeoutException() to MusicFailureKind.TIMEOUT,
      musicHttpError(502) to MusicFailureKind.SERVER, musicHttpError(401) to MusicFailureKind.AUTH,
      musicHttpError(404) to MusicFailureKind.NOT_FOUND, musicHttpError(410) to MusicFailureKind.EXPIRED,
      musicHttpError(429) to MusicFailureKind.RATE_LIMIT, musicHttpError(416) to MusicFailureKind.RANGE,
      musicBusinessError("-101", "auth", MusicFailureKind.SEARCH_FAILED) to MusicFailureKind.AUTH,
    )
    errors.forEach { (cause, kind) -> assertEquals(kind, musicFailure(IllegalStateException("wrapped", cause))) }
    val http = MusicHttpFailureEvidence()
    http.completed(musicHttpError(502))
    val failure = http.scriptFailure(MusicScriptDiagnostics.error("失败", "SEARCH_FAILED", "1012", true))
    assertEquals(MusicFailureKind.SERVER, failure.kind)
    assertEquals(502, failure.httpStatus)
    assertEquals("1012", failure.businessCode)
    assertEquals(MusicFailureKind.SCRIPT, MusicScriptDiagnostics.error("e", "AUTH", "401", false).kind)
    assertEquals(MusicFailureKind.AUTH, MusicScriptDiagnostics.error("e", "SEARCH_FAILED", "401", true).kind)
    assertEquals(MusicFailureKind.PREVIEW, MusicScriptDiagnostics.error("e", "PREVIEW", null, true).kind)
    val trace = MusicPlaybackTrace()
    trace.error(MusicPlaybackStage.SEARCH, failure)
    val problem = trace.report(MusicResult.FAILED).events.single()
    assertEquals(502, problem.status)
    assertEquals("1012", problem.code)
    assertEquals(MusicLayer.UPSTREAM, problem.error?.layer)
    assertTrue(problem.error!!.stack.isNotEmpty())
  }

  @Test fun traceCorrelatesQueueStagesAndRecoveryAndFreezesTerminalResult() {
    var nanos = 0L
    val saved = mutableListOf<MusicDiagnosticReport>()
    val trace = MusicPlaybackTrace({ saved += it.indexed() }) { nanos }
    val other = MusicPlaybackTrace()
    assertNotEquals(trace.id, other.id)
    trace.identify(song)
    trace.bind(41, 1, 3, "shuffle")
    val first = trace.operation("mg", "320k", "opaque-script")
    first.record(MusicPlaybackStage.ROUTE, MusicPlaybackOutcome.START, score = 95, detail = "configured")
    first.httpRequest("cdn.invalid")
    nanos += 17_000_000
    first.error(MusicPlaybackStage.SEARCH, musicHttpError(502))
    first.error(MusicPlaybackStage.ROUTE, musicHttpError(502))
    trace.bind(42, 1, 3, "shuffle", recovery = true)
    val second = trace.operation("bili", "dash", "bilibili")
    second.record(MusicPlaybackStage.ROUTE, MusicPlaybackOutcome.START, detail = "video")
    second.httpRequest("audio.invalid")
    second.record(MusicPlaybackStage.FIRST_BYTE, MusicPlaybackOutcome.OK, 8_000_000)
    second.selected("audio")
    nanos += 16_000_000
    second.record(MusicPlaybackStage.PLAYBACK, MusicPlaybackOutcome.OK)
    second.publish(MusicResult.RECOVERED)
    trace.publish(MusicResult.ENDED)
    first.publish(MusicResult.CANCELLED)
    first.error(MusicPlaybackStage.CONNECT, musicHttpError(500))
    assertEquals(listOf(MusicResult.RECOVERED, MusicResult.ENDED), saved.map { it.result })
    val report = saved.last()
    assertEquals(trace.id, report.traceId)
    assertEquals("bilibili", report.selected)
    assertEquals("audio", report.selectedQuality)
    assertTrue(report.played)
    assertEquals(42L, report.generation)
    assertEquals(1, report.queueIndex)
    assertEquals(3, report.queueSize)
    assertEquals(33L, report.startupMs)
    assertEquals(2, report.httpRequests)
    assertEquals(1, report.recoveries)
    assertEquals(2, report.attempts.size)
    assertEquals(MusicPlaybackStage.SEARCH, report.attempts.first().stage)
    assertEquals(502, report.attempts.first().httpStatus)
    assertEquals(8L, report.attempts.last().firstByteMs)
    assertTrue(report.matches("灯塔", "mg", MusicFailureKind.SERVER, 0))
    assertTrue(report.matches(trace.id.take(7), "bili", null, 0))
    assertFalse(report.matches("灯塔", "tx", MusicFailureKind.DECODE, 0))
    assertFalse(report.matches("", "tx", null, report.timeMillis + 1))
    val exported = Json.decodeFromString<MusicDiagnosticReport>(MusicDiagnosticStore.export(report))
    val alias = exported.attempts.first().source
    assertTrue(alias.startsWith("js."))
    assertNotEquals(report.attempts.first().source, alias)
    assertNotEquals(report.traceId, exported.traceId)
    val expected = report.safeForDiagnosticExport()
    assertEquals(expected.copy(traceId = exported.traceId, events = expected.events.map {
      if (it.operation == expected.attempts.first().operation) it.copy(source = alias) else it
    }).indexed(), exported)
  }

  @Test fun reportsWithoutPlaybackAreValidInBothExportFormats() {
    for (result in listOf(MusicResult.FAILED, MusicResult.CANCELLED, MusicResult.SKIPPED, MusicResult.SEARCHED)) {
      val trace = MusicPlaybackTrace()
      trace.operation("tx", source = "catalog").record(MusicPlaybackStage.SEARCH, MusicPlaybackOutcome.START)
      val report = trace.report(result).indexed()
      assertNull(report.startupMs)
      assertEquals(report.safeForDiagnosticExport().let { it.copy(traceId = "") }, Json.decodeFromString<MusicDiagnosticReport>(MusicDiagnosticStore.copy(report)).copy(traceId = ""))
      val exported = Json.decodeFromString<MusicDiagnosticReport>(MusicDiagnosticStore.export(report))
      assertEquals(report.safeForDiagnosticExport().copy(traceId = exported.traceId), exported)
    }
  }

  @Test fun duplicateSuppressionAndOverflowPreserveTerminalFailures() {
    val trace = MusicPlaybackTrace(clock = { 0L })
    repeat(100) { trace.record(MusicPlaybackStage.BUFFER, MusicPlaybackOutcome.START) }
    assertEquals(100, trace.report(MusicResult.READY).events.single().repeats)
    repeat(800) { trace.record(MusicPlaybackStage.HTTP_CONNECT, MusicPlaybackOutcome.OK, detail = "request=$it") }
    trace.error(MusicPlaybackStage.AUDIO_OUTPUT, IllegalStateException("sink"), MusicLayer.PLAYER, MusicFailureKind.AUDIO_OUTPUT)
    val last = trace.report(MusicResult.FAILED)
    assertEquals(320, last.events.size)
    assertTrue(last.suppressed > 0)
    assertEquals(MusicFailureKind.AUDIO_OUTPUT, last.events.last().error!!.kind)
    assertEquals(MusicLayer.PLAYER, last.events.last().error!!.layer)
    assertFalse(last.played)
  }

  @Test fun writerRotatesByCountBytesAndAgeSkipsCorruptionAndReplacesSnapshots() = runBlocking {
    val root = folder.newFolder()
    val store = MusicDiagnosticStore(root, this, maxFiles = 4)
    val trace = MusicPlaybackTrace(store)
    trace.publish(MusicResult.PLAYING)
    trace.publish(MusicResult.ENDED)
    store.close()
    assertEquals(MusicResult.ENDED, store.read().single().result)
    val other = MusicDiagnosticStore(root, this, maxFiles = 4)
    repeat(9) { MusicPlaybackTrace(other).publish(MusicResult.FAILED) }
    other.close()
    root.resolve("current.tmp").writeText("stale")
    assertEquals(4, other.read().size)
    assertTrue(root.listFiles()!!.none { it.extension == "tmp" })
    root.listFiles()!!.first().writeText("{")
    assertEquals(3, other.read().size)
    val future = MusicDiagnosticStore(root, this, now = { System.currentTimeMillis() + 8 * 86400_000L })
    future.close()
    assertTrue(future.read().isEmpty())
    val tiny = MusicDiagnosticStore(root, this, maxBytes = 10)
    MusicPlaybackTrace(tiny).publish(MusicResult.SEARCHED)
    tiny.close()
    assertTrue(tiny.read().isEmpty())
  }

  @Test fun stalledWriterDropsOldSnapshotsInsteadOfBlockingThePlayer() = runBlocking {
    val store = MusicDiagnosticStore(folder.newFolder(), this)
    repeat(100) { MusicPlaybackTrace(store).publish(MusicResult.CANCELLED) }
    store.close()
    assertEquals(68, store.dropped.get())
    assertEquals(32, store.read().size)
  }

  @Test fun musicFreeUsesTheSameMatcherAndCannotSupplyAnUnboundedReport() {
    val parent = MusicPlaybackTrace()
    val child = parent.operation("tx", "320k", "custom")
    val health = MusicResolutionHealth()
    val observer = MusicScriptDiagnostics(child, song, health)
    observer.stage(0, 0)
    observer.stage(1, 999)
    assertEquals(0, observer.rank("灯塔（现场）", "样本", "专辑", 182, true))
    assertEquals(0, observer.rank("灯塔", "其他歌手", "专辑", 182, true))
    val a = observer.rank("灯塔", "样本", "精选", 182, false)
    val b = observer.rank("灯塔", "样本", "专辑", 182, false)
    assertTrue(b > a && a > 0)
    repeat(60) { observer.rank("插件不能将此字段写入报告", "", "", 60, false) }
    observer.stage(2, 0)
    val report = parent.report(MusicResult.READY)
    assertEquals(30, report.events.last().count)
    assertEquals(100, report.events.last().score)
    assertFalse("插件不能" in MusicDiagnosticStore.export(report))
    val stats = health.snapshot("tx", child.source)
    assertEquals(MusicRate(1, 1), stats.search)
    assertEquals(MusicRate(1, 1), stats.match)
  }

  @Test fun canceledDispatchesCloseBeforePublishingAndCrossTraceSearchIsExact() {
    val requests = MusicPlaybackRequests()
    val reports = mutableListOf<MusicDiagnosticReport>()
    val trace = MusicPlaybackTrace(sink = { reports += it.indexed() })
    val previous = requests.select("lxmusic://tx/sample", run = MusicPlaybackRun(trace))
    val related = "11111111-2222-4333-8444-123456789012"
    trace.record(MusicPlaybackStage.SEARCH, MusicPlaybackOutcome.REUSED, relatedTraceId = related)
    trace.record(MusicPlaybackStage.SEARCH, MusicPlaybackOutcome.REUSED, relatedTraceId = "invalidPrivate")
    val child = trace.operation("bili", "dash", "bilibili")
    child.record(MusicPlaybackStage.ROUTE, MusicPlaybackOutcome.START)
    child.record(MusicPlaybackStage.SEARCH, MusicPlaybackOutcome.START)
    requests.select("lxmusic://tx/sample")
    assertNull(requests.current(previous.run))
    val report = reports.single()
    assertEquals(MusicResult.CANCELLED, report.result)
    assertEquals(MusicPlaybackOutcome.CANCELLED, report.attempts.single().outcome)
    assertTrue(report.matches(related, "bili", null, 0))
    assertTrue(report.matches("bilibili", "", null, 0))
    assertFalse(report.matches("invalidPrivate", "", null, 0))
    assertFalse(MusicDiagnosticStore.copy(report).contains("invalidPrivate"))
    child.error(MusicPlaybackStage.SEARCH, musicHttpError(502))
    assertEquals(report.events, trace.report(MusicResult.CANCELLED).events)
  }

  @Test fun atomicReplacementConsumesOneSlotAndOversizedInputPreservesEarlierReports() = runBlocking {
    val root = folder.newFolder()
    val store = MusicDiagnosticStore(root, this, maxFiles = 2, maxBytes = 4_096)
    val trace = MusicPlaybackTrace(store)
    trace.publish(MusicResult.PLAYING)
    MusicPlaybackTrace(store).publish(MusicResult.CANCELLED)
    trace.publish(MusicResult.ENDED)
    val large = MusicPlaybackTrace(store)
    repeat(100) { large.record(MusicPlaybackStage.REQUEST, MusicPlaybackOutcome.START, detail = "event $it") }
    large.publish(MusicResult.FAILED)
    store.close()
    assertEquals(1, store.dropped.get())
    assertEquals(setOf(MusicResult.CANCELLED, MusicResult.ENDED), store.read().map { it.result }.toSet())
    assertEquals(2, root.listFiles()!!.size)
  }
}
