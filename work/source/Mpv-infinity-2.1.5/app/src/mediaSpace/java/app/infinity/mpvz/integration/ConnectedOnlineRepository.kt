package app.infinity.mpvz.integration

import android.content.Context
import android.net.Uri
import android.widget.Toast
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import kotlinx.coroutines.channels.Channel
import app.infinity.mpvz.database.repository.PlaylistRepository
import app.infinity.mpvz.domain.download.AppDownload
import app.infinity.mpvz.domain.download.AppDownloadManager
import app.infinity.mpvz.music.*
import com.mediaspace.prototype.*
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.*
import kotlinx.serialization.json.*
import org.json.JSONArray
import org.json.JSONObject
import org.koin.core.component.KoinComponent
import org.koin.core.component.inject
import java.util.UUID

class ConnectedOnlineRepository private constructor(private val app:Context,private val restored:OnlineStartupState?=null):OnlineBackend,KoinComponent {
  private data class OnlineStartupState(val restored:MusicSnapshotRestore<JSONObject>,val artwork:Map<String,String?>?)
  private data class PendingSave(
    val saved:List<String>,val cloud:List<String>,val seeded:List<String>,
    val local:List<OnlineEntityData>,val remote:List<Pair<OnlineEntityData,PlatformCollection?>>,
    val members:Map<String,List<String>>,val owners:Map<String,String>,
    val recorded:List<Long>,val history:Map<String,List<String>>,
  )
  companion object {
    @Volatile private var instance:ConnectedOnlineRepository?=null
    fun get(context:Context)=instance?:synchronized(this){instance?:ConnectedOnlineRepository(context.applicationContext).also{instance=it}}
    suspend fun prepare(context:Context):ConnectedOnlineRepository {
      instance?.let{return it}
      val saved=withContext(Dispatchers.IO){
        OnlineMusic.get(context)
        readStartup(context,prepareArtwork=true)
      }
      return withContext(Dispatchers.Main.immediate){ run { instance?:synchronized(this@Companion){instance?:ConnectedOnlineRepository(context.applicationContext,saved).also{instance=it}} } }
    }
    private fun readStartup(context:Context,prepareArtwork:Boolean):OnlineStartupState {
      val saved=MusicSnapshotRestore.read(
        {context.getSharedPreferences("mediaspace_online_v1",0).getString("state",null)},
        {JSONObject()},::validateOnlineMusicSnapshot,
      )
      val covers=if(prepareArtwork) mutableMapOf<String,String?>().apply {
        saved.value.optJSONArray("remoteEntities")?.let { rows -> repeat(rows.length()){ i ->
          val cover=rows.getJSONObject(i).optString("cover")
          this[cover]=runCatching{MusicArtworkStore.cached(context,cover)?.absolutePath}.getOrNull()
        } }
      } else null
      return OnlineStartupState(saved,covers)
    }
    val platforms=listOf("wy","tx","kg","kw","mg","bili")
  }
  private val scope=CoroutineScope(SupervisorJob()+Dispatchers.Main)
  private val repo=OnlineMusic.get(app)
  private val audio=LocalAudioRepository.get(app)
  private val playlists:PlaylistRepository by inject()
  private val downloads:AppDownloadManager by inject()
  private val prefs=app.getSharedPreferences("mediaspace_online_v1",0)
  private val startup=restored?:readStartup(app,prepareArtwork=false)
  private var snapshotWritable=startup.restored.canWrite
  private val snapshotWrites=Channel<PendingSave>(Channel.CONFLATED)
  private val mutable=MutableStateFlow(OnlineSnapshot(error=if(snapshotWritable)null else ONLINE_SNAPSHOT_UNREADABLE))
  override val state=mutable.asStateFlow()
  private val rawSongs=mutableMapOf<String,OnlineSong>()
  private val rawEntities=mutableMapOf<String,PlatformCollection>()
  private val remoteEntities=mutableMapOf<String,OnlineEntityData>()
  private val localMembers=mutableMapOf<String,List<String>>()
  private val localEntities=mutableMapOf<String,OnlineEntityData>()
  private val savedEntities=mutableSetOf<String>()
  private val cloudEntities=mutableSetOf<String>()
  private val seededLikes=mutableSetOf<String>()
  private var favoritePaths=emptySet<String>()
  private val searchHistory=mutableMapOf<String,List<String>>()
  private var searchPlatform=-1
  private val ownerCache=OnlineOwnerCache()
  private val activeOwners=platforms.indices.associateWith{owner(it)}.toMutableMap()
  private val downloadOwners=mutableMapOf<String,String>()
  private val recordedDownloads=mutableSetOf<Long>()
  private fun AppDownload.musicOwner()=MusicDownloadOwnership.trackId(entity.source,downloadOwners[entity.sourceUrl?:entity.url])
  private val pendingDownloads=mutableMapOf<Long,OnlineDownloadData>()
  private val pendingJobs=mutableMapOf<Long,Job>()
  private val artworkJobs=mutableMapOf<String,Job>()
  private val entityArtworkJobs=mutableMapOf<String,Job>()
  private val artworkFailures=mutableMapOf<String,Long>()
  private data class ArtworkReady(val id:String,val cover:String,val path:String)
  private val artworkUpdates=Channel<ArtworkReady>(Channel.UNLIMITED)
  private var pendingSequence=-1L
  private var physicalDownloads=emptyList<OnlineDownloadData>()
  private fun publishDownloads(){mutable.update{it.copy(downloads=(pendingDownloads.values+physicalDownloads).filter{row->visibleSong(row.trackId)}.distinctBy{row->row.trackId})}}
  private val pageJobs=mutableMapOf<String,Job>()
  private val stores=mutableMapOf<String,PlatformPageStore>()
  private val profileChecks=mutableMapOf<String,Long>()
  private val candidates=mutableMapOf<String,MusicSourceCandidate>()
  private var searchGeneration=0L
  private var searchPage=0
  private var searchJob:Job?=null
  private var originalJob:Job?=null
  private var originalEpoch=0L
  private var searchContext:OnlineSearchRequest?=null
  var loginLauncher:((Int,Boolean,(Boolean)->Unit)->Unit)?=null
  private fun owner(p:Int):String {
    val account=repo.accounts.value[platforms[p]]
    return ownerCache.owner(p,account?.uid)
  }
  private fun prefix(p:Int)="online:${platforms[p]}:${owner(p)}:"
  private fun historyKey()=if(searchPlatform<0)platforms.indices.joinToString("|"){prefix(it)} else prefix(searchPlatform)
  private fun trackId(song:OnlineSong)=prefix(platforms.indexOf(song.platform))+song.kind+":"+song.id
  private fun visibleSong(id:String)=visible(id)&&MusicTrackScope.songId(id)
  private fun visible(id:String)=platforms.indices.any{id.startsWith(prefix(it))}
  private fun safe(error:Throwable)=error.message?.takeIf{it.isNotBlank()&&!Regex("cookie|token|authorization",RegexOption.IGNORE_CASE).containsMatchIn(it)}?.replace(Regex("https?://[^\\s]+"),"[接口地址]")?.take(240)?:"在线请求失败，请稍后重试"
  private fun fail(error:Throwable){mutable.update{it.copy(error=safe(error))}}
  private fun perform(block:suspend ()->Unit){scope.launch{try{block()}catch(e:CancellationException){throw e}catch(e:Exception){fail(e)}}}
  private fun requireWritableSnapshot(){check(snapshotWritable){ONLINE_SNAPSHOT_UNREADABLE}}
  private fun persist(){
    if(!snapshotWritable)return // An incomplete restore is not permission to replace the original bytes.
    // Capture immutable values on Main; serialization and disk I/O belong to one ordered consumer.
    snapshotWrites.trySend(PendingSave(savedEntities.toList(),cloudEntities.toList(),seededLikes.toList(),
      localEntities.values.toList(),remoteEntities.values.map{it to rawEntities[it.id]},
      localMembers.toMap(),downloadOwners.toMap(),recordedDownloads.toList(),searchHistory.toMap()))
  }
  private fun encode(snapshot:PendingSave):String =
    JSONObject().put("schema",1).put("saved",JSONArray(snapshot.saved)).put("cloudEntities",JSONArray(snapshot.cloud)).put("seededLikes",JSONArray(snapshot.seeded))
      .put("entities",JSONArray(snapshot.local.map{e->JSONObject().put("id",e.id).put("platform",e.platform).put("name",e.name).put("kind",e.kind)}))
      .put("remoteEntities",JSONArray(snapshot.remote.map{(e,raw)->JSONObject().put("id",e.id).put("platform",e.platform).put("name",e.name).put("subtitle",e.subtitle).put("kind",e.kind).put("owned",e.owned).put("native",raw?.id.orEmpty()).put("cover",raw?.cover.orEmpty())}))
      .put("members",JSONObject().apply{snapshot.members.forEach{(id,members)->put(id,JSONArray(members))}})
      .put("downloadOwners",JSONObject(snapshot.owners)).put("recordedDownloads",JSONArray(snapshot.recorded))
      .put("searchHistory",JSONObject().apply{snapshot.history.forEach{(key,rows)->put(key,JSONArray(rows))}}).toString()
  init {
    audio.activeFavoriteScopes.value=platforms.indices.map(::prefix).toSet()
    audio.artworkRecovery={path->
      val track=audio.state.value.tracks.firstOrNull{it.artworkPath==path&&visible(it.id)}
      val song=track?.let{rawSongs[it.id]?:repo.find(it.uri)}
      val cover=song?.cover?.ifBlank{repo.normalize(song.platform,song.raw)?.cover.orEmpty()}.orEmpty()
      val restored=if(cover.isNotBlank())MusicArtworkStore.resolve(app,cover)?.absolutePath else null
      if(restored!=null&&track!=null&&visible(track.id)){
        audio.stageOnlineTracks(listOf(track.copy(artworkPath=restored)))
        mutable.update{s->s.tracks[track.id]?.let{value->s.copy(tracks=s.tracks+(track.id to value.copy(artwork=restored)))}?:s}
        restored
      }else null
    }
    scope.launch{
      for(first in artworkUpdates){
        delay(40)
        val batch=linkedMapOf(first.id to first)
        while(true){val next=artworkUpdates.tryReceive().getOrNull()?:break;batch[next.id]=next}
        val current=batch.values.filter{visible(it.id)&&rawSongs[it.id]?.cover==it.cover}
        if(current.isNotEmpty()){
          mutable.update{s->s.copy(tracks=s.tracks+current.mapNotNull{done->
            s.tracks[done.id]?.let{done.id to it.copy(artwork=done.path)}
          })}
          val inCatalog=audio.state.value.tracks.associateBy{it.id}
          val known=current.mapNotNull{done->inCatalog[done.id]?.copy(artworkPath=done.path)}
          if(known.isNotEmpty())audio.stageOnlineTracks(known)
        }
      }
    }
    try { val json=startup.restored.value
      json.optJSONArray("saved")?.let{a->repeat(a.length()){savedEntities.add(a.getString(it))}}
      json.optJSONArray("seededLikes")?.let{a->repeat(a.length()){seededLikes.add(a.getString(it))}}
      json.optJSONArray("cloudEntities")?.let{a->repeat(a.length()){cloudEntities.add(a.getString(it))}}
      json.optJSONArray("entities")?.let{a->repeat(a.length()){val e=a.getJSONObject(it);val value=OnlineEntityData(e.getString("id"),e.getInt("platform"),e.getString("name"),kind=e.optString("kind","playlist"),owned=true);localEntities[value.id]=value}}
      json.optJSONArray("remoteEntities")?.let{a->repeat(a.length()){val e=a.getJSONObject(it);val value=OnlineEntityData(e.getString("id"),e.getInt("platform"),e.getString("name"),e.optString("subtitle"),e.optString("kind","playlist"),if(startup.artwork!=null)startup.artwork[e.optString("cover")] else runCatching{MusicArtworkStore.cached(app,e.optString("cover"))?.absolutePath}.getOrNull(),e.optBoolean("owned"));remoteEntities[value.id]=value;rawEntities[value.id]=PlatformCollection(e.getString("native"),value.name,e.optString("cover"),value.subtitle,value.kind)}}
      json.optJSONObject("members")?.let{o->o.keys().forEach{id->val a=o.getJSONArray(id);localMembers[id]=List(a.length()){a.getString(it)}}}
      localEntities.keys.toList().forEach{id->localEntities[id]=localEntities.getValue(id).copy(subtitle="${localMembers[id].orEmpty().size} 首")}
      json.optJSONObject("downloadOwners")?.let{o->o.keys().forEach{id->downloadOwners[id]=o.getString(id)}}
      json.optJSONArray("recordedDownloads")?.let{a->repeat(a.length()){recordedDownloads.add(a.getLong(it))}}
      json.optJSONObject("searchHistory")?.let{o->o.keys().forEach{key->val a=o.getJSONArray(key);searchHistory[key]=List(a.length()){a.getString(it)}}}
    } catch (_:Exception) {
      // Defensive guard if constructing domain models rejects a validated field.
      savedEntities.clear();seededLikes.clear();cloudEntities.clear();localEntities.clear();remoteEntities.clear()
      rawEntities.clear();localMembers.clear();downloadOwners.clear();recordedDownloads.clear();searchHistory.clear()
      snapshotWritable=false
      mutable.update{it.copy(error=ONLINE_SNAPSHOT_UNREADABLE)}
    }
    if(snapshotWritable)scope.launch(Dispatchers.IO){
      var previous:String?=null
      for(snapshot in snapshotWrites){
        try {
          val encoded=encode(snapshot)
          if(encoded==previous)continue
          check(prefs.edit().putString("state",encoded).commit())
          previous=encoded
        } catch(e:CancellationException){throw e}
        catch(_:Exception){withContext(Dispatchers.Main){mutable.update{it.copy(error="无法保存在线音乐记录，请检查设备存储空间")}}}
      }
    }
    scope.launch{
      var observedRevision=repo.platformAccountRevision.value
      var firstAccountSnapshot=true
      combine(repo.accounts,repo.platformAccountRevision){accounts,revision->accounts to revision}.collect{(accounts,revision)->
      var contextChanged=observedRevision!=revision
      observedRevision=revision
      audio.state.value.queue.filter{it.startsWith("online:")&&!visible(it)}.map{it.substringBefore(":song:")+":"}.distinct().forEach(audio::dropOnlineContext)
      platforms.indices.forEach{p->val current=owner(p);val previous=activeOwners.put(p,current);if(previous!=null&&previous!=current){
        contextChanged=true
        val oldPrefix="online:${platforms[p]}:$previous:"
        audio.dropOnlineContext(oldPrefix)
        artworkJobs.keys.filter{it.startsWith(oldPrefix)}.forEach{id->artworkJobs.remove(id)?.cancel()}
        pendingDownloads.values.filter{it.trackId.startsWith(oldPrefix)}.map{it.id}.forEach{id->pendingJobs.remove(id)?.cancel();pendingDownloads.remove(id)}
        downloads.downloads.value.filter{it.isActive&&it.musicOwner()?.startsWith(oldPrefix)==true}.forEach{downloads.pause(it.id)}
      }}
      if(contextChanged){pageJobs.values.forEach{it.cancel()};pageJobs.clear();stores.clear();cancelSearch()}
      val activeScopes=platforms.indices.map(::prefix).toSet()
      if(contextChanged){
        repo.favoriteGroups=MusicFavoriteGroups.EMPTY
      }
      audio.activeFavoriteScopes.value=activeScopes
      mutable.update{s->s.copy(pages=if(contextChanged)emptyMap()else s.pages,tracks=s.tracks.filterKeys(::visible),entities=(s.entities+localEntities+remoteEntities).filterKeys(::visible),savedEntities=savedEntities.filter(::visible).toSet(),searchHistory=searchHistory[historyKey()].orEmpty(),heartbeat=if(contextChanged)emptySet()else s.heartbeat,accountRevision=revision,activeTrackScopes=activeScopes,
        accounts=platforms.take(3).map{p->accounts[p]?.let{OnlineAccountData(it.nickname,true,it.verified,MusicArtworkStore.cached(app,it.avatar)?.absolutePath)}?:OnlineAccountData()})}
      platforms.take(3).forEachIndexed{p,key->accounts[key]?.takeIf{it.avatar.isNotBlank()}?.let{account->
        val capturedOwner=owner(p)
        scope.launch{
          val url=account.avatar.let{if(it.startsWith("//"))"https:$it" else it}
          val image=MusicArtworkStore.resolve(app,url)?.absolutePath
          if(image!=null&&capturedOwner==owner(p)&&repo.accounts.value[key]?.avatar==account.avatar)mutable.update{s->
            s.copy(accounts=s.accounts.mapIndexed{index,value->if(index==p)value.copy(avatar=image) else value})
          }
        }
      }}
      if (firstAccountSnapshot || contextChanged) {
        val restoredSongs = matchScopedCatalog(audio.state.value.tracks, activeScopes, repo.songs.value) { it.identity }
        stage(restoredSongs, fetchArtwork = false)
      }
      firstAccountSnapshot=false
      publishDownloads()
    }}
    scope.launch{
      repo.sourceConfiguration.map{it.revision}.distinctUntilChanged().drop(1).collect{
        originalJob?.cancel();originalEpoch++;mutable.update{s->s.copy(original=null,originalNotice=null)}
      }
    }
    scope.launch{combine(repo.sources,repo.options,repo.diagnostics.changes){sources,options,_->sources to options}.collect{(sources,options)->
      mutable.update{it.copy(sources=sources.map{s->OnlineSourceData(s.id,s.name,s.version,s.digest,s.origin,s.enabled,runCatching{s.requireAuthorization()}.isSuccess,s.authorization?.permissions?.publicInternet==true,s.authorization?.permissions?.insecureHttp==true,repo.resolver.sourceStatus(s,sources))},fixedSource=options.lockedSource.takeIf{it.isNotBlank()},
        playbackFamilies=options.playbackFamilies.run { OnlinePlaybackFamilies(official,scripts,bili) })}
    }}
    scope.launch {
      combine(playlists.observeMusicFavoriteEntries(),repo.songs,repo.accounts,repo.platformAccountRevision){entries,songs,_,revision->
        Triple(entries.map { it.filePath },songs,revision)
      }.collectLatest{(paths,songs,revision)->
        val keys=paths.toSet()
        val prefixes=platforms.indices.associate { platforms[it] to prefix(it) }
        val groups=withContext(Dispatchers.Default) {
          val indexed=songs.mapNotNull { song ->
            val prefix=prefixes[song.platform] ?: return@mapNotNull null
            val id=prefix+song.kind+":"+song.id
            if(id in keys) id to song else null
          }.toMap()
          MusicFavoriteGroups.build(revision,paths.mapNotNull { id -> indexed[id]?.let { id to it } })
        }
        if(revision!=repo.platformAccountRevision.value || platforms.indices.any{prefixes[platforms[it]]!=prefix(it)})return@collectLatest
        repo.favoriteGroups=groups
        favoritePaths=keys
        mutable.update{s->s.copy(favorites=s.tracks.keys.filter{it in keys}.toSet())}
        // A favorite made in the native music screen can predate this screen's catalog.
        // Rebuild only exact, currently scoped keys; never give a legacy bare URI to a signed-in account.
        val known=audio.state.value.tracks.associateBy{it.id}
        val missing=songs.filter{it.platform in platforms}.filter{song->
          val id=trackId(song)
          val old=known[id]
          id in keys && (old==null || song.platform=="kg" && (
            old.durationMs<=0 && song.duration>0 || old.title.isBlank() && song.title.isNotBlank() ||
            old.artist.isBlank() && song.artist.isNotBlank()))
        }
        if(missing.isNotEmpty()) stage(missing,fetchArtwork=false)
      }
    }
    scope.launch {
      // Observe account changes too: restored rows need a new projection even if Room did not emit.
      combine(downloads.downloads,repo.accounts){records,_->records}.collect{records->
        val rows=records.mapNotNull{d->d.musicOwner()?.takeIf{d.entity.isAudio&&visible(it)}?.let{d to it}}
        physicalDownloads=rows.map{(d,id)->OnlineDownloadData(d.id,id,d.status.name,d.entity.progress/100f,d.entity.failureReason)}
        publishDownloads()
        // The catalog entry and import history are saved together. Removing only the history
        // deliberately leaves the catalog entry; do not re-add it on the next Room emission.
        val registered=audio.state.value.tracks.mapTo(HashSet()){it.id}
        rows.filter{(d,_)->d.isPlayable&&"local:download:${d.id}" !in registered}.forEach{(d,id)->
          val song=rawSongs[id]?:repo.find(d.entity.sourceUrl?:d.entity.url)
          audio.registerDownloaded(d.id,d.file,song?.title?:d.displayTitle,song?.artist.orEmpty(),(song?.duration?:0)*1000L,mutable.value.tracks[id]?.artwork,song?.album)
          recordedDownloads.add(d.id);persist()
        }
      }
    }
  }
  private suspend fun stage(songs:List<OnlineSong>,fetchArtwork:Boolean=true):List<String> {
    if(songs.isEmpty())return emptyList()
    val expected=songs.map{platforms.indexOf(it.platform)}.distinct().associateWith{owner(it)}
    val prepared=songs.filter(MusicTrackScope::playable).map{row->
      val song=AccountSongMetadata.merge(rawSongs[trackId(row)],row)
      if(song.cover.isBlank())song.copy(cover=repo.normalize(song.platform,song.raw)?.cover.orEmpty()) else song
    }
    val changedSongs=prepared.filter{rawSongs[trackId(it)]!=it}
    if(changedSongs.isNotEmpty())repo.rememberSongs(changedSongs)
    if(expected.any{(p,value)->owner(p)!=value})return emptyList()
    val identified=prepared.map{song->trackId(song) to song}
    val previousArtwork=audio.state.value.tracks.associate{it.id to it.artworkPath}+mutable.value.tracks.mapValues{it.value.artwork}
    val artwork=withContext(Dispatchers.IO){identified.associate{(id,song)->id to
      (previousArtwork[id]?.takeIf{rawSongs[id]?.cover==song.cover&&(!fetchArtwork||MusicArtworkCachePolicy.existing(it)!=null)}?:MusicArtworkStore.cached(app,song.cover)?.absolutePath
        ?:if(!fetchArtwork)MusicArtworkStore.expectedPath(app,song.cover) else null)}}
    if(expected.any{(p,value)->owner(p)!=value})return emptyList()
    val values=identified.map{(id,song)->
      if(rawSongs[id]?.cover!=song.cover){artworkJobs.remove(id)?.cancel();artworkFailures.remove(id)}
      rawSongs[id]=song
      OnlineTrackData(id,platforms.indexOf(song.platform),song.title,song.artist,song.duration*1000L,artwork[id],song.kind)}
    mutable.update{val merged=it.tracks+values.associateBy{track->track.id};it.copy(tracks=merged,favorites=merged.keys.filter{key->key in favoritePaths}.toSet())}
    audio.stageOnlineTracks(values.map{value->LocalAudioTrack(value.id,rawSongs.getValue(value.id).identity,value.title,value.artist,value.durationMs,value.artwork,album=rawSongs.getValue(value.id).album.takeIf{it.isNotBlank()})})
    values.forEach{value->val raw=rawSongs.getValue(value.id);if(fetchArtwork&&raw.cover.isNotBlank()&&value.artwork==null&&artworkJobs[value.id]?.isActive!=true&&artworkFailures[value.id]?.let{android.os.SystemClock.elapsedRealtime()-it<60_000}!=true){
      artworkJobs[value.id]=scope.launch{
        try{val path=MusicArtworkStore.resolve(app,raw.cover)?.absolutePath
          if(path==null)artworkFailures[value.id]=android.os.SystemClock.elapsedRealtime()
          else if(rawSongs[value.id]?.cover==raw.cover){artworkFailures.remove(value.id);artworkUpdates.send(ArtworkReady(value.id,raw.cover,path))}
        }catch(e:CancellationException){throw e}catch(_:Exception){artworkFailures[value.id]=android.os.SystemClock.elapsedRealtime()}
        finally{if(artworkJobs[value.id]===coroutineContext[Job])artworkJobs.remove(value.id)}
      }
    }}
    return values.map{it.id}
  }
  override suspend fun load(platform:Int,section:String,id:String,more:Boolean) {
    if(platform !in 0..2){fail(IllegalStateException("当前平台未提供此内容接口"));return}
    val key=onlinePageKey(platform,section,id)
    if(id in localEntities){mutable.update{it.copy(pages=it.pages+(key to OnlinePageData(tracks=localMembers[id].orEmpty())))};return}
    if(pageJobs[key]?.isActive==true)return
    val capturedOwner=owner(platform)
    val job=scope.launch{
      try {
        val rawId=rawEntities[id]?.id?:id
        val accountRequired=section in listOf("daily","liked","my","sub","artists","albums","heartbeat")
        val savedUid=repo.accounts.value[platforms[platform]]?.uid.orEmpty()
        val accountOwner=if(savedUid.isNotBlank()&&repo.cookie(platforms[platform]).isNotBlank())"uid:$savedUid" else repo.platformCacheOwner(platforms[platform],accountRequired)
        if(capturedOwner!=owner(platform))return@launch
        val store=stores.getOrPut(key){repo.platformLists.store(PlatformCacheKey(platforms[platform],accountOwner,section,rawId),{page->repo.platformApi.load(platforms[platform],section,page,rawId)},::safe)}
        store.restore()
        publishPlatformPage(platform,section,key,capturedOwner,store.state.value)
        try{repo.platformCacheOwner(platforms[platform],accountRequired)}catch(e:CancellationException){throw e}catch(e:Exception){
          if(store.state.value.page>0||store.state.value.complete)return@launch
          throw e
        }
        if(capturedOwner!=owner(platform))return@launch
        val profileKey="${platforms[platform]}:$capturedOwner"
        val checkedAt=android.os.SystemClock.elapsedRealtime()
        if(section=="liked"&&!more&&profileChecks[profileKey]?.let{checkedAt-it<60_000}!=true){
          profileChecks[profileKey]=checkedAt
          scope.launch{try{repo.refreshAccount(platforms[platform])}catch(e:CancellationException){throw e}catch(_:Exception){}}
        }
        if(more)store.next()
        else if(section in setOf("liked","my","sub","artists","albums","playlist","artist","album"))store.synchronize{publishPlatformPage(platform,section,key,capturedOwner,store.state.value)}
        else store.open()
        publishPlatformPage(platform,section,key,capturedOwner,store.state.value)
      }catch(e:CancellationException){throw e}catch(e:Exception){if(capturedOwner==owner(platform))mutable.update{it.copy(pages=it.pages+(key to OnlinePageData(error=safe(e))),error=safe(e))}}
    }
    pageJobs[key]=job;job.join()
  }
  private suspend fun publishPlatformPage(platform:Int,section:String,key:String,capturedOwner:String,result:PlatformListState){
    if(capturedOwner!=owner(platform))return
    val previous=mutable.value.pages[key]
    val previousEntityIds=previous?.entities.orEmpty().toSet()
    val usable=result.initialized&&(result.page>0||result.complete)
    val error=result.error.takeUnless{usable}
    if(!result.initialized){mutable.update{it.copy(pages=it.pages+(key to (previous?:OnlinePageData()).copy(loading=result.loading,error=error)))};return}
    val expectedTracks=result.songs.map(::trackId)
    val expectedEntities=result.collections.map{prefix(platform)+it.kind+":"+it.id}
    val same=previous!=null&&previous.tracks==expectedTracks&&previous.entities==expectedEntities&&result.songs.all{song->
      val old=rawSongs[trackId(song)]
      old!=null&&old.copy(raw=song.raw)==song&&trackId(song) in mutable.value.tracks
    }&&result.collections.all{rawEntities[prefix(platform)+it.kind+":"+it.id]==it}
    if(same){
      val changed=result.songs.map{AccountSongMetadata.merge(rawSongs[trackId(it)],it)}
        .filter{rawSongs[trackId(it)]!=it}
      if(changed.isNotEmpty()){
        repo.rememberSongs(changed)
        if(capturedOwner!=owner(platform))return
        changed.forEach{rawSongs[trackId(it)]=it}
      }
      if(capturedOwner!=owner(platform))return
      mutable.update{it.copy(pages=it.pages+(key to previous!!.copy(loading=false,more=result.more,error=error)))}
      recoverEntityArtwork(expectedEntities)
      val missing=result.songs.filter{song->mutable.value.tracks[trackId(song)]?.artwork.let{it==null||MusicArtworkCachePolicy.existing(it)==null}}
      if(missing.isNotEmpty())stage(missing)
      return
    }
    val changed=result.songs.filter{song->val old=rawSongs[trackId(song)];old!=song||trackId(song) !in mutable.value.tracks}
    if(changed.isNotEmpty())stage(changed)
    val tracks=expectedTracks
    if(capturedOwner!=owner(platform))return
    val entities=result.collections.map{item->val entityId=prefix(platform)+item.kind+":"+item.id;rawEntities[entityId]=item
      OnlineEntityData(entityId,platform,item.title,item.subtitle,item.kind,MusicArtworkStore.cached(app,item.cover)?.absolutePath,section=="my")}
    if(section in listOf("my","sub","artists","albums")){
      val removed=previousEntityIds-entities.map{it.id}.toSet()
      removed.filter{id->id in cloudEntities&&mutable.value.pages.filterKeys{it!=key}.values.none{id in it.entities}}.forEach{id->savedEntities.remove(id);cloudEntities.remove(id);remoteEntities.remove(id);rawEntities.remove(id)}
      savedEntities.addAll(entities.map{it.id});cloudEntities.addAll(entities.map{it.id})
    }
    remoteEntities.putAll(entities.associateBy{it.id})
    mutable.update{it.copy(entities=it.entities.filterKeys{id->id !in previousEntityIds||id in remoteEntities||id in localEntities}+entities.associateBy{e->e.id},savedEntities=savedEntities.filter(::visible).toSet(),pages=it.pages+(key to OnlinePageData(tracks,entities.map{e->e.id},result.loading&&!usable,result.more,error)))}
    recoverEntityArtwork(expectedEntities)
    error?.let{message->mutable.update{it.copy(error=message)}}
    persist()
  }
  private fun recoverEntityArtwork(ids:List<String>){
    ids.forEach{id->
      val entity=mutable.value.entities[id]?:return@forEach
      val cover=rawEntities[id]?.cover.orEmpty()
      val now=android.os.SystemClock.elapsedRealtime()
      if(cover.isBlank()||entityArtworkJobs[id]?.isActive==true||entity.artwork?.let{MusicArtworkCachePolicy.existing(it)}!=null||
        artworkFailures[id]?.let{now-it<60_000}==true)return@forEach
      entityArtworkJobs[id]=scope.launch{
        try{
          val path=MusicArtworkStore.resolve(app,cover)?.absolutePath
          if(path==null)artworkFailures[id]=android.os.SystemClock.elapsedRealtime()
          else if(visible(id)&&rawEntities[id]?.cover==cover){artworkFailures.remove(id);mutable.update{s->s.entities[id]?.let{current->s.copy(entities=s.entities+(id to current.copy(artwork=path)))}?:s}}
        }catch(e:CancellationException){throw e}catch(_:Exception){artworkFailures[id]=android.os.SystemClock.elapsedRealtime()}
        finally{entityArtworkJobs.remove(id)}
      }
    }
  }
  override fun cancelSearch(){
    searchGeneration++;originalEpoch++;searchJob?.cancel();originalJob?.cancel()
    searchJob=null;originalJob=null;searchContext=null;searchPage=0
    mutable.update{it.copy(pages=it.pages-"search",searchRequest=null,original=null,originalNotice=null)}
  }

