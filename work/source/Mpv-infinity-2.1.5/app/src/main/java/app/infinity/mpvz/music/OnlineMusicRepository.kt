/* SPDX-License-Identifier: AGPL-3.0-or-later */
package app.infinity.mpvz.music

import android.content.Context
import android.net.Uri
import androidx.security.crypto.EncryptedSharedPreferences
import androidx.security.crypto.MasterKey
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.*
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.*
import java.io.File
import java.util.UUID
import java.security.MessageDigest

class OnlineMusicRepository(val context: Context) {
  val json=Json { ignoreUnknownKeys=true; encodeDefaults=true }
  private val prefs=EncryptedSharedPreferences.create(context,"online_music_v6",MasterKey.Builder(context).setKeyScheme(MasterKey.KeyScheme.AES256_GCM).build(),EncryptedSharedPreferences.PrefKeyEncryptionScheme.AES256_SIV,EncryptedSharedPreferences.PrefValueEncryptionScheme.AES256_GCM)
  private val dir=File(context.filesDir,"music_sources").apply { mkdirs() }
  private val sourceTasks=MusicSourceTasks()
  private val sourceStorage=MusicSourceStorage(dir)
  private val sourceVersions=MusicSourceVersions(dir,sourceStorage)
  private val sourceImports by lazy { createSourceImports() }
  val sourceStorageState:StateFlow<MusicSourceStorageState> = sourceStorage.state
  val sourceCandidateStorageState:StateFlow<MusicSourceCandidateStorageState> get()=sourceImports.storageState
  @Volatile private var sourceRecoveryComplete=false
  val sourceTaskStates:StateFlow<List<MusicSourceTaskState>> = sourceTasks.states
  internal val resolutionHealth = MusicResolutionHealth()
  internal val runtime=LxRuntime(context, resolutionHealth) { id -> sources.value.firstOrNull {
    it.id==id && sourceRecoveryComplete && !sourceStorage.state.value.requiresRestart && !sourceTasks.blocked(id)
  } }
  // Share the visitor lifecycle, rate-limit cooldown and metadata caches across the two paths.
  val bilibili = BilibiliMusicApi()
  internal val nativeVideo = NativeVideoPlayback(bilibili)
  @Volatile internal var favoriteGroups = MusicFavoriteGroups.EMPTY
  internal val routeMemory = MusicPlaybackMemory(
    { key -> prefs.getString(key, null) },
    { key, value -> prefs.edit().putString(key, value).apply() },
  )

  internal fun onStableMusic(ticket: MusicPlaybackRequests.Ticket) {
    val source = ticket.source ?: return
    ticket.stableSource.value = source
    if (ticket.run.audition != null) return
    val evidence = source.memory ?: return
    catalogScope.launch {
      try {
        playbackRequests.ifCurrent(ticket) {
          if (ticket.source !== source || ticket.failure != null || !ticket.connected) return@ifCurrent
          resolutionState.ifCurrent(source.revision) {
            if (evidence.part != null) {
              val saved = routeMemory.get(evidence.key).withPeers(evidence.peers.map(routeMemory::get))
              if (saved.bound != evidence.part && saved.preferred != evidence.part && evidence.part !in saved.denied)
                MusicFeedback.pending.value = MusicQuestion(ticket.id, evidence)
            } else if (evidence.route.platform != "bili") {
              // 只持久化本条目，已验证关联在读取时动态共享，解除关联后不留副本。
              routeMemory.change(evidence.key) { it.stable(evidence.route) }
            }
          }
        }
      } catch (_: Exception) {
        source.trace.record(MusicPlaybackStage.CACHE, MusicPlaybackOutcome.ERROR, detail = "source-memory")
      }
    }
  }

  internal fun updateChoice(ticket: MusicPlaybackRequests.Ticket, key: String, source: MusicPlayingSource,
    update: (SongRoutes) -> SongRoutes): Boolean {
    var changed = false
    playbackRequests.ifCurrent(ticket) {
      if (ticket.source !== source || source.memory?.let { it.key != key } == true) return@ifCurrent
      resolutionState.ifCurrent(source.revision) choice@{
        val part = source.memory?.part
        val before = routeMemory.get(key)
        val after = update(before)
        if (after.bound != null && after.bound != before.bound &&
            (ticket.failure != null || ticket.stableSource.value !== source || after.bound != part)) return@choice
        routeMemory.change(key) { after }
        if (part != null && part in after.denied && part !in before.denied) {
          source.resolved?.let { resolver.reject(it, quarantine = false) }
          source.trace.record(MusicPlaybackStage.MATCH, MusicPlaybackOutcome.REJECTED, detail = "user-feedback")
        } else if (part != null && (after.bound == part || after.preferred == part)) {
          source.trace.record(MusicPlaybackStage.MATCH, MusicPlaybackOutcome.OK, detail = "user-feedback")
        }
        MusicFeedback.clear(ticket.id)
        changed = true
      }
    }
    return changed
  }

