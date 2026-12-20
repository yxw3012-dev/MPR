/* SPDX-License-Identifier: AGPL-3.0-or-later */
package app.infinity.mpvz.music

import java.io.File
import java.util.UUID
import kotlinx.coroutines.*
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.serialization.json.*

/** Shares the repository lock; commit persists first and publishes via the existing resolution revision. */
internal class MusicSourceManager(
  private val directory: File, private val lock: Mutex,
  private val sources: () -> List<MusicSource>, private val commit: (List<MusicSource>) -> Unit,
  private val initialize: suspend (String, String) -> JsonElement,
  val tasks: MusicSourceTasks = MusicSourceTasks(),
  private val validateStop:(String,Boolean)->Unit={_,_->},
  private val commitWithUnlock:(List<MusicSource>,String?)->Unit={list,_->commit(list)},
  private val onQuiesce:()->Unit={},
  private val storage:MusicSourceStorage=MusicSourceStorage(directory),
) {
  private fun file(id: String): File {
    require(UUID.fromString(id).toString() == id) { "音源标识无效" }
    return musicSourceSafePath(directory,File(directory, "$id.js"))
  }
  private fun current(id: String):MusicSource { requireMusicSourceId(id);return sources().firstOrNull { it.id == id } ?: error("音源已移除") }
  private val versions=MusicSourceVersions(directory,storage)
  private fun save(list:List<MusicSource>)=storage.commit{commit(list)}
  private suspend fun read(source:MusicSource)=strictMusicSourceText(versions.read(source))
  suspend fun confirmInstall(candidate: MusicSourceCandidate, bytes: ByteArray, token:MusicSourceTasks.Token?=null): MusicSource = withContext(Dispatchers.IO) {
    lock.withLock {
      require(candidate.kind in listOf("本地文件", "链接文件") && candidate.updateTargetId == null) { "更新候选必须使用单独的确认与激活流程" }
      require(musicSourceDigest(bytes) == candidate.sha256) { "候选摘要不一致" }
      val code = strictMusicSourceText(bytes); staticMusicSourceMetadata(code)
      require(candidate.duplicateSourceIds.isEmpty()) { "此内容已经安装，请使用原音源" }
      val normalized=musicSourceDigest(code.removePrefix("\uFEFF").toByteArray(Charsets.UTF_8))
      require(sources().none { it.digest == candidate.sha256 || musicSourceDigest(read(it).removePrefix("\uFEFF").toByteArray(Charsets.UTF_8)) == normalized }) { "此内容已经安装，请使用原音源" }
      val source = MusicSource(UUID.randomUUID().toString(), candidate.name, candidate.version,
        enabled=false, origin=candidate.originalUrl, status="已安装 · 待授权", digest=candidate.sha256)
      check(directory.isDirectory || directory.mkdirs()) { "无法创建音源目录" }
      val target=file(source.id);val part=musicSourceSafePath(directory,File(directory, "${source.id}.part"))
      storage.reserve(sources(),listOf(target to bytes.size),addingSource=true)
      var committing=false
      try {
        java.io.FileOutputStream(part).use { out -> out.write(bytes);out.flush();out.fd.sync() }
        currentCoroutineContext().ensureActive()
        check(part.renameTo(target)) { "无法安装音源文件" }
        committing=true
        if(token!=null)tasks.commit(token){save(sources()+source)} else save(sources()+source)
        storage.collect(sources())
      } catch (error: Throwable) { part.delete();if(!committing)target.delete();throw error }
      source
    }
  }
  suspend fun authorize(id: String, expectedDigest: String, permissions: MusicSourcePermissions, expectedGeneration:Long?=null): MusicSource = withContext(Dispatchers.IO) {
    lock.withLock {
      expectedGeneration?.let{tasks.ensureGeneration(id,it)}
      require(!permissions.insecureHttp || permissions.publicInternet) { "HTTP 需要网络授权" }
      val old=current(id);val code=read(old);val digest=musicSourceDigest(code.toByteArray(Charsets.UTF_8))
      require(digest == expectedDigest) { "授权摘要已变化，请重新预览" }
      val grant=MusicSourceAuthorization(id,digest,permissions,MUSIC_SOURCE_POLICY_VERSION,UUID.randomUUID().toString(),System.currentTimeMillis())
      val result=old.copy(enabled=false,digest=digest,authorization=grant,previousVersion=null,status="已授权 · 待初始化")
      if(old.enabled)validateStop(id,false)
      val generation=tasks.quiesce(id)
      try{onQuiesce();save(sources().map { if(it.id==id)result else it });storage.collect(sources())}finally{tasks.release(id,generation)}
      result
    }
  }
  suspend fun enable(id: String): MusicSource = tasks.run(MusicSourceTaskKind.INITIALIZE,id) { token ->
    val pair=withContext(Dispatchers.IO) { lock.withLock {
      storage.requireWritable()
      tasks.ensure(token)
      val source=current(id);val code=read(source);source.requireAuthorization(code)
      tasks.bindDigest(token,source.digest)
      source to code
    } }
    if(pair.first.enabled)return@run pair.first
    try {
      val declared=withTimeout(15_000) { initialize(id,pair.second) }
      val platforms=musicSourceCompatiblePlatforms(declared)
      withContext(Dispatchers.IO) { lock.withLock {
        currentCoroutineContext().ensureActive();tasks.ensure(token)
        require(current(id) == pair.first) { "音源状态已变化，初始化结果已丢弃" }
        val old=current(id);old.requireAuthorization(read(old))
        val mf=(declared as? JsonObject)?.get("__musicfree") as? JsonObject
        val result=old.copy(enabled=true,platforms=platforms,musicFree=mf!=null,
          name=mf?.get("name")?.jsonPrimitive?.contentOrNull?.takeIf{it.isNotBlank()}?.take(100)?:old.name,
          version=mf?.get("version")?.jsonPrimitive?.contentOrNull?.takeIf{it.isNotBlank()}?.take(100)?:old.version,
          status=if(mf!=null)"MusicFree 初始化成功 · 未验证实际播放" else "初始化成功 · 未验证实际播放")
        tasks.commit(token){save(sources().map { if(it.id==id)result else it })};result
      } }
    } catch(error:Throwable) {
      withContext(NonCancellable+Dispatchers.IO) { lock.withLock {
        if(runCatching{tasks.ensure(token)}.isSuccess && sources().firstOrNull { it.id==id }==pair.first) {
          val result=pair.first.copy(enabled=false,status=if(error is CancellationException)"初始化已取消" else "初始化失败，请检查权限或重试")
          save(sources().map { if(it.id==id)result else it })
        }
      } }
      throw error
    }
  }
  suspend fun disable(id: String, revoke: Boolean = false, unlockLockedSource:Boolean=false):MusicSourceMutationResult =
    stop(id,revoke,unlockLockedSource)
  suspend fun remove(id:String,unlockLockedSource:Boolean=false):MusicSourceMutationResult=withContext(Dispatchers.IO){lock.withLock{
    requireMusicSourceId(id);storage.requireWritable();validateStop(id,unlockLockedSource)
    val old=sources().firstOrNull{it.id==id};val generation=tasks.quiesce(id)
    try {
      onQuiesce()
      // Registration, authorization, previous-version grants and the fixed option disappear together.
      if(old!=null || unlockLockedSource)storage.commit{commitWithUnlock(sources().filterNot{it.id==id},if(unlockLockedSource)id else null)}
      val state=storage.collect(sources())
      MusicSourceMutationResult(old!=null,invalidatedWork=true,sourceRemoved=true,
        cleanupPending=state.pendingSourceIds.contains(id)||state.blockedEntries>0||state.requiresRestart)
    }finally{tasks.release(id,generation)}
  }}
  private suspend fun stop(id:String,revoke:Boolean,unlock:Boolean):MusicSourceMutationResult=withContext(Dispatchers.IO) { lock.withLock {
    val old=current(id);validateStop(id,unlock)
    val result=old.copy(enabled=false,authorization=if(revoke)null else old.authorization,previousVersion=if(revoke)null else old.previousVersion,status=if(revoke)"授权已撤销" else "已停用")
    val hadTasks=tasks.states.value.any{it.sourceId==id && it.phase==MusicSourceTaskPhase.RUNNING}
    val generation=tasks.quiesce(id)
    try {
      onQuiesce()
      val list=sources().map{if(it.id==id)result else it}
      storage.commit{commitWithUnlock(list,if(unlock)id else null)}
      val cleanup=storage.collect(sources())
      MusicSourceMutationResult(result!=old || hadTasks || unlock,invalidatedWork=true,
        cleanupPending=cleanup.pendingSourceIds.contains(id)||cleanup.blockedEntries>0||cleanup.requiresRestart)
    } finally { tasks.release(id,generation) }
  } }

}

