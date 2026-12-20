/* SPDX-License-Identifier: AGPL-3.0-or-later */
package app.infinity.mpvz.music

import java.io.File
import java.io.InputStream
import java.io.IOException
import java.net.InetAddress
import java.net.ServerSocket
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import kotlinx.coroutines.*
import kotlinx.serialization.json.*
import org.junit.Assert.*
import org.junit.AfterClass
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class MusicSourceImportServiceTest {
  @get:Rule val temporary = TemporaryFolder()
  // Authored inert test data: these bytes are read and hashed, never evaluated.
  private val script = "/*\n * @name Fixture source\n * @version 1.2.3\n */\nlx.send('inited', {status:true});"
  private var executions = 0
  private val gate = MusicScriptExecutionGate({ id -> installed.firstOrNull { it.id==id } }) { executions++; JsonPrimitive("fixture audio") }
  private val installed = mutableListOf<MusicSource>()
  private lateinit var formal: File

  private fun service(
    fetch: suspend (String) -> MusicSourceRemoteContent = { MusicSourceRemoteContent(script.toByteArray(), "https://final.invalid/source.js") },
    open: suspend (String) -> InputStream = { File(it).inputStream() },
    read: suspend (MusicSource) -> ByteArray = { formal.readBytes() },
    limits: MusicSourceImportLimits = MusicSourceImportLimits(), clock: () -> Long = { 0 },
  ): MusicSourceImportService = MusicSourceImportService(File(temporary.root, "drafts"), open, fetch, { installed.toList() }, read, limits, clock)

  private fun installedSource(): MusicSource {
    formal = temporary.newFile("installed.js").apply { writeText(script) }
    return MusicSource("installed", "original", "1", origin = "https://origin.invalid/update", digest = musicSourceDigest(script.toByteArray()))
      .also { installed += it }
  }
  private fun drafts() = File(temporary.root,"drafts").listFiles().orEmpty().filter { it.isFile }
  private suspend fun rejected(block: suspend () -> Unit) {
    try { block(); fail("Invalid candidate accepted") } catch (e: CancellationException) { throw e } catch (_: Exception) { }
  }

  @Test fun localFileImportAndRepeatedPreviewAreStaticAndDoNotInstall() = runBlocking {
    val input = temporary.newFile("not-a-trusted-filename.bin").apply { writeText(script) }
    val manager = service()
    val candidate = manager.prepareImportUri(input.path)
    assertEquals("Fixture source",candidate.name); assertEquals("1.2.3",candidate.version)
    assertEquals(musicSourceDigest(input.readBytes()),candidate.sha256)
    assertEquals(candidate,manager.previewCandidate(candidate.id))
    assertEquals(0,executions);assertTrue(installed.isEmpty())
    assertTrue(drafts().single().name.matches(Regex("[a-f0-9-]{36}\\.js")))
    assertTrue(input.exists())
  }

  @Test fun remoteImportUsesRealDownloaderAndReportsRedirectedFinalUrlWithoutExecuting() = runBlocking {
    HttpFixture { path -> if(path=="/start") Reply(302,byteArrayOf(),"/source") else Reply(200,script.toByteArray()) }.use { server ->
      val downloader=MusicSourceRemoteFetcher()
      val manager=service(fetch=downloader::fetch)
      val original=server.url("/start")
      val candidate=manager.prepareImportUrl(original)
      assertEquals(original,candidate.originalUrl);assertEquals(server.url("/source"),candidate.finalUrl)
      assertEquals(candidate.sha256,manager.previewCandidate(candidate.id).sha256)
      assertEquals(0,executions);assertTrue(installed.isEmpty())
      assertEquals(10_000,MusicSourceRemoteFetcher.defaultClient.connectTimeoutMillis)
      assertEquals(25_000,MusicSourceRemoteFetcher.defaultClient.callTimeoutMillis)
    }
  }

  @Test fun duplicateImportIncludingUtf8BomIsFoundBeforeAnyExecution() = runBlocking {
    installedSource();val before=formal.readBytes();val records=installed.toList()
    val file=temporary.newFile("same.js").apply { writeBytes(byteArrayOf(0xef.toByte(),0xbb.toByte(),0xbf.toByte())+before) }
    val manager=service();val candidate=manager.prepareImportUri(file.path)
    assertEquals(listOf("installed"),candidate.duplicateSourceIds)
    assertEquals(listOf("installed"),manager.previewCandidate(candidate.id).duplicateSourceIds)
    assertArrayEquals(before,formal.readBytes());assertEquals(records,installed);assertEquals(0,executions)
  }

  @Test fun checkingInstalledSourceIsStaticAndDoesNotRewriteItsRecord() = runBlocking {
    val source=installedSource();val before=formal.readBytes();val records=installed.toList()
    val manager=service();val candidate=manager.checkSource(source.id)
    assertEquals(true,candidate.installedDigestMatches)
    assertEquals(candidate.sha256,manager.previewCandidate(candidate.id).sha256)
    assertEquals(records,installed);assertArrayEquals(before,formal.readBytes());assertEquals(0,executions)
  }

  @Test fun updateManifestAndDownloadedScriptOnlyCreateDraftsLeavingOldSourceIntact() = runBlocking {
    val source=installedSource();val before=formal.readBytes();val records=installed.toList()
    val changed=script.replace("1.2.3","2.0.0")
    val manager=service(fetch={ url ->
      if(url==source.origin)MusicSourceRemoteContent("{\"downloadUrl\":\"https://script.invalid/new.js\"}".toByteArray(),"https://manifest.invalid/latest")
      else MusicSourceRemoteContent(changed.toByteArray(),"https://cdn.invalid/new.js")
    })
    val candidate=manager.prepareUpdate(source.id)
    assertEquals(source.id,candidate.updateTargetId);assertEquals("2.0.0",candidate.version)
    assertEquals(source.origin,candidate.originalUrl);assertEquals("https://cdn.invalid/new.js",candidate.finalUrl)
    assertNull(candidate.installedDigestMatches)
    manager.previewCandidate(candidate.id)
    assertEquals(records,installed);assertArrayEquals(before,formal.readBytes());assertEquals(0,executions)
  }

  @Test fun inlineUpdateManifestCannotExecuteOrOverwriteOldSource() = runBlocking {
    val source=installedSource();val before=formal.readBytes()
    val data=buildJsonObject { put("data",buildJsonObject { put("script",script.replace("1.2.3","3.0.0")) }) }.toString()
    val manager=service(fetch={MusicSourceRemoteContent(data.toByteArray(),"https://manifest.invalid/inline")})
    val candidate=manager.prepareUpdate(source.id)
    assertEquals("3.0.0",candidate.version);assertEquals("https://manifest.invalid/inline",candidate.finalUrl)
    assertArrayEquals(before,formal.readBytes());assertEquals(source,installed.single());assertEquals(0,executions)
  }

  @Test fun cancellingPreviewDeletesOnlyItsTemporaryFileAndIsIdempotent() = runBlocking {
    installedSource();val manager=service();val candidate=manager.checkSource("installed")
    assertEquals(1,drafts().size);manager.cancelCandidate(candidate.id);manager.cancelCandidate(candidate.id)
    assertTrue(drafts().isEmpty());assertTrue(formal.exists());assertEquals(0,executions)
    rejected { manager.previewCandidate(candidate.id) }
    rejected { manager.cancelCandidate("../installed") }
  }

  @Test fun oversizedMalformedUtf8HtmlBinaryJsonAndPlainDocumentsAreRejected() = runBlocking {
    val bad=listOf(ByteArray(2*1024*1024+1){65},byteArrayOf(0xc3.toByte(),0x28),
      "<!DOCTYPE html><html>error</html>".toByteArray(),"/* @name fake */<body>error</body>".toByteArray(),
      byteArrayOf(0,1,2,3),"{\"message\":\"not a source\"}".toByteArray(),"ordinary document without script".toByteArray(),byteArrayOf())
    val manager=service()
    for((index,bytes) in bad.withIndex()) {
      val file=temporary.newFile("bad-$index.js").apply{writeBytes(bytes)}
      rejected { manager.prepareImportUri(file.path) };assertTrue(drafts().isEmpty())
    }
    assertEquals(0,executions);assertTrue(installed.isEmpty())
  }

  @Test fun streamingLimitRejectsOversizeEvenWithoutDeclaredLength() = runBlocking {
    HttpFixture { Reply(200,ByteArray(2*1024*1024+1){65},length=false) }.use { server ->
      val manager=service(fetch=MusicSourceRemoteFetcher()::fetch)
      rejected { manager.prepareImportUrl(server.url("/large")) }
      assertTrue(drafts().isEmpty());assertTrue(installed.isEmpty());assertEquals(0,executions)
    }
  }

  @Test fun downloadFailureCreatesNeitherDraftNorInstalledRecord() = runBlocking {
    HttpFixture { Reply(503,"unavailable".toByteArray()) }.use { server ->
      val manager=service(fetch=MusicSourceRemoteFetcher()::fetch)
      rejected { manager.prepareImportUrl(server.url("/error")) }
      assertTrue(drafts().isEmpty());assertTrue(installed.isEmpty());assertEquals(0,executions)
    }
  }

  @Test fun countTotalSizeExpiryAndRestartCleanupAreEnforced() = runBlocking {
    var clock=0L;val limits=MusicSourceImportLimits(maxCandidates=2,maxTotalBytes=script.toByteArray().size.toLong()*2,ttlMillis=100)
    val manager=service(limits=limits,clock={clock})
    val first=manager.prepareImportUrl("https://fixture.invalid/1");manager.prepareImportUrl("https://fixture.invalid/2")
    rejected { manager.prepareImportUrl("https://fixture.invalid/3") }
    manager.cancelCandidate(first.id)
    val large=service(fetch={MusicSourceRemoteContent((script+" ".repeat(100)).toByteArray(),it)},limits=limits,clock={clock})
    // A new service represents a process restart and removes orphaned files from this dedicated directory.
    large.cleanupExpired();assertTrue(drafts().isEmpty())
    val quota=service(limits=MusicSourceImportLimits(maxTotalBytes=script.toByteArray().size.toLong()))
    quota.prepareImportUrl("https://fixture.invalid/one")
    rejected { quota.prepareImportUrl("https://fixture.invalid/two") }
    val expiry=service(clock={clock},limits=limits);val candidate=expiry.prepareImportUrl("https://fixture.invalid/expire")
    clock=100;expiry.cleanupExpired();assertTrue(drafts().isEmpty());rejected{expiry.previewCandidate(candidate.id)}
    assertEquals(0,executions)
  }

  @Test fun cancellationClosesBlockedReaderAndCleansReservation() = runBlocking {
    val entered=CompletableDeferred<Unit>();val released=CountDownLatch(1)
    val manager=service(open={object:InputStream(){
      override fun read():Int { entered.complete(Unit);check(released.await(3,TimeUnit.SECONDS));return -1 }
      override fun close(){released.countDown()}
    }})
    withTimeout(5_000) {
      val job=launch{manager.prepareImportUri("fixture")};entered.await();job.cancelAndJoin()
      assertTrue(job.isCancelled);assertEquals(0L,released.count);assertTrue(drafts().isEmpty())
      assertEquals(0,executions)
    }
  }

  @Test fun alteredCandidateFailsPreviewWithoutExecuting() = runBlocking {
    val manager=service();val candidate=manager.prepareImportUrl("https://fixture.invalid/source")
    drafts().single().writeText(script.replace("Fixture source","changed"))
    rejected { manager.previewCandidate(candidate.id) }
    assertTrue(drafts().isEmpty());assertEquals(0,executions)
  }

  @Test fun managementContextBlocksExecutionEvenWhenAnIoAdapterTriesToCallIt() = runBlocking {
    suspend fun forbidden():ByteArray {
      gate.installed("installed",script,OnlineSong("wy","fixture","fixture"),"320k",15)
      return script.toByteArray()
    }
    val source=installedSource()
    val manager=service(open={forbidden().inputStream()},fetch={MusicSourceRemoteContent(forbidden(),it)},read={forbidden()})
    rejected { manager.prepareImportUri("fixture") }
    rejected { manager.prepareImportUrl("https://fixture.invalid/source") }
    rejected { manager.prepareUpdate(source.id) }
    rejected { manager.checkSource(source.id) }
    assertEquals(0,executions);assertTrue(drafts().isEmpty())
    rejected { musicSourceStaticOperation { gate.builtin(MusicScriptInvocation("","1",15,true)) } }
    rejected { gate.builtin(MusicScriptInvocation(script,"__sourceInfo()",15,false)) }
    assertEquals(0,executions)
    installed[0]=testAuthorizedSource("installed",script)
    // Positive control: the same injected evaluator is reachable for installed playback outside management.
    gate.installed("installed",script,OnlineSong("wy","fixture","fixture"),"320k",15)
    assertEquals(1,executions)
  }

  @Test fun unknownMetadataIsNotInventedAndInstalledPlaybackGateStillPassesUnchangedInputs() = runBlocking {
    val manager=service(fetch={MusicSourceRemoteContent("const x = '@name fake'; lx.send('inited', {});".toByteArray(),it)})
    val candidate=manager.prepareImportUrl("https://fixture.invalid/no-metadata")
    assertEquals("未声明",candidate.name);assertEquals("未声明",candidate.version);assertEquals(0,executions)
    var captured:MusicScriptInvocation?=null
    val fixtureSource=testAuthorizedSource("fixture",script)
    val playback=MusicScriptExecutionGate({fixtureSource}) { captured=it;JsonPrimitive("fixture audio") }
    val song = OnlineSong(
      "wy", "fixture", "Fixture title", artist = "Fixture artist", album = "Fixture album",
      cover = "https://fixture.invalid/cover.jpg", duration = 123,
      raw = buildJsonObject { put("songmid", "fixture") },
    )
    assertEquals("fixture audio",playback.installed("fixture",script,song,"320k",15,true).jsonPrimitive.content)
    assertEquals(script,captured!!.code);assertFalse(captured!!.sdkMode);assertEquals("",captured!!.cookie)
    val expectedInput = buildJsonObject {
      put("songmid", "fixture")
      put("__msMusicItem", buildJsonObject {
        put("id", song.id)
        put("title", song.title)
        put("artist", song.artist)
        put("album", song.album)
        put("artwork", song.cover)
        put("duration", song.duration)
      })
    }
    assertEquals("__resolveMusic(\"wy\",$expectedInput,\"320k\")", captured!!.expression)
    assertTrue(captured!!.playback)
  }

  @Test fun staticManagementLeavesWarmPlaybackCacheAndPendingPlaybackWorkAlone() = runBlocking {
    val source=installedSource();val manager=service()
    val state=MusicResolutionState();val song=OnlineSong("wy","fixture","fixture")
    val snapshot=state.snapshot({MusicOptions()},{installed.toList()},{1})
    val cached=state.remember(song,snapshot,ResolvedMusic(song,"https://fixture.invalid/audio","installed","320k",expiresAtMillis=Long.MAX_VALUE))
    val started=CompletableDeferred<Unit>()
    val active=launch { state.using(snapshot){started.complete(Unit);awaitCancellation()} }
    started.await()
    manager.checkSource(source.id);manager.prepareUpdate(source.id)
    assertTrue(active.isActive);assertEquals(cached,state.cached(song,snapshot));assertEquals(0,executions)
    active.cancelAndJoin()
  }

  companion object {
    @JvmStatic @AfterClass fun closeFixtureTransport() {
      MusicSourceRemoteFetcher.defaultClient.connectionPool.evictAll()
      MusicSourceRemoteFetcher.defaultClient.dispatcher.executorService.shutdown()
    }
  }

  private data class Reply(val status:Int,val bytes:ByteArray,val location:String?=null,val length:Boolean=true)
  private class HttpFixture(private val reply:(String)->Reply):java.io.Closeable {
    private val server=ServerSocket(0,8,InetAddress.getByName("127.0.0.1"))
    private val thread=Thread {
      while(!server.isClosed) {
        try { server.accept().use { socket ->
          socket.soTimeout=3_000
          val reader=socket.getInputStream().bufferedReader()
          val path=reader.readLine()?.split(' ')?.getOrNull(1) ?: "/"
          while(true){val line=reader.readLine() ?: break;if(line.isEmpty())break}
          val result=reply(path)
          val headers="HTTP/1.1 ${result.status} Fixture\r\nConnection: close\r\n"+
            (if(result.length)"Content-Length: ${result.bytes.size}\r\n" else "")+
            (result.location?.let{"Location: $it\r\n"} ?: "")+"\r\n"
          socket.getOutputStream().apply{write(headers.toByteArray());write(result.bytes);flush()}
        }}catch(_:IOException){if(server.isClosed)break}
      }
    }.apply{isDaemon=true;start()}
    fun url(path:String)="http://127.0.0.1:${server.localPort}$path"
    override fun close(){server.close();thread.join(3_000)}
  }
}