  internal fun answerMusic(ticket: MusicPlaybackRequests.Ticket, question: MusicQuestion, correct: Boolean): Boolean {
    var accepted = false
    playbackRequests.ifCurrent(ticket) {
      val source = ticket.source ?: return@ifCurrent
      val part = question.evidence.part ?: return@ifCurrent
      if (ticket.id != question.ticket || source.memory !== question.evidence || ticket.failure != null) return@ifCurrent
      resolutionState.ifCurrent(source.revision) decision@{
        if (MusicFeedback.pending.value !== question) return@decision
        routeMemory.change(question.evidence.key) { it.feedback(part, correct) }
        if (!correct) source.resolved?.let { resolver.reject(it, quarantine = false) }
        source.trace.record(MusicPlaybackStage.MATCH,
          if (correct) MusicPlaybackOutcome.OK else MusicPlaybackOutcome.REJECTED, detail = "user-feedback")
        accepted = true
      }
    }
    return accepted
  }
  private val kgDevice by lazy {prefs.getString("kg.device_mid",null)?:KugouAccountApi.md5(UUID.randomUUID().toString()).also{check(prefs.edit().putString("kg.device_mid",it).commit())}}
  val kugou=KugouAccountApi({cookie("kg")},{kgDevice})
  val platformApi=PlatformMusicApi(this)
  val platformLists by lazy { PlatformPlaylistCache(File(context.noBackupFilesDir, "music_platform_lists_v13"), json) }
  val platformAccountRevision = MutableStateFlow(prefs.getLong("music_account_revision", 0L))
  suspend fun platformCacheOwner(platform: String, requiresAccount: Boolean): String {
    val saved = cookie(platform).isNotBlank()
    if (!saved) {
      require(!requiresAccount) { "请先登录当前音乐平台" }
      return "public"
    }
    if (requiresAccount) require(accountLabel(platform).isNotBlank()) { "请先登录当前音乐平台" }
    var account = accounts.value[platform]
    if (account?.verified != true || account.uid.isBlank()) account = refreshAccount(platform)
    val uid = account?.uid.orEmpty()
    require(account?.verified == true && uid.isNotBlank()) { "请先验证当前平台账号" }
    return "uid:$uid"
  }
  val accounts=MutableStateFlow(read<Map<String,MusicAccount>>("accounts")?:emptyMap())
  private val mutableSources=MutableStateFlow((read<List<MusicSource>>("sources") ?: emptyList()).map(::musicSourceAuthorizationMigration))
  val sources:StateFlow<List<MusicSource>> = mutableSources.asStateFlow()
  private val mutableOptions=MutableStateFlow(read<MusicOptions>("options") ?: MusicOptions())
  val options:StateFlow<MusicOptions> = mutableOptions.asStateFlow()
  private val mutableConfiguration=MutableStateFlow(MusicSourceConfigurationState(prefs.getLong("source_configuration_revision",0),options.value,sources.value))
  private var audioCacheConfigRevision=prefs.getLong("audio_cache_config_revision",mutableConfiguration.value.revision)
  val sourceConfiguration:StateFlow<MusicSourceConfigurationState> = mutableConfiguration.asStateFlow()
  val audioCache=MusicAudioCache(File(context.cacheDir,"music_audio")){options.value.audioCacheMb.coerceIn(0,1024)*1024L*1024}
  val songs=MutableStateFlow((read<List<OnlineSong>>("songs_v2") ?: read<List<OnlineSong>>("songs").orEmpty())
    .filter(MusicTrackScope::playable).map(KugouSongMetadata::restore))
  val playbackQualities=MutableStateFlow<Map<String,String>>(emptyMap())
  val status=MutableStateFlow("")
  val history=MutableStateFlow(read<List<String>>("searches") ?: emptyList())
  val accountLabels=MutableStateFlow(listOf("wy","tx","kg").associateWith{prefs.getString("account.$it","").orEmpty()})
  private val lock=Mutex()
  private val resolutionState = MusicResolutionState()
  internal val playbackRequests = MusicPlaybackRequests()
  internal val diagnostics = MusicDiagnosticStore(File(context.noBackupFilesDir, "music_diagnostics"))
  private val catalog = MusicCatalogSearch({ platformAccountRevision.value }, resolutionHealth, ::fetchPage)
  internal val resolver = MusicPlaybackResolver(this, resolutionState, catalog, resolutionHealth)
  private val catalogScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
  private val originalMetadata by lazy { OriginalMetadata(json, ::normalize) }
  private val originalCache by lazy { OriginalLookupCache(catalogScope) }

  /** This route never calls search(), opens media, refreshes an account or writes search history. */
  internal suspend fun resolveOriginal(query:String, platform:String):OriginalMatch? {
    val raw = query.trim()
    // ALL already authorizes searching the displayed catalog providers. A fixed-platform
    // search still does not query the other provider if the existing opt-out is set.
    if (raw.isEmpty() || raw.length > 200 || !originalLookupAllowed(platform, options.value.crossPlatform)) return null
    val title = java.text.Normalizer.normalize(raw, java.text.Normalizer.Form.NFKC)
      .trim().lowercase(java.util.Locale.ROOT)
    val key = OriginalCacheKey(title, platform, platformAccountRevision.value,
      sourceConfiguration.value.revision, java.util.Locale.getDefault().toLanguageTag())
    val match = originalCache.get(key) { originalMetadata.resolve(raw, platform) }
    currentCoroutineContext().ensureActive()
    if (!originalLookupAllowed(platform, options.value.crossPlatform) || platformAccountRevision.value!=key.accountRevision ||
        sourceConfiguration.value.revision!=key.configRevision ||
        java.util.Locale.getDefault().toLanguageTag()!=key.locale) return null
    return match
  }

  private val catalogSaves = kotlinx.coroutines.channels.Channel<Unit>(kotlinx.coroutines.channels.Channel.CONFLATED)
  @Volatile private var persistedSongs = songs.value
  init {
    catalogScope.launch {
      try { ensureSourceRecovery();lock.withLock { save("sources",sources.value) };retrySourceCleanup() }
      catch (e:CancellationException){throw e}
      catch (_:Exception) { status.value="音源恢复或清理待重试；未授权音源仍保持停用" }
    }
    catalogScope.launch {
      while(isActive){
        delay(MusicSourceStoragePolicy.MAINTENANCE_INTERVAL)
        try{retrySourceCleanup()}catch(e:CancellationException){throw e}catch(_:Exception){status.value="音源临时文件清理待重试"}
      }
    }
    catalogScope.launch {
      for (request in catalogSaves) {
        delay(300)
        while (catalogSaves.tryReceive().isSuccess) { /* coalesce rapid queue changes */ }
        try { lock.withLock { persistSongCatalog() } }
        catch (e: CancellationException) { throw e }
        catch (_: Exception) { status.value = "歌曲信息暂未保存，当前播放仍可使用" }
      }
    }
  }
  private fun persistSongCatalog() {
    val current = songs.value
    if (current != persistedSongs) { save("songs_v2", current); persistedSongs = current }
  }
  /** Register metadata before handing URIs to the player; disk encryption is not on the tap path. */
  fun stagePlaybackSongs(items: List<OnlineSong>) {
    songs.update { existing ->
      val byKey = existing.associateByTo(LinkedHashMap()) { it.key }
      items.filter(MusicTrackScope::playable).forEach { byKey[it.key] = AccountSongMetadata.merge(byKey[it.key], KugouSongMetadata.restore(it)) }
      val merged = byKey.values.toList()
      if (merged == existing) existing else merged
    }
    if (songs.value != persistedSongs) catalogSaves.trySend(Unit)
  }

