/* SPDX-License-Identifier: AGPL-3.0-or-later */
package app.infinity.mpvz.music

import java.util.UUID
import kotlinx.coroutines.*
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.serialization.json.JsonElement

data class MusicSourceUpdatePreview(val candidate:MusicSourceCandidate,val currentVersion:String,
  val change:MusicSourceVersionChange,val currentPermissions:MusicSourcePermissions?,
  val confirmedUpdateUrl:String,val sourceChanged:Boolean,val crossesHosts:Boolean)

/** Construct only following an explicit user confirmation of all these preview fields. */
data class MusicSourceUpdateConfirmation(val candidateId:String,val sha256:String,val targetDigest:String,
  val targetVersionRevision:Long,val targetGeneration:Long,val retrievalUrls:List<String>,
  val permissions:MusicSourcePermissions,val allowOlderOrUnknown:Boolean=false)

/** Short-lived authority for exactly one confirmed candidate; never a registered playback source. */
internal class MusicSourceUpdateLease(val base:MusicSource,val candidate:MusicSource,val code:String,
  private val checkCurrent:()->Unit) {
  @Volatile private var open=true
  fun validate(){check(open){"更新初始化授权已结束"};checkCurrent()}
  fun close(){open=false}
}

internal class MusicSourceUpdates(private val lock:Mutex,private val sources:()->List<MusicSource>,
  private val imports:MusicSourceImportService,private val previews:MusicSourcePreviews,
  private val versions:MusicSourceVersions,private val tasks:MusicSourceTasks,
  private val initialize:suspend(MusicSourceUpdateLease)->JsonElement,
  private val commit:(List<MusicSource>)->Unit) {
  private fun current(id:String)=sources().firstOrNull{it.id==id} ?: error("音源已移除")
  suspend fun preview(candidateId:String):MusicSourceUpdatePreview {
    val candidate=previews.preview(candidateId)
    require(candidate.kind=="更新候选"){"不是更新候选"}
    return withContext(Dispatchers.IO){lock.withLock{
      previews.verify(candidate)
      val old=current(requireNotNull(candidate.updateTargetId))
      val hosts=candidate.retrievalUrls.mapNotNull{runCatching{java.net.URI(it).host?.lowercase()}.getOrNull()}.distinct()
      MusicSourceUpdatePreview(candidate,old.version,musicSourceVersionChange(old,candidate),old.authorization?.permissions,
        old.confirmedUpdateUrl,candidate.originalUrl.isNotBlank() && candidate.originalUrl!=old.confirmedUpdateUrl.ifBlank{old.origin},hosts.size>1)
    }}
  }
  suspend fun activate(confirmation:MusicSourceUpdateConfirmation):MusicSource {
    val (candidate,bytes)=imports.installationInput(confirmation.candidateId,confirmation.sha256)
    require(candidate.kind=="更新候选"){"不是更新候选"}
    val id=requireNotNull(candidate.updateTargetId)
    return tasks.run(MusicSourceTaskKind.UPDATE_ACTIVATE,id,candidate.sha256){token->
      withContext(Dispatchers.IO){
        val base=lock.withLock {
          versions.storage.requireWritable();tasks.ensure(token);previews.verify(candidate)
          require(candidate.targetDigest==confirmation.targetDigest && candidate.targetVersionRevision==confirmation.targetVersionRevision &&
            candidate.targetGeneration==confirmation.targetGeneration && candidate.retrievalUrls==confirmation.retrievalUrls){"更新确认与预览不一致"}
          val old=current(id)
          require(candidate.duplicateSourceIds.none{it!=id}){"相同内容已由其他音源安装，请使用已有音源"}
          val change=musicSourceVersionChange(old,candidate)
          require(change !in listOf(MusicSourceVersionChange.OLDER,MusicSourceVersionChange.UNKNOWN) || confirmation.allowOlderOrUnknown){"版本更旧或无法自动比较，需要明确确认"}
          old
        }
        if(base.digest==candidate.sha256)return@withContext base
        val permissions=confirmation.permissions
        require(!permissions.insecureHttp||permissions.publicInternet){"HTTP 需要网络授权"}
        val grant=MusicSourceAuthorization(id,candidate.sha256,permissions,MUSIC_SOURCE_POLICY_VERSION,UUID.randomUUID().toString(),System.currentTimeMillis())
        val proposed=base.copy(name=candidate.name,version=candidate.version,digest=candidate.sha256,authorization=grant,
          previousVersion=null,versionedFile=true,versionRevision=base.versionRevision+1,
          lastFetchedUrl=candidate.finalUrl,status="更新初始化成功 · 未验证实际播放")
        val lease=MusicSourceUpdateLease(base,proposed,strictMusicSourceText(bytes)){
          tasks.ensure(token);check(current(id)==base){"音源状态已变化，请重新确认更新"}
        }
        try {
          val declaration=withTimeout(15_000){initialize(lease)}
          val platforms=musicSourceCompatiblePlatforms(declaration)
          lock.withLock {
            currentCoroutineContext().ensureActive();lease.validate();previews.verify(candidate)
            // No old bytes are overwritten. Any failure before the atomic pointer commit leaves the old source intact.
            val oldBytes=versions.read(base)
            val archive=base.copy(versionedFile=true,previousVersion=null)
            val canKeepOld=runCatching{base.requireAuthorization(strictMusicSourceText(oldBytes))}.isSuccess
            val writes=mutableListOf(versions.file(proposed) to bytes.size)
            if(canKeepOld)writes+=versions.file(archive) to oldBytes.size
            versions.storage.reserve(sources(),writes)
            val previous=if(canKeepOld)
              versions.prepare(base,oldBytes) else null
            val prepared=versions.prepare(proposed.copy(platforms=platforms,musicFree=(declaration as? kotlinx.serialization.json.JsonObject)?.containsKey("__musicfree")==true),bytes)
            val result=prepared.copy(previousVersion=previous)
            tasks.commit(token){versions.storage.commit{commit(sources().map{if(it.id==id)result else it})}}
            versions.storage.collect(sources())
            result
          }
        }finally{lease.close()}
      }
    }
  }
  suspend fun rollback(id:String,expectedDigest:String,expectedRevision:Long,expectedPreviousDigest:String):MusicSource =
    tasks.run(MusicSourceTaskKind.ROLLBACK,id,expectedPreviousDigest){token->withContext(Dispatchers.IO){
      val (base,previous,code)=lock.withLock {
        versions.storage.requireWritable();tasks.ensure(token);val base=current(id)
        require(base.digest==expectedDigest && base.versionRevision==expectedRevision){"音源版本已变化，请重新确认回退"}
        base.requireAuthorization() // A revoked current grant can never be bypassed via an old grant.
        val previous=base.previousVersion ?: error("没有可回退的已授权版本")
        require(previous.id==id && previous.digest==expectedPreviousDigest && previous.previousVersion==null){"回退版本已变化"}
        val code=strictMusicSourceText(versions.read(previous));previous.requireAuthorization(code)
        Triple(base,previous,code)
      }
      val lease=MusicSourceUpdateLease(base,previous,code){tasks.ensure(token);check(current(id)==base){"音源状态已变化，回退已取消"}}
      try {
        val platforms=if(base.enabled)musicSourceCompatiblePlatforms(withTimeout(15_000){initialize(lease)}) else previous.platforms
        lock.withLock {
          currentCoroutineContext().ensureActive();lease.validate()
          previous.requireAuthorization(strictMusicSourceText(versions.read(previous)))
          val result=previous.copy(enabled=base.enabled,platforms=platforms,versionRevision=base.versionRevision+1,
            confirmedUpdateUrl=base.confirmedUpdateUrl,previousVersion=null,status="已回退 · ${if(base.enabled)"已启用" else "保持停用"}")
          tasks.commit(token){versions.storage.commit{commit(sources().map{if(it.id==id)result else it})}}
            versions.storage.collect(sources());result
        }
      }finally{lease.close()}
    }}
}
