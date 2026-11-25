/* SPDX-License-Identifier: AGPL-3.0-or-later */
package app.infinity.mpvz.music

import java.io.File
import java.nio.file.Files
import kotlinx.coroutines.flow.*

internal object MusicSourceStoragePolicy {
  const val FILE_BYTES=2*1024*1024
  const val CANDIDATES=8
  const val CANDIDATE_BYTES=8L*1024*1024
  const val CANDIDATE_TTL=60*60_000L
  const val SOURCES=32
  const val INSTALLED_BYTES=64L*1024*1024
  const val MAINTENANCE_INTERVAL=15*60_000L
}

internal data class MusicSourceStorageLimits(val maxSources:Int=MusicSourceStoragePolicy.SOURCES,
  val maxBytes:Long=MusicSourceStoragePolicy.INSTALLED_BYTES)

data class MusicSourceStorageState(val installedCount:Int=0,val managedBytes:Long=0,
  val maxSources:Int=MusicSourceStoragePolicy.SOURCES,val maxBytes:Long=MusicSourceStoragePolicy.INSTALLED_BYTES,
  val pendingFiles:Int=0,val pendingSourceIds:Set<String> = emptySet(),val blockedEntries:Int=0,
  val requiresRestart:Boolean=false) {
  val overLimit:Boolean get()=installedCount>maxSources||managedBytes>maxBytes
}
data class MusicSourceCandidateStorageState(val candidates:Int=0,val managedBytes:Long=0,
  val pendingFiles:Int=0,val blockedEntries:Int=0)
data class MusicSourceCleanupResult(val installed:MusicSourceStorageState,val candidates:MusicSourceCandidateStorageState) {
  val cleanupPending:Boolean get()=installed.pendingFiles>0||installed.blockedEntries>0||installed.requiresRestart||
    candidates.pendingFiles>0||candidates.blockedEntries>0
}

/** Only app-owned direct paths are accepted. No recursive deletion or traversal through symlinks/junctions. */
internal fun musicSourceSafePath(root:File,file:File):File {
  val absolute=root.absoluteFile.normalize()
  // Android's /data/user/0 may alias /data/data. Trust the supplied app root, not links below it.
  require(!Files.isSymbolicLink(absolute.toPath())){"音源目录边界异常"}
  val target=file.absoluteFile.normalize()
  require(target.toPath().startsWith(absolute.toPath())){"音源文件越过私有目录边界"}
  val expected=absolute.canonicalFile.toPath().resolve(absolute.toPath().relativize(target.toPath())).normalize()
  require(target.canonicalFile.toPath()==expected){"音源文件越过私有目录边界"}
  var node:File?=target
  while(node!=null && node!=absolute){require(!Files.isSymbolicLink(node.toPath())){"音源路径含符号链接"};node=node.parentFile}
  return target
}