  private inline fun <reified T> read(key:String):T?=runCatching { json.decodeFromString<T>(prefs.getString(key,"").orEmpty()) }.getOrNull()
  private inline fun <reified T> save(key:String,value:T){check(prefs.edit().putString(key,json.encodeToString(value)).commit()){"无法保存音乐配置"}}
  private fun sourceFile(id:String):File = sourceVersions.file(sources.value.firstOrNull{it.id==id} ?: error("音源已移除"))
  private suspend fun ensureSourceRecovery()=withContext(Dispatchers.IO){lock.withLock{
    if(!sourceRecoveryComplete){
      val recovered=sources.value.map{sourceVersions.recover(it)}
      if(recovered!=sources.value)persistSourceConfiguration(mutableConfiguration.value.copy(sources=recovered,revision=mutableConfiguration.value.revision+1))
      sourceStorage.collect(sources.value)
      sourceRecoveryComplete=true
    }
  }}
  private fun resetResolutionHints() = resolver.reset()
  private fun persistSourceConfiguration(state:MusicSourceConfigurationState) {
    val cacheRevision=state.audioCacheRevisionAfter(mutableConfiguration.value,audioCacheConfigRevision)
    sourceStorage.commit{
      check(prefs.edit().putString("sources",json.encodeToString(state.sources)).putString("options",json.encodeToString(state.options))
        .putLong("source_configuration_revision",state.revision).putLong("audio_cache_config_revision",cacheRevision).commit()) { "无法保存音源与音乐设置" }
    }
    resolutionState.change { audioCacheConfigRevision=cacheRevision;mutableSources.value=state.sources;mutableOptions.value=state.options;mutableConfiguration.value=state;resetResolutionHints() }
  }
  private val sourceConfigurationStore by lazy { MusicSourceConfiguration(lock,{mutableConfiguration.value},::persistSourceConfiguration) }
  suspend fun setOptions(value:MusicOptions,expectedRevision:Long?=null):MusicSourceConfigurationState =
    run{ensureSourceRecovery();sourceConfigurationStore.replace(value,expectedRevision)}.also { withContext(Dispatchers.IO){audioCache.trim()} }
  suspend fun patchOptions(value:MusicOptionsPatch):MusicSourceConfigurationState =
    run{ensureSourceRecovery();sourceConfigurationStore.patch(value)}.also { withContext(Dispatchers.IO){audioCache.trim()} }
  fun cancelSourceTask(id:String):Boolean=sourceTasks.cancel(id)
  suspend fun rememberSong(song:OnlineSong) = rememberSongs(listOf(song))
  suspend fun rememberSongs(items:List<OnlineSong>) = withContext(Dispatchers.IO) {
    stagePlaybackSongs(items)
    lock.withLock { persistSongCatalog() }
  }
  fun find(identity:String)=songs.value.firstOrNull {it.identity==identity}
  private fun createSourceImports():MusicSourceImportService {
    val remote = MusicSourceRemoteFetcher()
    return MusicSourceImportService(File(context.cacheDir,"music_source_candidates_a"),
      openUri = { openMusicSourceDocument(context.contentResolver,Uri.parse(it)) },
      fetch = remote::fetch,
      installed = { sources.value.toList() },
      readInstalled = { source -> withContext(Dispatchers.IO) {
        lock.withLock {
          require(sources.value.any { it.id==source.id && it.digest==source.digest }) { "音源已变化，请重新检查" }
          sourceFile(source.id).inputStream().use { readMusicSourceBytes(it) }
        }
      } },isCurrentTarget={candidate->candidate.updateTargetId?.let{id->
        sources.value.any{it.id==id && it.digest==candidate.targetDigest && it.versionRevision==candidate.targetVersionRevision} &&
          (candidate.targetGeneration==null || candidate.targetGeneration==sourceTasks.generation(id))
      } ?: true})
  }
  suspend fun prepareImportUri(uri:Uri):MusicSourceCandidate=sourceTasks.run(MusicSourceTaskKind.IMPORT_FILE,
    onDiscard={candidate:MusicSourceCandidate->sourceImports.cancelCandidate(candidate.id)}){ensureSourceRecovery();sourceImports.prepareImportUri(uri.toString())}
  suspend fun prepareImportUrl(url:String):MusicSourceCandidate=sourceTasks.run(MusicSourceTaskKind.IMPORT_URL,
    onDiscard={candidate:MusicSourceCandidate->sourceImports.cancelCandidate(candidate.id)}){ensureSourceRecovery();sourceImports.prepareImportUrl(url)}
  private val sourcePreviews by lazy { MusicSourcePreviews(lock,{sources.value},sourceImports,sourceTasks) }
  suspend fun previewCandidate(id:String):MusicSourceCandidate {ensureSourceRecovery();return sourcePreviews.preview(id)}
  suspend fun cancelCandidate(id:String) { requireMusicSourceId(id);sourceImports.cancelCandidate(id) }
  fun discardCandidate(id:String) { catalogScope.launch { try{cancelCandidate(id)}catch(e:CancellationException){throw e}catch(_:Exception){status.value="候选临时文件未能清理，请稍后重试"} } }
  suspend fun importUri(uri:Uri):MusicSourceCandidate=prepareImportUri(uri)
  suspend fun importUrl(url:String):MusicSourceCandidate=prepareImportUrl(url)
  suspend fun update(source:MusicSource):MusicSourceCandidate {ensureSourceRecovery();return sourcePreviews.prepare(source,MusicSourceTaskKind.UPDATE_PREVIEW)}
  suspend fun prepareUpdateUri(source:MusicSource,uri:Uri):MusicSourceCandidate {ensureSourceRecovery();return sourcePreviews.prepare(source,MusicSourceTaskKind.UPDATE_PREVIEW,uri=uri.toString())}
  suspend fun prepareUpdateUrl(source:MusicSource,url:String):MusicSourceCandidate {ensureSourceRecovery();return sourcePreviews.prepare(source,MusicSourceTaskKind.UPDATE_PREVIEW,url=url)}
  private val sourceUpdates by lazy { MusicSourceUpdates(lock,{sources.value},sourceImports,sourcePreviews,sourceVersions,sourceTasks,
    runtime::initializeUpdate,{list->sourceConfigurationStore.commitSourcesLocked(list);Unit}) }
  suspend fun previewUpdate(candidateId:String):MusicSourceUpdatePreview {ensureSourceRecovery();return sourceUpdates.preview(candidateId)}
  suspend fun activateUpdate(confirmation:MusicSourceUpdateConfirmation):MusicSource {
    ensureSourceRecovery()
    val result=sourceUpdates.activate(confirmation)
    try{sourceImports.cancelCandidate(confirmation.candidateId)}catch(_:Exception){status.value="更新已完成，候选文件待清理"}
    return result
  }
  suspend fun rollbackSource(id:String,expectedDigest:String,expectedRevision:Long,expectedPreviousDigest:String):MusicSource {
    ensureSourceRecovery();return sourceUpdates.rollback(id,expectedDigest,expectedRevision,expectedPreviousDigest)
  }
  /** Only a URL explicitly confirmed by the user is stored here; script declarations never populate it. */
  suspend fun setSourceUpdateUrl(source:MusicSource,url:String):MusicSource=withContext(Dispatchers.IO){
    ensureSourceRecovery();val normalized=if(url.isBlank())"" else validateMusicSourceUrl(url)
    lock.withLock{
      require(sources.value.firstOrNull{it.id==source.id}==source){"音源已变化，请重新确认更新地址"}
      val result=source.copy(confirmedUpdateUrl=normalized,versionRevision=source.versionRevision+1)
      if(source.confirmedUpdateUrl!=normalized)sourceConfigurationStore.commitSourcesLocked(sources.value.map{if(it.id==source.id)result else it})
      if(source.confirmedUpdateUrl==normalized)source else result
    }
  }
  private val sourceManager by lazy {
    MusicSourceManager(dir,lock,{sources.value}, { list -> sourceConfigurationStore.commitSourcesLocked(list);Unit },runtime::initializeSource,
      sourceTasks,{id,unlock->sourceConfigurationStore.requireUnlockLocked(id,unlock)},
      {list,unlockId->sourceConfigurationStore.commitSourcesLocked(list,unlockId);Unit},
      {resolutionState.change{resetResolutionHints()}},sourceStorage)
  }
  suspend fun confirmInstall(candidateId:String,expectedDigest:String):MusicSource = sourceTasks.run(MusicSourceTaskKind.INSTALL,digest=expectedDigest) { token ->
    ensureSourceRecovery()
    val (candidate,bytes)=sourceImports.installationInput(candidateId,expectedDigest)
    val installed=sourceManager.confirmInstall(candidate,bytes,token)
    try{sourceImports.cancelCandidate(candidateId)}catch(_:Exception){status.value="安装已完成，候选临时文件将在后续清理"}
    installed
  }
  suspend fun authorizeCandidate(candidateId:String,expectedDigest:String,permissions:MusicSourcePermissions):MusicSource {
    ensureSourceRecovery()
    val (candidate,_)=sourceImports.installationInput(candidateId,expectedDigest)
    require(candidate.kind=="已安装文件静态检查"){"请先安装音源，再确认授权"};sourcePreviews.verify(candidate)
    val source=sourceManager.authorize(requireNotNull(candidate.updateTargetId),expectedDigest,permissions,candidate.targetGeneration)
    sourceImports.invalidateTarget(source.id,sourceTasks.generation(source.id));return source
  }
  private suspend fun cleanupStoppedCandidates(id:String):Boolean {
    return try{
      sourceImports.invalidateTarget(id,sourceTasks.generation(id))
      val state=sourceImports.cleanupExpired();state.pendingFiles>0||state.blockedEntries>0
    }catch(e:CancellationException){throw e}catch(_:Exception){status.value="音源操作已完成，旧候选临时文件待清理";true}
  }
  /** Safe to retry: active/current and explicitly retained previous bytes are always protected. */
  suspend fun retrySourceCleanup():MusicSourceCleanupResult=withContext(Dispatchers.IO){
    ensureSourceRecovery()
    val installed=lock.withLock{sourceStorage.collect(sources.value)}
    val candidates=try{sourceImports.cleanupExpired()}catch(e:CancellationException){throw e}catch(_:Exception){
      sourceImports.storageState.value.copy(blockedEntries=sourceImports.storageState.value.blockedEntries+1)
    }
    MusicSourceCleanupResult(installed,candidates).also{if(it.cleanupPending)status.value="音源登记状态已保留，部分文件待清理；可重试"}
  }
  suspend fun revokeSourceAuthorization(id:String,unlockLockedSource:Boolean=false):MusicSourceMutationResult =
    run{ensureSourceRecovery();sourceManager.disable(id,true,unlockLockedSource)}.let{it.copy(cleanupPending=cleanupStoppedCandidates(id)||it.cleanupPending)}
  suspend fun changeSource(id:String,enabled:Boolean?=null,move:Int=0,unlockLockedSource:Boolean=false):MusicSourceMutationResult {
    ensureSourceRecovery();requireMusicSourceId(id);require(enabled==null || move==0){"启停与排序必须分别操作"}
    require(!unlockLockedSource || enabled==false){"解除固定仅适用于明确确认的停用操作"}
    require(move in -1..1){"仅支持逐项移动排序"}
    if(enabled==true){val before=sources.value.firstOrNull{it.id==id};val result=sourceManager.enable(id);return MusicSourceMutationResult(before!=result)}
    if(enabled==false)return sourceManager.disable(id,false,unlockLockedSource).let{it.copy(cleanupPending=cleanupStoppedCandidates(id)||it.cleanupPending)}
    return withContext(Dispatchers.IO){lock.withLock{
      val list=sources.value.toMutableList();val i=list.indexOfFirst{it.id==id};require(i>=0){"音源已移除"}
      val target=(i+move).coerceIn(list.indices);if(target==i)return@withLock MusicSourceMutationResult(false)
      val item=list.removeAt(i);list.add(target,item);sourceConfigurationStore.commitSourcesLocked(list);MusicSourceMutationResult(true)
    }}
  }
  suspend fun deleteSource(id:String,unlockLockedSource:Boolean=false):MusicSourceMutationResult =
    run{ensureSourceRecovery();sourceManager.remove(id,unlockLockedSource)}.let{it.copy(cleanupPending=cleanupStoppedCandidates(id)||it.cleanupPending)}
  /** Extension audio connections use the same granted destination boundary as script requests. */
  internal fun sourcePlaybackClient(resolved:ResolvedMusic,base:okhttp3.OkHttpClient):okhttp3.OkHttpClient {
    if (musicSourceUsesBuiltinTransport(resolved.source)) return base.builtinMediaClient(resolved.source)
    require(sourceRecoveryComplete){"音源版本恢复尚未完成，请稍后重试"}
    sourceStorage.requireWritable()
    val source=sources.value.firstOrNull{it.id==resolved.source} ?: error("音源已移除")
    require(source.enabled && !sourceTasks.blocked(source.id) && source.digest==resolved.sourceDigest){"音源配置已变化"}
    val policy=MusicSourceNetworkPolicy(source.requireAuthorization().permissions)
    policy.validate(resolved.url)
    return policy.client(base)
  }
  /** Static inspection only. Initialization requires a separate authorization and explicit enable. */
  suspend fun checkSource(source:MusicSource):MusicSourceCandidate {ensureSourceRecovery();return sourcePreviews.prepare(source,MusicSourceTaskKind.CHECK)}
  internal suspend fun tracedSearch(
    query: String, platform: String, kind: String, block: suspend (MusicPlaybackTrace) -> MusicPage,
  ): MusicPage {
    val trace = MusicPlaybackTrace(diagnostics)
    trace.identify(OnlineSong(platform, "search", query))
    trace.record(MusicPlaybackStage.SEARCH, MusicPlaybackOutcome.START, detail = kind)
    return try {
      val result = block(trace)
      if (result.incompleteWithoutResults) {
        trace.error(MusicPlaybackStage.SEARCH, MusicResolutionException(
          MusicFailureKind.SEARCH_FAILED, "部分平台未返回结果，不能确认无匹配"))
        trace.publish(MusicResult.FAILED)
      } else {
        trace.record(MusicPlaybackStage.SEARCH, if (result.songs.isEmpty()) MusicPlaybackOutcome.EMPTY else MusicPlaybackOutcome.OK,
          count = result.songs.size)
        trace.publish(MusicResult.SEARCHED)
      }
      result
    } catch (e: Exception) {
      trace.error(MusicPlaybackStage.SEARCH, e, default = MusicFailureKind.SEARCH_FAILED)
      trace.publish(if (e is CancellationException && e !is TimeoutCancellationException) MusicResult.CANCELLED else MusicResult.FAILED)
      throw e
    }
  }

