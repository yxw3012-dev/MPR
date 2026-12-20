/* SPDX-License-Identifier: AGPL-3.0-or-later */
package app.infinity.mpvz.music

import java.io.File
import java.net.InetAddress
import java.net.Proxy
import java.util.UUID
import kotlinx.coroutines.*
import kotlinx.coroutines.sync.Mutex
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.*
import okhttp3.*
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

internal fun testAuthorizedSource(id:String,code:String,enabled:Boolean=true):MusicSource {
  val digest=musicSourceDigest(code.toByteArray())
  return MusicSource(id,"fixture","1",enabled=enabled,digest=digest,
    authorization=MusicSourceAuthorization(id,digest,MusicSourcePermissions(),MUSIC_SOURCE_POLICY_VERSION,UUID.randomUUID().toString(),1))
}

class MusicSourceAuthorizationTest {
  @get:Rule val temporary=TemporaryFolder()
  private val code="/* @name Fixture */\nlx.send('inited',{});"
  private val declaration=Json.parseToJsonElement("""{"wy":{"type":"music","actions":["musicUrl"],"qualitys":["320k","flac"]}}""")
  private var records=emptyList<MusicSource>()
  private var writes=0
  private var executions=0
  private var failCommit=false
  private val json=Json { encodeDefaults=true;ignoreUnknownKeys=true }
  private val metadata get()=File(temporary.root,"records.json")
  private val folder get()=File(temporary.root,"installed")
  private val gate=MusicScriptExecutionGate({id->records.firstOrNull{it.id==id}}){executions++;declaration}
  private fun manager(initialize:suspend(String,String)->JsonElement=gate::initialize)=MusicSourceManager(folder,Mutex(),{records},{list->
    if(failCommit)error("fixture persistence failure")
    metadata.writeText(json.encodeToString(list));records=list;writes++
  },initialize)
  private fun candidate()=MusicSourceCandidate(UUID.randomUUID().toString(),"Fixture","未声明",code.toByteArray().size,musicSourceDigest(code.toByteArray()),"本地文件")
  private suspend fun rejected(block:suspend()->Unit) {
    try{block();fail("Forbidden operation succeeded")}catch(e:CancellationException){throw e}catch(_:Exception){}
  }
  private suspend fun install(manager:MusicSourceManager)=manager.confirmInstall(candidate(),code.toByteArray())

  @Test fun installAndAuthorizePersistSeparatelyWithoutExecutingAndRestartKeepsGrant()=runBlocking {
    val manager=manager();val installed=install(manager)
    assertFalse(installed.enabled);assertNull(installed.authorization);assertEquals(0,executions)
    assertEquals(code,File(folder,"${installed.id}.js").readText())
    val authorized=manager.authorize(installed.id,installed.digest,MusicSourcePermissions())
    assertFalse(authorized.enabled);assertNotNull(authorized.authorization);assertEquals(0,executions)
    val restored=json.decodeFromString<List<MusicSource>>(metadata.readText()).map(::musicSourceAuthorizationMigration)
    assertEquals(records,restored);assertEquals(authorized.authorization,restored.single().requireAuthorization(code))
    assertEquals(2,writes)
  }
  @Test fun noConsentBlocksEnableAndBothRuntimeEntriesBeforeExecutor()=runBlocking {
    val manager=manager();val installed=install(manager)
    rejected { manager.enable(installed.id) }
    rejected { gate.initialize(installed.id,code) }
    rejected { gate.installed(installed.id,code,OnlineSong("wy","1","fixture"),"320k",10) }
    assertEquals(0,executions);assertFalse(records.single().enabled)
  }
  @Test fun explicitEnableInitializesThenPublishesCompatibleSource()=runBlocking {
    val manager=manager();val source=install(manager)
    manager.authorize(source.id,source.digest,MusicSourcePermissions())
    val ready=manager.enable(source.id)
    assertTrue(ready.enabled);assertEquals(listOf("320k","flac"),ready.platforms["wy"]);assertEquals(1,executions)
    gate.installed(source.id,code,OnlineSong("wy","1","fixture"),"320k",10)
    assertEquals(2,executions)
  }
  @Test fun catalogCredentialsAndSignedUrlsStayOutsideTheScript() = runBlocking {
    val source = testAuthorizedSource("fixture", code)
    val guarded = MusicScriptExecutionGate({ source }) { request ->
      assertFalse(request.expression.contains("privateMarker"))
      assertTrue(request.expression.contains("publicMid"))
      assertTrue(request.expression.contains("publicHash"))
      assertTrue(request.cookie.isEmpty())
      declaration
    }
    val raw = Json.parseToJsonElement("""{"cookie":"privateMarker","file":{"media_mid":"publicMid","token":"privateMarker"},
      "types":[{"hash":"publicHash","url":"https://fixture.invalid/privateMarker"}]}""").jsonObject
    guarded.installed(source.id, code, OnlineSong("wy","1","fixture",cover="https://fixture.invalid/art.jpg?token=privateMarker",raw=raw),"320k",10)
    Unit
  }