  // Main-confined registration. Search results are transient: do not serialize the entire
  // local audio library or fetch/decode every cover just to draw a page of text.
  private fun stageSearchRows(songs:List<OnlineSong>,preferKnown:Boolean=false):List<String>{
    val additions=linkedMapOf<String,OnlineTrackData>()
    val ordered=ArrayList<String>(songs.size)
    for(row in songs){
      val p=platforms.indexOf(row.platform);if(p<0||!MusicTrackScope.playable(row))continue
      val id=trackId(row);ordered.add(id)
      val old=rawSongs[id]
      val song=if(preferKnown&&old!=null)AccountSongMetadata.merge(row,old)
        else AccountSongMetadata.merge(old,row)
      if(old==song&&id in mutable.value.tracks)continue
      if(old?.cover!=song.cover){artworkJobs.remove(id)?.cancel();artworkFailures.remove(id)}
      rawSongs[id]=song
      additions[id]=OnlineTrackData(id,p,song.title,song.artist,song.duration*1000L,
        if(old?.cover==song.cover)mutable.value.tracks[id]?.artwork else null,song.kind)
    }
    if(additions.isNotEmpty())mutable.update{it.copy(tracks=it.tracks+additions,
      favorites=it.favorites+(additions.keys intersect favoritePaths))}
    return ordered
  }