  suspend fun search(
    query: String, platform: String, page: Int = 1, playback: Boolean = false,
    trace: MusicPlaybackTrace? = null, forResolution: Boolean = false,
  ): MusicPage = searchPage(query, platform, page, playback, trace, forResolution, null)

  /** Catalog caching and diagnostics stay in one route; only the normal song first page can stream. */
  internal suspend fun searchPage(
    query: String, platform: String, page: Int, playback: Boolean, trace: MusicPlaybackTrace?,
    forResolution: Boolean = false, onPartial: ((List<OnlineSong>) -> Unit)?,
  ): MusicPage = withContext(Dispatchers.Default) {
    val account = platformAccountRevision.value
    fun ensureOwner() {
      if (platformAccountRevision.value != account) throw CancellationException("搜索账号已切换")
    }
    val requested = if (forResolution) platform else visibleMusicSearchPlatform(platform)
    val q = query.trim().take(200)
    val partial = if (page == 1 && !playback && !forResolution) onPartial else null
    suspend fun fetch(request: MusicPlaybackTrace?) = catalog.search(
      q, requested, page, playback, request, forResolution = forResolution,
      onPartial = partial?.let { publish -> { rows -> ensureOwner(); publish(rows) } },
    ).also { ensureOwner() }
    if (playback || trace != null || forResolution) return@withContext fetch(trace)
    tracedSearch(q, requested, "songs") { request ->
      val result = fetch(request)
      if (page == 1) withContext(Dispatchers.IO) {
        try {
          lock.withLock {
            ensureOwner()
            val h = (listOf(q) + history.value.filterNot { it == q }).take(20)
            if (h != history.value) { save("searches", h); history.value = h }
          }
        } catch (e: CancellationException) { throw e }
          catch (_: Exception) { /* History is optional, including during a write failure. */ }
      }
      ensureOwner()
      status.value = result.searchWarning.orEmpty()
      result
    }
  }

