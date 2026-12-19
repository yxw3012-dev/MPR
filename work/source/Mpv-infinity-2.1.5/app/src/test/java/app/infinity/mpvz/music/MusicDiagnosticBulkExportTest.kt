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
    assertEquals(listOf("较新歌曲", "另一首歌", "较早歌曲"), decoded.map { it.title })
    assertEquals(retained, decoded)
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
            stack = listOf("BilibiliMusicApi.search:78", address, "Authorization: Bearer $marker"),
          ),
        )
      },
    )
    dir.resolve("${raw.traceId}.json").writeText(Json.encodeToString(raw))
    store.close()
    val clipboard = (store.copyAll() as MusicDiagnosticClipboard.Complete).text
    val file = StringWriter()
    assertEquals(1, store.exportAll { file })
    assertEquals(clipboard, file.toString())
    for (text in listOf(clipboard, MusicDiagnosticStore.copy(raw), MusicDiagnosticStore.export(raw))) {
      assertFalse(marker in text)
      assertFalse("private.invalid" in text)
      assertFalse("Authorization:" in text)
    }
    val payload = Json.decodeFromString<List<MusicDiagnosticReport>>(clipboard).single()
    val problem = payload.events.last().error!!
    assertEquals(raw.traceId, payload.traceId)
    assertEquals(302, payload.events.last().status)
    assertTrue(problem.message.startsWith("原故障"))
    assertTrue("搜索保留词" in payload.events.last().detail)
    assertEquals(listOf("BilibiliMusicApi.search:78"), problem.stack)
    assertEquals("aac", payload.media?.codec)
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
    assertTrue(bytes > full.text.length)
    assertEquals(full, store.copyAll(bytes))
    assertEquals(MusicDiagnosticClipboard.TooLarge, store.copyAll(bytes - 1))
    val writer = StringWriter()
    assertEquals(2, store.exportAll { writer })
    assertEquals(full.text, writer.toString())
  }

  @Test fun defaultClipboardCapStillAllowsOneCompleteFileExport() = runBlocking {
    val store = MusicDiagnosticStore(folder.newFolder(), this)
    for (i in 1..2) {
      val snapshot = report("长报告 $i", i.toLong())
      val event = snapshot.events.first()
      store.submit(snapshot.copy(events = List(120) { offset ->
        event.copy(atMs = offset.toLong(), operation = 0, detail = "步骤 $offset：" + "样".repeat(170))
      }))
    }
    store.close()

    assertEquals(MusicDiagnosticClipboard.TooLarge, store.copyAll())
    val writer = StringWriter()
    assertEquals(2, store.exportAll { writer })
    assertTrue(writer.toString().toByteArray(Charsets.UTF_8).size > 96 * 1024)
    val decoded = Json.decodeFromString<List<MusicDiagnosticReport>>(writer.toString())
    assertEquals(listOf("长报告 2", "长报告 1"), decoded.map { it.title })
    assertTrue(decoded.all { it.events.size == 120 })
  }

  @Test fun existingDetailCopyAndExportRemainAFullSingleReport() {
    val detail = report("一条完整记录", 20L)
    assertEquals(detail, Json.decodeFromString<MusicDiagnosticReport>(MusicDiagnosticStore.copy(detail)))
    assertEquals(detail, Json.decodeFromString<MusicDiagnosticReport>(MusicDiagnosticStore.export(detail)))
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