  private fun prepareSearchAction(ids:List<String>){
    val active=audio.state.value.tracks.associateBy{it.id}
    val native=ids.distinct().filter(::visible).mapNotNull{id->rawSongs[id]?.let{id to it}}
    if(native.isEmpty())return
    repo.stagePlaybackSongs(native.map{it.second})
    val add=native.mapNotNull{(id,song)->
      val row=mutable.value.tracks[id]?:return@mapNotNull null
      if(id in active)return@mapNotNull null
      LocalAudioTrack(id,song.identity,row.title,row.artist,row.durationMs,
        row.artwork,album=song.album.takeIf{it.isNotBlank()})
    }
    if(add.isNotEmpty())audio.stageOnlineTracks(add)
  }

  override suspend fun requestSearchArtwork(id:String){
    if(!visible(id)||artworkJobs[id]?.isActive==true||id !in mutable.value.pages["search"]?.tracks.orEmpty())return
    val song=rawSongs[id]?:return
    val value=mutable.value.tracks[id]?:return
    if(song.cover.isBlank()||artworkFailures[id]?.let{android.os.SystemClock.elapsedRealtime()-it<60_000}==true)return
    // Owned by the actual LazyColumn item: changing query, hiding the row or scrolling it
    // out of composition cancels only its load, not playback or other visible artwork.
    val job=currentCoroutineContext().job
    artworkJobs[id]=job
    try{
      val existing=withContext(Dispatchers.IO){value.artwork?.let{MusicArtworkCachePolicy.existing(it)}}
      if(existing!=null)return
      val path=MusicArtworkStore.resolve(app,song.cover)?.absolutePath
      if(path==null)artworkFailures[id]=android.os.SystemClock.elapsedRealtime()
      else if(visible(id)&&rawSongs[id]?.cover==song.cover){artworkFailures.remove(id);artworkUpdates.send(ArtworkReady(id,song.cover,path))}
    }catch(e:CancellationException){throw e}catch(_:Exception){artworkFailures[id]=android.os.SystemClock.elapsedRealtime()}
    finally{if(artworkJobs[id]===job)artworkJobs.remove(id)}
  }