  private suspend fun fetchPage(
    platform: String, query: String, page: Int, playback: Boolean, trace: MusicPlaybackTrace?,
  ): MusicPage {
    if (platform == "bili") return bilibili.search(query, page, trace)
    val raw = runtime.run("", "__lxSearch(${JsonPrimitive(platform)},${JsonPrimitive(query)},$page)",
      if (playback) 5 else options.value.timeoutSeconds, true, cookie(platform), platform, playback, trace).jsonObject
    val rows = raw["list"] as? JsonArray
      ?: throw MusicResolutionException(MusicFailureKind.PARSE, "平台未返回歌曲列表")
    val list = rows.mapNotNull { normalize(platform, it as? JsonObject ?: return@mapNotNull null) }
    if (rows.isNotEmpty() && list.isEmpty()) throw MusicResolutionException(MusicFailureKind.PARSE, "歌曲元数据无效")
    return MusicPage(list, raw["allPage"]?.jsonPrimitive?.intOrNull?.let { page < it } ?: (list.size >= 30))
  }

  fun normalize(platform:String,raw:JsonObject):OnlineSong?{
    if(platform=="kg") return KugouSongMetadata.normalize(raw,false)
    if(platform=="tx" || platform=="wy") return AccountSongMetadata.normalize(platform,raw,false)
    fun s(vararg keys:String)=keys.firstNotNullOfOrNull{(raw[it] as? JsonPrimitive)?.contentOrNull?.takeIf{v->v.isNotBlank()&&v!="null"}}.orEmpty()
    val id=s("songmid","songId","id","hash","rid","copyrightId");if(id.isBlank())return null
    val secs=musicDurationSeconds(s("interval","duration"))
    val cover=s("img","cover","picUrl","pic_url","artwork","albumPic","pic")
      .let { if(it.startsWith("//")) "https:$it" else it }
    return OnlineSong(platform,id,s("name","title"),s("singer","artist"),s("albumName","album"),cover,secs,raw)
  }
  /** Opaque persistent cache epoch; never shares credentials. */
  private fun audioCacheEpoch():String? =
    prefs.getString("audio_cache_scope_v2",null)?.takeIf{it.isNotBlank()}
      ?: UUID.randomUUID().toString().takeIf{prefs.edit().putString("audio_cache_scope_v2",it).commit()}
  internal fun resolutionSnapshot() = resolutionState.snapshot({ options.value }, { sources.value }, { platformAccountRevision.value }) {
    audioCacheEpoch()?.let { MusicAudioCacheScope(it, audioCacheConfigRevision, options.value.quality, options.value.lockedSource.isNotBlank()) }
  }
  internal fun ifPlaybackContextCurrent(snapshot: MusicResolutionSnapshot, ticket: MusicPlaybackRequests.Ticket?, publish: () -> Unit): Boolean {
    return playbackRequests.publishCurrent(ticket, resolutionState, snapshot.revision, publish)
  }
  internal suspend fun <T> usingResolution(snapshot: MusicResolutionSnapshot, block: suspend () -> T): T = resolutionState.using(snapshot, block)
  internal fun ensureResolutionCurrent(snapshot: MusicResolutionSnapshot) = resolutionState.ensureCurrent(snapshot)
  internal fun searchTrace(song: OnlineSong) = catalog.searchTrace(song)
  internal suspend fun readySnapshot(): MusicResolutionSnapshot {
    ensureSourceRecovery()
    return resolutionSnapshot()
  }

