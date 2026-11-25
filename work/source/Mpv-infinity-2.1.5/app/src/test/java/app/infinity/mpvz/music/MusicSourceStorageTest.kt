/* SPDX-License-Identifier: AGPL-3.0-or-later */
package app.infinity.mpvz.music

import java.io.File
import java.util.UUID
import kotlinx.coroutines.*
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.*
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class MusicSourceStorageTest {
  @get:Rule val temp=TemporaryFolder()
  private val lock=Mutex()
  private val tasks=MusicSourceTasks()
  private val json=Json{encodeDefaults=true}
  private val id=UUID.randomUUID().toString()
  private val root get()=File(temp.root,"sources").apply{mkdirs()}
  private val metadata get()=File(temp.root,"metadata.json")
  private var records=emptyList<MusicSource>()
  private var limits=MusicSourceStorageLimits()
  private var denyDeletes=false
  private var failCommit=""
  private var executions=0
  private val deleted=mutableListOf<File>()
  private var code="/* @name Fixture\n * @version 2.0.0\n */ const fixture=2;"
  private val oldCode="/* @name Old\n * @version 1.0.0\n */ const fixture=1;"
  private val declaration=Json.parseToJsonElement("""{"wy":{"type":"music","actions":["musicUrl"],"qualitys":["320k"]}}""")
  private val storage by lazy{MusicSourceStorage(root,limits){file->deleted+=file;if(denyDeletes)false else file.delete()}}
  private val versions by lazy{MusicSourceVersions(root,storage)}
  private var execute:suspend(MusicScriptInvocation)->JsonElement={declaration}
  private val gate=MusicScriptExecutionGate({key->records.firstOrNull{it.id==key&&!tasks.blocked(key)}}){executions++;execute(it)}
  private fun commit(value:List<MusicSource>) {
    if(failCommit=="before")error("fixture persistence failed")
    val part=File(temp.root,"metadata.part");part.writeText(json.encodeToString(value))
    java.nio.file.Files.move(part.toPath(),metadata.toPath(),java.nio.file.StandardCopyOption.ATOMIC_MOVE,java.nio.file.StandardCopyOption.REPLACE_EXISTING)
    if(failCommit=="after")error("fixture interrupted after pointer")
    records=value
  }
  private fun manager(store:MusicSourceStorage=storage)=MusicSourceManager(root,lock,{records},::commit,gate::initialize,tasks,storage=store)
  private fun start():MusicSource {
    File(root,"$id.js").writeText(oldCode)
    return testAuthorizedSource(id,oldCode).copy(version="1.0.0",origin="https://fixtures.invalid/source.js").also{commit(listOf(it))}
  }
  private val imports by lazy{MusicSourceImportService(File(temp.root,"candidates"),{code.byteInputStream()},
    {MusicSourceRemoteContent(code.toByteArray(),it)},{records},{versions.read(it)})}
  private val previews by lazy{MusicSourcePreviews(lock,{records},imports,tasks)}
  private val updates by lazy{MusicSourceUpdates(lock,{records},imports,previews,versions,tasks,gate::initializeUpdate,::commit)}
  private suspend fun update():MusicSource {
    val c=previews.prepare(records.single(),MusicSourceTaskKind.UPDATE_PREVIEW)
    return updates.activate(MusicSourceUpdateConfirmation(c.id,c.sha256,c.targetDigest!!,c.targetVersionRevision!!,
      c.targetGeneration!!,c.retrievalUrls,MusicSourcePermissions()))
  }
  private fun candidate(value:String=code)=MusicSourceCandidate(UUID.randomUUID().toString(),"Fixture","2.0.0",value.toByteArray().size,musicSourceDigest(value.toByteArray()),"本地文件")
  private suspend fun rejected(block:suspend()->Unit){try{block();fail("Unexpected success")}catch(e:CancellationException){throw e}catch(_:Exception){}}
  private suspend fun version(value:String,base:MusicSource):MusicSource=versions.prepare(
    testAuthorizedSource(base.id,value).copy(versionedFile=true,version=value),value.toByteArray())

  @Test fun collectorKeepsCurrentAndPreviousAndRemovesLegacyAtomicAndAbandonedFiles()=runBlocking<Unit> {
    val old=start();val next=update();val previous=next.previousVersion!!
    val abandoned=version("const abandoned=1;",old)
    for(name in listOf("$id.js.bak","$id.js.new","$id.part"))File(root,name).writeText("stale")
    val vpart=File(versions.file(next).parentFile,"${"a".repeat(64)}.part").apply{writeText("stale")}
    val userFile=File(temp.root,"user-download.mp3").apply{writeText("download")}
    val status=storage.collect(records)
    assertEquals(0,status.pendingFiles);assertEquals(0,status.blockedEntries)
    assertTrue(versions.file(next).exists());assertTrue(versions.file(previous).exists());assertFalse(versions.file(abandoned).exists())
    assertFalse(File(root,"$id.js").exists());assertFalse(vpart.exists());assertEquals("download",userFile.readText());assertEquals(1,executions)
  }
  @Test fun repeatedUpdatesAndRollbackRetainOnlyReferencedBytes()=runBlocking<Unit> {
    val first=start();update();code=code.replace("2.0.0","3.0.0").replace("fixture=2","fixture=3");val third=update()
    assertFalse(versions.file(first.copy(versionedFile=true)).exists())
    assertEquals(2,versions.file(third).parentFile!!.listFiles()!!.count{it.name.endsWith(".js")})
    val back=updates.rollback(id,third.digest,third.versionRevision,third.previousVersion!!.digest)
    assertNull(back.previousVersion);assertFalse(versions.file(third).exists());assertTrue(versions.file(back).exists())
  }
  @Test fun removalIsIdempotentAndRemovesAllVersionsAndAtomicRemnants()=runBlocking<Unit> {
    start();val current=update();File(root,"$id.js.bak").writeText("old")
    val first=manager().remove(id);assertTrue(first.sourceRemoved);assertTrue(first.changed);assertFalse(first.cleanupPending)
    assertTrue(records.isEmpty());assertFalse(versions.file(current).exists());assertFalse(versions.file(current.previousVersion!!).exists())
    val second=manager().remove(id);assertTrue(second.sourceRemoved);assertFalse(second.changed);assertFalse(second.cleanupPending)
    assertEquals(1,executions);assertTrue(root.listFiles().orEmpty().all{it.name=="versions"})
  }
  @Test fun failedDeleteNeverRestoresRegistrationAndCanRetryAfterRestart()=runBlocking<Unit> {
    start();val current=update();denyDeletes=true
    val removed=manager().remove(id)
    assertTrue(removed.sourceRemoved);assertTrue(removed.cleanupPending);assertTrue(records.isEmpty());assertTrue(storage.state.value.pendingFiles>0)
    assertTrue(versions.file(current).exists());rejected{gate.installed(id,code,OnlineSong("wy","1","fixture"),"320k",10)}
    records=json.decodeFromString(metadata.readText());val restarted=MusicSourceStorage(root)
    val retried=manager(restarted).remove(id)
    assertTrue(retried.sourceRemoved);assertFalse(retried.changed);assertFalse(retried.cleanupPending);assertFalse(versions.file(current).exists());assertEquals(1,executions)
  }
  @Test fun commitFailureDefersEveryDeleteUntilAuthoritativeRestart()=runBlocking<Unit> {
    val old=start();File(root,"$id.part").writeText("orphan");failCommit="before"
    rejected{manager().remove(id)}
    assertEquals(old,records.single());assertTrue(storage.state.value.requiresRestart);assertTrue(deleted.isEmpty())
    storage.collect(records);assertTrue(deleted.isEmpty());assertTrue(File(root,"$id.part").exists())
    rejected{manager().confirmInstall(candidate(),code.toByteArray())}
    val restored=json.decodeFromString<List<MusicSource>>(metadata.readText());MusicSourceStorage(root).collect(restored)
    assertEquals(oldCode,File(root,"$id.js").readText());assertFalse(File(root,"$id.part").exists())
  }
  @Test fun installInterruptedAfterCommitKeepsReferencedFileOnRestartWithoutExecuting()=runBlocking<Unit> {
    failCommit="after";rejected{manager().confirmInstall(candidate(),code.toByteArray())}
    assertTrue(records.isEmpty());assertTrue(storage.state.value.requiresRestart)
    val saved=json.decodeFromString<List<MusicSource>>(metadata.readText());assertEquals(1,saved.size);assertFalse(saved.single().enabled)
    val restarted=MusicSourceStorage(root);restarted.collect(saved)
    assertTrue(MusicSourceVersions(root,restarted).file(saved.single()).exists());assertEquals(0,executions)
  }
  @Test fun sourceCountQuotaRejectsNewInstallWithoutEvictingInstalledSource()=runBlocking<Unit> {
    limits=MusicSourceStorageLimits(maxSources=1);val old=start()
    rejected{manager().confirmInstall(candidate(),code.toByteArray())}
    assertEquals(old,records.single());assertTrue(File(root,"$id.js").exists());assertEquals(0,executions)
    manager().remove(id);val installed=manager().confirmInstall(candidate(),code.toByteArray());assertFalse(installed.enabled)
  }
  @Test fun byteQuotaRejectsStagingAndKeepsCurrentSource()=runBlocking<Unit> {
    limits=MusicSourceStorageLimits(maxBytes=oldCode.toByteArray().size.toLong()+1);val old=start()
    rejected{update()};assertEquals(old,records.single());assertTrue(File(root,"$id.js").exists())
    assertTrue(root.listFiles().orEmpty().none{it.name=="versions"});assertEquals(1,executions)
  }
  @Test fun preexistingOverQuotaNeverEvictsReferencedData()=runBlocking<Unit> {
    limits=MusicSourceStorageLimits(maxSources=0,maxBytes=1);val old=start();val state=storage.collect(records)
    assertTrue(state.overLimit);assertTrue(File(root,"$id.js").exists());assertEquals(old,records.single())
    rejected{storage.reserve(records,listOf(File(root,"${UUID.randomUUID()}.js") to 1),true)}
  }
  @Test fun quotaUsesPhysicalBytesLeftByFailedCleanup()=runBlocking<Unit> {
    limits=MusicSourceStorageLimits(maxBytes=5);val stale=File(root,"${UUID.randomUUID()}.js").apply{writeText("12345")};denyDeletes=true
    rejected{storage.reserve(emptyList(),listOf(File(root,"${UUID.randomUUID()}.js") to 1))}
    assertEquals(5L,storage.state.value.managedBytes);assertEquals(1,storage.state.value.pendingFiles);assertTrue(stale.exists())
  }
  @Test fun safePathsAndUnknownDirectoriesAreNeverTraversedOrDeleted()=runBlocking<Unit> {
    val outside=File(temp.root,"outside.js").apply{writeText("private")}
    rejected{musicSourceSafePath(root,File(root,"../outside.js"))};rejected{manager().remove("../outside")}
    val fake=File(root,"${UUID.randomUUID()}.js").apply{mkdir()};File(fake,"user.dat").writeText("keep")
    val state=storage.collect(emptyList());assertTrue(state.blockedEntries>0);assertEquals("private",outside.readText());assertEquals("keep",File(fake,"user.dat").readText())
  }
  @Test fun invalidMetadataReferenceStopsDestructiveCollection()=runBlocking<Unit> {
    val old=start();val bad=old.copy(id="../outside");val state=storage.collect(listOf(bad))
    assertTrue(state.blockedEntries>0);assertTrue(deleted.isEmpty());assertTrue(File(root,"$id.js").exists())
  }
  @Test fun failedCandidateCancellationInvalidatesBeforeDeleteAndHonorsQuota()=runBlocking<Unit> {
    var deny=true;val folder=File(temp.root,"drafts")
    val importer=MusicSourceImportService(folder,{code.byteInputStream()},{error("unused")},{emptyList()},{error("unused")},
      limits=MusicSourceImportLimits(maxCandidates=1),deleteFile={if(deny)false else it.delete()})
    val candidate=importer.prepareImportUri("fixture")
    rejected{importer.cancelCandidate(candidate.id)};assertEquals(1,importer.storageState.value.pendingFiles)
    rejected{importer.previewCandidate(candidate.id)};rejected{importer.installationInput(candidate.id,candidate.sha256)}
    rejected{importer.prepareImportUri("fixture")}
    deny=false;assertEquals(0,importer.cleanupExpired().pendingFiles);assertEquals(0,importer.storageState.value.candidates)
    importer.prepareImportUri("fixture");assertEquals(0,executions)
  }
  @Test fun candidateCancellationFailurePersistsAsRetryInventoryAcrossRestart()=runBlocking<Unit> {
    val folder=File(temp.root,"drafts")
    val first=MusicSourceImportService(folder,{code.byteInputStream()},{error("unused")},{emptyList()},{error("unused")},deleteFile={false})
    val candidate=first.prepareImportUri("fixture");rejected{first.cancelCandidate(candidate.id)}
    val restarted=MusicSourceImportService(folder,{error("unused")},{error("unused")},{emptyList()},{error("unused")})
    assertEquals(0,restarted.cleanupExpired().pendingFiles);assertTrue(folder.listFiles().orEmpty().isEmpty());assertEquals(0,executions)
  }
  @Test fun expiredAndStaleTargetDraftsAreCleanedWithoutTouchingCurrentDrafts()=runBlocking<Unit> {
    var clock=0L;var current=true;start();val folder=File(temp.root,"drafts")
    val importer=MusicSourceImportService(folder,{code.byteInputStream()},{MusicSourceRemoteContent(code.toByteArray(),it)},
      {records},{versions.read(it)},limits=MusicSourceImportLimits(ttlMillis=100),now={clock},isCurrentTarget={it.updateTargetId==null||current})
    val target=importer.prepareUpdate(id);val local=importer.prepareImportUri("fixture")
    importer.invalidateTarget(id,7)
    assertEquals(target,importer.previewCandidate(target.id)) // A new unbound preview must survive an old stop's cleanup.
    current=false
    importer.cleanupExpired();rejected{importer.previewCandidate(target.id)};assertEquals(local,importer.previewCandidate(local.id))
    clock=100;importer.cleanupExpired();assertEquals(0,importer.storageState.value.candidates);assertEquals(oldCode,File(root,"$id.js").readText());assertEquals(0,executions)
  }
  @Test fun garbageCollectionDuringInitializationCannotDeleteActiveOrStagedVersion()=runBlocking<Unit> {
    val old=start();val entered=CompletableDeferred<Unit>();val release=CompletableDeferred<Unit>()
    execute={entered.complete(Unit);release.await();declaration}
    val updating=async{update()};entered.await();lock.withLock{storage.collect(records)}
    assertEquals(oldCode,File(root,"$id.js").readText());release.complete(Unit);val next=updating.await()
    assertTrue(versions.file(next).exists());assertTrue(versions.file(next.previousVersion!!).exists());assertEquals(1,executions)
  }
  @Test fun emptyVersionDirectoryDeleteFailureIsVisibleAndRetryable()=runBlocking<Unit> {
    File(root,"versions/$id").mkdirs();denyDeletes=true
    assertTrue(storage.collect(emptyList()).pendingSourceIds.contains(id))
    denyDeletes=false;assertEquals(0,storage.collect(emptyList()).pendingFiles);assertFalse(File(root,"versions/$id").exists())
  }
}