  @Composable override fun SearchOriginalCard(value:OnlineOriginalData,selected:String?,onChoose:(String)->Unit,
    onPlay:(String)->Unit,onLike:(String)->Unit,favorites:Set<String>,brand:@Composable (Int,Modifier)->Unit){
    val rows=value.ids.mapNotNull{rawSongs[it]}
    if(rows.isEmpty()||rows.size!=value.ids.size)return
    val metadataOnly=value.metadataOnly.mapNotNull{(id,availability)->
      rawSongs[id]?.let{song->OriginalSource(song,when(availability){
        OnlineOriginalMetadataAccess.UNAVAILABLE->OriginalAvailability.UNAVAILABLE
        OnlineOriginalMetadataAccess.UNVERIFIED->OriginalAvailability.UNVERIFIED
      })}
    }
    val ui=OriginalUi(value.epoch,value.request.query,platforms.getOrNull(value.request.platform)?:"all",rows,
      value.portrait,selected?.takeIf{it in value.selectableIds}?.let{rawSongs[it]?.platform},metadataOnly)
    // Keep the exact owner-scoped ID even for a source that can only be saved locally.
    val id=value.selectableIds.firstOrNull{rawSongs[it]?.key==ui.current.key}?:return
    fun actionable()=searchContext==value.request&&mutable.value.original?.epoch==value.epoch&&
      value.accountRevision==repo.platformAccountRevision.value&&value.configRevision==repo.sourceConfiguration.value.revision&&visible(id)
    OriginalCard(ui,id in favorites,true,
      onPlay={if(actionable() && value.canPlay(id) && ui.canPlayCurrent)onPlay(id)},
      onFavorite={if(actionable())onLike(id)},
      onChoose={code->if(actionable())value.selectableIds.firstOrNull{visible(it)&&rawSongs[it]?.platform==code}?.let(onChoose)},
      brand={code,modifier->brand(platforms.indexOf(code),modifier)})
  }

