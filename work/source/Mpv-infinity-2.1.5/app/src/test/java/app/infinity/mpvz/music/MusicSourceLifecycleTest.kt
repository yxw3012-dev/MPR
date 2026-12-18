/* SPDX-License-Identifier: AGPL-3.0-or-later */
package app.infinity.mpvz.music

import java.io.File
import java.util.UUID
import kotlinx.coroutines.*
import kotlinx.coroutines.sync.Mutex
import kotlinx.serialization.json.Json
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class MusicSourceLifecycleTest {
  @get:Rule val temp=TemporaryFolder()
  private val code="/* @name fixture */ lx.send('inited', {});"
  private val id=UUID.randomUUID().toString()
  private val lock=Mutex()
  private val tasks=MusicSourceTasks()
  private var state=MusicSourceConfigurationState(0,MusicOptions(),emptyList())
  private var writes=0
  private var fail=false
  private var duringPersist:()->Unit={}
  private val configuration=MusicSourceConfiguration(lock,{state}) { next ->
    duringPersist();if(fail)error("fixture persistence failure")
    File(temp.root,"state.txt").writeText("${next.revision}|${next.options.lockedSource}|${next.sources.joinToString{it.enabled.toString()}}")
    state=next;writes++
  }
  private val folder get()=File(temp.root,"installed").apply{mkdirs()}
  private fun source(enabled:Boolean=false):MusicSource {
    File(folder,"$id.js").writeText(code)
    return testAuthorizedSource(id,code,enabled).copy(origin="https://fixture.invalid/script")
  }
  private fun manager(onQuiesce:()->Unit={},initialize:suspend(String,String)->kotlinx.serialization.json.JsonElement={_,_->Json.parseToJsonElement("""{"wy":{"type":"music","actions":["musicUrl"],"qualitys":["320k"]}}""")})=
    MusicSourceManager(folder,lock,{state.sources},{configuration.commitSourcesLocked(it);Unit},initialize,tasks,
      configuration::requireUnlockLocked,{list,unlock->configuration.commitSourcesLocked(list,unlock);Unit},onQuiesce)
  private fun previews(fetch:suspend(String)->MusicSourceRemoteContent={MusicSourceRemoteContent(code.toByteArray(),it)}):Pair<MusicSourcePreviews,MusicSourceImportService> {
    val imports=MusicSourceImportService(File(temp.root,"drafts"),{error("unused")},fetch,{state.sources},{File(folder,"${it.id}.js").readBytes()})
    return MusicSourcePreviews(lock,{state.sources},imports,tasks) to imports
  }
  private suspend fun rejected(block:suspend()->Unit) {
    try{block();fail("Forbidden operation accepted")}catch(error:CancellationException){throw error}catch(_:Exception){}
  }
  @Test fun independentOptionPatchesNeverOverwriteEachOther()=runBlocking {
    coroutineScope {
      val a=async{configuration.patch(MusicOptionsPatch(quality="flac"))}
      val b=async{configuration.patch(MusicOptionsPatch(timeoutSeconds=30))}
      val c=async{configuration.patch(MusicOptionsPatch(autoSwitch=false))}
      awaitAll(a,b,c)
    }
    assertEquals("flac",state.options.quality);assertEquals(30,state.options.timeoutSeconds);assertFalse(state.options.autoSwitch)
    assertEquals(3L,state.revision);assertEquals(3,writes)
  }
  @Test fun wholeReplacementNeedsCurrentRevisionAndNoopDoesNotPublish()=runBlocking {
    rejected{configuration.replace(MusicOptions(),null)}
    configuration.patch(MusicOptionsPatch(quality="flac"))
    rejected{configuration.replace(MusicOptions(),0)}
    configuration.replace(state.options,state.revision);assertEquals(1,writes)
    configuration.replace(state.options.copy(timeoutSeconds=25),state.revision);assertEquals(2,writes)
  }
  @Test fun invalidQualityBoundsAndLockedTargetsAreRejected()=runBlocking {
    for(patch in listOf(MusicOptionsPatch(quality="fake"),MusicOptionsPatch(attempts=0),MusicOptionsPatch(timeoutSeconds=100),
      MusicOptionsPatch(audioCacheMb=-1),MusicOptionsPatch(lockedSource="../file"),MusicOptionsPatch(lockedSource=id)))rejected{configuration.patch(patch)}
    val disabled=source();state=state.copy(sources=listOf(disabled));rejected{configuration.patch(MusicOptionsPatch(lockedSource=id))}
    state=state.copy(sources=listOf(disabled.copy(enabled=true,authorization=null)));rejected{configuration.patch(MusicOptionsPatch(lockedSource=id))}
    assertEquals(0,writes)
  }
  @Test fun fixedSourceStopNeedsConfirmationAndAtomicallyClearsLock()=runBlocking {
    val ready=source(true);state=state.copy(options=state.options.copy(lockedSource=id),sources=listOf(ready))
    val manager=manager();rejected{manager.disable(id)}
    assertEquals(0,writes);assertTrue(state.sources.single().enabled);assertEquals(id,state.options.lockedSource)
    assertTrue(manager.disable(id,unlockLockedSource=true).changed)
    assertEquals(1,writes);assertFalse(state.sources.single().enabled);assertEquals("",state.options.lockedSource)
    assertEquals("1||false",File(temp.root,"state.txt").readText())
  }
  @Test fun failedAtomicStopKeepsBothConfigurationValuesAndReleasesBarrier()=runBlocking {
    val ready=source(true);state=state.copy(options=state.options.copy(lockedSource=id),sources=listOf(ready));fail=true
    rejected{manager().disable(id,unlockLockedSource=true)}
    assertTrue(state.sources.single().enabled);assertEquals(id,state.options.lockedSource);assertEquals(0L,state.revision)
    assertFalse(tasks.blocked(id));assertEquals(0,writes)
  }
  @Test fun executionIsBlockedBeforeOldEnabledRecordIsPersisted()=runBlocking {
    state=state.copy(sources=listOf(source(true)));var observed=false;var executed=0
    val gate=MusicScriptExecutionGate({key->state.sources.firstOrNull{it.id==key && !tasks.blocked(key)}}){executed++;Json.parseToJsonElement("{}")}
    duringPersist={
      assertTrue(state.sources.single().enabled);assertTrue(tasks.blocked(id));observed=true
      runBlocking{rejected{gate.installed(id,code,OnlineSong("wy","1","fixture"),"320k",10)}}
    }
    manager().disable(id);assertTrue(observed);assertEquals(0,executed);assertFalse(state.sources.single().enabled)
  }
  @Test fun lateUpdateAfterStopIsCancelledAndLeavesNoReadyCandidate()=runBlocking {
    val source=source();state=state.copy(sources=listOf(source));val entered=CompletableDeferred<Unit>();val release=CompletableDeferred<Unit>()
    val (previews,_)=previews{entered.complete(Unit);withContext(NonCancellable){release.await()};MusicSourceRemoteContent(code.toByteArray(),it)}
    val job=async{previews.prepare(source,MusicSourceTaskKind.UPDATE_PREVIEW)};entered.await()
    manager().disable(id);release.complete(Unit)
    try{job.await();fail("Late preview survived")}catch(_:CancellationException){}
    assertTrue(File(temp.root,"drafts").listFiles().orEmpty().isEmpty())
    assertTrue(tasks.states.value.any{it.kind==MusicSourceTaskKind.UPDATE_PREVIEW && it.phase==MusicSourceTaskPhase.CANCELLED})
    assertEquals(code,File(folder,"$id.js").readText())
  }
  @Test fun previousReadyPreviewCannotAuthorizeAfterRevocation()=runBlocking {
    val source=source();state=state.copy(sources=listOf(source));val (previews,_)=previews()
    val candidate=previews.prepare(source,MusicSourceTaskKind.CHECK);assertEquals(0L,candidate.targetGeneration)
    manager().disable(id,true)
    rejected{previews.preview(candidate.id)}
    rejected{manager().authorize(id,candidate.sha256,MusicSourcePermissions(),candidate.targetGeneration)}
    assertNull(state.sources.single().authorization)
  }
  @Test fun newerSameKindPreviewSupersedesOldWithoutDeletingNewCandidate()=runBlocking {
    val source=source();state=state.copy(sources=listOf(source));val entered=CompletableDeferred<Unit>();val release=CompletableDeferred<Unit>();var calls=0
    val (previews,_)=previews{if(++calls==1){entered.complete(Unit);withContext(NonCancellable){release.await()}};MusicSourceRemoteContent(code.toByteArray(),it)}
    val old=async{previews.prepare(source,MusicSourceTaskKind.UPDATE_PREVIEW)};entered.await()
    val latest=previews.prepare(source,MusicSourceTaskKind.UPDATE_PREVIEW);release.complete(Unit)
    try{old.await();fail("Old operation survived")}catch(_:CancellationException){}
    assertEquals(latest,previews.preview(latest.id));assertEquals(1,File(temp.root,"drafts").listFiles().orEmpty().size)
  }
  @Test fun cancellingByTaskIdIsExplicitAndRejectsLateInitialization()=runBlocking {
    val source=source();state=state.copy(sources=listOf(source));val entered=CompletableDeferred<Unit>()
    val manager=manager{_,_->entered.complete(Unit);awaitCancellation()}
    val job=async{manager.enable(id)};entered.await()
    val task=tasks.states.value.single{it.phase==MusicSourceTaskPhase.RUNNING}
    assertTrue(tasks.cancel(task.id));assertFalse(tasks.cancel(task.id))
    try{job.await();fail("Cancelled initialization completed")}catch(_:CancellationException){}
    assertFalse(state.sources.single().enabled);assertEquals(MusicSourceTaskPhase.CANCELLED,tasks.states.value.single().phase)
  }
  @Test fun enablingAlreadyReadySourceDoesNotExecuteOrCommit()=runBlocking {
    state=state.copy(sources=listOf(source(true)));var count=0
    manager{_,_->count++;Json.parseToJsonElement("{}")}.enable(id)
    assertEquals(0,count);assertEquals(0,writes)
  }
  @Test fun invalidIdsMissingSourcesAndDuplicateIdsFailBeforeMutation()=runBlocking {
    rejected{manager().enable("../bad")};rejected{manager().disable(id)}
    rejected{tasks.run(MusicSourceTaskKind.CHECK,"bad"){true}}
    val source=source();state=state.copy(sources=listOf(source))
    rejected{configuration.commitSourcesLocked(listOf(source,source))};assertEquals(0,writes)
  }
  @Test fun managementCommitDoesNotCancelItselfButCancelsOldResolutionStartup()=runBlocking {
    val resolution=MusicResolutionState();val before=resolution.snapshot({MusicOptions()},{emptyList()},{0})
    val started=CompletableDeferred<Job>();val old=launch{resolution.using(before){started.complete(currentCoroutineContext().job);awaitCancellation()}}
    val registeredStartup=started.await();state=state.copy(sources=listOf(source(true)))
    duringPersist={assertTrue(registeredStartup.isCancelled)}
    manager(onQuiesce={resolution.change()}).disable(id)
    currentCoroutineContext().ensureActive();old.join();assertTrue(old.isCancelled);assertFalse(state.sources.single().enabled)
  }
  @Test fun cancellationAfterCommitCannotClaimToUndoActivation()=runBlocking {
    state=state.copy(sources=listOf(source()))
    val entered=CompletableDeferred<Unit>();val release=java.util.concurrent.CountDownLatch(1)
    duringPersist={entered.complete(Unit);check(release.await(3,java.util.concurrent.TimeUnit.SECONDS))}
    val operation=async{manager().enable(id)};entered.await()
    val task=tasks.states.value.single{it.phase==MusicSourceTaskPhase.RUNNING}
    val cancellation=async(Dispatchers.IO){tasks.cancel(task.id)}
    release.countDown();assertFalse(cancellation.await());assertTrue(operation.await().enabled)
    assertTrue(state.sources.single().enabled);assertEquals(MusicSourceTaskPhase.COMPLETED,tasks.states.value.single().phase)
  }
  @Test fun oldUnlockConfirmationDoesNotUnlockAnotherSelectedSource()=runBlocking {
    val ready=source(true);val other=testAuthorizedSource(UUID.randomUUID().toString(),code,true)
    state=state.copy(options=state.options.copy(lockedSource=other.id),sources=listOf(ready,other))
    manager().disable(id,unlockLockedSource=true)
    assertEquals(other.id,state.options.lockedSource);assertTrue(state.sources.last().enabled);assertFalse(state.sources.first().enabled)
  }
  @Test fun taskQuotaAndHistoryAreBounded()=runBlocking {
    val ready=CompletableDeferred<Unit>();val release=CompletableDeferred<Unit>();var entered=0
    val jobs=(1..8).map{async{tasks.run(MusicSourceTaskKind.IMPORT_URL){if(++entered==8)ready.complete(Unit);release.await()}}}
    ready.await();rejected{tasks.run(MusicSourceTaskKind.IMPORT_FILE){true}}
    release.complete(Unit);jobs.awaitAll()
    repeat(40){tasks.run(MusicSourceTaskKind.IMPORT_FILE){true}}
    assertTrue(tasks.states.value.size<=24);assertTrue(tasks.states.value.all{it.phase==MusicSourceTaskPhase.COMPLETED})
  }
  @Test fun oldFailureCannotRepopulateHintsAfterConfigurationChange() {
    val resolution=MusicResolutionState();val snapshot=resolution.snapshot({MusicOptions()},{emptyList()},{0})
    val health=MusicResolutionHealth();val links=MusicFailedLinks();val routes=MusicRouteBackoff();val songs=MusicResolutionCooldown<String>(1000)
    health.record("wy","fixture",MusicMetric.MEDIA,false,MusicFailureKind.NETWORK);links.failed("fixture");songs.failed("fixture")
    val route=MusicResolutionRoute("wy","fixture","hash","320k");routes.failed(route,MusicResolutionException(MusicFailureKind.NETWORK,"fixture"))
    val limited=MusicResolutionRoute("wy","fixture","hash","flac")
    routes.failed(limited,MusicResolutionException(MusicFailureKind.RATE_LIMIT,"fixture",60_000))
    routes.retainSources(mapOf("fixture" to "hash"));assertFalse(routes.available(limited))
    routes.retainSources(mapOf("fixture" to "new"));assertTrue(routes.available(limited))
    resolution.change{health.clear();links.clear();routes.clear();songs.clear()}
    assertFalse(resolution.ifCurrent(snapshot.revision){health.record("wy","fixture",MusicMetric.MEDIA,false,MusicFailureKind.NETWORK);links.failed("fixture");songs.failed("fixture")})
    assertEquals(0,health.snapshot("wy","fixture").consecutiveFailures);assertFalse(links.blocked("fixture"));assertFalse(songs.blocked("fixture"));assertTrue(routes.available(route))
  }
}
