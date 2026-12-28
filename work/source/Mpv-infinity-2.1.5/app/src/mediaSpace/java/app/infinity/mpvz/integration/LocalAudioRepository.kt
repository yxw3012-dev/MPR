package app.infinity.mpvz.integration

import android.content.*
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.media.MediaMetadataRetriever
import android.net.Uri
import android.os.IBinder
import android.provider.OpenableColumns
import android.util.Log
import android.view.LayoutInflater
import androidx.core.content.ContextCompat
import app.infinity.mpvz.R
import app.infinity.mpvz.music.MUSIC_STARTUP_MS
import app.infinity.mpvz.music.OnlineMusic
import app.infinity.mpvz.music.MusicFailureKind
import app.infinity.mpvz.music.MusicLayer
import app.infinity.mpvz.music.MusicPlaybackOutcome
import app.infinity.mpvz.music.MusicPlaybackStage
import app.infinity.mpvz.music.MusicPlaybackTrace
import app.infinity.mpvz.music.MusicTrigger
import app.infinity.mpvz.music.MusicTrackScope
import app.infinity.mpvz.music.MusicResult
import app.infinity.mpvz.database.repository.PlaylistRepository
import app.infinity.mpvz.preferences.AudioPreferences
import app.infinity.mpvz.ui.player.*
import app.infinity.mpvz.utils.storage.PrivateDocumentCopy
import com.mediaspace.prototype.*
import kotlinx.coroutines.*
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.flow.*
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import org.koin.core.component.KoinComponent
import org.koin.core.component.inject
import java.io.File
import java.util.UUID