  override suspend fun search(query:String,platform:Int,more:Boolean,contentType:String) {
    val q=query.trim().take(200)
    val requested=visibleMusicSearchPlatform(platforms.getOrNull(platform) ?: "all")
    searchPlatform=platforms.indexOf(requested)
    if(q.isEmpty()){cancelSearch();mutable.update{it.copy(searchHistory=searchHistory[historyKey()].orEmpty())};return}
    val key=OnlineSearchRequest(q,searchPlatform,contentType)
    val append=more&&key==searchContext&&searchPage>0
    if(more&&!append)return
    searchJob?.cancel();val generation=++searchGeneration
    searchContext=key
    val historyScope=historyKey()
    val next=if(append)searchPage+1 else 1
    val previous=if(append)mutable.value.pages["search"]?:OnlinePageData() else OnlinePageData()
    val account=repo.platformAccountRevision.value
    fun current()=searchGeneration==generation&&key==searchContext&&account==repo.platformAccountRevision.value&&historyScope==historyKey()
    if(!append){
      searchPage=0;originalJob?.cancel();val epoch=++originalEpoch
      mutable.update{it.copy(searchRequest=key,original=null,originalNotice=null,pages=it.pages+("search" to previous.copy(loading=true)))}
      if(contentType=="song" && requested in setOf("all","tx","wy")){
        val config=repo.sourceConfiguration.value.revision
        fun originalCurrent()=epoch==originalEpoch && searchContext==key &&
          account==repo.platformAccountRevision.value && historyScope==historyKey() &&
          config==repo.sourceConfiguration.value.revision
        fun notice(reason:OnlineOriginalReason, recording:OriginalRecording?=null) {
          if(originalCurrent())mutable.update{it.copy(originalNotice=OnlineOriginalNotice(
            key,reason,recording?.title.orEmpty(),recording?.artist.orEmpty()))}
        }
        if(!originalLookupAllowed(requested,repo.options.value.crossPlatform)){
          notice(OnlineOriginalReason.SOURCE_SCOPE)
        }else originalJob=scope.launch{
          try{
            // Wrap a legitimate null so deadline expiry is distinguishable from unconfirmed evidence.
            val completed=withTimeoutOrNull(ORIGINAL_LOOKUP_TIMEOUT_MS){listOf(repo.resolveOriginal(q,requested))}
            if(!originalCurrent())return@launch
            if(completed==null){notice(OnlineOriginalReason.TIMED_OUT);return@launch}
            val match=completed.single()
            if(match==null){notice(OnlineOriginalReason.NOT_VERIFIED);return@launch}
            val valid=match.songs.filter{it.kind=="song"&&it.platform in listOf("wy","tx","kg")&&
              (requested=="all"||it.platform==requested)&&it.id.isNotBlank()&&it.title.isNotBlank()&&it.artist.isNotBlank()}
              .distinctBy{it.key}.sortedBy{platforms.indexOf(it.platform)}
            if(valid.isEmpty()){
              if(match.recording!=null)notice(OnlineOriginalReason.NO_AVAILABLE_SOURCE,match.recording)
              else notice(OnlineOriginalReason.NOT_VERIFIED)
              return@launch
            }
            if(valid.size!=valid.distinctBy{it.platform}.size){notice(OnlineOriginalReason.NOT_VERIFIED);return@launch}
            val ids=stageSearchRows(valid,preferKnown=true)
            val metadata=originalMetadataOptions(match.metadataOnly,valid,requested)
            // Stage only metadata in the transient catalog. A heart uses the existing owner-scoped
            // local favorite path; source selection alone must never invoke a resolver.
            val metadataIds=stageSearchRows(metadata.map{it.song},preferKnown=true).zip(metadata).associate{(id,entry)->
              id to if(entry.availability==OriginalAvailability.UNAVAILABLE)OnlineOriginalMetadataAccess.UNAVAILABLE
                else OnlineOriginalMetadataAccess.UNVERIFIED
            }
            mutable.update{it.copy(original=OnlineOriginalData(key,epoch,ids,match.portrait,account,config,metadataIds),originalNotice=null)}
          }catch(e:CancellationException){throw e}
           catch(_:Exception){notice(OnlineOriginalReason.TEMPORARILY_UNAVAILABLE)}
        }
      }
    }else mutable.update{it.copy(pages=it.pages+("search" to previous.copy(loading=true,error=null,warning=null)))}
    val running=scope.launch{
      try{
        val seen=linkedSetOf<String>()
        fun publish(songs:List<OnlineSong>){
          if(!current())return
          val delta=songs.filter{seen.add(it.key)}
          if(delta.isEmpty())return
          val ids=stageSearchRows(delta);mutable.update{s->
            val page=s.pages["search"]?:OnlinePageData()
            s.copy(pages=s.pages+("search" to page.copy(tracks=(page.tracks+ids).distinct(),loading=true)))
          }
        }
        val result=when{
          contentType=="song"&&!append->coroutineScope{
            // Snapshots are cumulative; only the most recent is needed. Registration and
            // publication run serially on Main before the final page, never on provider threads.
            val partial=Channel<List<OnlineSong>>(Channel.CONFLATED)
            val consumer=launch{for(rows in partial)publish(rows)}
            try{repo.searchPage(q,requested,next,false,null){partial.trySend(it)}}
            finally{partial.close();consumer.join()}
          }
          else->repo.search(q,requested,next)
        }
        if(!current())return@launch
        if(contentType=="song")publish(result.songs)
        val tracks=if(contentType=="song")result.songs.map(::trackId) else emptyList()
        val entities=if(contentType=="artist"||contentType=="album")deriveEntities(result.songs).filter{it.kind==contentType} else emptyList()
        searchHistory[historyScope]=(listOf(q)+searchHistory[historyScope].orEmpty().filterNot{it==q}).take(20)
        searchPage=next;mutable.update{s->s.copy(searchHistory=searchHistory[historyScope].orEmpty(),
          entities=s.entities+entities.associateBy{it.id},pages=s.pages+("search" to OnlinePageData(
            (previous.tracks+tracks).distinct(),(previous.entities+entities.map{it.id}).distinct(),more=result.hasMore,completedPages=next,warning=result.searchWarning)))}
        persist()
      }catch(e:CancellationException){
        // Catalog clear/config rebind can invalidate a live request without a new query.
        // Do not leave it spinning; superseded/cancelled route jobs never publish at all.
        if (currentCoroutineContext().isActive && current()) mutable.update { s -> s.copy(
          pages=s.pages+("search" to (s.pages["search"]?:previous).copy(loading=false,error="搜索设置已变化，请重试"))) }
        throw e
      }catch(e:Exception){if(current())mutable.update{s->s.copy(
        pages=s.pages+("search" to (s.pages["search"]?:previous).copy(loading=false,error=safe(e))),error=safe(e))}}
    }
    searchJob=running;running.join()
  }
  private fun deriveEntities(songs:List<OnlineSong>):List<OnlineEntityData> {
    val found=mutableListOf<OnlineEntityData>()
    songs.forEach{song->val p=platforms.indexOf(song.platform)
      val artists=(song.raw["singer"] as? JsonArray)?: (song.raw["ar"] as? JsonArray)?: (song.raw["artists"] as? JsonArray)
      fun add(row:JsonObject,kind:String,fallback:String){
        val id=PlatformContentCodec.id(row,"mid","id");if(id.isBlank())return
        val title=PlatformContentCodec.text(row,"name","title").ifBlank{fallback}
        val cover=PlatformContentCodec.text(row,"picUrl","cover").ifBlank{if(kind=="album")song.cover else ""}
        val key=prefix(p)+kind+":"+id;rawEntities[key]=PlatformCollection(id,title,cover,kind=kind)
        found.add(OnlineEntityData(key,p,title,song.artist,kind,MusicArtworkStore.cached(app,cover)?.absolutePath))
      }
      artists?.mapNotNull{it as? JsonObject}?.forEach{add(it,"artist",song.artist)}
      ((song.raw["al"] as? JsonObject)?: (song.raw["album"] as? JsonObject))?.let{add(it,"album",song.album)}
    }
    return found.distinctBy{it.id}.also{entities->remoteEntities.putAll(entities.associateBy{it.id})}
  }
  override fun clearSearchHistory(){if(!snapshotWritable){mutable.update{it.copy(error=ONLINE_SNAPSHOT_UNREADABLE)};return};searchHistory.remove(historyKey());persist();mutable.update{it.copy(searchHistory=emptyList())}}
  override fun heartbeat(platform:Int,enabled:Boolean){perform{
    if(enabled){load(platform,"heartbeat");val ids=state.value.pages[onlinePageKey(platform,"heartbeat")]?.tracks.orEmpty();check(ids.isNotEmpty()){"平台没有返回心动歌单，请检查登录状态"};play(ids.first(),ids)}
    mutable.update{it.copy(heartbeat=if(enabled)it.heartbeat+platform else it.heartbeat-platform)}
  }}
  override fun play(id:String,queue:List<String>) = playFrom(id,queue,"ACCOUNT_PAGE")
  override fun playFrom(id:String,queue:List<String>,entry:String){if(!visibleSong(id)){fail(IllegalStateException("账号已变化，请重新打开当前列表"));return};prepareSearchAction(queue+id);audio.playFrom(id,queue.filter(::visibleSong),entry)}
  override suspend fun addFavoritesOrdered(ids:List<String>):BulkFavoriteResult {
    require(ids.all(::visibleSong)){"账号已变化，请重新打开列表"}
    prepareSearchAction(ids)
    return audio.addFavoritesOrdered(ids)
  }

