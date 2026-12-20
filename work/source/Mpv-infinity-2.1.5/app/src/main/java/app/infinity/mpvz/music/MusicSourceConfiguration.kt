/* SPDX-License-Identifier: AGPL-3.0-or-later */
package app.infinity.mpvz.music

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock

data class MusicOptionsPatch(val quality:String?=null,val autoSwitch:Boolean?=null,val downgrade:Boolean?=null,
  val crossPlatform:Boolean?=null,val attempts:Int?=null,val timeoutSeconds:Int?=null,val lockedSource:String?=null,val audioCacheMb:Int?=null,
  val officialPlayback:Boolean?=null,val scriptPlayback:Boolean?=null,val biliPlayback:Boolean?=null) {
  internal fun apply(old:MusicOptions)=old.copy(quality=quality ?: old.quality,autoSwitch=autoSwitch ?: old.autoSwitch,downgrade=downgrade ?: old.downgrade,
    crossPlatform=crossPlatform ?: old.crossPlatform,attempts=attempts ?: old.attempts,timeoutSeconds=timeoutSeconds ?: old.timeoutSeconds,
    lockedSource=lockedSource ?: old.lockedSource,audioCacheMb=audioCacheMb ?: old.audioCacheMb,
    playbackFamilies=old.playbackFamilies.run { copy(official=officialPlayback ?: official,scripts=scriptPlayback ?: scripts,bili=biliPlayback ?: bili) })
}
data class MusicSourceConfigurationState(val revision:Long,val options:MusicOptions,val sources:List<MusicSource>) {
  val lockedSourceNeedsAttention:Boolean get()=options.lockedSource.isNotBlank() && sources.none {
    it.id==options.lockedSource && it.enabled && runCatching{it.requireAuthorization()}.isSuccess
  }
}
/** A playback family is a network routing choice; toggling only it must not discard completed audio.
 * Every other config mutation keeps the previous cache isolation rule. */
internal fun MusicSourceConfigurationState.audioCacheRevisionAfter(
  previous:MusicSourceConfigurationState,previousCacheRevision:Long,
):Long = if (options.playbackFamilies != previous.options.playbackFamilies && sources == previous.sources &&
  options.copy(playbackFamilies=previous.options.playbackFamilies) == previous.options) previousCacheRevision else revision

class MusicSourceLockedException(val sourceId:String):IllegalStateException("此音源已固定，请明确确认解除固定后再停用或移除")
data class MusicSourceMutationResult(val changed:Boolean,val invalidatedWork:Boolean=false,
  val sourceRemoved:Boolean=false,val cleanupPending:Boolean=false)

/** Caller holds the shared repository lock for source commits. Options use patches or compare-and-set. */
internal class MusicSourceConfiguration(private val lock:Mutex,private val state:()->MusicSourceConfigurationState,
  private val persistAndPublish:(MusicSourceConfigurationState)->Unit) {
  private fun validate(value:MusicOptions,sources:List<MusicSource>) {
    require(value.quality in setOf("128k","320k","flac","flac24bit","hires")){"音质不支持"}
    require(value.attempts in 1..5 && value.timeoutSeconds in 5..30 && value.audioCacheMb in 0..1024){"音乐设置超出允许范围"}
    if(value.lockedSource.isNotBlank()) {
      requireMusicSourceId(value.lockedSource)
      val target=sources.firstOrNull{it.id==value.lockedSource} ?: error("固定音源不存在")
      require(target.enabled){"固定音源必须已授权并启用"};target.requireAuthorization()
    }
  }
  suspend fun patch(value:MusicOptionsPatch):MusicSourceConfigurationState=withContext(Dispatchers.IO){lock.withLock{
    val old=state();val options=value.apply(old.options);validate(options,old.sources)
    if(options==old.options)old else old.copy(revision=old.revision+1,options=options).also(persistAndPublish)
  }}
  suspend fun replace(value:MusicOptions,expectedRevision:Long?):MusicSourceConfigurationState=withContext(Dispatchers.IO){lock.withLock{
    require(expectedRevision!=null){"整份设置提交必须携带修订号；请改用字段更新"}
    val old=state();check(old.revision==expectedRevision){"音乐设置已变化，请重新读取后提交"};validate(value,old.sources)
    if(value==old.options)old else old.copy(revision=old.revision+1,options=value).also(persistAndPublish)
  }}
  fun requireUnlockLocked(id:String,unlock:Boolean) {
    if(state().options.lockedSource==id && !unlock)throw MusicSourceLockedException(id)
  }
  fun commitSourcesLocked(sources:List<MusicSource>,unlockId:String?=null):MusicSourceConfigurationState {
    val old=state()
    require(sources.map{it.id}.distinct().size==sources.size){"音源标识重复"}
    sources.forEach { requireMusicSourceId(it.id);if(it.enabled)it.requireAuthorization() }
    val fixed=old.options.lockedSource
    val previous=old.sources.firstOrNull{it.id==fixed};val next=sources.firstOrNull{it.id==fixed}
    val breaksLock=fixed.isNotBlank() && (next==null || previous?.enabled==true && !next.enabled)
    if(breaksLock && unlockId!=fixed)throw MusicSourceLockedException(fixed)
    val options=if(unlockId!=null && fixed==unlockId)old.options.copy(lockedSource="") else old.options
    if(sources==old.sources && options==old.options)return old
    return old.copy(revision=old.revision+1,options=options,sources=sources.toList()).also(persistAndPublish)
  }
}
