/* SPDX-License-Identifier: AGPL-3.0-or-later */
package app.infinity.mpvz.music

import kotlinx.coroutines.*
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import org.junit.Assert.*
import org.junit.Test
import java.util.concurrent.atomic.AtomicInteger

class OriginalLookupCacheTest {
    private val key = OriginalCacheKey("晴天","all",1,1,"zh-CN")
    private val tx = OnlineSong("tx","test-mid","晴天","周杰伦")
    private val confirmed = OriginalMatch(listOf(tx))

    @Test fun concurrentLookupsShareOneTransportAndCanCancelIndependently() = runBlocking {
        val worker = CoroutineScope(SupervisorJob()+Dispatchers.Default)
        try { withTimeout(5_000L) {
            val cache=OriginalLookupCache(worker)
            val entered=CompletableDeferred<Unit>(); val release=CompletableDeferred<Unit>()
            val starts=AtomicInteger()
            val fetch:suspend ()->OriginalMatch? = { starts.incrementAndGet(); entered.complete(Unit); release.await(); confirmed }
            val first=async(start=CoroutineStart.UNDISPATCHED){cache.get(key,fetch)}
            entered.await()
            val second=async(start=CoroutineStart.UNDISPATCHED){cache.get(key,fetch)}
            first.cancelAndJoin()
            assertFalse(second.isCompleted)
            release.complete(Unit)
            assertEquals(confirmed,second.await())
            assertEquals(1,starts.get())
        } } finally { worker.cancel() }
    }

    @Test fun lastWaiterCancelsTransportAndNextCallerRetries() = runBlocking {
        val worker=CoroutineScope(SupervisorJob()+Dispatchers.Default)
        try { withTimeout(5_000L) {
            val cache=OriginalLookupCache(worker)
            val entered=CompletableDeferred<Unit>(); val stopped=CompletableDeferred<Unit>()
            val waiter=launch(start=CoroutineStart.UNDISPATCHED) { cache.get(key) {
                entered.complete(Unit)
                try { awaitCancellation() } finally { stopped.complete(Unit) }
            } }
            entered.await(); waiter.cancelAndJoin(); stopped.await()
            assertEquals(confirmed,cache.get(key){confirmed})
        } } finally {worker.cancel()}
    }

    @Test fun ttlAndScopeSeparateEmptyAnswersFromTransientFailures() = runBlocking {
        val worker=CoroutineScope(SupervisorJob()+Dispatchers.Default)
        var clock=80L
        val cache=OriginalLookupCache(worker){clock}
        try { withTimeout(5_000L) {
            assertEquals(confirmed,cache.get(key){confirmed})
            clock+=30*60_000L-1
            assertEquals(confirmed,cache.get(key){error("unexpected positive expiry")})
            clock+=1
            assertNull(cache.get(key){null})
            clock+=59_999
            assertNull(cache.get(key){error("unexpected negative expiry")})
            clock+=1
            val reads=AtomicInteger()
            repeat(2){ assertTrue(runCatching {cache.get(key){
                reads.incrementAndGet(); throw java.io.IOException("temporary")
            }}.exceptionOrNull() is java.io.IOException) }
            assertEquals(2,reads.get())
            assertEquals(confirmed,cache.get(key){confirmed})
            for (separate in listOf(key.copy(accountRevision=2),key.copy(configRevision=2),
                key.copy(locale="en-GB"),key.copy(platform="tx"),key.copy(rules=5)))
                assertNull(cache.get(separate){null})
            assertEquals(confirmed,cache.get(key){error("other scopes must not replace this entry")})
        } } finally {worker.cancel()}
    }

    @Test fun ordinarySearchDoesNotReuseAProvidersCachedPageAcrossAccounts() = runBlocking<Unit> {
        var revision=1L
        var calls=0
        val cache=MusicCatalogSearch({revision}, MusicResolutionHealth()) { _,_,_,_,_ ->
            calls++
            MusicPage(listOf(tx.copy(artist="测试账号 $revision")),false)
        }
        suspend fun search()=cache.search("晴天","tx",1,false,null,forResolution=false)
        assertEquals("测试账号 1",search().songs.single().artist)
        assertEquals("测试账号 1",search().songs.single().artist)
        assertEquals(1,calls)
        revision=2L
        assertEquals("测试账号 2",search().songs.single().artist)
        assertEquals(2,calls)
    }

    @Test fun queueReusesNativeRecordInsteadOfHidingSameTitleCovers() {
        val native=tx.copy(raw=JsonObject(mapOf("songmid" to JsonPrimitive("test-mid"),"strMediaMid" to JsonPrimitive("native-file-mid"))))
        val cover=tx.copy(id="cover-mid",artist="翻唱")
        val ui=OriginalUi(1,"晴天","all",listOf(tx),"")
        assertSame(native,ui.withNativeRows(listOf(cover,native)).current)
        val queue=ui.queue(listOf(cover,native))
        assertSame(native,queue[0]);assertSame(native.raw,queue[0].raw)
        assertSame(cover,queue[1])
        assertEquals(2,queue.size)
    }
}