  /** Resolve metadata for the entire list without publishing intermediate UI pages or downloading artwork. */
  override suspend fun addAllFavorites(platform:Int,section:String,id:String,sort:Int,excluded:Set<String>):BulkFavoriteResult {
    require(platform in 0..2 && section in setOf("liked","daily","playlist","artist","album"))
    val captured=owner(platform);val revision=repo.platformAccountRevision.value
    fun valid()=captured==owner(platform)&&revision==repo.platformAccountRevision.value
    val key=onlinePageKey(platform,section,id)
    if(id in localEntities){
      require(visible(id)&&valid()){"账号已变化，请重新打开列表"}
      val members=localMembers[id].orEmpty().filter{it !in excluded}
      val sorted=when(sort){1->members.sortedBy{mutable.value.tracks[it]?.title.orEmpty()};2->members.sortedBy{mutable.value.tracks[it]?.artist.orEmpty()};else->members}
      return addFavoritesOrdered(sorted)
    }
    val rawId=rawEntities[id]?.id?:id
    val required=section in setOf("liked","daily")
    val accountOwner=repo.platformCacheOwner(platforms[platform],required)
    require(valid()){"账号已变化，请重新打开列表"}
    pageJobs[key]?.join()
    require(valid()){"账号已变化，请重新打开列表"}
    val store=stores.getOrPut(key){repo.platformLists.store(PlatformCacheKey(platforms[platform],accountOwner,section,rawId),{page->repo.platformApi.load(platforms[platform],section,page,rawId)},::safe)}
    store.restore()
    if(!store.state.value.complete || store.state.value.error!=null)store.synchronize()
    require(valid()){"账号已变化，请重新打开列表"}
    val page=store.state.value
    check(page.complete&&page.error==null){"未能加载全部歌曲，请重新尝试"}
    val songs=page.songs.filter{MusicTrackScope.playable(it)&&trackId(it) !in excluded}.distinctBy{it.key}
    val sorted=when(sort){1->songs.sortedBy{it.title};2->songs.sortedBy{it.artist};else->songs}
    val ids=stage(sorted,fetchArtwork=false)
    require(valid()&&ids.size==sorted.size){"账号已变化，请重新打开列表"}
    return audio.addFavoritesOrdered(ids)
  }
  override fun favorite(id:String){
    if(!visibleSong(id)){fail(IllegalStateException("账号已变化，请重新打开当前列表"));return}
    prepareSearchAction(listOf(id));audio.toggleFavorite(id)
  }
  override fun removeFavorites(ids:List<String>,onResult:(Boolean)->Unit){
    val requested=ids.distinct()
    if(requested.any{!visibleSong(it)||it !in state.value.favorites}){
      fail(IllegalStateException("账号已变化，请重新打开当前列表"));onResult(false);return
    }
    audio.removeExactFavoriteRows(requested,onResult)
  }
  override fun saveEntity(id:String){perform{
    requireWritableSnapshot()
    require(visible(id)){"账号已变化，请重新打开列表"}
    require(id !in cloudEntities){"当前平台接口未提供云端取消收藏，未修改平台数据"}
    if(id in savedEntities)savedEntities.remove(id) else savedEntities.add(id)
    persist();mutable.update{it.copy(savedEntities=savedEntities.filter(::visible).toSet())}
  }}
  override fun createPlaylist(platform:Int,name:String){perform{
    requireWritableSnapshot()
    require(name.isNotBlank());val id=prefix(platform)+"local:"+UUID.randomUUID()
    val entity=OnlineEntityData(id,platform,name.trim().take(80),"0 首",owned=true)
    localEntities[id]=entity;localMembers[id]=emptyList();savedEntities.add(id);persist()
    mutable.update{it.copy(entities=it.entities+(id to entity),savedEntities=savedEntities.filter(::visible).toSet())}
  }}
  override fun addToPlaylist(entity:String,tracks:List<String>){perform{
    requireWritableSnapshot()
    require(entity in localEntities&&visible(entity)){"当前平台未提供此云端歌单的编辑接口，未修改平台数据"}
    val platform=localEntities.getValue(entity).platform
    val accepted=tracks.filter{it.startsWith(prefix(platform))&&MusicTrackScope.songId(it)};require(accepted.isNotEmpty()){"请选择当前平台的歌曲"}
    val previous=localMembers[entity].orEmpty();localMembers[entity]=(previous+accepted).distinct();persist()
    val value=localEntities.getValue(entity).copy(subtitle="${localMembers.getValue(entity).size} 首");localEntities[entity]=value
    mutable.update{it.copy(entities=it.entities+(entity to value),pages=it.pages+(onlinePageKey(platform,"playlist",entity) to OnlinePageData(localMembers.getValue(entity))))}
    Toast.makeText(app,if(localMembers.getValue(entity).size>previous.size)"已添加到歌单" else "所选歌曲已在歌单中",Toast.LENGTH_SHORT).show()
  }}
  override fun removeEntities(ids:List<String>){perform{
    requireWritableSnapshot()
    require(ids.all{visible(it)&&it !in cloudEntities}){"当前平台未提供云端删除接口，未修改平台数据"}
    ids.forEach{localEntities.remove(it);localMembers.remove(it);savedEntities.remove(it)};persist()
    mutable.update{it.copy(entities=it.entities-ids.filter{key->key !in remoteEntities}.toSet(),savedEntities=savedEntities.filter(::visible).toSet())}
  }}
  override fun download(ids:List<String>){ids.distinct().forEach{id->
    if(pendingDownloads.values.any{it.trackId==id&&it.status=="RESOLVING"})return@forEach
    val ticket=pendingDownloads.values.firstOrNull{it.trackId==id}?.id?:pendingSequence--
    pendingDownloads[ticket]=OnlineDownloadData(ticket,id,"RESOLVING",0f);publishDownloads()
    pendingJobs[ticket]=scope.launch{
      try {
        require(visible(id));val song=rawSongs[id]?:error("歌曲信息失效，请重新打开列表");require(MusicTrackScope.playable(song)){"该条目不支持音乐下载"}
        val message=MusicUserActions.download(app,song,expectedTrackId=id)
        pendingDownloads.remove(ticket);Toast.makeText(app,message,Toast.LENGTH_SHORT).show()
      }catch(e:CancellationException){pendingDownloads.remove(ticket);throw e}catch(e:Exception){pendingDownloads[ticket]=OnlineDownloadData(ticket,id,"FAILED",0f,safe(e));fail(e)}
      finally{pendingJobs.remove(ticket);publishDownloads()}
    }
  }}
  override fun transfer(id:Long,action:String){
    if(id<0){val row=pendingDownloads[id]?.takeIf{visible(it.trackId)}?:return;if(action=="retry"||action=="resume")download(listOf(row.trackId)) else{pendingJobs.remove(id)?.cancel();pendingDownloads.remove(id);publishDownloads()};return}
    val record=downloads.downloads.value.firstOrNull{it.id==id&&it.entity.isAudio&&it.musicOwner()?.let(::visible)==true}?:return
    when(action){"pause"->downloads.pause(id);"resume"->downloads.resume(id);"retry"->downloads.retry(id);"remove"->downloads.remove(record,deleteFile=false);"cancel"->downloads.cancel(id)}
  }
  override fun login(platform:Int,web:Boolean,onResult:(Boolean)->Unit){loginLauncher?.invoke(platform,web,onResult)?:onResult(false)}
  override suspend fun refreshAccount(platform:Int){try{repo.refreshAccount(platforms[platform])}catch(e:CancellationException){throw e}catch(e:Exception){fail(e)}}
  override suspend fun logout(platform:Int){try{repo.logout(platforms[platform])}catch(e:CancellationException){throw e}catch(e:Exception){fail(e)}}
  override suspend fun previewSource(value:String,local:Boolean):OnlineSourcePreview {
    val candidate=if(local)repo.prepareImportUri(Uri.parse(value)) else repo.prepareImportUrl(value)
    candidates[candidate.id]=candidate
    return candidate.presentation()
  }
  private fun MusicSourceCandidate.presentation()=OnlineSourcePreview(id,name,version,sha256,originalUrl.ifBlank{kind},sizeBytes,updateTargetId!=null)
  override suspend fun setPlaybackFamily(family:OnlinePlaybackFamily,enabled:Boolean) {
    val patch=when(family){
      OnlinePlaybackFamily.OFFICIAL -> MusicOptionsPatch(officialPlayback=enabled)
      OnlinePlaybackFamily.SCRIPTS -> MusicOptionsPatch(scriptPlayback=enabled)
      OnlinePlaybackFamily.BILI -> MusicOptionsPatch(biliPlayback=enabled)
    }
    repo.patchOptions(patch)
  }
  override suspend fun sourceAction(action:String,id:String,digest:String,internet:Boolean,http:Boolean):OnlineSourcePreview? {
    val source=repo.sources.value.firstOrNull{it.id==id}
    when(action){
      "install"->{repo.confirmInstall(id,digest);candidates.remove(id)}
      "cancel"->{repo.cancelCandidate(id);candidates.remove(id)}
      "enable"->repo.changeSource(id,enabled=true)
      "disable"->repo.changeSource(id,enabled=false,unlockLockedSource=repo.options.value.lockedSource==id)
      "up"->repo.changeSource(id,move=-1)
      "down"->repo.changeSource(id,move=1)
      "remove"->repo.deleteSource(id,unlockLockedSource=repo.options.value.lockedSource==id)
      "revoke"->repo.revokeSourceAuthorization(id,unlockLockedSource=repo.options.value.lockedSource==id)
      "fixed"->repo.patchOptions(MusicOptionsPatch(lockedSource=id))
      "authorize"->{val candidate=repo.checkSource(requireNotNull(source));require(candidate.sha256==digest){"摘要已变化，请重新查看"};if(repo.options.value.lockedSource==id)repo.patchOptions(MusicOptionsPatch(lockedSource=""));repo.authorizeCandidate(candidate.id,digest,MusicSourcePermissions(internet,http))}
      "update"->{val candidate=repo.update(requireNotNull(source));candidates[candidate.id]=candidate;return candidate.presentation()}
      "activateUpdate"->{val candidate=candidates[id]?:error("更新预览已失效，请重新检查")
        require(candidate.sha256==digest)
        repo.activateUpdate(MusicSourceUpdateConfirmation(candidate.id,digest,requireNotNull(candidate.targetDigest),requireNotNull(candidate.targetVersionRevision),requireNotNull(candidate.targetGeneration),candidate.retrievalUrls,MusicSourcePermissions(internet,http)))
        candidates.remove(id)
      }
    }
    return null
  }
  override fun clearError(){mutable.update{it.copy(error=null)}}
}