/** Caller holds the repository mutex on Dispatchers.IO for scans, reservations and commits. */
internal class MusicSourceStorage(private val directory:File,private val limits:MusicSourceStorageLimits=MusicSourceStorageLimits(),
  private val deleteFile:(File)->Boolean={it.delete()}) {
  private val mutable=MutableStateFlow(MusicSourceStorageState(maxSources=limits.maxSources,maxBytes=limits.maxBytes))
  val state:StateFlow<MusicSourceStorageState> = mutable.asStateFlow()
  private var uncertain=false
  private val legacy=Regex("([0-9a-f-]{36})\\.(?:js(?:\\.(?:bak|new|part))?|part|bak|new)")
  private val version=Regex("[a-f0-9]{64}\\.(?:js(?:\\.(?:bak|new|part))?|part)")
  private data class Entry(val file:File,val sourceId:String)
  private fun validId(value:String)=runCatching{requireMusicSourceId(value)}.isSuccess
  fun requireWritable(){check(!uncertain){"音源提交结果待恢复，请重启应用后再试"}}
  fun markUncertain(){uncertain=true;mutable.value=mutable.value.copy(requiresRestart=true)}
  fun <T> commit(block:()->T):T {
    requireWritable()
    return try{block()}catch(error:Throwable){markUncertain();throw error}
  }
  fun collect(sources:List<MusicSource>):MusicSourceStorageState {
    if(uncertain)return mutable.value.copy(installedCount=sources.size,requiresRestart=true).also{mutable.value=it}
    val entries=mutableListOf<Entry>();val directories=mutableListOf<Pair<File,String>>()
    var blocked=0
    fun safe(file:File)=runCatching{musicSourceSafePath(directory,file)}.isSuccess
    fun children(file:File):List<File> {
      if(!safe(file)){blocked++;return emptyList()}
      if(!file.exists())return emptyList()
      return file.listFiles()?.toList() ?: run{blocked++;emptyList()}
    }
    for(file in children(directory)) {
      if(file.name=="versions") {
        for(folder in children(file)) {
          if(!validId(folder.name)||!safe(folder)||!folder.isDirectory){blocked++;continue}
          directories+=folder to folder.name
          for(child in children(folder)) {
            if(version.matches(child.name)&&safe(child)&&child.isFile)entries+=Entry(child,folder.name) else blocked++
          }
        }
      }else {
        val id=legacy.matchEntire(file.name)?.groupValues?.get(1)
        if(id!=null&&validId(id)&&safe(file)&&file.isFile)entries+=Entry(file,id) else blocked++
      }
    }
    val keep=mutableSetOf<File>()
    var invalidReference=false
    for(source in sources)for(record in listOfNotNull(source,source.previousVersion)) {
      if(record.id!=source.id){blocked++;invalidReference=true;continue}
      try{keep+=musicSourceSafePath(directory,MusicSourceVersions.path(directory,record))}catch(_:Exception){blocked++;invalidReference=true}
    }
    if(invalidReference)return MusicSourceStorageState(sources.size,entries.sumOf{it.file.length()},limits.maxSources,limits.maxBytes,
      pendingFiles=entries.count{it.file.absoluteFile.normalize() !in keep},blockedEntries=blocked).also{mutable.value=it}
    var bytes=0L;var pending=0;val pendingIds=mutableSetOf<String>()
    for(entry in entries) {
      val file=entry.file
      if(file.absoluteFile.normalize() in keep)bytes+=file.length()
      else if(!runCatching{deleteFile(musicSourceSafePath(directory,file))||!file.exists()}.getOrDefault(false)) {
        pending++;pendingIds+=entry.sourceId;bytes+=file.length()
      }
    }
    for((folder,id) in directories)if(safe(folder) && folder.listFiles()?.isEmpty()==true) {
      if(!runCatching{deleteFile(folder)||!folder.exists()}.getOrDefault(false)){pending++;pendingIds+=id}
    }
    return MusicSourceStorageState(sources.size,bytes,limits.maxSources,limits.maxBytes,pending,pendingIds,blocked)
      .also{mutable.value=it}
  }
  /** Reserve exact missing immutable targets; no valid installed source is evicted to make room. */
  fun reserve(sources:List<MusicSource>,writes:List<Pair<File,Int>>,addingSource:Boolean=false) {
    requireWritable()
    val status=collect(sources)
    require(status.blockedEntries==0){"音源目录含无法安全处理的条目，请先处理存储状态"}
    require(!addingSource || sources.size<limits.maxSources){"已达到音源数量上限（${limits.maxSources}）"}
    var additional=0L
    for((file,size) in writes.distinctBy{it.first.absolutePath}) {
      require(size in 1..MusicSourceStoragePolicy.FILE_BYTES){"音源文件大小无效"}
      val safe=musicSourceSafePath(directory,file)
      if(!safe.exists())additional+=size
    }
    require(status.managedBytes+additional<=limits.maxBytes){"音源存储达到上限，请移除不再使用的音源或重试清理"}
  }
}
