/* SPDX-License-Identifier: AGPL-3.0-or-later */
package app.infinity.mpvz.music

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeout
import kotlinx.coroutines.TimeoutCancellationException
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive

data class PlatformListState(
  val songs: List<OnlineSong> = emptyList(), val collections: List<PlatformCollection> = emptyList(),
  val page: Int = 0, val more: Boolean = false, val loading: Boolean = false, val error: String? = null,
  val retryPage: Int = 1, val endNotice: String = "", val complete: Boolean = false, val updatedAt: Long = 0,
  val initialized: Boolean = false, val fromCache: Boolean = false, val loadedSongs: Int = 0,
  val loadedCollections: Int = 0, val cacheNotice: String = "",
)

/** Existing sequential pagination plus an optional metadata journal. View changes never call this store. */
class PlatformPageStore(private val loader: suspend (Int) -> PlatformPage, private val errorText: (Throwable) -> String,
  private val cache: PlatformPlaylistCache.Slot? = null) {
  private val mutex = Mutex()
  private val opening = Mutex()
  private val value = MutableStateFlow(PlatformListState())
  val state = value.asStateFlow()
  private var pendingSongs = emptyList<OnlineSong>()
  private var pendingItems = emptyList<PlatformCollection>()
  private var retainedSongs = emptyList<OnlineSong>()
  private var retainedItems = emptyList<PlatformCollection>()
  private var lastFailure = Long.MIN_VALUE
  private var synchronizing = false
  private var lastSync = Long.MIN_VALUE
  private fun valid() = cache?.valid() != false
  private fun now() = cache?.now() ?: System.currentTimeMillis()
  fun invalidate() { value.value = PlatformListState() }

  /** Disk restore is deliberately independent of network verification. */
  suspend fun restore() = opening.withLock { restoreCache() }
  private suspend fun restoreCache() {
    if(!valid()||value.value.initialized)return
    val snapshot=cache?.read()?:return
    if(!valid())return
    val (songs,items)=withContext(Dispatchers.Default){snapshot.pages.flatMap{it.songs}.distinctBy{it.key} to
      PlatformContentCodec.distinctCollections(snapshot.pages.flatMap{it.items})}
    value.value=PlatformListState(songs,items,snapshot.pages.size,more=!snapshot.complete&&snapshot.pages.lastOrNull()?.more==true,
      complete=snapshot.complete,updatedAt=snapshot.updatedAt,initialized=true,fromCache=true,loadedSongs=songs.size,loadedCollections=items.size)
  }

  /** One background verification round. Old snapshots remain visible until a complete replacement. */
  suspend fun synchronize(onSnapshot:suspend()->Unit = {}) = opening.withLock {
    restoreCache()
    if(lastSync!=Long.MIN_VALUE&&now()-lastSync in 0 until 60_000L)return@withLock
    if(!valid()||lastFailure!=Long.MIN_VALUE&&now()-lastFailure in 0 until PlatformPlaylistCachePolicy.FAILURE_BACKOFF_MS)return@withLock
    mutex.lock()
    if(!valid()){mutex.unlock();return@withLock}
    val before=value.value
    synchronizing=true
    val pages=mutableListOf<PlatformPage>()
    val songs=linkedMapOf<String,OnlineSong>()
    val items=linkedMapOf<String,PlatformCollection>()
    var cacheNotice=""
    suspend fun savePage(number:Int,page:PlatformPage,complete:Boolean){
      try{cache?.write(number,page,complete)}catch(e:CancellationException){throw e}catch(_:Exception){
        if(!valid())throw CancellationException("账号缓存已失效")
        cacheNotice="缓存未能保存，当前列表仍可使用"
      }
    }
    try {
      if(!before.initialized){value.value=before.copy(loading=true,error=null);onSnapshot()}
      withTimeout(90_000){
        var page=1
        while(true){
          check(page<=4096){"平台分页超出范围"}
          val result=PlatformPlaylistCache.metadataPage(loader(page))
          if(!valid())throw CancellationException("账号缓存已失效")
          val previous=songs.size+items.size
          result.songs.forEach{songs[it.key]=it};result.items.forEach{items[it.kind+":"+it.id]=it}
          check(!result.more||songs.size+items.size>previous||result.advanceWithoutItems){"平台重复返回同一页，已保留原有数据"}
          pages+=result
          if(!before.initialized){
            savePage(page,result,complete=!result.more)
            value.value=PlatformListState(songs.values.toList(),items.values.toList(),page,result.more,complete=!result.more,
              updatedAt=now(),initialized=true,loadedSongs=songs.size,loadedCollections=items.size,cacheNotice=cacheNotice)
            onSnapshot()
          }
          if(!result.more)break
          page++
        }
      }
      val freshSongs=songs.values.toList();val freshItems=items.values.toList()
      val unchanged=before.complete&&before.songs==freshSongs&&before.collections==freshItems
      if(before.initialized&&(!unchanged||before.cacheNotice.isNotBlank()))pages.forEachIndexed{index,result->savePage(index+1,result,index==pages.lastIndex)}
      if(!valid())throw CancellationException("账号缓存已失效")
      pendingSongs=freshSongs;pendingItems=freshItems;retainedSongs=emptyList();retainedItems=emptyList();lastFailure=Long.MIN_VALUE
      lastSync=now()
      value.value=if(unchanged)before.copy(error=null,loading=false,updatedAt=now(),cacheNotice=cacheNotice)else PlatformListState(freshSongs,freshItems,pages.size,
        complete=true,updatedAt=now(),initialized=true,loadedSongs=freshSongs.size,loadedCollections=freshItems.size,cacheNotice=cacheNotice)
      onSnapshot()
    }catch(e:Exception){
      val cancelled=e is CancellationException
      if(cancelled&&e !is TimeoutCancellationException){if(valid())value.value=before.copy(loading=false)else invalidate();throw e}
      currentCoroutineContext().ensureActive()
      lastFailure=now()
      val fallback=if(before.initialized)before else value.value
      if(valid())value.value=fallback.copy(loading=false,error=if(e is TimeoutCancellationException)"后台同步超时，已保留本地数据"else errorText(e),initialized=true)else invalidate()
      onSnapshot()
    }finally{synchronizing=false;mutex.unlock()}
  }

  suspend fun open() = opening.withLock {
    if (!valid()) return@withLock
    if (!value.value.initialized) {
      val snapshot = cache?.read()
      if (!valid()) return@withLock
      if (snapshot != null) {
        val merged = withContext(Dispatchers.Default) {
          snapshot.pages.flatMap { it.songs }.distinctBy { it.key } to PlatformContentCodec.distinctCollections(snapshot.pages.flatMap { it.items })
        }
        val songs = merged.first; val items = merged.second
        value.value = PlatformListState(songs, items, snapshot.pages.size, complete = snapshot.complete,
          updatedAt = snapshot.updatedAt, initialized = true, fromCache = true, loadedSongs = songs.size, loadedCollections = items.size)
      }
    }
    val s = value.value
    val age = now() - s.updatedAt
    if (s.complete && age >= 0 && age < PlatformPlaylistCachePolicy.VALID_FOR_MS) return@withLock
    if (lastFailure != Long.MIN_VALUE && now() - lastFailure in 0 until PlatformPlaylistCachePolicy.FAILURE_BACKOFF_MS) return@withLock
    // Current APIs provide page numbers, not a stable snapshot/cursor. Never append to an interrupted cache.
    refresh()
  }
  suspend fun refresh() = load(1, wait = true)
  suspend fun retry() = load(value.value.retryPage)
  suspend fun next() { val s = value.value; if (!synchronizing && s.more && !s.loading && s.error == null) load(s.page + 1) }
  private suspend fun load(page: Int, wait: Boolean = false) {
    if (!valid()) return
    if (wait) mutex.lock() else if (!mutex.tryLock()) return
    if (!valid()) { mutex.unlock(); return }
    val before = value.value
    if (page == 1) {
      retainedSongs = before.songs; retainedItems = before.collections
      pendingSongs = emptyList(); pendingItems = emptyList()
    }
    value.value = before.copy(loading = true, error = null, retryPage = page, loadedSongs = pendingSongs.size, loadedCollections = pendingItems.size)
    try {
      val fetched = loader(page)
      if (!valid()) { invalidate(); return }
      val result = withContext(Dispatchers.Default) { PlatformPlaylistCache.metadataPage(fetched) }
      val oldSize = pendingSongs.size + pendingItems.size
      val merged = withContext(Dispatchers.Default) {
        (pendingSongs + result.songs).distinctBy { it.key } to PlatformContentCodec.distinctCollections(pendingItems + result.items)
      }
      pendingSongs = merged.first; pendingItems = merged.second
      val grew = pendingSongs.size + pendingItems.size > oldSize
      val more = result.more && (grew || result.advanceWithoutItems)
      var cacheNotice = ""
      try { cache?.write(page, result, complete = !result.more) }
      catch (e: CancellationException) { throw e }
      catch (_: Exception) { cacheNotice = "缓存未能保存，当前列表仍可使用" }
      if (!valid()) { invalidate(); return }
      lastFailure = Long.MIN_VALUE
      // Keep the previous snapshot visible throughout a refresh; atomically replace it after a complete sync.
      val retain = result.more && (retainedSongs.isNotEmpty() || retainedItems.isNotEmpty())
      value.value = PlatformListState(if (retain) retainedSongs else pendingSongs, if (retain) retainedItems else pendingItems,
        page, more, retryPage = page, complete = !result.more, updatedAt = if (!result.more) now() else 0,
        initialized = true, fromCache = retain && before.fromCache, loadedSongs = pendingSongs.size, loadedCollections = pendingItems.size,
        cacheNotice = cacheNotice, endNotice = if (result.more && !grew && !result.advanceWithoutItems) "平台未返回更多新内容" else "")
    } catch (e: CancellationException) {
      if (valid()) value.value = before.copy(loading = false) else invalidate()
      throw e
    } catch (e: Exception) {
      lastFailure = now()
      if (valid()) value.value = before.copy(loading = false, error = errorText(e), retryPage = page, initialized = true) else invalidate()
    } finally { mutex.unlock() }
  }
}
