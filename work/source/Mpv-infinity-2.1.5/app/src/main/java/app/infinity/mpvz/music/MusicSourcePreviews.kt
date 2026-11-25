/* SPDX-License-Identifier: AGPL-3.0-or-later */
package app.infinity.mpvz.music

import kotlinx.coroutines.*
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock

/** Shared by old UI and new frontend. Stale checks/updates cannot publish or authorize a candidate. */
internal class MusicSourcePreviews(private val lock:Mutex,private val sources:()->List<MusicSource>,
  private val imports:MusicSourceImportService,private val tasks:MusicSourceTasks) {
  fun verify(candidate:MusicSourceCandidate) {
    candidate.updateTargetId?.let{id->
      requireMusicSourceId(id);val source=sources().firstOrNull{it.id==id} ?: error("目标音源已移除")
      require(source.digest==candidate.targetDigest && source.versionRevision==candidate.targetVersionRevision){"目标版本已变化，请重新预览"}
      tasks.ensureGeneration(id,requireNotNull(candidate.targetGeneration){"候选没有管理修订号，请重新预览"})
    }
  }
  suspend fun preview(id:String):MusicSourceCandidate {
    requireMusicSourceId(id)
    return try{imports.previewCandidate(id).also(::verify)}
    catch(error:Throwable){withContext(NonCancellable){imports.cancelCandidate(id)};throw error}
  }
  suspend fun prepare(source:MusicSource,kind:MusicSourceTaskKind,uri:String?=null,url:String?=null):MusicSourceCandidate {
    require(kind in listOf(MusicSourceTaskKind.CHECK,MusicSourceTaskKind.UPDATE_PREVIEW))
    return tasks.run(kind,source.id,source.digest,onDiscard={candidate:MusicSourceCandidate->imports.cancelCandidate(candidate.id)}) { token ->
      withContext(Dispatchers.IO){lock.withLock{
        tasks.ensure(token);require(sources().firstOrNull{it.id==source.id}==source){"音源已变化，请重新读取"}
      }}
      val candidate=if(kind==MusicSourceTaskKind.CHECK)imports.checkSource(source.id) else if(uri!=null)imports.prepareUpdateUri(source.id,uri) else imports.prepareUpdate(source.id,url)
      try {
        val bound=imports.bindTarget(candidate.id,source.id,token.generation)
        withContext(Dispatchers.IO){lock.withLock{
          tasks.ensure(token);require(sources().firstOrNull{it.id==source.id}==source){"音源已变化，请重新预览"}
          tasks.bindDigest(token,bound.sha256)
        }}
        bound
      }catch(error:Throwable){withContext(NonCancellable){imports.cancelCandidate(candidate.id)};throw error}
    }
  }
}