/** Application-scoped adapter: leaving a Composable or Activity never owns/stops the player. */
class LocalAudioRepository private constructor(private val app:Context):LocalAudioBackend,KoinComponent {
  companion object {
    @Volatile private var instance:LocalAudioRepository?=null
    fun get(context:Context)=instance?:synchronized(this){instance?:LocalAudioRepository(context.applicationContext).also{instance=it}}
  }
  private val scope=CoroutineScope(SupervisorJob()+Dispatchers.Main.immediate)
  private val prefs=app.getSharedPreferences("mediaspace_local_audio_v1",Context.MODE_PRIVATE)
  // Keep progress ticks out of the large catalog XML. Old versions can still read state_v2.
  private val progressPrefs=app.getSharedPreferences("mediaspace_local_audio_progress_v1",Context.MODE_PRIVATE)
  private val playlists:PlaylistRepository by inject()
  private val audioPreferences:AudioPreferences by inject()
  private val mutations=Mutex()
  private val playbackMutations=Mutex()
  private data class PendingSave(val state:LocalAudioSnapshot,val timeline:LocalAudioTimeline)
  private val writes=Channel<PendingSave>(Channel.CONFLATED)
  private val restored=MusicSnapshotRestore.read(
    readRaw={prefs.getString("state_v2",null) ?: prefs.getString("state",null)},
    empty={LocalAudioSnapshot() to LocalAudioTimeline()},decode=::decodeLocalAudioSnapshot,
  )
  private val initial=if(!restored.canWrite)restored.value else runCatching {
    val generation=prefs.getString("progress_revision",null)
    val revision=prefs.getString("state_v2",null)?.let{encoded->generation?.let{audioSnapshotRevision(it,encoded)}}
    val savedRevision=progressPrefs.getString("revision",null)
    val current=progressPrefs.getString("current",null)
    val checkpoint=if(savedRevision!=null&&current!=null)LocalAudioProgressCheckpoint(savedRevision,current,
      LocalAudioTimeline(progressPrefs.getLong("position",-1L),progressPrefs.getLong("duration",-1L)))else null
    restoreAudioProgress(restored.value,revision,checkpoint)
  }.getOrDefault(restored.value)
  private val mutableState=MutableStateFlow(
    if(restored.canWrite) initial.first else initial.first.copy(error=LOCAL_SNAPSHOT_UNREADABLE),
  )
  override val state=mutableState.asStateFlow()
  private val mutableTimeline=MutableStateFlow(initial.second)
  override val timeline=mutableTimeline.asStateFlow()
  private val mutableMusicPlaylists=MutableStateFlow<List<MusicPlaylistData>>(emptyList())
  override val musicPlaylists=mutableMusicPlaylists.asStateFlow()
  override fun createMusicPlaylist(name:String){scope.launch{
    try{require(name.trim().isNotEmpty());playlists.createPlaylist(name.trim().take(80),isAudio=true)}catch(_:Exception){fail("新建歌单失败，请重试")}
  }}
  private var engineView:MPVView?=null
  private var serviceBinding:PlaybackServiceBinding?=null
  private var importJob:Job?=null
  private var albumIndexJob:Job?=null
  private var selectionJob:Job?=null
  private var localLoadTimeout: Job? = null
  private var generation=0L
  private var selectionId:String?=null
  private var connectedToSession=false
  var artworkRecovery:(suspend (String)->String?)?=null
  override suspend fun recoverArtwork(path:String):String?=artworkRecovery?.invoke(path)
  internal val activeFavoriteScopes=MutableStateFlow<Set<String>>(emptySet())
  private fun availableToCurrentAccount(id:String)=!id.startsWith("online:")||MusicTrackScope.songId(id)&&activeFavoriteScopes.value.any(id::startsWith)
  private fun LocalAudioTrack.favoriteKey()=LocalAudioPolicy.favoriteKey(id,uri)
  private fun LocalAudioTrack.playbackArtworkUri()=artworkPath?.let{Uri.fromFile(File(it)).toString()}
  fun stageOnlineTracks(tracks:List<LocalAudioTrack>){
    if(tracks.isEmpty())return
    mutableState.update { snapshot ->
      val merged=snapshot.tracks.associateByTo(LinkedHashMap()){it.id}
      for(track in tracks) {
        val old=merged[track.id]
        merged[track.id]=if(old==null||old.uri!=track.uri)track else track.copy(
          title=track.title.ifBlank { old.title },artist=track.artist.ifBlank { old.artist },
          album=track.album?.takeIf { it.isNotBlank() } ?: old.album,
          durationMs=track.durationMs.takeIf { it>0 } ?: old.durationMs,
          artworkPath=track.artworkPath ?: old.artworkPath)
      }
      snapshot.copy(tracks=merged.values.toList())
    }
    save()
    PlaybackSession.updateQueueArtwork(tracks.mapNotNull{track->track.playbackArtworkUri()?.let{track.id to it}}.toMap())
  }
  fun registerDownloaded(id:Long,file:File,title:String,artist:String,duration:Long,artwork:String?,album:String?){
    val key="local:download:$id"
    val albumName=album?.trim()?.takeIf{it.isNotEmpty()}
    val existing=state.value.tracks.firstOrNull{it.id==key}
    if(existing!=null){
      val hasNewAlbum=existing.album.isNullOrBlank()&&albumName!=null
      if(key !in state.value.imports||hasNewAlbum){
        mutableState.update{snapshot->snapshot.copy(
          tracks=if(hasNewAlbum)snapshot.tracks.map{if(it.id==key)it.copy(album=albumName)else it}else snapshot.tracks,
          imports=if(key in snapshot.imports)snapshot.imports else listOf(key)+snapshot.imports)}
        save()
      }
      return
    }
    val track=LocalAudioTrack(key,Uri.fromFile(file).toString(),title,artist,duration,artwork,album=albumName)
    mutableState.update{it.copy(tracks=it.tracks+track,imports=listOf(key)+it.imports)};save()
  }
  fun dropOnlineContext(prefix:String){
    if(selectionId?.startsWith(prefix)==true){generation++;selectionJob?.cancel();selectionId=null}
    val ids=state.value.queue.filter{it.startsWith(prefix)}.toSet()
    if(state.value.currentId in ids)PlaybackSession.setPropertyBoolean("pause",true)
    if(ids.isNotEmpty())removeQueueItems(ids)
  }
  private inner class PlaybackServiceBinding:ServiceConnection {
    var ready=CompletableDeferred<MediaPlaybackService>()
      private set

    override fun onServiceConnected(name:ComponentName,binder:IBinder){
      if(serviceBinding!==this)return
      val active=(binder as MediaPlaybackService.MediaPlaybackBinder).getService()
      if(active==null)release() else ready.complete(active)
    }
    override fun onServiceDisconnected(name:ComponentName){
      if(serviceBinding===this&&ready.isCompleted)ready=CompletableDeferred()
    }
    override fun onBindingDied(name:ComponentName)=release()
    override fun onNullBinding(name:ComponentName)=release()

    fun release(){
      if(serviceBinding!==this)return
      serviceBinding=null
      ready.completeExceptionally(IllegalStateException("播放服务连接中断，请重试"))
      app.unbindService(this)
    }
  }
  init {
    scope.launch{
      val listsFlow=playlists.observeAllPlaylists(true).map{it.filterNot(playlists::isProtectedPlaylist)}.distinctUntilChanged()
      val identitiesFlow=state.map{it.tracks}.distinctUntilChanged()
        .map { tracks -> tracks.associate { it.id to it.uri } }.distinctUntilChanged()
        .flowOn(Dispatchers.Default)
      combine(listsFlow,identitiesFlow){lists,tracks->lists to tracks}.collectLatest{(lists,tracks)->
        val indexed=LocalAudioPolicy.playlistTrackIndex(tracks)
        mutableMusicPlaylists.value=lists.map{list->
          val items=playlists.getPlaylistItems(list.id)
          MusicPlaylistData(list.id,list.name,items.mapNotNull{indexed[it.filePath]}.distinct(),items.size)
        }
      }
    }
    // This legacy marker is never consumed. Do not cast or replace an existing value.
    if (restored.canWrite && !prefs.contains("initialized")) {
      prefs.edit().putBoolean("initialized",true).apply()
    }
    scope.launch(Dispatchers.IO){
      val codec=LocalAudioSnapshotCodec()
      var previous:PendingSave?=null
      var revision:String?=null
      for(snapshot in writes){
        if(!restored.canWrite)continue
        try {
          val last=previous
          if(last==null||!samePersistentAudioState(last.state,snapshot.state)){
            val encoded=codec.encode(snapshot.state,snapshot.timeline)
            val nextGeneration=UUID.randomUUID().toString()
            val nextRevision=audioSnapshotRevision(nextGeneration,encoded)
            // A separate generation key and the exact state_v2 digest prevent reuse even
            // when a new catalog serializes to the same bytes or an older version rewrites it.
            check(prefs.edit().putString("state_v2",encoded).putString("progress_revision",nextGeneration).commit())
            revision=nextRevision
            previous=snapshot
          } else if(last.timeline!=snapshot.timeline&&snapshot.state.currentId!=null){
            check(progressPrefs.edit().putString("revision",checkNotNull(revision))
              .putString("current",snapshot.state.currentId).putLong("position",snapshot.timeline.positionMs)
              .putLong("duration",snapshot.timeline.durationMs).commit())
            previous=snapshot
          }
        } catch(e:CancellationException){throw e}
        catch(_:Exception){withContext(Dispatchers.Main){fail("无法保存本地音乐状态，请检查设备存储空间")}}
      }
    }
    scope.launch {
      combine(playlists.observeMusicFavoriteEntries(),state.map{it.tracks}.distinctUntilChanged(),activeFavoriteScopes){entries,tracks,scopes->
        Triple(entries,tracks,scopes)
      }.collectLatest{(entries,tracks,scopes)->
        val (local,order,groups)=withContext(Dispatchers.Default){
          val known=tracks.mapTo(HashSet()){it.favoriteKey()}
          // Restore only public device paths, never an anonymous online key.
          val local=entries.asSequence().filter{it.filePath !in known}.mapNotNull{entry->
            val uri=LocalAudioPolicy.publicMusicUri(entry.filePath)?:return@mapNotNull null
            LocalAudioTrack(LocalAudioPolicy.favoriteOnlyId(entry.filePath),uri,entry.fileName,"",0L)
          }.distinctBy{it.id}.toList()
          val tracked=tracks+local
          val order=LocalAudioPolicy.orderedFavoriteTrackIds(tracked,entries.map{it.filePath},scopes)
          Triple(local,order,LocalAudioPolicy.favoriteRows(tracked,order))
        }
        val ids=order.toSet()
        mutableState.update{old->
          if(old.tracks!=tracks || activeFavoriteScopes.value!=scopes) old
          else old.copy(tracks=if(local.isEmpty())tracks else tracks+local,
            favorites=ids,favoriteOrder=order,favoriteGroups=groups)
        }
      }
    }
    scope.launch{combine(PlaybackSession.state,PlaybackSession.queue,PlaybackSession.propBoolean["pause"]){s,q,p->Triple(s,q,p)}.collect{(session,queue,paused)->
      if(!connectedToSession&&PlaybackSession.isInitialized&&queue.currentItem?.stableId in state.value.tracks.map{it.id})connectedToSession=true
      if(connectedToSession){
        // Engine/queue handoff is transient; keep the displayed song until selection completes.
        if(queue.items.isEmpty()&&selectionJob?.isActive==true)return@collect
        val known=state.value.tracks.map{it.id}.toSet()
        val current=queue.currentItem?.stableId?.takeIf{it in known}
        mutableState.update{old->old.copy(queue=queue.items.map{it.stableId}.filter{it in known},currentId=current,
          playing=current!=null&&paused==false&&session.phase !in setOf(PlaybackPhase.ERROR,PlaybackPhase.STOPPING,PlaybackPhase.IDLE),
          mode=if(queue.shuffleEnabled)LocalAudioMode.SHUFFLE else if(queue.repeatMode==RepeatMode.ONE)LocalAudioMode.SINGLE else if(queue.repeatMode==RepeatMode.ALL)LocalAudioMode.REPEAT_ALL else LocalAudioMode.SEQUENCE,
          history=if(current!=null&&session.phase in setOf(PlaybackPhase.READY,PlaybackPhase.BACKGROUND)) (listOf(current)+old.history.filterNot{it==current}).take(100) else old.history)}
        session.error?.takeIf{session.phase==PlaybackPhase.ERROR}?.let{
          val online=current?.startsWith("online:")==true
          fail(if(online)it.takeIf{message->message.isNotBlank()}?:"在线播放加载失败，请重试" else "音频加载失败，请确认文件仍可读取")
        }
        if(session.phase==PlaybackPhase.READY&&!MediaPlaybackService.activityForeground)PlaybackSession.markBackground()
        save()
      }
    }}
    scope.launch{combine(PlaybackSession.propDouble["time-pos"],PlaybackSession.propDouble["duration"]){p,d->LocalAudioTimeline(((p?:0.0)*1000).toLong().coerceAtLeast(0),((d?:0.0)*1000).toLong().coerceAtLeast(0))}.collect{
      if(connectedToSession)mutableTimeline.value=it
    }}
    scope.launch{while(isActive){delay(1000);if(connectedToSession)save()}}
  }
  private fun fail(message:String){mutableState.update{it.copy(error=message)}}
  override fun clearError(){mutableState.update{it.copy(error=null)}}
  private fun save(){
    if(!restored.canWrite)return // Never overwrite an unreadable/partial snapshot.
    // Immutable state references only: JSON work and storage belong to the IO consumer.
    writes.trySend(PendingSave(state.value,timeline.value))
  }
  private data class AlbumTags(val name:String,val artist:String)
  private fun MediaMetadataRetriever.readAlbumTags()=AlbumTags(
    extractMetadata(MediaMetadataRetriever.METADATA_KEY_ALBUM).orEmpty().trim(),
    extractMetadata(MediaMetadataRetriever.METADATA_KEY_ALBUMARTIST).orEmpty().trim(),
  )

