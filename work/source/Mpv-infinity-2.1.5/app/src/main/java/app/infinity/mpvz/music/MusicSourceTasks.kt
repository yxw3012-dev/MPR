/* SPDX-License-Identifier: AGPL-3.0-or-later */
package app.infinity.mpvz.music

import java.util.UUID
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.*

enum class MusicSourceTaskKind { IMPORT_FILE, IMPORT_URL, CHECK, UPDATE_PREVIEW, INSTALL, INITIALIZE, UPDATE_ACTIVATE, ROLLBACK }
enum class MusicSourceTaskPhase { RUNNING, COMPLETED, FAILED, CANCELLED }
data class MusicSourceTaskState(val id:String,val sourceId:String?,val digest:String?,val kind:MusicSourceTaskKind,
  val generation:Long,val phase:MusicSourceTaskPhase)

/** Separate from playback jobs: publishing configuration cannot cancel its own management commit. */
internal class MusicSourceTasks {
  internal data class Token(val id:String,val sourceId:String?,val generation:Long)
  private data class Active(val token:Token,val kind:MusicSourceTaskKind,val job:Job,var committed:Boolean=false)
  private val active=linkedMapOf<String,Active>()
  private val generations=mutableMapOf<String,Long>()
  private val barriers=mutableMapOf<String,Long>()
  private val rows=linkedMapOf<String,MusicSourceTaskState>()
  private val mutable=MutableStateFlow<List<MusicSourceTaskState>>(emptyList())
  val states:StateFlow<List<MusicSourceTaskState>> = mutable.asStateFlow()
  @Synchronized fun generation(id:String)=generations[id] ?: 0L
  @Synchronized fun blocked(id:String)=id in barriers
  @Synchronized fun ensureGeneration(id:String,expected:Long) {
    check(!blocked(id) && generation(id)==expected) { "音源管理状态已变化，请重新预览" }
  }
  @Synchronized fun ensure(token:Token) {
    if(active[token.id]?.token!=token)throw CancellationException("音源管理任务已取消或被替代")
    token.sourceId?.let { if(blocked(it) || generation(it)!=token.generation)throw CancellationException("音源管理状态已变化") }
  }
  @Synchronized fun bindDigest(token:Token,digest:String) {
    ensure(token);rows[token.id]=rows.getValue(token.id).copy(digest=digest);publish()
  }
  private fun publish() {
    while(rows.size>24) {
      val old=rows.entries.firstOrNull{it.key !in active} ?: break
      rows.remove(old.key)
    }
    mutable.value=rows.values.toList()
  }
  private fun finishLocked(id:String,phase:MusicSourceTaskPhase) {
    active.remove(id);rows[id]?.let { rows[id]=it.copy(phase=phase) };publish()
  }
  /** Cancellation and publication share this boundary: after commit, cancel reports false. */
  @Synchronized fun <T> commit(token:Token,block:()->T):T {
    ensure(token);active.getValue(token.id).job.ensureActive()
    val result=block()
    active.getValue(token.id).committed=true
    rows[token.id]=rows.getValue(token.id).copy(phase=MusicSourceTaskPhase.COMPLETED);publish()
    return result
  }
  fun cancel(id:String):Boolean {
    requireMusicSourceId(id)
    val job=synchronized(this) { active[id]?.takeIf{!it.committed}?.job?.also { finishLocked(id,MusicSourceTaskPhase.CANCELLED) } } ?: return false
    job.cancel(CancellationException("音源管理任务已取消"));return true
  }
  /** Block execution before disk persistence/publication; cancellation happens outside the monitor. */
  fun quiesce(id:String):Long {
    requireMusicSourceId(id)
    val (generation,jobs)=synchronized(this) {
      val next=generation(id)+1;generations[id]=next;barriers[id]=next
      val targets=active.values.filter{it.token.sourceId==id && !it.committed}
      targets.forEach{finishLocked(it.token.id,MusicSourceTaskPhase.CANCELLED)}
      next to targets.map{it.job}
    }
    jobs.forEach{it.cancel(CancellationException("音源已停用、撤销授权或移除"))}
    return generation
  }
  @Synchronized fun release(id:String,generation:Long) { if(barriers[id]==generation)barriers.remove(id) }

  suspend fun <T> run(kind:MusicSourceTaskKind,sourceId:String?=null,digest:String?=null,
    onDiscard:suspend(T)->Unit={},block:suspend(Token)->T):T = coroutineScope {
    sourceId?.let(::requireMusicSourceId)
    val job=currentCoroutineContext().job
    val (token,old)=synchronized(this@MusicSourceTasks) {
      sourceId?.let { check(!blocked(it)){"音源正在停止，请稍后重试"} }
      val prior=active.values.firstOrNull{sourceId!=null && it.token.sourceId==sourceId && it.kind==kind}
      if(prior!=null)finishLocked(prior.token.id,MusicSourceTaskPhase.CANCELLED)
      require(active.size<8){"音源管理任务已满，请先取消旧任务"}
      val token=Token(UUID.randomUUID().toString(),sourceId,sourceId?.let(::generation) ?: 0)
      active[token.id]=Active(token,kind,job)
      rows[token.id]=MusicSourceTaskState(token.id,sourceId,digest,kind,token.generation,MusicSourceTaskPhase.RUNNING);publish()
      token to prior?.job
    }
    old?.cancel(CancellationException("音源管理任务已被新操作替代"))
    var obtained=false;var result:T?=null
    try {
      val value=block(token);result=value;obtained=true
      currentCoroutineContext().ensureActive()
      synchronized(this@MusicSourceTasks) { if(active[token.id]?.committed!=true)ensure(token);finishLocked(token.id,MusicSourceTaskPhase.COMPLETED) }
      value
    } catch(error:Throwable) {
      if(obtained)withContext(NonCancellable+Dispatchers.IO) {
        @Suppress("UNCHECKED_CAST")
        try{onDiscard(result as T)}catch(cleanup:Throwable){error.addSuppressed(cleanup)}
      }
      synchronized(this@MusicSourceTasks) {
        if(active.containsKey(token.id))finishLocked(token.id,if(active[token.id]?.committed==true)MusicSourceTaskPhase.COMPLETED else if(error is CancellationException)MusicSourceTaskPhase.CANCELLED else MusicSourceTaskPhase.FAILED)
      }
      throw error
    }
  }
}

internal fun requireMusicSourceId(id:String) {
  require(runCatching{UUID.fromString(id).toString()==id}.getOrDefault(false)){"音源或任务标识无效"}
}