  suspend fun resolve(
    song: OnlineSong, force: Boolean = false, exclude: Set<String> = emptySet(),
    playback: Boolean = false, trace: MusicPlaybackTrace? = null,
  ): ResolvedMusic {
    val snapshot = readySnapshot()
    return usingResolution(snapshot) {
      val budget = if (playback) musicStartupBudgetMillis(snapshot.options)
        else ((snapshot.options.timeoutSeconds * snapshot.options.attempts + 10).coerceAtMost(90)) * 1000L
      try {
        withTimeout(budget) {
          resolver.select(song, snapshot, playback, trace, force = force, exclude = exclude, remember = !playback) { _, _ -> Unit }.resolved
        }
      } catch (e: TimeoutCancellationException) {
        currentCoroutineContext().ensureActive()
        throw MusicResolutionException(MusicFailureKind.TIMEOUT, "获取音源超时", cause = e)
      }
    }
  }

  internal suspend fun resolutionCode(source:MusicSource,snapshot:MusicResolutionSnapshot):String = withContext(Dispatchers.IO) {
    lock.withLock {
      sourceStorage.requireWritable()
      ensureResolutionCurrent(snapshot)
      require(!sourceTasks.blocked(source.id) && sources.value.any { it.id==source.id && it.enabled && it.digest==source.digest }) { "音源配置已变化" }
      sourceFile(source.id).inputStream().use { strictMusicSourceText(readMusicSourceBytes(it)) }.also { code ->
        source.requireAuthorization(code)
        val digest=MessageDigest.getInstance("SHA-256").digest(code.toByteArray()).joinToString(""){"%02x".format(it)}
        require(source.digest.isBlank() || digest==source.digest) { "音源文件与已登记版本不一致，请重新导入" }
      }
    }
  }
  internal fun selectedQuality(identity: String, value: ResolvedMusic) {
    resolutionState.ifCurrent(value.contextRevision) {
      val label = resolvedMusicQualityLabel(value.source, value.quality)
      playbackQualities.update { old ->
        val keep = if (old.size >= 256) old.entries.drop(1).associate { it.toPair() } else old
        keep + (identity to label)
      }
    }
  }

  private fun cachedPlayback(song: OnlineSong): ResolvedMusic? {
    val snapshot = resolutionSnapshot()
    val groups = if (snapshot.options.autoSwitch && snapshot.options.crossPlatform)
      favoriteGroups else MusicFavoriteGroups.EMPTY
    return resolutionState.cached(song, snapshot, context = groups.context(song, snapshot.accountRevision))
  }
  fun resolvedSong(song:OnlineSong):OnlineSong=try{cachedPlayback(song)?.song?:song}catch(_:CancellationException){song}
  suspend fun lyrics(song:OnlineSong):String? = loadCatalogLrc(song, {
    cachedPlayback(song)
  }) { candidate ->
    val info = buildJsonObject { put("songmid", candidate.id) }
    (runtime.run("","__lxLyric(${JsonPrimitive(candidate.platform)},$info)",
      options.value.timeoutSeconds,true).jsonObject["lyric"] as? JsonPrimitive)?.contentOrNull
  }
  fun cookie(platform:String):String=prefs.getString("cookie.$platform","").orEmpty()
  fun accountLabel(platform:String):String=prefs.getString("account.$platform","").orEmpty()
  suspend fun saveAccount(platform:String,cookie:String):String {
    verifyWebLogin(platform,cookie)
    return accountLabel(platform)
  }

