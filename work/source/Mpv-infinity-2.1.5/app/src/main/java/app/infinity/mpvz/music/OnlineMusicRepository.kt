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

/** Ordinary search can depend on the signed-in provider. A late response must never be
 * read as data from the new account. Only the monotonically increasing revision is stored.
 */
internal class AccountSearchPages<V>(private val revision:()->Long) {
  private val pages=object:LinkedHashMap<Pair<Long,String>,V>(24,.75f,true) {
    override fun removeEldestEntry(e:MutableMap.MutableEntry<Pair<Long,String>,V>?)=size>24
  }
  @Synchronized fun get(account:Long,key:String):V?=if(account==revision())pages[account to key] else null
  @Synchronized fun admit(account:Long,key:String,value:V){if(account==revision())pages[account to key]=value}
  @Synchronized fun clear()=pages.clear()
}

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
  internal val runtime=LxRuntime(context) { id -> sources.value.firstOrNull {
    it.id==id && sourceRecoveryComplete && !sourceStorage.state.value.requiresRestart && !sourceTasks.blocked(id)
  } }
  val bilibili=BilibiliMusicApi()
  private val kgDevice by lazy {prefs.getString("kg.device_mid",null)?:KugouAccountApi.md5(UUID.randomUUID().toString()).also{check(prefs.edit().putString("kg.device_mid",it).commit())}}
  val kugou=KugouAccountApi({cookie("kg")},{kgDevice})
  val platformApi=PlatformMusicApi(this)
  val platformLists by lazy { PlatformPlaylistCache(File(context.noBackupFilesDir, "music_platform_lists_v13"), json) }
  val platformAccountRevision = MutableStateFlow(0L)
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
  val sourceConfiguration:StateFlow<MusicSourceConfigurationState> = mutableConfiguration.asStateFlow()
  val audioCache=MusicAudioCache(File(context.cacheDir,"music_audio")){options.value.audioCacheMb.coerceIn(0,1024)*1024L*1024}
  val songs=MutableStateFlow(read<List<OnlineSong>>("songs") ?: emptyList())
  val playbackQualities=MutableStateFlow<Map<String,String>>(emptyMap())
  val status=MutableStateFlow("")
  val history=MutableStateFlow(read<List<String>>("searches") ?: emptyList())
  val accountLabels=MutableStateFlow(listOf("wy","tx","kg").associateWith{prefs.getString("account.$it","").orEmpty()})
  private val lock=Mutex()
  private val pageCache=AccountSearchPages<MusicPage>{platformAccountRevision.value}
  private val resolutionState = MusicResolutionState()
  internal val playbackRequests = MusicPlaybackRequests()
  private val resolutionHealth = MusicResolutionHealth()
  private val failedPlaybackLinks = MusicFailedLinks()
  private val routeBackoff = MusicRouteBackoff()
  private val failedResolutions = MusicResolutionCooldown<MusicPlaybackFailureKey>(15_000)
  private val resolutionLocks = Array(32) { Mutex() }
  private val catalogScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
  private val originalMetadata by lazy { OriginalMetadata(this) }
  private val originalCache by lazy { OriginalLookupCache(catalogScope) }

  /** This route never calls search(), opens media, refreshes an account or writes search history. */
  internal suspend fun resolveOriginal(query:String, platform:String):OriginalMatch? {
    val raw = query.trim()
    // V4 relies on evidence from both services. With cross-provider queries disabled,
    // do not issue speculative calls, even if the ordinary search spans several sources.
    if (raw.isEmpty() || raw.length > 200 || platform !in setOf("all","wy","tx") || !options.value.crossPlatform) return null
    val title = java.text.Normalizer.normalize(raw, java.text.Normalizer.Form.NFKC)
      .trim().lowercase(java.util.Locale.ROOT)
    val key = OriginalCacheKey(title, platform, platformAccountRevision.value,
      sourceConfiguration.value.revision, java.util.Locale.getDefault().toLanguageTag())
    val match = originalCache.get(key) { originalMetadata.resolve(raw, platform) }
    currentCoroutineContext().ensureActive()
    if (!options.value.crossPlatform || platformAccountRevision.value!=key.accountRevision ||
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
    if (current != persistedSongs) { save("songs", current); persistedSongs = current }
  }
  /** Register metadata before handing URIs to the player; disk encryption is not on the tap path. */
  fun stagePlaybackSongs(items: List<OnlineSong>) {
    songs.update { existing ->
      val byKey = existing.associateByTo(LinkedHashMap()) { it.key }
      items.forEach { byKey[it.key] = it }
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
  private fun resetResolutionHints() { resolutionHealth.clear();failedPlaybackLinks.clear();routeBackoff.retainSources(sources.value.associate{it.id to it.digest}+listOf("account.wy","account.tx").associateWith{platformAccountRevision.value.toString()});failedResolutions.clear() }
  private fun persistSourceConfiguration(state:MusicSourceConfigurationState) {
    sourceStorage.commit{
      check(prefs.edit().putString("sources",json.encodeToString(state.sources)).putString("options",json.encodeToString(state.options))
        .putLong("source_configuration_revision",state.revision).commit()) { "无法保存音源与音乐设置" }
    }
    resolutionState.change { mutableSources.value=state.sources;mutableOptions.value=state.options;mutableConfiguration.value=state;resetResolutionHints() }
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
    if(musicSourceUsesBuiltinTransport(resolved.source))return base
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
  suspend fun search(query:String,platform:String,page:Int=1,playback:Boolean=false,trace:MusicPlaybackTrace?=null,forResolution:Boolean=false):MusicPage =
    searchPage(query,platform,page,playback,trace,forResolution,null)

  internal suspend fun searchPage(
    query:String,platform:String,page:Int,playback:Boolean,trace:MusicPlaybackTrace?,forResolution:Boolean=false,
    onPartial:((List<OnlineSong>)->Unit)?
  ):MusicPage=withContext(Dispatchers.Default){
    val account=platformAccountRevision.value
    fun ensureSearchOwner(){if(platformAccountRevision.value!=account)throw CancellationException("搜索账号已切换")}
    val preview=onPartial.takeIf{page==1 && !playback && !forResolution}?.let { publish ->
      { rows:List<OnlineSong> -> ensureSearchOwner(); publish(rows) }
    }
    val q=query.trim().take(200);require(q.isNotEmpty()){"请输入歌曲或歌手"}
    val requested=if(forResolution)platform else visibleMusicSearchPlatform(platform)
    val cacheScope=if(forResolution)"resolve" else if(preview!=null)"progress" else "interactive"
    val cacheKey="$cacheScope/$requested/$q/$page"
    pageCache.get(account,cacheKey)?.let{ensureSearchOwner();if(preview!=null)status.value="";return@withContext it}
    val platforms=musicSearchTargets(requested,forResolution)
    require(platforms.isNotEmpty()){"不支持此搜索平台"}
    val results=collectSearchBatches(platforms,preview) worker@{p->try{
      if(p=="bili") {
        val result=bilibili.search(q,page)
        return@worker Triple(result.songs,result.hasMore,null as String?)
      }
      val raw=runtime.run("","__lxSearch(${JsonPrimitive(p)},${JsonPrimitive(q)},$page)",options.value.timeoutSeconds,true,cookie(p),p,playback=playback,trace=trace).jsonObject
      val list=(raw["list"] as? JsonArray).orEmpty().mapNotNull{normalize(p,it as? JsonObject ?: return@mapNotNull null)}
      Triple(list,raw["allPage"]?.jsonPrimitive?.intOrNull?.let{page<it} ?: (list.size>=30),null as String?)
    }catch(e:CancellationException){
      // A provider's own timeout/cancel must not erase another provider's result.
      // A cancelled search still stops promptly and never becomes a cached warning.
      currentCoroutineContext().ensureActive()
      Triple(emptyList<OnlineSong>(),false,"${musicPlatforms[p]}：请求中止")
    }catch(e:Exception){Triple(emptyList<OnlineSong>(),false,"${musicPlatforms[p]}：${safeMessage(e)}")}}
    currentCoroutineContext().ensureActive()
    ensureSearchOwner()
    val failures=results.mapNotNull{it.third};val list=results.flatMap{it.first}.distinctBy{it.key}
    if(list.isEmpty()&&failures.size==platforms.size)error(failures.joinToString("；"))
    val warning=failures.takeIf{it.isNotEmpty()}?.joinToString("；",prefix="部分平台暂不可用：")
    status.value=warning.orEmpty()
    if(page==1 && !forResolution && !playback)withContext(Dispatchers.IO){
      try {lock.withLock{ensureSearchOwner();val h=(listOf(q)+history.value.filterNot{it==q}).take(20);save("searches",h);history.value=h}}
      catch(e:CancellationException){throw e}
      catch(_:Exception){/* History is optional: search results remain usable if the write fails. */}
    }
    MusicPage(list,results.any{it.second},searchWarning=warning).also{result->
      // Do not keep a transient platform failure as the cached search answer.
      ensureSearchOwner()
      if(result.searchWarning==null)pageCache.admit(account,cacheKey,result)
    }
  }
  fun normalize(platform:String,raw:JsonObject):OnlineSong?{
    fun s(vararg keys:String)=keys.firstNotNullOfOrNull{(raw[it] as? JsonPrimitive)?.contentOrNull?.takeIf{v->v.isNotBlank()&&v!="null"}}.orEmpty()
    val id=s("songmid","songId","id","hash","rid","copyrightId");if(id.isBlank())return null
    val interval=s("interval","duration");val secs=if(':' in interval)interval.split(':').fold(0){a,v->a*60+(v.toIntOrNull()?:0)} else (interval.toDoubleOrNull()?:0.0).toInt()
    val cover=s("img","cover","picUrl","pic_url","artwork","albumPic","pic")
      .let { if(platform=="wy" && !it.startsWith("http://") && !it.startsWith("https://") && !it.startsWith("//")) "" else it }
      .ifBlank { if(platform=="wy") (raw["al"] as? JsonObject ?: raw["album"] as? JsonObject)
        ?.get("picUrl")?.let { (it as? JsonPrimitive)?.contentOrNull }.orEmpty() else "" }
      .let { if(it.startsWith("//")) "https:$it" else it }
      .let { if(platform=="wy") MusicArtworkCachePolicy.requestUrl(it) else it }
    return OnlineSong(platform,id,s("name","title"),s("singer","artist"),s("albumName","album"),cover,secs,raw)
  }
  /** Opaque persistent epoch, unrelated to credentials. Rotate before publishing account changes. */
  private fun audioCacheEpoch():String? =
    prefs.getString("audio_cache_scope_v2",null)?.takeIf{it.isNotBlank()}
      ?: UUID.randomUUID().toString().takeIf{prefs.edit().putString("audio_cache_scope_v2",it).commit()}
  private fun rotateAudioCacheEpoch() {
    check(prefs.edit().putString("audio_cache_scope_v2",UUID.randomUUID().toString()).commit()){"无法更新音乐缓存范围"}
  }
  internal fun resolutionSnapshot() = resolutionState.snapshot({ options.value }, { sources.value }, { platformAccountRevision.value }) {
    audioCacheEpoch()?.let{MusicAudioCacheScope(it,mutableConfiguration.value.revision,options.value.quality,options.value.lockedSource.isNotBlank())}
  }
  internal fun ifPlaybackContextCurrent(snapshot:MusicResolutionSnapshot,ticket:MusicPlaybackRequests.Ticket?,publish:()->Unit):Boolean {
    var accepted=false
    resolutionState.ifCurrent(snapshot.revision) {
      if(ticket==null){publish();accepted=true} else accepted=playbackRequests.ifCurrent(ticket,publish)
    }
    return accepted
  }
  internal suspend fun <T> usingResolution(snapshot: MusicResolutionSnapshot, block: suspend () -> T): T = resolutionState.using(snapshot, block)
  internal suspend fun <T> usingPlaybackAlternatives(song:OnlineSong,snapshot:MusicResolutionSnapshot,playback:Boolean,trace:MusicPlaybackTrace?=null,block:suspend()->T):T {
    if(!musicAlternativesAllowed(song,playback,snapshot.options.lockedSource)){
      if(playback&&song.kind!="mv"&&song.platform!="bili"){
        trace?.candidate(MusicCandidateRoute.BILIBILI,MusicCandidateOutcome.SKIPPED)
        trace?.candidate(MusicCandidateRoute.MV,MusicCandidateOutcome.SKIPPED)
      }
      return block()
    }
    return withMusicAlternativePreparation({bilibili.fallback(song)},{platformApi.fallbackMv(song)},trace?.candidateObserver,block=block)
  }
  internal fun ensureResolutionCurrent(snapshot: MusicResolutionSnapshot) = resolutionState.ensureCurrent(snapshot)
  suspend fun resolve(song:OnlineSong,force:Boolean=false,exclude:Set<String> = emptySet(),playback:Boolean=false,trace:MusicPlaybackTrace?=null):ResolvedMusic =
    run{ensureSourceRecovery();resolveInSnapshot(song, resolutionSnapshot(), force, exclude, playback, trace)}

  internal suspend fun resolveInSnapshot(song:OnlineSong,snapshot:MusicResolutionSnapshot,force:Boolean=false,exclude:Set<String> = emptySet(),playback:Boolean=false,trace:MusicPlaybackTrace?=null,manualRetry:Boolean=false):ResolvedMusic = usingResolution(snapshot) {
    ensureSourceRecovery()
    val queued = System.nanoTime()
    val failureKey = snapshot.failureKey(song)
    resolutionLocks[(song.key.hashCode() and Int.MAX_VALUE) % resolutionLocks.size].withLock {
      ensureResolutionCurrent(snapshot); currentCoroutineContext().ensureActive()
      trace?.record(MusicPlaybackStage.RESOLVE_QUEUE, MusicPlaybackOutcome.OK, System.nanoTime()-queued)
      if (playback && !force && !manualRetry && failedResolutions.blocked(failureKey)) {
        trace?.record(MusicPlaybackStage.RESOLVE, MusicPlaybackOutcome.COOLDOWN)
        throw java.io.IOException("此歌曲刚刚解析失败，请稍后重试或切换音源")
      }
      try {
        trace.measure(MusicPlaybackStage.RESOLVE) {
          val config=snapshot.options
          val budget = if (playback) musicStartupBudgetMillis(config) else ((config.timeoutSeconds*config.attempts+10).coerceAtMost(90))*1000L
          withTimeout(budget) { resolveInternal(song,snapshot,force,exclude,playback,trace,manualRetry) }
            .also { resolved->
              ensureResolutionCurrent(snapshot); failedResolutions.recovered(failureKey)
              val label=resolvedMusicQualityLabel(resolved.source,resolved.quality)
              playbackQualities.update{old->(if(old.size>=256)old.entries.drop(1).associate{it.toPair()}else old)+(song.identity to label)}
            }
        }
      } catch(e:TimeoutCancellationException) {
        currentCoroutineContext().ensureActive()
        if (playback) resolutionState.ifCurrent(snapshot.revision){failedResolutions.failed(failureKey)}
        throw MusicResolutionException(MusicFailureKind.TIMEOUT,"音源尝试已超时，请更换音源后重试",cause=e)
      } catch(e:CancellationException) { throw e
      } catch(e:Exception) {
        if (playback) resolutionState.ifCurrent(snapshot.revision){failedResolutions.failed(failureKey)}
        throw e
      }
    }
  }
  internal fun playbackFailureKey(song:OnlineSong) = resolutionSnapshot().failureKey(song)
  internal fun playbackAttemptTimedOut(key:MusicPlaybackFailureKey) { resolutionState.ifCurrent(key.contextRevision){failedResolutions.failed(key)} }
  private suspend fun resolutionCode(source:MusicSource,snapshot:MusicResolutionSnapshot):String = withContext(Dispatchers.IO) {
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
  private suspend fun resolveInternal(song:OnlineSong,snapshot:MusicResolutionSnapshot,force:Boolean=false,exclude:Set<String> = emptySet(),playback:Boolean=false,trace:MusicPlaybackTrace?=null,manualRetry:Boolean=false):ResolvedMusic{
    if(song.kind=="mv"){
      if(!force)resolutionState.cached(song,snapshot)?.takeUnless{failedPlaybackLinks.blocked(it.url)}?.let{return it}
      return resolutionState.remember(song,snapshot,platformApi.resolveMv(song))
    }
    if(!musicAlternativesAllowed(song,playback,snapshot.options.lockedSource))return resolvePrimary(song,snapshot,force,exclude,playback,trace,manualRetry).also{
      if(playback)trace?.candidate(musicCandidateRoute(it.source),MusicCandidateOutcome.SELECTED)
    }
    if(!force)resolutionState.cached(song,snapshot)?.takeIf{it.source !in exclude&&!failedPlaybackLinks.blocked(it.url)}?.let{cached->
      snapshot.sources.firstOrNull{it.id==cached.source}?.let{resolutionCode(it,snapshot)}
      trace?.record(MusicPlaybackStage.RESOLVE,MusicPlaybackOutcome.CACHE_HIT)
      trace?.candidate(musicCandidateRoute(cached.source),MusicCandidateOutcome.SELECTED)
      return cached
    }
    val result=orderedMusicFallback(
      primary={resolvePrimary(song,snapshot,force,exclude,playback,trace,manualRetry)},
      bili={preparedBilibiliAlternative{bilibili.fallback(song)}?.takeUnless{failedPlaybackLinks.blocked(it.url)}},
      mv={preparedMvAlternative{platformApi.fallbackMv(song)}?.takeUnless{it.source in exclude||failedPlaybackLinks.blocked(it.url)}},
      observer=trace?.candidateObserver,
      skipPrimary=exclude.any{it in setOf("primary.exhausted","bilibili","mv.wy","mv.tx")},
      skipBili="bilibili" in exclude,
      skipMv="mv.wy" in exclude&&"mv.tx" in exclude,
    )
    ensureResolutionCurrent(snapshot)
    return resolutionState.remember(song,snapshot,result).also{status.value=when(it.source){"bilibili"->if(it.clipStartSeconds!=null)"B站章节音轨"else"B站音轨";"mv.wy","mv.tx"->"对应MV音轨";else->status.value}}
  }
  private suspend fun resolvePrimary(song:OnlineSong,snapshot:MusicResolutionSnapshot,force:Boolean=false,exclude:Set<String> = emptySet(),playback:Boolean=false,trace:MusicPlaybackTrace?=null,manualRetry:Boolean=false):ResolvedMusic{
    ensureResolutionCurrent(snapshot)
    if(!force)resolutionState.cached(song,snapshot)?.takeIf{it.source !in exclude && !failedPlaybackLinks.blocked(it.url)}?.let{
      snapshot.sources.firstOrNull { source -> source.id==it.source }?.let { source -> resolutionCode(source,snapshot) }
      trace?.record(MusicPlaybackStage.RESOLVE, MusicPlaybackOutcome.CACHE_HIT);return it
    }
    if(song.platform=="bili")return resolutionState.remember(song,snapshot,bilibili.resolve(song)).also{status.value="哔哩哔哩 · 平台可用音质"}
    val config=snapshot.options;val active=snapshot.sources.filter{it.enabled&&(config.lockedSource.isBlank()||it.id==config.lockedSource)}
    val accountSource="account.${song.platform}"
    val accountRoute=MusicResolutionRoute(song.platform,accountSource,snapshot.accountRevision.toString(),config.quality)
    var accountPermit:MusicRouteBackoff.Permit?=null
    var accountFailure:String?=null
    var accountError:Throwable?=null
    if(song.platform in setOf("wy","tx")&&cookie(song.platform).isNotBlank()&&config.lockedSource.isBlank()&&accountSource !in exclude&&(!playback || routeBackoff.acquire(accountRoute,manualRetry).also{accountPermit=it}!=null)){
      try{
        val hasFallback = active.any { source -> source.id !in exclude &&
          (musicResolutionQualities(config,source.platforms[song.platform].orEmpty()).isNotEmpty() ||
            (config.autoSwitch && config.crossPlatform && source.platforms.any { (p,qs) -> p in musicPlatforms && p !in listOf("all","bili") && musicResolutionQualities(config,qs).isNotEmpty() })) }
        val accountTimeout = if (playback) minOf(config.timeoutSeconds,6) else config.timeoutSeconds
        val accountTrace=trace?.operation(song.platform,config.quality)
        val resolved=accountTrace.measure(MusicPlaybackStage.ACCOUNT) {
          withTimeout(accountTimeout*1000L){
            if(song.platform=="tx")platformApi.qqAccountPlayback(song,config.quality)
            else {
              val info=JsonObject(song.raw+mapOf("songmid" to JsonPrimitive(song.id)))
              val raw=runtime.run("","__lxAccountUrl($info,${JsonPrimitive(config.quality)})",accountTimeout,true,cookie("wy"),playback=playback,trace=accountTrace).jsonObject
              ResolvedMusic(song,raw["url"]?.jsonPrimitive?.content.orEmpty(),accountSource,config.quality)
            }
          }
        }
        val url=resolved.url
        if(!(url.startsWith("https://") || url.startsWith("http://")) || failedPlaybackLinks.blocked(url))throw MusicResolutionException(MusicFailureKind.UNAVAILABLE,"账号未返回可用播放链接")
        return resolutionState.remember(song,snapshot,resolved).also{status.value="${musicPlatforms[song.platform]}账号 · 请求音质 ${config.quality}"}
      }catch(e:TimeoutCancellationException){currentCoroutineContext().ensureActive();accountError=e;accountFailure="账号取流超时";if(playback)resolutionState.ifCurrent(snapshot.revision){routeBackoff.failed(accountRoute,e)};status.value="账号取流超时，正在尝试音源"}
       catch(e:CancellationException){throw e}catch(e:Exception){accountError=e;accountFailure=safeMessage(e);if(playback)resolutionState.ifCurrent(snapshot.revision){routeBackoff.failed(accountRoute,e)};trace?.failure(musicFailure(e));status.value="账号接口暂不可用，正在尝试音源"}finally{if(playback)routeBackoff.released(accountPermit)}
    }
    if(config.lockedSource.isNotBlank())require(active.any{it.id==config.lockedSource}){"固定音源尚未可用，请授权启用或明确解除固定"}
    if(active.isEmpty())throw MusicResolutionException(accountError?.let(::musicFailure)?:MusicFailureKind.UNAVAILABLE,
      accountFailure?.let{"账号播放失败：$it"} ?: "请先到音乐设置导入并启用音源",cause=accountError)
    var count=0;var last="没有音源支持 ${musicPlatforms[song.platform]}";var lastError:Throwable?=null
    val codeBySource=mutableMapOf<String,String>()
    val limit=if(playback)1 else if(config.autoSwitch)config.attempts else 1
    suspend fun attempt(candidate:OnlineSong,fallbackQualities:Boolean=false):ResolvedMusic?{
      val eligible = active.filter { candidate.platform in it.platforms && it.id !in exclude }.associateBy { it.id }
      for(sourceId in resolutionHealth.ordered(candidate.platform, eligible.keys.toList())) {
        val source = eligible.getValue(sourceId)
        val supported=musicResolutionQualities(config,source.platforms[candidate.platform].orEmpty())
        // Try each source once before spending the remaining budget on lower qualities.
        for(q in if(fallbackQualities)supported.drop(1) else supported.take(1)){
          val route=MusicResolutionRoute(candidate.platform,source.id,source.digest,q)
          val sourceTrace=trace?.operation(candidate.platform,q)
          if(playback && !routeBackoff.available(route,manualRetry)) {
            sourceTrace?.record(MusicPlaybackStage.SOURCE,MusicPlaybackOutcome.COOLDOWN)
            last="音源暂时退避，请稍后重试或切换音源"
            continue
          }
          if(count>=limit)return null
          val permit=if(playback)routeBackoff.acquire(route,manualRetry) ?: continue else null
          count++
          status.value="正在解析 · ${source.name} · ${musicPlatforms[candidate.platform]} · $q（$count/$limit）"
          try {
            val raw=codeBySource[source.id] ?: resolutionCode(source,snapshot).also{codeBySource[source.id]=it}
            val response=sourceTrace.measure(MusicPlaybackStage.SOURCE) {
              runtime.runInstalledSource(source.id,raw,candidate,q,config.timeoutSeconds,playback=playback,trace=sourceTrace)
            }
            val url=when(response){is JsonPrimitive->response.content;is JsonObject->response["url"]?.jsonPrimitive?.content;else->null}.orEmpty()
            if(!(url.startsWith("https://")||url.startsWith("http://")) || failedPlaybackLinks.blocked(url))throw MusicResolutionException(MusicFailureKind.UNAVAILABLE,"音源未返回可用播放链接")
            MusicSourceNetworkPolicy(source.requireAuthorization().permissions).validate(url)
            val expiry=(response as? JsonObject)?.get("expiresAtMillis")?.jsonPrimitive?.longOrNull
            currentCoroutineContext().ensureActive()
            val headers=musicSourcePlaybackHeaders((response as? JsonObject)?.get("headers"))
            return resolutionState.remember(song,snapshot,ResolvedMusic(candidate,url,source.id,q,headers=headers,expiresAtMillis=expiry)).also{status.value="${source.name} · ${musicPlatforms[candidate.platform]} · 请求音质 $q" }
          }catch(e:CancellationException){throw e}catch(e:Exception){
            if(playback)resolutionState.ifCurrent(snapshot.revision){routeBackoff.failed(route,e)}
            sourceTrace?.failure(musicFailure(e))
            last=safeMessage(e);lastError=e
          }finally{if(playback)routeBackoff.released(permit)}
        }
      };return null
    }
    attempt(song)?.let{return it}
    if(config.autoSwitch&&config.crossPlatform&&config.lockedSource.isBlank()&&count<limit){
      for(p in musicPlatforms.keys.filter{platform->platform!="all"&&platform!="bili"&&platform!=song.platform&&active.any{s->platform in s.platforms}}){
        if(count>=limit)break
        // No search request is useful when every permitted route on that platform is cooling down.
        if(playback && active.none { source -> source.id !in exclude && musicResolutionQualities(config,source.platforms[p].orEmpty()).take(1).any { q -> routeBackoff.available(MusicResolutionRoute(p,source.id,source.digest,q),manualRetry) } })continue
        val searchTrace=trace?.operation(p)
        val found=try{searchTrace.measure(MusicPlaybackStage.SEARCH) { search(song.title+" "+song.artist,p,playback=playback,trace=searchTrace,forResolution=true).songs }}catch(e:CancellationException){throw e}catch(_:Exception){emptyList()}
        val match=found.firstOrNull{sameRecording(song,it)} ?: continue
        attempt(match)?.let{return it}
      }
    }
    if(config.autoSwitch&&config.downgrade&&count<limit)attempt(song,true)?.let{return it}
    val failureMessage=accountFailure?.let{"账号：$it；音源：$last"} ?: last
    status.value="解析失败：$failureMessage"
    val cause=lastError?:accountError
    throw MusicResolutionException(cause?.let(::musicFailure)?:MusicFailureKind.UNAVAILABLE,"播放链接获取失败：$failureMessage",cause=cause)
  }
  /** Invalidate only the URL that failed, leaving a newer concurrent resolution intact. */
  fun playbackLinkFailed(song:OnlineSong,resolved:ResolvedMusic,markSource:Boolean,error:Throwable?=null) {
    resolutionState.invalidate(resolved)
    resolutionState.ifCurrent(resolved.contextRevision){failedPlaybackLinks.failed(resolved.url)}
    if(markSource)resolutionState.ifCurrent(resolved.contextRevision) {
      if(error!=null)routeBackoff.failed(MusicResolutionRoute(resolved.song.platform,resolved.source,
        if(resolved.source in setOf("account.wy","account.tx"))platformAccountRevision.value.toString() else resolved.sourceDigest,resolved.quality),error)
      if(resolved.source in setOf("account.wy","account.tx")) resolutionHealth.failed("${resolved.source}:${platformAccountRevision.value}")
      else resolutionHealth.failed("${resolved.song.platform}:${resolved.source}")
    }
  }
  fun playbackLinkConnected(resolved:ResolvedMusic) {
    resolutionState.ifCurrent(resolved.contextRevision) {
    if(resolved.source in setOf("account.wy","account.tx")) routeBackoff.succeeded(MusicResolutionRoute(resolved.song.platform,resolved.source,platformAccountRevision.value.toString(),resolved.quality))
    else {
      routeBackoff.succeeded(MusicResolutionRoute(resolved.song.platform,resolved.source,resolved.sourceDigest,resolved.quality))
      resolutionHealth.succeeded(resolved.song.platform,resolved.source)
    }
    }
  }
  fun resolvedSong(song:OnlineSong):OnlineSong=try{resolutionState.cached(song,resolutionSnapshot())?.song?:song}catch(_:CancellationException){song}
  suspend fun lyrics(song:OnlineSong):String?=try{
    // The resolver can select the same recording on another platform. Its ID owns the lyrics.
    val resolved=resolutionState.cached(song,resolutionSnapshot())
    val actual=resolvedSong(song)
    if(resolved?.source=="bilibili"||resolved?.source?.startsWith("mv.")==true||actual.kind=="mv"||actual.platform !in listOf("wy","tx"))null else runtime.run("","__lxLyric(${JsonPrimitive(actual.platform)},${actual.raw})",options.value.timeoutSeconds,true).jsonObject["lyric"]?.jsonPrimitive?.contentOrNull
  }catch(e:CancellationException){throw e}catch(_:Exception){null}
  fun cookie(platform:String):String=prefs.getString("cookie.$platform","").orEmpty()
  fun accountLabel(platform:String):String=prefs.getString("account.$platform","").orEmpty()
  suspend fun saveAccount(platform:String,cookie:String):String=withContext(Dispatchers.IO){
    require(platform in listOf("wy","tx","kg"));require(cookie.length in 1..64*1024){"登录信息为空或过大"}
    val label=if(platform=="wy"){
      val uid=runtime.run("","__lxAccount().getUid(__accountCookie)",20,true,cookie).jsonPrimitive.content
      "已验证 · UID $uid"
    }else{
      val marker=if(platform=="tx")Regex("(?:^|;\\s*)(?:uin|wxuin|qqmusic_key|qm_keyst)=[^;]+") else Regex("(?:^|;\\s*)(?:token|KUGOU_API_TOKEN|userid|KuGoo)=[^;]+",RegexOption.IGNORE_CASE)
      require(marker.containsMatchIn(cookie)){"尚未取得平台登录信息，请完成网页登录"};"登录信息已保存 · 有效性待平台确认"
    }
    persistLogin(platform,cookie,label,null)
    label
  }
  suspend fun verifyWebLogin(platform:String,candidate:String)=withContext(Dispatchers.IO){
    require(candidate.length in 1..64*1024)
    val account=when(platform){
      "kg"->KugouAccountApi({candidate},{kgDevice}).profile()
      "wy","tx"->{
        if(platform=="tx") require(Regex("(?:^|;\\s*)(?:qqmusic_key|qm_keyst)=[^;]+").containsMatchIn(candidate))
        PlatformMusicApi(this@OnlineMusicRepository){candidate}.profile(platform)
      }
      else->error("未知平台")
    }
    require(account.verified && account.uid.isNotBlank() && account.uid!="0")
    persistLogin(platform,candidate,"已验证 · ${account.nickname.ifBlank{account.uid}}",account)
  }
  private suspend fun persistLogin(platform:String,cookie:String,label:String,account:MusicAccount?){
    platformLists.invalidatePlatform(platform)
    lock.withLock {
      val updated=if(account==null)accounts.value-platform else accounts.value+(platform to account)
      resolutionState.change {
        rotateAudioCacheEpoch()
        save("accounts",updated)
        check(prefs.edit().putString("cookie.$platform",cookie).putString("account.$platform",label).commit())
        accountLabels.value=accountLabels.value+(platform to label)
        accounts.value=updated
        platformAccountRevision.update { it + 1 }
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
        if(identityChanged || validityChanged)rotateAudioCacheEpoch()
        save("accounts",updated)
        accounts.value=updated
        if (identityChanged || validityChanged) platformAccountRevision.update { it + 1 }
        if(account.verified){val label="已验证 · ${account.nickname.ifBlank{musicPlatforms[platform].orEmpty()}}";check(prefs.edit().putString("account.$platform",label).commit());accountLabels.value=accountLabels.value+(platform to label)}
      }
      if(identityChanged || validityChanged)resolutionState.change(publish) else publish()
    }
    account
  }
  suspend fun sendKugouCode(phone:String,country:String){require(country=="86"){"酷狗短信登录目前支持中国大陆区号 86"};kugou.sendCode(phone)}
  suspend fun loginKugouPhone(phone:String,code:String,country:String):String=withContext(Dispatchers.IO){
    require(country=="86"){"酷狗短信登录目前支持中国大陆区号 86"}
    saveAccount("kg",kugou.login(phone,code));refreshAccount("kg");"已登录酷狗"
  }
  suspend fun sendPhoneCode(phone:String,country:String)=withContext(Dispatchers.IO){
    require(phone.matches(Regex("[0-9]{6,15}"))&&country.matches(Regex("[0-9]{1,4}"))){"请输入有效的手机号和国家区号"}
    runtime.run("","__wySms(${JsonPrimitive(phone)},${JsonPrimitive(country)})",20,true)
    Unit
  }
  suspend fun loginPhone(phone:String,code:String,country:String):String=withContext(Dispatchers.IO){
    require(phone.matches(Regex("[0-9]{6,15}"))&&code.matches(Regex("[0-9]{4,8}"))&&country.matches(Regex("[0-9]{1,4}"))){"请检查手机号、区号和验证码"}
    val result=runtime.run("","__wyPhoneLogin(${JsonPrimitive(phone)},${JsonPrimitive(code)},${JsonPrimitive(country)})",25,true).jsonObject
    saveAccount("wy",result["cookie"]!!.jsonPrimitive.content)
    try{refreshAccount("wy")}catch(e:CancellationException){throw e}catch(_:Exception){}
    "已登录网易云"
  }
  suspend fun logout(platform:String)=withContext(Dispatchers.IO){
    platformLists.invalidatePlatform(platform)
    lock.withLock {
      val updated=accounts.value-platform
      resolutionState.change {
        rotateAudioCacheEpoch()
        save("accounts",updated)
        check(prefs.edit().remove("cookie.$platform").remove("account.$platform").commit())
        accountLabels.value=accountLabels.value+(platform to "")
        accounts.value=updated
        platformAccountRevision.update { it + 1 }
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
      }?.file?.takeIf{it.isFile&&it.length()>0}
  }
  fun localAudio(identity:String):File?=localAudio(identity,resolutionSnapshot())
  internal fun localAudio(identity:String,snapshot:MusicResolutionSnapshot):File?{
    return musicLocalAudio({downloadedAudio(identity)}){
      snapshot.audioCacheScope?.let{audioCache.find(it,identity,songs.value.firstOrNull{song->song.identity==identity}?.duration ?: 0)}
    }
  }
  suspend fun clearCaches()=withContext(Dispatchers.IO){pageCache.clear();audioCache.clear();MusicArtworkStore.clear(context);platformLists.clear();resolutionState.change { platformAccountRevision.update { it + 1 } }}
  companion object{
    fun safeMessage(e:Throwable):String=if(e is TimeoutCancellationException)"请求超时" else if(e is javax.net.ssl.SSLException)"安全连接验证失败，请更新应用或稍后重试" else e.message.orEmpty().replace(Regex("https?://[^\\s]+"),"[接口地址]").replace(Regex("(?i)(cookie|token|key)[:=][^\\s,;]+"),"$1=[已隐藏]").take(180).ifBlank{"请求失败"}
    fun sameRecording(a:OnlineSong,b:OnlineSong):Boolean=MusicRecordingMatch.matches(a.title,a.artist,a.duration.toDouble(),b.title,b.artist,b.duration.toDouble(),8.0)
  }
}

object OnlineMusic {
  @Volatile private var instance:OnlineMusicRepository?=null
  fun get(context:Context):OnlineMusicRepository=instance ?: synchronized(this){instance ?: OnlineMusicRepository(context.applicationContext).also{instance=it}}
  /** Call when a future frontend leaves online playback; existing player code stays unchanged. */
  fun cancelPendingPlayback(context:Context) { get(context).playbackRequests.cancelPending() }
  /** Explicit retry hook for the future frontend; normal HTTP reopen never bypasses backoff. */
  fun retryPlayback(context:Context,uri:String):String {
    require(uri.startsWith("lxmusic://"))
    return MusicGateway.get(context).url(uri,manualRetry=true)
  }
  fun gateway(context:Context,uri:String,forDownload:Boolean=false):String=if(uri.startsWith("lxmusic://")) {
    // Explicit user downloads remain direct offline files. Automatic cache hits, however,
    // must retain their gateway ticket/configuration until response publication.
    val repo=get(context)
    val downloaded=if(forDownload)null else repo.downloadedAudio(uri)
    if(downloaded!=null){repo.playbackRequests.select(uri);android.net.Uri.fromFile(downloaded).toString()}
    else MusicGateway.get(context).url(uri,forDownload=forDownload)
  } else uri
}
