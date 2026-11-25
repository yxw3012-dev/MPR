/* SPDX-License-Identifier: AGPL-3.0-or-later */
package app.infinity.mpvz.music

import java.io.File
import java.util.UUID
import kotlinx.coroutines.*
import kotlinx.coroutines.sync.Mutex
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.*
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class MusicSourceUpdateTest {
  @get:Rule val temp=TemporaryFolder()
  private val lock=Mutex()
  private val tasks=MusicSourceTasks()
  private val json=Json{encodeDefaults=true}
  private val id=UUID.randomUUID().toString()
  private fun code(version:String,extra:String="")="/* @name Fixture\n * @version $version\n */\nconst fixture=1;$extra"
  private val oldCode=code("1.0.0")
  private var records=emptyList<MusicSource>()
  private var executions=0
  private var failure=""
  private var remoteBytes=code("2.0.0").toByteArray()
  private var remoteFinal="https://fixtures.invalid/new.js"
  private var fetched=mutableListOf<String>()
  private var execute:suspend(MusicScriptInvocation)->JsonElement={declaration}
  private val declaration=Json.parseToJsonElement("""{"wy":{"type":"music","actions":["musicUrl"],"qualitys":["320k"]}}""")
  private val folder get()=File(temp.root,"installed")
  private val metadata get()=File(temp.root,"metadata.json")
  private val versions by lazy{MusicSourceVersions(folder)}
  private val gate=MusicScriptExecutionGate({key->records.firstOrNull{it.id==key&&!tasks.blocked(key)}}){executions++;execute(it)}
  private fun commit(value:List<MusicSource>){
    if(failure=="before")error("fixture before atomic pointer")
    val part=File(temp.root,"metadata.part");part.writeText(json.encodeToString(value))
    java.nio.file.Files.move(part.toPath(),metadata.toPath(),java.nio.file.StandardCopyOption.ATOMIC_MOVE,java.nio.file.StandardCopyOption.REPLACE_EXISTING)
    if(failure=="after")error("fixture process stopped after pointer, before publication")
    records=value
  }
  private val imports by lazy{MusicSourceImportService(File(temp.root,"candidates"),
    {remoteBytes.inputStream()},{url->fetched.add(url);MusicSourceRemoteContent(remoteBytes,remoteFinal)},
    {records},{versions.read(it)})}
  private val previews by lazy{MusicSourcePreviews(lock,{records},imports,tasks)}
  private val updates by lazy{MusicSourceUpdates(lock,{records},imports,previews,versions,tasks,gate::initializeUpdate,::commit)}
  private val manager by lazy{MusicSourceManager(folder,lock,{records},::commit,gate::initialize,tasks)}
  private fun start(enabled:Boolean=true):MusicSource {
    folder.mkdirs();File(folder,"$id.js").writeText(oldCode)
    val source=testAuthorizedSource(id,oldCode,enabled).copy(version="1.0.0",origin="https://fixtures.invalid/source.js")
    commit(listOf(source));return source
  }
  private suspend fun candidate()=previews.prepare(records.single(),MusicSourceTaskKind.UPDATE_PREVIEW)
  private fun confirmation(c:MusicSourceCandidate)=MusicSourceUpdateConfirmation(c.id,c.sha256,c.targetDigest!!,
    c.targetVersionRevision!!,c.targetGeneration!!,c.retrievalUrls,MusicSourcePermissions())
  private suspend fun rejected(block:suspend()->Unit){try{block();fail("Unexpected success")}catch(e:CancellationException){throw e}catch(_:Exception){}}
  private suspend fun restart(){records=json.decodeFromString<List<MusicSource>>(metadata.readText()).map{versions.recover(it)}}

  @Test fun previewAndLocalUpdateNeverExecuteAndDoNotWriteInstalledBytes()=runBlocking<Unit> {
    val old=start();val remote=candidate();val local=previews.prepare(old,MusicSourceTaskKind.UPDATE_PREVIEW,uri="fixture")
    assertEquals(MusicSourceVersionChange.NEWER,updates.preview(remote.id).change)
    assertEquals(old.digest,local.targetDigest);assertEquals(old,records.single());assertEquals(oldCode,versions.read(old).toString(Charsets.UTF_8));assertEquals(0,executions)
  }
  @Test fun successfulUpdateRetainsStableIdOldBytesAndBothGrantsAcrossRestart()=runBlocking<Unit> {
    val old=start();val next=updates.activate(confirmation(candidate()))
    assertEquals(id,next.id);assertTrue(next.enabled);assertTrue(next.versionedFile);assertEquals(1L,next.versionRevision)
    assertEquals(old.digest,next.previousVersion!!.digest);assertEquals(old.authorization,next.previousVersion!!.authorization)
    assertNotEquals(old.authorization!!.consentId,next.authorization!!.consentId)
    assertEquals(oldCode,strictMusicSourceText(versions.read(next.previousVersion!!)))
    restart();assertEquals(next,records.single());assertEquals(1,executions)
    gate.installed(id,strictMusicSourceText(versions.read(next)),OnlineSong("wy","1","fixture"),"320k",10);assertEquals(2,executions)
  }
  @Test fun identicalBytesSkipInitializationAndPersistence()=runBlocking<Unit> {
    val old=start();remoteBytes=oldCode.toByteArray();val before=metadata.readText()
    assertEquals(MusicSourceVersionChange.IDENTICAL,updates.preview(candidate().id).change)
    assertEquals(old,updates.activate(confirmation(candidate())));assertEquals(before,metadata.readText());assertEquals(0,executions)
  }
  @Test fun semverPrecedenceAndUnknownLabelsAreHonest() {
    val old=testAuthorizedSource(id,oldCode).copy(version="1.0.0")
    fun result(version:String)=musicSourceVersionChange(old,MusicSourceCandidate("x","x",version,1,"f".repeat(64),"更新候选"))
    assertEquals(MusicSourceVersionChange.NEWER,result("1.0.10"));assertEquals(MusicSourceVersionChange.OLDER,result("1.0.0-rc.1"))
    assertEquals(MusicSourceVersionChange.UNKNOWN,result("v2"));assertEquals(MusicSourceVersionChange.UNKNOWN,result("01.2.3"))
    assertEquals(MusicSourceVersionChange.SAME_VERSION_CHANGED,result("1.0.0+new"))
    assertEquals(MusicSourceVersionChange.SAME_VERSION_CHANGED,result("1.0.0"))
    val pre=old.copy(version="1.0.0-rc.9")
    assertEquals(MusicSourceVersionChange.NEWER,musicSourceVersionChange(pre,MusicSourceCandidate("x","x","1.0.0-rc.10",1,"f".repeat(64),"更新候选")))
  }
  @Test fun olderVersionRequiresExplicitConfirmation()=runBlocking<Unit> {
    start();remoteBytes=code("0.9.0").toByteArray();val confirmation=confirmation(candidate())
    rejected{updates.activate(confirmation)};assertEquals(0,executions)
    updates.activate(confirmation.copy(allowOlderOrUnknown=true));assertEquals(1,executions)
  }
  @Test fun sameVersionChangedStillNeedsExactNewDigestConsent()=runBlocking<Unit> {
    start();remoteBytes=code("1.0.0","const newContent=2;").toByteArray();val c=candidate()
    assertEquals(MusicSourceVersionChange.SAME_VERSION_CHANGED,updates.preview(c.id).change)
    rejected{updates.activate(confirmation(c).copy(sha256=records.single().digest))};assertEquals(0,executions)
    updates.activate(confirmation(c));assertEquals(1,executions)
  }
  @Test fun failedInitializationAndUnsupportedDeclarationKeepOldActive()=runBlocking<Unit> {
    val old=start();execute={error("fixture init failure")};rejected{updates.activate(confirmation(candidate()))}
    assertEquals(old,records.single());execute={JsonObject(emptyMap())};rejected{updates.activate(confirmation(candidate()))}
    assertEquals(old,records.single());assertEquals(oldCode,File(folder,"$id.js").readText())
  }
  @Test fun pointerCommitFailureLeavesOldUsableAfterRestart()=runBlocking<Unit> {
    val old=start();val c=candidate();failure="before";rejected{updates.activate(confirmation(c))}
    assertEquals(old,records.single());restart();assertEquals(old,records.single())
    gate.installed(id,oldCode,OnlineSong("wy","1","fixture"),"320k",10)
  }
  @Test fun interruptionAfterPointerBeforePublicationRecoversNewWithoutExecuting()=runBlocking<Unit> {
    start();val c=candidate();failure="after";rejected{updates.activate(confirmation(c))}
    val calls=executions;restart();assertEquals(c.sha256,records.single().digest);assertEquals(calls,executions)
    assertEquals(c.sha256,musicSourceDigest(versions.read(records.single())))
  }
  @Test fun staleCompletedPreviewCannotReplaceANewerCommit()=runBlocking<Unit> {
    start();val first=candidate();remoteBytes=code("3.0.0").toByteArray();val second=candidate()
    val next=updates.activate(confirmation(second));rejected{updates.activate(confirmation(first))}
    assertEquals(next,records.single());assertEquals(1,executions)
  }
  @Test fun revokeWhileInitializingCancelsAndCannotResurrectOldGrant()=runBlocking<Unit> {
    start();val c=candidate();val entered=CompletableDeferred<Unit>();val release=CompletableDeferred<Unit>()
    execute={entered.complete(Unit);withContext(NonCancellable){release.await()};declaration}
    val updating=async{runCatching{updates.activate(confirmation(c))}}
    entered.await();manager.disable(id,true);release.complete(Unit);updating.await()
    assertNull(records.single().authorization);assertNull(records.single().previousVersion);assertFalse(records.single().enabled)
    rejected{updates.activate(confirmation(c))};assertEquals(1,executions)
  }
  @Test fun cancelledInitializationNeverCommitsAndOldCanStillPlay()=runBlocking<Unit> {
    val old=start();val entered=CompletableDeferred<Unit>();execute={entered.complete(Unit);awaitCancellation()}
    val job=launch{updates.activate(confirmation(candidate()))};entered.await()
    assertTrue(tasks.cancel(tasks.states.value.last{it.kind==MusicSourceTaskKind.UPDATE_ACTIVATE}.id));job.join()
    assertEquals(old,records.single())
  }
  @Test fun rollbackRequiresCurrentAndPreviousDigestAndPreservesDisabledState()=runBlocking<Unit> {
    val old=start(false);val next=updates.activate(confirmation(candidate()));assertFalse(next.enabled)
    rejected{updates.rollback(id,next.digest,next.versionRevision,"f".repeat(64))}
    val calls=executions;val back=updates.rollback(id,next.digest,next.versionRevision,old.digest)
    assertEquals(old.digest,back.digest);assertFalse(back.enabled);assertNull(back.previousVersion);assertEquals(calls,executions)
  }
  @Test fun rollbackOfEnabledSourceInitializesUnderSavedPermission()=runBlocking<Unit> {
    val old=start();val next=updates.activate(confirmation(candidate()))
    val back=updates.rollback(id,next.digest,next.versionRevision,old.digest)
    assertTrue(back.enabled);assertEquals(old.authorization,back.authorization);assertEquals(2,executions)
  }
  @Test fun revokeThenReauthorizeCannotRecoverHistoricalPermission()=runBlocking<Unit> {
    val old=start();val next=updates.activate(confirmation(candidate()));manager.disable(id,true)
    rejected{updates.rollback(id,next.digest,next.versionRevision,old.digest)}
    manager.authorize(id,next.digest,MusicSourcePermissions())
    rejected{updates.rollback(id,next.digest,next.versionRevision,old.digest)};assertNull(records.single().previousVersion)
  }
  @Test fun confirmedUpdateLocationIsUsedAndScriptUpdateUrlIsNeverTrusted()=runBlocking<Unit> {
    val old=start();records=listOf(old.copy(origin="",updateUrl="https://untrusted.invalid/script.js"));rejected{candidate()};assertTrue(fetched.isEmpty())
    records=listOf(old.copy(confirmedUpdateUrl="https://approved.invalid/manifest"))
    val c=candidate();assertEquals("https://approved.invalid/manifest",fetched.single())
    assertTrue(updates.preview(c.id).crossesHosts)
    rejected{updates.activate(confirmation(c).copy(retrievalUrls=listOf("wrong")))};assertEquals(0,executions)
  }
  @Test fun leaseCannotExecuteInStaticContextOrAfterEndOrUnderChangedTarget()=runBlocking<Unit> {
    val old=start();val fresh=testAuthorizedSource(id,code("2.0.0"))
    val lease=MusicSourceUpdateLease(old,fresh,code("2.0.0")){}
    rejected{musicSourceStaticOperation{gate.initializeUpdate(lease)}}
    records=listOf(old.copy(authorization=null));rejected{gate.initializeUpdate(lease)}
    records=listOf(old);lease.close();rejected{gate.initializeUpdate(lease)};assertEquals(0,executions)
  }
  @Test fun missingActiveVersionDisablesWithoutAutoExecutingOrGrantRevival()=runBlocking<Unit> {
    val old=start();val next=updates.activate(confirmation(candidate()));versions.file(next).delete()
    restart();assertFalse(records.single().enabled);assertEquals(old.digest,records.single().previousVersion!!.digest);assertEquals(1,executions)
    val damaged=records.single();updates.rollback(id,damaged.digest,damaged.versionRevision,old.digest)
    assertEquals(old.digest,records.single().digest);assertFalse(records.single().enabled)
  }
  @Test fun rollbackInitializationFailureDoesNotReplaceCurrentVersion()=runBlocking<Unit> {
    val old=start();val next=updates.activate(confirmation(candidate()));execute={error("fixture old version no longer initializes")}
    rejected{updates.rollback(id,next.digest,next.versionRevision,old.digest)}
    assertEquals(next,records.single());restart();assertEquals(next,records.single())
  }
  @Test fun newPermissionsReachOnlyTheConfirmedCandidateWithoutCookies()=runBlocking<Unit> {
    val old=start();val c=candidate();val granted=MusicSourcePermissions(publicInternet=true)
    execute={request->assertEquals(granted,request.permissions);assertEquals("",request.cookie);assertFalse(request.sdkMode)
      assertEquals(old,records.single());request.validateAuthorization();declaration}
    val next=updates.activate(confirmation(c).copy(permissions=granted))
    assertEquals(granted,next.requireAuthorization().permissions);assertEquals(MusicSourcePermissions(),next.previousVersion!!.requireAuthorization().permissions)
  }
  @Test fun removeDuringUpdateDiscardsLateInitializer()=runBlocking<Unit> {
    start();val c=candidate();val entered=CompletableDeferred<Unit>();val release=CompletableDeferred<Unit>()
    execute={entered.complete(Unit);withContext(NonCancellable){release.await()};declaration}
    val job=async{runCatching{updates.activate(confirmation(c))}};entered.await();manager.remove(id);release.complete(Unit);job.await()
    assertTrue(records.isEmpty());assertFalse(File(folder,"$id.js").exists());restart();assertTrue(records.isEmpty())
  }
  @Test fun actualDownloaderRecordsRedirectsWithoutExecutingCandidate()=runBlocking<Unit> {
    val server=com.sun.net.httpserver.HttpServer.create(java.net.InetSocketAddress("127.0.0.1",0),0)
    val base="http://127.0.0.1:${server.address.port}"
    server.createContext("/start"){exchange->exchange.responseHeaders.add("Location","$base/end");exchange.sendResponseHeaders(302,-1);exchange.close()}
    server.createContext("/end"){exchange->exchange.sendResponseHeaders(200,remoteBytes.size.toLong());exchange.responseBody.use{it.write(remoteBytes)}}
    server.start()
    val client=okhttp3.OkHttpClient.Builder().callTimeout(5,java.util.concurrent.TimeUnit.SECONDS).build()
    try{val result=MusicSourceRemoteFetcher(client).fetch("$base/start")
      assertEquals(listOf("$base/start","$base/end"),result.retrievalUrls);assertEquals("$base/end",result.finalUrl);assertEquals(0,executions)
    }finally{server.stop(0);client.connectionPool.evictAll();client.dispatcher.executorService.shutdown()}
  }
}
