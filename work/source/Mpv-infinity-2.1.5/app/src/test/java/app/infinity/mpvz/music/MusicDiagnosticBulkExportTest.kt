/* SPDX-License-Identifier: AGPL-3.0-or-later */
package app.infinity.mpvz.music

import java.io.StringWriter
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class MusicDiagnosticBulkExportTest {
  @get:Rule val folder = TemporaryFolder()

  @Test fun clipboardIncludesEveryRetainedReportEvenWhenAllAreHiddenByFilters() = runBlocking {
    val store = MusicDiagnosticStore(folder.newFolder(), this)
    store.submit(report("较新歌曲", 30L))
    store.submit(report("较早歌曲", 10L))
    store.submit(report("另一首歌", 20L))
    store.close()
    val retained = store.read()
    assertTrue(retained.filter { it.matches("不存在的歌", "tx", null, 1_000L) }.isEmpty())

    val complete = store.copyAll() as MusicDiagnosticClipboard.Complete
    val decoded = Json.decodeFromString<List<MusicDiagnosticReport>>(complete.text)
    assertEquals(3, complete.count)
    assertEquals(listOf(30L, 20L, 10L), decoded.map { it.timeMillis })
    assertTrue(decoded.all { it.title.isEmpty() && it.artist.isEmpty() })
    decoded.forEach {
      assertEquals(302, it.events.last().status)
      assertEquals(MusicPlaybackStage.SEARCH, it.attempts.single().stage)
    }
  }

  @Test fun legacyStoredReportsAreRedactedAgainForClipboardAndJsonFile() = runBlocking {
    val dir = folder.newFolder()
    val store = MusicDiagnosticStore(dir, this)
    val standard = report("保留歌名", 30L)
    val marker = "fixtureNeverExport"
    val address = "https://private.invalid/$marker"
    val raw = standard.copy(
      artist = "演唱者 Authorization: Bearer $marker",
      song = address,
      selected = "raw-$marker",
      selectedQuality = "Cookie: $marker",
      media = MusicMediaInfo("m4a", "aac", "//private.invalid/$marker", sampleRateHz = 44_100),
      attempts = standard.attempts.map { it.copy(reason = "guessed-$marker") },
      events = standard.events.map { event ->
        event.copy(
          quality = "vkey=$marker",
          code = marker,
          detail = "搜索保留词 Location: /relative/$marker",
          relatedTraceId = address,
          error = event.error?.copy(
            message = "原故障 $address",
            type = "Cookie: $marker",
            stack = listOf(
              "BilibiliMusicApi.search:78", address, "Authorization: Bearer $marker",
              "MusicMediaProxy.open:/private/$marker", "ArbitraryClass.$marker:123",
              "MusicMediaProxy.serve:-1",
            ),
          ),
        )
      },
    )
    dir.resolve("${raw.traceId}.json").writeText(Json.encodeToString(raw))
    store.close()
    val clipboard = (store.copyAll() as MusicDiagnosticClipboard.Complete).text
    val file = StringWriter()
    assertEquals(1, store.exportAll { file })
    assertNotEquals(clipboard, file.toString())
    for (text in listOf(clipboard, file.toString(), MusicDiagnosticStore.copy(raw), MusicDiagnosticStore.export(raw))) {
      assertFalse(marker in text)
      assertFalse("private.invalid" in text)
      assertFalse("Authorization:" in text)
    }
    val payload = Json.decodeFromString<List<MusicDiagnosticReport>>(clipboard).single()
    val problem = payload.events.last().error!!
    assertNotEquals(raw.traceId, payload.traceId)
    assertEquals(302, payload.events.last().status)
    assertTrue(problem.message.isEmpty())
    assertTrue(payload.events.last().detail.isEmpty())
    assertTrue(problem.type.isEmpty())
    assertEquals(listOf("BilibiliMusicApi.kt:78"), problem.stack)
    assertEquals("aac", payload.media?.codec)
  }

  @Test fun proxyFaultRetainsCauseAndCodesInAllExportPaths() = runBlocking {
    val store = MusicDiagnosticStore(folder.newFolder(), this)
    val trace = MusicPlaybackTrace(store)
    val marker = "syntheticPrivateValue"
    val fault = IllegalArgumentException("Cookie=$marker Token=$marker https://private.invalid/$marker").apply {
      stackTrace = arrayOf(
        StackTraceElement("app.infinity.mpvz.music.MusicPlaybackResolver\$prepare\$1", "invokeSuspend", "/private/$marker", 122),
        StackTraceElement("app.infinity.mpvz.music.MusicMediaProxy", "serve", "/private/$marker", 154),
        StackTraceElement("app.infinity.mpvz.music.MusicPlatformPlayback", "prepare", "/private/$marker", 22),
      )
    }
    trace.error(MusicPlaybackStage.PROXY, IllegalStateException("Bearer $marker", fault),
      MusicLayer.PROXY, MusicFailureKind.PROXY, detail = "response=503")
    trace.error(MusicPlaybackStage.PROXY,
      MusicResolutionException(MusicFailureKind.PERMISSION, "Token=$marker", httpStatus = 403, businessCode = "104003"),
      MusicLayer.UPSTREAM, MusicFailureKind.PROXY, detail = "response=503")
    trace.error(MusicPlaybackStage.PROXY, MusicResolutionException(MusicFailureKind.NO_ROUTE, "No route"),
      MusicLayer.SCHEDULER, MusicFailureKind.PROXY, detail = "response=503")
    trace.publish(MusicResult.FAILED)
    store.close()

    val raw = store.read().single()
    val clipboard = (store.copyAll() as MusicDiagnosticClipboard.Complete).text
    val writer = StringWriter()
    assertEquals(1, store.exportAll { writer })
    val singleReports = listOf(MusicDiagnosticStore.copy(raw), MusicDiagnosticStore.export(raw))
    val bulkReports = listOf(clipboard, writer.toString())
    for (text in singleReports + bulkReports) {
      for (privateValue in listOf(marker, "private.invalid", "/private/", "Bearer ", "Cookie=", "Token=")) {
        assertFalse(privateValue in text)
      }
    }
    val copies = singleReports.map { Json.decodeFromString<MusicDiagnosticReport>(it) } +
      bulkReports.map { Json.decodeFromString<List<MusicDiagnosticReport>>(it).single() }
    for (copy in copies) {
      assertEquals(0, copy.httpRequests)
      assertEquals(3, copy.events.size)
      val (local, permission, noRoute) = copy.events
      assertEquals(MusicLayer.PROXY, local.error?.layer)
      assertEquals(MusicFailureKind.PROXY, local.error?.kind)
      assertEquals("IllegalArgumentException", local.error?.type)
      assertEquals(listOf("MusicPlaybackResolver.kt:122", "MusicMediaProxy.kt:154"), local.error?.stack)
      assertEquals("response=503", local.detail)
      assertNull(local.status)
      assertEquals(MusicLayer.UPSTREAM, permission.error?.layer)
      assertEquals(MusicFailureKind.PERMISSION, permission.error?.kind)
      assertEquals(403, permission.status)
      assertEquals("104003", permission.code)
      assertEquals("response=503", permission.detail)
      assertEquals(MusicLayer.SCHEDULER, noRoute.error?.layer)
      assertEquals(MusicFailureKind.NO_ROUTE, noRoute.error?.kind)
      assertEquals("response=503", noRoute.detail)
      assertTrue(copy.events.all { it.error?.message == "" })
    }
  }

  @Test fun emptyStoreNeitherCopiesNorOpensOutput() = runBlocking {
    val store = MusicDiagnosticStore(folder.newFolder(), this)
    store.close()
    assertEquals(MusicDiagnosticClipboard.Empty, store.copyAll())
    assertEquals(0, store.exportAll { throw AssertionError("No file should be opened") })
  }

  @Test fun capIsUtf8AndNoPartialClipboardPayloadIsReturned() = runBlocking {
    val store = MusicDiagnosticStore(folder.newFolder(), this)
    store.submit(report("汉字🙂".repeat(25), 20L))
    store.submit(report("第二首歌", 10L))
    store.close()

    val full = store.copyAll() as MusicDiagnosticClipboard.Complete
    val bytes = full.text.toByteArray(Charsets.UTF_8).size
    assertTrue(bytes >= full.text.length)
    assertTrue(store.copyAll(bytes) is MusicDiagnosticClipboard.Complete)
    assertEquals(MusicDiagnosticClipboard.TooLarge, store.copyAll(bytes - 1))
    val writer = StringWriter()
    assertEquals(2, store.exportAll { writer })
    assertEquals(bytes, writer.toString().toByteArray().size)
  }

  @Test fun defaultClipboardCapStillAllowsOneCompleteFileExport() = runBlocking {
    val store = MusicDiagnosticStore(folder.newFolder(), this)
    for (i in 1..2) {
      val snapshot = report("长报告 $i", i.toLong())
      val event = snapshot.events.first()
      store.submit(snapshot.copy(events = List(320) { offset ->
        event.copy(atMs = offset.toLong(), operation = 0, durationMs = 234, http = offset + 1, status = 502, count = 123, score = 99, code = "104003", detail = "步骤 $offset：" + "样".repeat(170))
      }))
    }
    store.close()

    assertEquals(MusicDiagnosticClipboard.TooLarge, store.copyAll())
    val writer = StringWriter()
    assertEquals(2, store.exportAll { writer })
    assertTrue(writer.toString().toByteArray(Charsets.UTF_8).size > 96 * 1024)
    val decoded = Json.decodeFromString<List<MusicDiagnosticReport>>(writer.toString())
    assertEquals(listOf(2L, 1L), decoded.map { it.timeMillis })
    assertTrue(decoded.all { it.events.size == 320 })
  }

  @Test fun existingDetailCopyAndExportRemainAFullSingleReport() {
    val detail = report("一条完整记录", 20L)
    assertEquals(detail.safeForDiagnosticExport().let { it.copy(traceId = "") }, Json.decodeFromString<MusicDiagnosticReport>(MusicDiagnosticStore.copy(detail)).copy(traceId = ""))
    assertEquals(detail.safeForDiagnosticExport().let { it.copy(traceId = "") }, Json.decodeFromString<MusicDiagnosticReport>(MusicDiagnosticStore.export(detail)).copy(traceId = ""))
  }

  @Test fun mixedSchemasKeepLocalTitlesAndRenewRelatedIdsPerExport() = runBlocking {
    val store = MusicDiagnosticStore(folder.newFolder(), this)
    val first = report("privateTitle", 20L).copy(schema = 1)
    val second = report("privateQuery", 10L)
    store.submit(first)
    store.submit(second.copy(events = second.events.map { it.copy(relatedTraceId = first.traceId) }))
    store.close()
    assertEquals(setOf(1, 2), store.read().map { it.schema }.toSet())
    assertTrue(store.read().any { it.matches("privateTitle", "", null, 0) })
    val text = (store.copyAll() as MusicDiagnosticClipboard.Complete).text
    assertFalse("private" in text || first.traceId in text || first.song in text)
    val rows = Json.decodeFromString<List<MusicDiagnosticReport>>(text)
    assertEquals(rows.first().traceId, rows.last().events.first().relatedTraceId)
    assertNotEquals(text, (store.copyAll() as MusicDiagnosticClipboard.Complete).text)
  }

  @Test fun routingDecisionsSurviveBothExportsWithoutPrivateDetails() {
    val trace = MusicPlaybackTrace()
    repeat(MUSIC_ROUTE_PLAN_LIMIT + 2) { index ->
      trace.routePlan(MusicRoutePlanReport(index, mapOf(MusicProvider.SCRIPT to 1), listOf(
        MusicRouteDecisionCount(MusicProvider.ACCOUNT, MusicRouteDecision.ACCOUNT_NOT_CONFIGURED, 1),
      )))
    }
    trace.identify(OnlineSong("wy", "fixture-private-key", "fixture-private-title", "fixture-private-artist"))
    trace.routesNotStarted(listOf(MusicRouteDecisionCount(MusicProvider.SCRIPT, MusicRouteDecision.COOLDOWN, 1)))
    trace.operation("wy", "320k", "js.0123456789ab").record(
      MusicPlaybackStage.ROUTE, MusicPlaybackOutcome.COOLDOWN,
      detail = "fixture-private-script https://private.invalid/fixture-private-link Cookie=fixture-private-cookie",
      routeProvider = MusicProvider.SCRIPT, routeDecision = MusicRouteDecision.COOLDOWN,
    )
    val full = trace.report(MusicResult.FAILED).indexed()
    val compact = MusicDiagnosticStore.copy(full)
    val pretty = MusicDiagnosticStore.export(full)
    val clipboard = (MusicDiagnosticArchive.clipboard(listOf(full), MusicDiagnosticArchive.CLIPBOARD_BYTES)
      as MusicDiagnosticClipboard.Complete).text
    val archive = StringWriter().also { MusicDiagnosticArchive.write(listOf(full), it) }.toString()
    for (payload in listOf(compact, pretty, clipboard, archive)) {
      assertFalse("fixture-private" in payload || "private.invalid" in payload || "js.0123456789ab" in payload ||
        full.traceId in payload || full.song in payload)
      val decoded = if (payload.startsWith("[")) Json.decodeFromString<List<MusicDiagnosticReport>>(payload).single()
        else Json.decodeFromString<MusicDiagnosticReport>(payload)
      assertEquals(listOf(0, 1, 2, 5), decoded.routePlans.map { it.configuredScripts })
      assertEquals(2, decoded.routePlansOmitted)
      assertEquals(full.routesNotStarted, decoded.routesNotStarted)
      assertEquals(MusicRouteDecision.COOLDOWN, decoded.events.single().routeDecision)
      assertEquals(MusicProvider.SCRIPT, decoded.attempts.single().routeProvider)
      assertEquals(false, decoded.attempts.single().routeStarted)
      assertTrue(decoded.events.single().detail.isEmpty())
    }
  }

  @Test fun untypedLegacyRouteDetailsDoNotInventAnAttemptOrDecision() {
    val trace = MusicPlaybackTrace()
    trace.operation("wy", "128k", "account.wy").record(
      MusicPlaybackStage.ROUTE, MusicPlaybackOutcome.SKIPPED, detail = "route-backoff fixture-private-canary",
    )
    val json = MusicDiagnosticStore.copy(trace.report(MusicResult.FAILED))
    val decoded = Json.decodeFromString<MusicDiagnosticReport>(json)
    assertTrue(decoded.routePlans.isEmpty())
    assertTrue(decoded.routesNotStarted.isEmpty())
    assertNull(decoded.attempts.single().routeStarted)
    assertNull(decoded.events.single().routeDecision)
    assertTrue(decoded.events.single().detail.isEmpty())
    assertFalse("fixture-private-canary" in json)
  }

  private fun report(title: String, time: Long): MusicDiagnosticReport =
    MusicPlaybackTrace().run {
      identify(OnlineSong("wy", "fixture", title, "样本歌手", duration = 199))
      operation("wy", "320k", "account.wy").apply {
        record(MusicPlaybackStage.ROUTE, MusicPlaybackOutcome.START, detail = "元数据读取")
        error(MusicPlaybackStage.SEARCH, musicHttpError(302))
      }
      report(MusicResult.FAILED).copy(timeMillis = time).indexed()
    }
}