  override fun indexLocalAlbums(){
    if(albumIndexJob?.isActive==true)return
    val pending=state.value.tracks.filter{it.id.startsWith("local:")&&it.album==null}
    if(pending.isEmpty())return
    mutableState.update{it.copy(indexingAlbums=true)}
    albumIndexJob=scope.launch{
      try{
        val albums=withContext(Dispatchers.IO){
          pending.associate{track->
            ensureActive()
            val tags=runCatching{
              val retriever=MediaMetadataRetriever()
              try{
                retriever.setDataSource(app,Uri.parse(track.uri))
                retriever.readAlbumTags()
              }finally{retriever.release()}
            }.getOrNull()
            track.id to tags
          }
        }
        mutableState.update{snapshot->snapshot.copy(tracks=snapshot.tracks.map{track->
          val tags=albums[track.id]
          if(tags!=null&&track.album==null)track.copy(album=tags.name,albumArtist=tags.artist)else track
        })}
        save()
      }finally{mutableState.update{it.copy(indexingAlbums=false)}}
    }
  }
  override fun importDocuments(uris:List<String>){
    if(!restored.canWrite){fail(LOCAL_SNAPSHOT_UNREADABLE);return}
    if(uris.isEmpty()||importJob?.isActive==true)return
    mutableState.update{it.copy(importing=true,error=null)}
    importJob=scope.launch{
      var failures=0
      try {
        for(source in uris.distinct()){
          ensureActive()
          try {
            val id=LocalAudioPolicy.identity(source)
            val existing=state.value.tracks.firstOrNull{it.id==id}
            if(existing!=null){
              withContext(Dispatchers.IO){requireNotNull(app.contentResolver.openAssetFileDescriptor(Uri.parse(existing.uri),"r")).use{}}
              mutableState.update{it.copy(imports=listOf(id)+it.imports.filterNot{value->value==id})}
            } else {
              val track=withContext(Dispatchers.IO){importOne(source,id)}
              mutableState.update{it.copy(tracks=it.tracks+track,imports=listOf(id)+it.imports.filterNot{value->value==id})}
            }
            save()
          }catch(e:CancellationException){throw e}catch(_:Exception){failures++}
        }
        if(failures>0)fail("$failures 个文件无法导入，请确认文件为可读取的音频，然后重新选择")
      }finally{mutableState.update{it.copy(importing=false)};save()}
    }
  }
  private fun importOne(source:String,id:String):LocalAudioTrack {
    val original=Uri.parse(source)
    require(original.scheme=="content"){"请选择系统文件提供器中的音频"}
    var displayName="音乐"
    app.contentResolver.query(original,arrayOf(OpenableColumns.DISPLAY_NAME),null,null,null)?.use{if(it.moveToFirst())displayName=it.getString(0)?:displayName}
    val persistent=runCatching{app.contentResolver.takePersistableUriPermission(original,Intent.FLAG_GRANT_READ_URI_PERMISSION)}.isSuccess
    var created:File?=null
    val stable=if(persistent)original else {
      val directory=File(app.filesDir,"mediaspace-local-audio").apply{mkdirs()}
      val target=File(directory,UUID.randomUUID().toString()+".audio")
      created=target
      try{requireNotNull(app.contentResolver.openInputStream(original)).use{input->PrivateDocumentCopy.copy(input,target,null,{}, {})}}
      catch(e:Exception){target.delete();throw e}
      Uri.fromFile(target)
    }
    try {
      val retriever=MediaMetadataRetriever()
      try {
        retriever.setDataSource(app,stable)
        require(retriever.extractMetadata(MediaMetadataRetriever.METADATA_KEY_HAS_AUDIO)=="yes"){"文件不含音轨"}
        val title=retriever.extractMetadata(MediaMetadataRetriever.METADATA_KEY_TITLE)?.takeIf{it.isNotBlank()}?:displayName.substringBeforeLast('.')
        val artist=retriever.extractMetadata(MediaMetadataRetriever.METADATA_KEY_ARTIST).orEmpty()
        val duration=retriever.extractMetadata(MediaMetadataRetriever.METADATA_KEY_DURATION)?.toLongOrNull()?:0
        val art=runCatching{retriever.embeddedPicture?.takeIf{it.size<=12*1024*1024}?.let{bytes->
          val bounds=BitmapFactory.Options().apply{inJustDecodeBounds=true};BitmapFactory.decodeByteArray(bytes,0,bytes.size,bounds)
          var sample=1;while(bounds.outWidth/sample>512||bounds.outHeight/sample>512)sample*=2
          BitmapFactory.decodeByteArray(bytes,0,bytes.size,BitmapFactory.Options().apply{inSampleSize=sample})?.let{bitmap->
            try{val file=File(File(app.filesDir,"mediaspace-local-artwork").apply{mkdirs()},id.substringAfterLast(':')+".png")
              file.outputStream().use{bitmap.compress(Bitmap.CompressFormat.PNG,100,it)};file.absolutePath
            }finally{bitmap.recycle()}
          }
        }}.getOrNull()
        val tags=runCatching{retriever.readAlbumTags()}.getOrNull()
        return LocalAudioTrack(id,stable.toString(),title,artist,duration,art,
          album=tags?.name,albumArtist=tags?.artist.orEmpty())
      }finally{retriever.release()}
    }catch(e:Exception){created?.delete();throw e}
  }
  private fun LocalAudioTrack.playbackItem()=PlaybackItem.fromUri(uri=uri,stableId=id,title=title,artist=artist,mimeType="audio/*",
    artworkUri=playbackArtworkUri(),durationSeconds=(durationMs/1000).toInt())
  private suspend fun ensureEngine(){
    if(!PlaybackSession.isInitialized){
      withContext(Dispatchers.IO){if(!File(app.filesDir,"mpv.conf").exists())`is`.xyz.mpv.Utils.copyAssets(app)}
      // Framework views require compiled resource attributes, not a text XML parser.
      // This view only owns initialization; it is never attached to the frontend.
      val view=LayoutInflater.from(app).inflate(R.layout.mediaspace_music_engine,null,false) as MPVView
      view.initializeSession(app.filesDir.absolutePath,app.cacheDir.absolutePath).getOrThrow()
      engineView=view
    }
    connectedToSession=true
  }
  private suspend fun ensureService(item:PlaybackItem,requestAudioFocus:Boolean=true,trace:MusicPlaybackTrace?=null){
    fun remaining() = trace?.let { MUSIC_STARTUP_MS - it.elapsedMs } ?: 10_000L
    if(remaining()<=0)throw LocalAudioServiceTimeout("本次点歌等待已超时，请重试")
    state.value.tracks.firstOrNull{it.id==item.stableId}?.artworkPath?.let{path->scope.launch{recoverArtwork(path)}}
    val intent=Intent(app,MediaPlaybackService::class.java).putExtra("audio_background_playback",true)
    ContextCompat.startForegroundService(app,intent)
    val binding=serviceBinding?:PlaybackServiceBinding().also{
      check(app.bindService(intent,it,Context.BIND_AUTO_CREATE)){"播放服务连接失败"}
      serviceBinding=it
    }
    val active=awaitLocalAudioService(
      connect={binding.ready.await()},
      isForegroundReady=MediaPlaybackService::isForegroundReady,
      releaseTimedOutBinding=binding::release,
      remaining=::remaining,
    )
    active.setPlaylistInfo(true)
    check(!requestAudioFocus||active.takeAudioOwnership()){ "暂时无法获取音频焦点，请稍后重试" }
  }
  override fun play(id:String,queue:List<String>) = playFrom(id,queue,"LIBRARY")
  override fun playFrom(id:String,queue:List<String>,entry:String){
    if(!availableToCurrentAccount(id)){fail("账号已切换，请重新打开当前列表");return}
    val allowed=queue.filter(::availableToCurrentAccount)
    val items=if(entry=="FAVORITES")state.value.favoriteQueue(allowed,id) else allowed
    startPlayback(id,items,0, trigger=MusicTrigger.MANUAL,entry=entry)
  }
  private class MusicQueueExhausted: IllegalStateException()
  private fun startPlayback(id:String,queue:List<String>,resumePosition:Long,initiallyPaused:Boolean=false,trigger:MusicTrigger=MusicTrigger.RESUME,entry:String=""){
    PlaybackSession.beginMusicSelection()
    selectionId=id
    clearError()
    val ticket=++generation
    selectionJob?.cancel()
    localLoadTimeout?.cancel()
    var trace = if (id.startsWith("online:")) {
      val repo = OnlineMusic.get(app)
      MusicPlaybackTrace(repo.diagnostics).also { trace ->
        trace.intent(trigger,ticket)
        trace.entry(entry)
        state.value.tracks.firstOrNull { it.id == id }?.uri?.let(repo::find)?.let(trace::identify)
        trace.record(MusicPlaybackStage.REQUEST, MusicPlaybackOutcome.START,
          detail = "selection=$ticket index=${queue.indexOf(id)} size=${queue.size}")
      }
    } else null
    var submitted = false
    selectionJob=scope.launch{playbackMutations.withLock{
      var musicQueue:PlaybackQueueState?=null
      val failed=linkedSetOf<String>()
      runLocalAudioPlaybackAttempt(
        validate={
          val snapshot=state.value
          val tracksById=snapshot.tracks.associateBy{it.id}
          var selected=tracksById[id]?:error("歌曲不存在，请重新导入")
          val mode=snapshot.mode
          if(selected.playbackItem().isMprMusic()){
            val items=(queue+id).distinct().mapNotNull(tracksById::get).map{it.playbackItem()}
            val seed=PlaybackQueueState(repeatMode=when(mode){
              LocalAudioMode.SINGLE->RepeatMode.ONE
              LocalAudioMode.REPEAT_ALL->RepeatMode.ALL
              else->RepeatMode.OFF
            },shuffleEnabled=mode==LocalAudioMode.SHUFFLE)
            musicQueue=PlaybackQueueReducer.replace(seed,items,items.indexOfFirst{it.stableId==id},true,false)
          }
          suspend fun validate(track:LocalAudioTrack){
            if(track.id.startsWith("online:"))require(availableToCurrentAccount(track.id) &&
                MusicTrackScope.validTrack(track.id,track.uri))
            else withContext(Dispatchers.IO){
              requireNotNull(app.contentResolver.openAssetFileDescriptor(Uri.parse(track.uri),"r")).use{}
            }
          }
          val planned=musicQueue
          if(planned!=null){
            val validated=validateMusicCandidates(planned,failed,
              validate={candidate->validate(tracksById.getValue(candidate.stableId))},
              onFailure={current,e->
                if(ticket!=generation)throw CancellationException("Superseded music selection")
                musicQueue=current
                val failedId=current.currentItem!!.stableId
                Log.w("MediaSpacePlayback","music_failure track=${musicFailureTrackKey(failedId)} queueIndex=${current.currentIndex} reason=VALIDATE_${e.javaClass.simpleName} code=unknown")
              },
            )?:throw MusicQueueExhausted()
            musicQueue=validated
            selected=tracksById.getValue(validated.currentItem!!.stableId)
            selectionId=selected.id
            if (selected.id != id) {
              val previous = trace
              trace = if (selected.id.startsWith("online:")) {
                val repo = OnlineMusic.get(app)
                MusicPlaybackTrace(repo.diagnostics).also { next ->
                  next.intent(MusicTrigger.FAILURE_SKIP, ticket, previous)
                  repo.find(selected.uri)?.let(next::identify)
                }
              } else null
              previous?.record(MusicPlaybackStage.SKIP, MusicPlaybackOutcome.SKIPPED,
                detail="preflight-failed", relatedTraceId=trace?.id)
              previous?.publish(MusicResult.SKIPPED)
            }
          }else validate(selected)
          selected to mode
        },
        initialize=::ensureEngine,
        prepare={(selected,_)->
          val tracksById=state.value.tracks.associateBy{it.id}
          val tracks=queue.distinct().mapNotNull(tracksById::get).toMutableList()
          if(tracks.none{it.id==selected.id})tracks.add(selected)
          val items=musicQueue?.items?:tracks.map{it.playbackItem()}
          val index=musicQueue?.currentIndex?:tracks.indexOfFirst{it.id==selected.id}
          ensureService(items[index],requestAudioFocus=!initiallyPaused,trace=trace)
          items to index
        },
        commit=commit@{(selected,wantedMode),(items,index)->
          if(ticket!=generation)throw CancellationException("superseded-selection")
          val position=if(selected.id==id)resumePosition else 0L
          // Preserve artwork arriving while the service is starting, including the preflight queue.
          val latestTracks=state.value.tracks.associateBy{it.id}
          val refreshedItems=items.map{item->item.copy(artworkUri=latestTracks[item.stableId]?.playbackArtworkUri()?:item.artworkUri)}
          val planned=musicQueue?.copy(items=refreshedItems)
          val loadGeneration=if(planned!=null){
            PlaybackSession.loadMusicQueue(planned,failed,position/1000.0,initiallyPaused, musicTrace=trace)
          }else{
            PlaybackSession.replaceQueue(refreshedItems,index,isExplicitQueue=true)
            applyMode(wantedMode)
            PlaybackSession.load(refreshedItems[index],initialPositionSeconds=position/1000.0,
              initiallyPaused=initiallyPaused,musicTrace=trace)
          }
          check(loadGeneration>=0){"音频加载失败，请重新选择文件"}
          submitted = true
          // The session owns watchdogs for its online ticket and for the local music queue.
          if(planned==null && !selected.uri.startsWith("lxmusic://")){
            localLoadTimeout=scope.launch{
              delay(LocalAudioPolicy.loadTimeoutMillis(selected.uri))
              if(PlaybackSession.reportLoadTimeout(loadGeneration,"音频加载超时，请重新选择文件后重试"))
                PlaybackSession.setPropertyBoolean("pause",true)
            }
          }
          mutableTimeline.value=LocalAudioTimeline(position,selected.durationMs)
          save()
        },
        pauseFailedLoad={PlaybackSession.setPropertyBoolean("pause",true)},
        reportFailure=report@{stage,e->
          if(ticket!=generation)return@report
          trace?.error(MusicPlaybackStage.REQUEST, e, MusicLayer.PLAYER,
            if (e is LocalAudioServiceTimeout) MusicFailureKind.TIMEOUT else MusicFailureKind.PLAYER,
            detail = "stage=$stage")
          trace?.publish(MusicResult.FAILED)
          if(e is MusicQueueExhausted){
            val exhausted=musicQueue
            if(connectedToSession){
              PlaybackSession.stop(clearQueue=false)
              if(exhausted!=null)PlaybackSession.replaceQueue(exhausted.items,exhausted.currentIndex,isExplicitQueue=true)
            }
            mutableState.update{it.copy(playing=false,queue=exhausted?.items?.map{item->item.stableId}?:it.queue,currentId=exhausted?.currentItem?.stableId?:it.currentId)}
            save()
            return@report
          }
          // Exception messages outside our timeout errors may contain private URLs.
          Log.e("MediaSpacePlayback","music_failure track=${musicFailureTrackKey(selectionId?:id)} reason=${stage}_${e.javaClass.simpleName} code=unknown")
          fail(when(stage){
            LocalAudioPlaybackStage.ENGINE->"播放器初始化失败，请重启应用后重试"
            LocalAudioPlaybackStage.SERVICE->if(e is LocalAudioServiceTimeout)e.message.orEmpty() else "后台播放服务启动失败，请重试并检查系统后台运行限制"
            else->if(id.startsWith("online:"))"在线播放启动失败，请检查网络及音源状态后重试" else "播放失败，请确认文件仍可读取，或重新导入后重试"
          })
        },
      )
    }}.also { job ->
      job.invokeOnCompletion { error ->
        if (error is CancellationException && !submitted) {
          trace?.record(MusicPlaybackStage.REQUEST, MusicPlaybackOutcome.SUPERSEDED, detail = "selection-changed")
          trace?.publish(MusicResult.CANCELLED)
        }
      }
    }
  }
  override fun togglePlayback(){
    if(!PlaybackSession.isInitialized||!connectedToSession){state.value.currentId?.let{startPlayback(it,state.value.queue,timeline.value.positionMs)};return}
    scope.launch{try{val paused=PlaybackSession.getPropertyBoolean("pause")!=false
      if(paused)state.value.currentId?.let{id->state.value.tracks.firstOrNull{it.id==id}}?.let{ensureService(it.playbackItem())}
      if(paused&&timeline.value.durationMs>0&&timeline.value.positionMs>=timeline.value.durationMs-100)PlaybackSession.command("seek","0","absolute+exact")
      PlaybackSession.setPropertyBoolean("pause",!paused)
    }catch(e:CancellationException){throw e}
    catch(e:LocalAudioServiceTimeout){fail(e.message.orEmpty())}
    catch(_:Exception){fail("无法恢复播放，请重新选择歌曲")}}
  }
  override fun seek(fraction:Float){if(!fraction.isFinite()||!connectedToSession||PlaybackSession.state.value.phase !in setOf(PlaybackPhase.READY,PlaybackPhase.BACKGROUND))return
    val duration=timeline.value.durationMs.takeIf{it>0}?:state.value.tracks.firstOrNull{it.id==state.value.currentId}?.durationMs?:0
    if(duration>0)PlaybackSession.command("seek",(fraction.coerceIn(0f,1f)*duration/1000.0).toString(),"absolute+exact")
  }
  override fun step(delta:Int){
    if(selectionJob?.isActive==true){generation++;selectionJob?.cancel();selectionId=null}
    PlaybackSession.cancelMusicFailureRecovery()
    if(!connectedToSession){val ids=state.value.queue;val index=ids.indexOf(state.value.currentId);ids.getOrNull((index+delta).coerceIn(0,(ids.size-1).coerceAtLeast(0)))?.let{play(it,ids)};return}
    if(delta<0)PlaybackSession.playPrevious() else PlaybackSession.playNext()
  }
  override fun removeFavoriteRow(id:String) {
    val initial=state.value
    val ids=initial.favoriteGroups[id]?.filter { it in initial.favorites }.orEmpty()
    if(ids.size<2){changeFavorite(id,false,null);return}
    val captured=activeFavoriteScopes.value
    val revision=OnlineMusic.get(app).platformAccountRevision.value
    fun valid()=captured==activeFavoriteScopes.value&&revision==OnlineMusic.get(app).platformAccountRevision.value&&ids.all(::availableToCurrentAccount)
    scope.launch { mutations.withLock {
      if(!valid()||ids.any { !availableToCurrentAccount(it) } || state.value.favoriteGroups[id]!=initial.favoriteGroups[id]){
        fail("收藏或账号已变化，请重新选择");return@withLock
      }
      try {
        withContext(Dispatchers.IO){playlists.removeMusicFavoriteGroup(ids,::valid)}
        mutableState.update { old -> old.copy(favorites=old.favorites-ids.toSet(),
          favoriteOrder=old.favoriteOrder.filterNot { it in ids }) }
      } catch(e:CancellationException){ throw e }
      catch(_:Exception){fail("收藏更新失败，请重试")}
    } }
  }
  override fun removeFavoriteRows(groups:Map<String,List<String>>,onResult:(Boolean)->Unit) {
    deleteFavoriteBatch(groups,exact=false,onResult=onResult)
  }
  /** Platform page removes only selected concrete source IDs, never their cross-platform group. */
  internal fun removeExactFavoriteRows(ids:List<String>,onResult:(Boolean)->Unit) {
    deleteFavoriteBatch(ids.distinct().associateWith{listOf(it)},exact=true,onResult=onResult)
  }
  private fun deleteFavoriteBatch(groups:Map<String,List<String>>,exact:Boolean,onResult:(Boolean)->Unit) {
    if(groups.isEmpty()){onResult(true);return}
    val requested=groups.mapValues { it.value.toList() }
    val scopes=activeFavoriteScopes.value
    val revision=OnlineMusic.get(app).platformAccountRevision.value
    fun valid()=scopes==activeFavoriteScopes.value&&revision==OnlineMusic.get(app).platformAccountRevision.value
    scope.launch { mutations.withLock {
      val current=state.value
      val members=requested.values.flatten().distinct()
      val tracks=current.tracks.associateBy{it.id}
      if(!valid() ||
        requested.any{(id,group)->id !in current.favorites ||
          (!exact&&group!=(current.favoriteGroups[id]?:listOf(id)))} ||
        members.any{it !in current.favorites || !availableToCurrentAccount(it) || it !in tracks}){
        fail("收藏或账号已变化，请重新选择");onResult(false);return@withLock
      }
      try {
        val paths=members.map{tracks.getValue(it).favoriteKey()}
        // One transaction and one Room invalidation; the existing observer publishes the result.
        withContext(Dispatchers.IO){playlists.removeMusicFavoriteBatch(paths,::valid)}
        onResult(valid())
      }catch(e:CancellationException){throw e}
      catch(_:Exception){fail("收藏更新失败，请重试");onResult(false)}
    } }
  }
  override suspend fun addFavoritesOrdered(ids:List<String>):BulkFavoriteResult=mutations.withLock {
    val captured=activeFavoriteScopes.value
    val unique=ids.distinct()
    val revision=OnlineMusic.get(app).platformAccountRevision.value
    fun valid()=activeFavoriteScopes.value==captured && revision==OnlineMusic.get(app).platformAccountRevision.value && unique.all(::availableToCurrentAccount)
    check(valid()){"账号已变化，请重新打开列表"}
    val snapshot=state.value
    val byId=snapshot.tracks.associateBy{it.id}
    val tracks=unique.map{requireNotNull(byId[it]){"歌曲信息未就绪，请重试"}}
    val order=snapshot.favoriteOrder.filter{it in snapshot.favorites}
    val anchors=withContext(Dispatchers.Default){
      LocalAudioPolicy.favoriteGroupAnchors(snapshot.tracks,unique,order).mapNotNull{(id,anchor)->
        val track=byId[id] ?: return@mapNotNull null
        val linked=byId[anchor] ?: return@mapNotNull null
        track.favoriteKey() to linked.favoriteKey()
      }.toMap()
    }
    val count=withContext(Dispatchers.IO){playlists.addMusicFavorites(tracks.map{it.favoriteKey() to it.title},anchors,::valid)}
    BulkFavoriteResult(count,unique.size-count)
  }
  override fun toggleFavorite(id:String){changeFavorite(id,null,null)}
  override fun setFavorite(id:String,liked:Boolean,onResult:(Boolean)->Unit){changeFavorite(id,liked,onResult)}
  private fun changeFavorite(id:String,desired:Boolean?,onResult:((Boolean)->Unit)?){scope.launch{mutations.withLock{
    if(!availableToCurrentAccount(id)){fail("账号已切换，请重新打开当前列表");onResult?.invoke(false);return@withLock}
    val track=state.value.tracks.firstOrNull{it.id==id}
    if(track==null){fail("歌曲信息暂未加载，请重新打开后再收藏");onResult?.invoke(false);return@withLock}
    val captured=activeFavoriteScopes.value
    val revision=OnlineMusic.get(app).platformAccountRevision.value
    fun valid()=captured==activeFavoriteScopes.value&&revision==OnlineMusic.get(app).platformAccountRevision.value&&availableToCurrentAccount(id)
    try{
      val liked=withContext(Dispatchers.IO){playlists.changeMusicFavorite(track.favoriteKey(),track.title,desired,::valid)}
      if(valid())mutableState.update{old->
        val order=if(liked)listOf(id)+old.favoriteOrder.filterNot{it==id}else old.favoriteOrder.filterNot{it==id}
        old.copy(favorites=if(liked)old.favorites+id else old.favorites-id,favoriteOrder=order)
      }
      onResult?.invoke(valid())
    }catch(e:CancellationException){throw e}
    catch(_:Exception){fail("收藏更新失败，请重试");onResult?.invoke(false)}
  }}}
  private fun applyMode(mode:LocalAudioMode){PlaybackSession.setRepeatMode(when(mode){LocalAudioMode.SINGLE->RepeatMode.ONE;LocalAudioMode.REPEAT_ALL->RepeatMode.ALL;else->RepeatMode.OFF});PlaybackSession.setShuffleEnabled(mode==LocalAudioMode.SHUFFLE)}
  override fun setMode(mode:LocalAudioMode){mutableState.update{it.copy(mode=mode)};if(connectedToSession)applyMode(mode);save()}
  override fun moveQueueItem(from:Int,to:Int){if(connectedToSession)PlaybackSession.moveQueueItem(from,to) else {
    val queue=state.value.queue.toMutableList();if(from !in queue.indices||to !in queue.indices)return;queue.add(to,queue.removeAt(from));mutableState.update{it.copy(queue=queue)};save()
  }}
  override fun removeQueueItems(ids:Set<String>){
    val old=state.value;val (remaining,next)=LocalAudioPolicy.remove(old.queue,old.currentId,ids);val current=old.currentId
    if(remaining.isEmpty()){generation++;selectionJob?.cancel();selectionId=null;if(connectedToSession)PlaybackSession.stop(clearQueue=true);mutableState.update{it.copy(queue=emptyList(),currentId=null,playing=false)};save();return}
    if(next==null)return
    if(current in ids&&connectedToSession)startPlayback(next,remaining,0,initiallyPaused=PlaybackSession.state.value.paused) else if(connectedToSession){
      val items=remaining.mapNotNull{id->old.tracks.firstOrNull{it.id==id}?.playbackItem()};PlaybackSession.replaceQueue(items,items.indexOfFirst{it.stableId==next},isExplicitQueue=true)
    }else{mutableState.update{it.copy(queue=remaining,currentId=next,playing=false)};save()}
  }
  override fun removeImportRecords(ids:Set<String>){if(!restored.canWrite){fail(LOCAL_SNAPSHOT_UNREADABLE);return};mutableState.update{it.copy(imports=it.imports.filterNot{value->value in ids})};save()}
  override fun removeHistory(ids:Set<String>){if(!restored.canWrite){fail(LOCAL_SNAPSHOT_UNREADABLE);return};mutableState.update{it.copy(history=it.history.filterNot{value->value in ids})};save()}
  fun onFrontendResumed(){if(PlaybackSession.isInitialized&&connectedToSession&&!MediaPlaybackService.activityForeground){PlaybackSession.markBackground()}}
  private var openPlayerRequest=0L
  private fun attachableFullPlayerTrack():LocalAudioTrack? {
    val current=PlaybackSession.queue.value.currentItem?.stableId
    if(!LocalAudioPolicy.canAttachFullPlayer(PlaybackSession.isInitialized,connectedToSession,PlaybackSession.state.value.phase.name,current,selectionId,selectionJob?.isActive==true))return null
    return state.value.tracks.firstOrNull{it.id==current}
  }
  fun prepareFullPlayer(onReady:(LocalAudioTrack)->Unit){
    val request=++openPlayerRequest
    scope.launch {
      try {
        attachableFullPlayerTrack()?.let{if(request==openPlayerRequest)onReady(it);return@launch}
        selectionJob?.join()
        if(!PlaybackSession.isInitialized||!connectedToSession){
          val snapshot=state.value
          val id=snapshot.currentId?:return@launch
          startPlayback(id,snapshot.queue,timeline.value.positionMs)
          selectionJob?.join()
        }
        val uri=state.value.tracks.firstOrNull{it.id==state.value.currentId}?.uri.orEmpty()
        val session=withTimeout(LocalAudioPolicy.loadTimeoutMillis(uri)+5000){PlaybackSession.state.first{it.phase in setOf(PlaybackPhase.LOADING,PlaybackPhase.READY,PlaybackPhase.BACKGROUND,PlaybackPhase.ERROR)}}
        if(request!=openPlayerRequest||session.phase==PlaybackPhase.ERROR)return@launch
        val current=PlaybackSession.queue.value.currentItem?.stableId
        state.value.tracks.firstOrNull{it.id==current}?.let(onReady)
      }catch(e:CancellationException){if(e is TimeoutCancellationException)fail("播放器尚未准备好，请稍后重试") else throw e}
      catch(_:Exception){fail("无法打开完整播放器，请重新选择歌曲后重试")}
    }
  }
  fun onFrontendStopped(changingConfiguration:Boolean){
    if(!changingConfiguration&&!audioPreferences.audioBackgroundPlayback.get()&&!MediaPlaybackService.activityForeground)PlaybackSession.setPropertyBoolean("pause",true)
    save()
  }
}