  suspend fun verifyWebLogin(platform:String,candidate:String) = verifyLogin(platform,"WEB_LOGIN") { candidate }

  private suspend fun verifyLogin(platform:String,origin:String,submit:suspend () -> String) = withContext(Dispatchers.IO){
    val revision = platformAccountRevision.value
    val progress = LoginProgress(platform,origin,diagnostics)
    try {
      if (origin == "SMS_LOGIN") progress.mark("SUBMIT")
      val candidate = submit()
      progress.mark("SESSION")
      val session = webLoginSession(platform,candidate)
      if(platform=="tx") QqPlaybackLogin.parse(session)
      progress.mark("PROFILE")
      val account = when(platform){
        "kg" -> KugouAccountApi({session},{kgDevice}).profile()
        "wy","tx" -> PlatformMusicApi(this@OnlineMusicRepository){session}.profile(platform)
        else -> error("未知平台")
      }
      require(account.verified && account.uid.isNotBlank() && account.uid!="0")
      progress.mark("SAVE")
      persistLogin(platform,session,"已验证 · ${account.nickname.ifBlank{account.uid}}",account,revision)
      progress.finish()
    } catch(e:CancellationException){throw e}
    catch(e:Exception){
      progress.finish(e)
      if(e is WebLoginFailure || progress.stage=="SUBMIT") throw e
      if(platform=="kg" && progress.stage=="PROFILE" && e is IllegalArgumentException)
        throw WebLoginFailure("酷狗登录信息不完整，请改用手机号登录")
      val code=(e as? MusicResolutionException)?.businessCode?.takeIf{it.matches(Regex("-?[0-9]{1,12}"))}
      throw WebLoginFailure(when(progress.stage){
        "SESSION" -> "未取得完整登录信息，请在网页完成授权后重试"
        "SAVE" -> "账号已核验，但保存失败，请检查设备存储空间"
        else -> "账号核验失败"+code?.let{"（平台代码 $it）"}.orEmpty()+"，请检查网络或重新登录"
      })
    }
  }
  private suspend fun persistLogin(platform:String,cookie:String,label:String,account:MusicAccount,revision:Long){
    lock.withLock {
      if(revision!=platformAccountRevision.value)throw WebLoginFailure("账号状态已变化，请重新登录")
      platformLists.invalidatePlatform(platform)
      val updated=accounts.value+(platform to account)
      resolutionState.change {
        check(prefs.edit()
          .putString("accounts",json.encodeToString(updated))
          .putString("audio_cache_scope_v2",UUID.randomUUID().toString())
          .putLong("music_account_revision",platformAccountRevision.value+1)
          .putString("cookie.$platform",cookie).putString("account.$platform",label).commit())
        accountLabels.value=accountLabels.value+(platform to label)
        accounts.value=updated
        platformAccountRevision.update { it + 1 };resetResolutionHints()
      }
    }
  }
  suspend fun refreshAccount(platform:String):MusicAccount=withContext(Dispatchers.IO){
    val startedCookie = cookie(platform)
    val account=platformApi.profile(platform)
    lock.withLock {
      if (cookie(platform) != startedCookie) throw CancellationException("账号已切换")
      val previous = accounts.value[platform]
      val identityChanged = previous?.uid != account.uid
      val validityChanged = previous?.verified != account.verified
      if (identityChanged) platformLists.invalidatePlatform(platform)
      val updated=accounts.value+(platform to account)
      val publish={
        val changed=identityChanged || validityChanged
        val label=if(account.verified) "已验证 · ${account.nickname.ifBlank{musicPlatforms[platform].orEmpty()}}" else null
        val edit=prefs.edit().putString("accounts",json.encodeToString(updated))
        if(changed)edit.putString("audio_cache_scope_v2",UUID.randomUUID().toString())
          .putLong("music_account_revision",platformAccountRevision.value+1)
        if(label!=null)edit.putString("account.$platform",label)
        check(edit.commit())
        accounts.value=updated
        if(label!=null)accountLabels.value=accountLabels.value+(platform to label)
        if(changed){platformAccountRevision.update { it + 1 };resetResolutionHints()}
      }
      if(identityChanged || validityChanged)resolutionState.change(publish) else publish()
    }
    account
  }
  suspend fun sendKugouCode(phone:String,country:String){require(country=="86"){"酷狗短信登录目前支持中国大陆区号 86"};kugou.sendCode(phone)}
  suspend fun loginKugouPhone(phone:String,code:String,country:String):String=withContext(Dispatchers.IO){
    require(country=="86"){"酷狗短信登录目前支持中国大陆区号 86"}
    verifyLogin("kg","SMS_LOGIN"){kugou.login(phone,code)}
    "已登录酷狗"
  }
  suspend fun sendPhoneCode(phone:String,country:String)=withContext(Dispatchers.IO){
    require(phone.matches(Regex("[0-9]{6,15}"))&&country.matches(Regex("[0-9]{1,4}"))){"请输入有效的手机号和国家区号"}
    wyLoginStep("发送验证码") { runtime.run("","__wySms(${JsonPrimitive(phone)},${JsonPrimitive(country)})",20,true) }
    Unit
  }
  suspend fun loginPhone(phone:String,code:String,country:String):String=withContext(Dispatchers.IO){
    require(phone.matches(Regex("[0-9]{6,15}"))&&code.matches(Regex("[0-9]{4,8}"))&&country.matches(Regex("[0-9]{1,4}"))){"请检查手机号、区号和验证码"}
    val revision = platformAccountRevision.value
    val progress = LoginProgress("wy","SMS_LOGIN",diagnostics)
    progress.mark("SUBMIT")
    try {
      completeWyLogin(
        submit = {
          runtime.run("","__wyPhoneLogin(${JsonPrimitive(phone)},${JsonPrimitive(code)},${JsonPrimitive(country)})",25,true).jsonObject
        },
        verify = { session ->
          progress.mark("PROFILE")
          runtime.run("", "__wyVerifyPhoneSession()", 20, true, session).jsonObject
        },
        save = { session, account ->
          progress.mark("SAVE")
          persistLogin("wy",session,"已验证 · ${account.nickname.ifBlank { account.uid }}",account,revision)
        },
      )
      progress.finish()
    } catch(e:CancellationException){throw e}
    catch(e:Exception){progress.finish(e);throw e}
    "已登录网易云"
  }
  suspend fun logout(platform:String)=withContext(Dispatchers.IO){
    platformLists.invalidatePlatform(platform)
    lock.withLock {
      val updated=accounts.value-platform
      resolutionState.change {
        check(prefs.edit()
          .putString("accounts",json.encodeToString(updated))
          .putString("audio_cache_scope_v2",UUID.randomUUID().toString())
          .putLong("music_account_revision",platformAccountRevision.value+1)
          .remove("cookie.$platform").remove("account.$platform").commit())
        accountLabels.value=accountLabels.value+(platform to "")
        accounts.value=updated
        platformAccountRevision.update { it + 1 };resetResolutionHints()
      }
    }
    Unit
  }
  suspend fun accountPlaylists():JsonArray {val c=cookie("wy");require(c.isNotBlank()){"请先登录网易云账号"};return runtime.run("","(async()=>{const a=__lxAccount();return await a.getUserPlaylists(await a.getUid(__accountCookie),__accountCookie)})()",20,true,c).jsonArray}
  suspend fun accountSongs(id:String,page:Int):MusicPage{
    val c=cookie("wy");require(c.isNotBlank()){"请先登录网易云账号"}
    val raw=runtime.run("",if(id=="daily")"__lxDaily()" else "__lxPlaylist(${JsonPrimitive(id)},$page)",20,true,c).jsonObject
    val list=(raw["list"] as? JsonArray).orEmpty().mapNotNull{normalize("wy",it as? JsonObject ?: return@mapNotNull null)}
    return MusicPage(list,(raw["allPage"]?.jsonPrimitive?.intOrNull ?: page)>page)
  }
  internal fun cacheAdmission(snapshot: MusicResolutionSnapshot, ticket: MusicPlaybackRequests.Ticket): MusicCacheAdmission =
    MusicCacheAdmission(publishIfCurrent = { publish -> ifPlaybackContextCurrent(snapshot, ticket, publish) }) { commit ->
      catalogScope.launch { commit() }
    }