  @Test fun digestChangeCannotBorrowAuthorizationOrRun()=runBlocking {
    val manager=manager();val source=install(manager);manager.authorize(source.id,source.digest,MusicSourcePermissions())
    rejected { gate.initialize(source.id,code+" ") }
    rejected { manager.authorize(source.id,"0".repeat(64),MusicSourcePermissions()) }
    File(folder,"${source.id}.js").appendText(" ")
    rejected { manager.enable(source.id) };assertEquals(0,executions)
  }
  @Test fun policyChangeWrongSourceAndRevocationInvalidateGrant()=runBlocking {
    val source=testAuthorizedSource("fixture",code)
    rejected { source.copy(authorization=source.authorization!!.copy(policyVersion=999)).requireAuthorization(code) }
    rejected { source.copy(id="another").requireAuthorization(code) }
    rejected { source.copy(authorization=null).requireAuthorization(code) }
    assertFalse(musicSourceAuthorizationMigration(source.copy(authorization=null)).enabled)
    assertEquals(0,executions)
  }
  @Test fun legacyEnabledIsMigratedWithoutFakeConsentOrExecution() {
    val legacy=MusicSource("legacy","old","1",enabled=true)
    val migrated=musicSourceAuthorizationMigration(legacy)
    assertFalse(migrated.enabled);assertNull(migrated.authorization);assertEquals(legacy.id,migrated.id);assertEquals(0,executions)
  }
  @Test fun failedInitializationPreservesFileAndGrantButStaysDisabled()=runBlocking {
    val manager=manager {_,_->executions++;error("fixture rejected")};val source=install(manager)
    manager.authorize(source.id,source.digest,MusicSourcePermissions())
    rejected { manager.enable(source.id) }
    assertFalse(records.single().enabled);assertNotNull(records.single().authorization)
    assertEquals(code,File(folder,"${source.id}.js").readText());assertEquals(1,executions)
  }
  @Test fun unsupportedDeclarationNeverEnablesSource()=runBlocking {
    val manager=manager {_,_->Json.parseToJsonElement("""{"wy":{"type":"music","actions":["lyric"],"qualitys":["320k"]}}""")}
    val source=install(manager);manager.authorize(source.id,source.digest,MusicSourcePermissions())
    rejected{manager.enable(source.id)};assertFalse(records.single().enabled)
  }
  @Test fun revokeDuringInitializationCancelsTaskAndRejectsLateCommit()=runBlocking {
    val started=CompletableDeferred<Unit>()
    val manager=manager {_,_->started.complete(Unit);awaitCancellation()};val source=install(manager)
    manager.authorize(source.id,source.digest,MusicSourcePermissions())
    val task=async {manager.enable(source.id)};started.await();manager.disable(source.id,true)
    try{task.await();fail("Initialization survived revocation")}catch(_:CancellationException){}
    assertNull(records.single().authorization);assertFalse(records.single().enabled)
  }
  @Test fun removeDuringInitializationDoesNotResurrectRecord()=runBlocking {
    val started=CompletableDeferred<Unit>()
    val manager=manager {_,_->started.complete(Unit);withContext(NonCancellable){delay(50)};declaration};val source=install(manager)
    manager.authorize(source.id,source.digest,MusicSourcePermissions())
    val task=async {manager.enable(source.id)};started.await();manager.remove(source.id)
    try{task.await();fail("Removed source reappeared")}catch(_:CancellationException){}
    assertTrue(records.isEmpty());assertFalse(File(folder,"${source.id}.js").exists())
  }
  @Test fun duplicateUpdateCandidateAndChangedBytesCannotInstall()=runBlocking {
    val manager=manager();install(manager);val before=metadata.readText()
    rejected{install(manager)}
    val bom=("\uFEFF"+code).toByteArray()
    rejected{manager.confirmInstall(candidate().copy(sha256=musicSourceDigest(bom),sizeBytes=bom.size),bom)}
    rejected{manager.confirmInstall(candidate().copy(kind="更新候选",updateTargetId=records.single().id),code.toByteArray())}
    rejected{manager.confirmInstall(candidate(),(code+" ").toByteArray())}
    assertEquals(before,metadata.readText());assertEquals(1,records.size);assertEquals(0,executions)
  }
  @Test fun persistenceFailurePreservesUncertainFileUntilRestartWithoutInstallingOrExecuting()=runBlocking {
    val manager=manager();failCommit=true;rejected{install(manager)}
    assertTrue(records.isEmpty());assertEquals(1,folder.listFiles().orEmpty().count{it.name.endsWith(".js")});assertEquals(0,executions)
    val recoveredStorage=MusicSourceStorage(folder);assertEquals(0,recoveredStorage.collect(records).pendingFiles)
    assertTrue(folder.listFiles().orEmpty().isEmpty())
  }
  @Test fun staticCandidateRevalidationPreventsInstallingTamperedBytes()=runBlocking {
    val input=File(temporary.root,"input.js").apply{writeText(code)}
    val imports=MusicSourceImportService(File(temporary.root,"drafts"),{input.inputStream()},{error("unused")},{emptyList()},{error("unused")})
    val candidate=imports.prepareImportUri(input.path)
    rejected{imports.installationInput(candidate.id,"0".repeat(64))}
    File(temporary.root,"drafts/${candidate.id}.js").appendText(" ")
    rejected{imports.installationInput(candidate.id,candidate.sha256)};assertEquals(0,executions)
  }
  @Test fun revokedDuringExecutionCannotPublishResult()=runBlocking {
    records=listOf(testAuthorizedSource("fixture",code))
    val guarded=MusicScriptExecutionGate({records.firstOrNull()}){records=records.map{it.copy(authorization=null)};declaration}
    rejected{guarded.installed("fixture",code,OnlineSong("wy","1","fixture"),"320k",10)}
  }
  @Test fun networkPermissionAndUrlBoundaryAreEnforced() {
    // Actual resolver route IDs, distinct from OnlineSong.platform == "bili".
    assertTrue(musicSourceUsesBuiltinTransport("bilibili"));assertTrue(musicSourceUsesBuiltinTransport("account.wy"))
    assertFalse(musicSourceUsesBuiltinTransport("bili"));assertFalse(musicSourceUsesBuiltinTransport(UUID.randomUUID().toString()))
    val denied=MusicSourceNetworkPolicy(MusicSourcePermissions())
    assertThrows(IllegalArgumentException::class.java){denied.validate("https://public.invalid")}
    val allowed=MusicSourceNetworkPolicy(MusicSourcePermissions(true))
    assertEquals("https",allowed.validate("https://public.invalid/audio").scheme)
    for(url in listOf("http://public.invalid","https://public.invalid:8443","https://user:secret@public.invalid","file:///tmp/a","https://127.0.0.1","https://[::1]","https://169.254.169.254","https://100.64.0.1")) {
      assertThrows(IllegalArgumentException::class.java){allowed.validate(url)}
    }
    assertEquals("http",MusicSourceNetworkPolicy(MusicSourcePermissions(true,true)).validate("http://public.invalid/audio").scheme)
  }
  @Test fun privateDnsAnswerIsRejectedByActualTransportBeforeConnecting() {
    var lookups=0
    val policy=MusicSourceNetworkPolicy(MusicSourcePermissions(true),Dns { lookups++;listOf(InetAddress.getByName("127.0.0.1")) })
    val client=policy.client(OkHttpClient())
    try {
      assertFalse(client.followRedirects);assertFalse(client.followSslRedirects);assertEquals(Proxy.NO_PROXY,client.proxy)
      assertThrows(java.io.IOException::class.java){client.newCall(Request.Builder().url("https://source.invalid/").build()).execute().close()}
      assertEquals(1,lookups)
    } finally {client.connectionPool.evictAll();client.dispatcher.executorService.shutdown()}
  }
  @Test fun publicAddressClassifierRejectsReservedIpv4AndIpv6() {
    for(ip in listOf("0.0.0.0","10.1.2.3","172.16.0.1","192.168.1.1","198.18.0.1","192.0.2.1","224.0.0.1","::","::1","fc00::1","fe80::1","2001:db8::1","2002::1"))assertFalse(ip,musicSourcePublicAddress(InetAddress.getByName(ip)))
    for(ip in listOf("8.8.8.8","1.1.1.1","2606:4700:4700::1111"))assertTrue(ip,musicSourcePublicAddress(InetAddress.getByName(ip)))
  }
  @Test fun nativeAndNetworkQuotasRejectBeforeUnboundedWork() {
    assertThrows(IllegalArgumentException::class.java){MusicSourceHostBudget().check("__crypto_get_random_values_hex",listOf(Int.MAX_VALUE))}
    assertThrows(IllegalArgumentException::class.java){MusicSourceHostBudget().check("__crypto_pbkdf2_hex",listOf("","",Int.MAX_VALUE,256))}
    assertThrows(IllegalArgumentException::class.java){MusicSourceHostBudget().check("__music_aes",listOf("a".repeat(256*1024+1)))}
    val host=MusicSourceHostBudget();repeat(256){host.check("fixture",emptyList())}
    assertThrows(IllegalArgumentException::class.java){host.check("fixture",emptyList())}
    val network=MusicSourceNetworkBudget();repeat(8){network.request("","")}
    assertThrows(IllegalArgumentException::class.java){network.request("","")}
    assertThrows(IllegalArgumentException::class.java){network.received(8*1024*1024+1)}
  }
}