internal fun musicSourceCompatiblePlatforms(value: JsonElement): Map<String,List<String>> {
  val declared=value as? JsonObject ?: error("初始化声明不是平台对象")
  require(declared.size <= 16) { "初始化声明过大" }
  val known=setOf("wy","tx","kg","kw","mg")
  val qualities=setOf("128k","320k","flac","flac24bit","hires")
  val platforms=declared.entries.mapNotNull { (id,raw) ->
    if(id !in known)return@mapNotNull null
    val obj=raw as? JsonObject ?: error("平台声明格式不支持")
    require(obj["type"]?.jsonPrimitive?.content == "music") { "平台类型不支持" }
    val actions=obj["actions"] as? JsonArray ?: error("缺少音源动作声明")
    require(actions.size<=16 && actions.all { it is JsonPrimitive && it.isString }) { "动作声明不支持" }
    if(actions.none { it.jsonPrimitive.content=="musicUrl" })return@mapNotNull null
    val qs=obj["qualitys"] as? JsonArray ?: error("缺少音质声明")
    require(qs.size<=16 && qs.all { it is JsonPrimitive && it.isString }) { "音质声明不支持" }
    id to qs.map { it.jsonPrimitive.content }.filter { it in qualities }.distinct()
  }.filter { it.second.isNotEmpty() }.toMap()
  require(platforms.isNotEmpty()) { "未声明可用的音乐平台、musicUrl 动作与音质" }
  return platforms
}