  internal fun evictAudio(key: String) {
    audioCache.invalidate(key) { remove -> catalogScope.launch { remove() } }
  }

  internal fun downloadedAudio(identity:String):File? {
    val scoped=app.infinity.mpvz.BuildConfig.MEDIA_SPACE_INTEGRATION
    val legacy=if(scoped)MusicDownloadOwnership.legacyTrackId(context,identity) else null
    return org.koin.core.context.GlobalContext.get().get<app.infinity.mpvz.domain.download.AppDownloadManager>().downloads.value
      .firstOrNull{download->
        val row=download.entity
        if(!row.isAudio||!download.isPlayable||(row.sourceUrl!=identity&&row.url!=identity))false
        else if(MusicDownloadOwnership.isScoped(row.source))MusicDownloadOwnership.matchesCurrentAccount(this,row.source,identity)
        else if(!scoped)true
        else MusicDownloadOwnership.trackId(row.source,legacy)?.let{id->
          MusicDownloadOwnership.matchesCurrentAccount(this,MusicDownloadOwnership.source(id),identity)
        }==true
      }?.let { download ->
        // 用户下载只做只读校验，避免截断文件反复抢占播放。旧记录无长度时沿用原检查。
        download.file?.takeIf { validMusicDownload(it, download.entity.totalBytes) }
      }
  }
  fun localAudio(identity:String):File?=localAudio(identity,resolutionSnapshot())
  internal fun localAudio(identity:String,snapshot:MusicResolutionSnapshot):File?{
    return musicLocalAudio({downloadedAudio(identity)}){
      snapshot.audioCacheScope?.let{audioCache.find(it,identity,songs.value.firstOrNull{song->song.identity==identity}?.duration ?: 0)}
    }
  }
  suspend fun clearCaches() = withContext(Dispatchers.IO) {
    resolutionState.change { resetResolutionHints(); bilibili.clear() }
    audioCache.clear()
    MusicArtworkStore.clear(context)
    platformLists.clear()
  }

  companion object {
    fun safeMessage(e: Throwable): String = when (e) {
      is TimeoutCancellationException -> "请求超时"
      is javax.net.ssl.SSLException -> "安全连接验证失败，请更新应用或稍后重试"
      else -> MusicRedaction.clean(e.message).ifBlank { "请求失败" }
    }
    fun sameRecording(a: OnlineSong, b: OnlineSong) = MusicRecordingMatch.recording(a, b).accepted
  }
}

object OnlineMusic {
  @Volatile private var instance:OnlineMusicRepository?=null
  fun get(context:Context):OnlineMusicRepository=instance ?: synchronized(this){instance ?: OnlineMusicRepository(context.applicationContext).also{instance=it}}
  internal fun cancelPlayback() { instance?.playbackRequests?.cancelPending() }

  fun cancelPendingPlayback(context: Context) { get(context).playbackRequests.cancelPending() }

  fun retryPlayback(context: Context, uri: String): String {
    require(uri.startsWith("lxmusic://"))
    return MusicGateway.get(context).url(uri, manualRetry = true)
  }
  fun gateway(context: Context, uri: String, forDownload: Boolean = false): String =
    if (uri.startsWith("lxmusic://")) MusicGateway.get(context).url(uri, forDownload = forDownload) else uri
}
