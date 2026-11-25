/* SPDX-License-Identifier: AGPL-3.0-or-later */
package app.infinity.mpvz.music

import java.io.File
import java.io.FileOutputStream
import java.math.BigInteger
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.CancellationException

enum class MusicSourceVersionChange { IDENTICAL, NEWER, OLDER, SAME_VERSION_CHANGED, UNKNOWN }

/** Strict SemVer only. Build metadata does not participate in precedence. */
internal fun musicSourceVersionChange(old:MusicSource,candidate:MusicSourceCandidate):MusicSourceVersionChange {
  if(old.digest==candidate.sha256)return MusicSourceVersionChange.IDENTICAL
  if(old.version==candidate.version && old.version!="未声明")return MusicSourceVersionChange.SAME_VERSION_CHANGED
  fun parse(value:String):Pair<List<BigInteger>,List<String>>? {
    if(value.length>100)return null
    val m=Regex("(0|[1-9][0-9]*)\\.(0|[1-9][0-9]*)\\.(0|[1-9][0-9]*)(?:-([0-9A-Za-z-]+(?:\\.[0-9A-Za-z-]+)*))?(?:\\+[0-9A-Za-z-]+(?:\\.[0-9A-Za-z-]+)*)?").matchEntire(value) ?: return null
    val pre=m.groupValues[4].takeIf{it.isNotEmpty()}?.split('.') ?: emptyList()
    if(pre.any{it.all(Char::isDigit)&&it.length>1&&it.startsWith('0')})return null
    return (1..3).map{m.groupValues[it].toBigInteger()} to pre
  }
  val a=parse(old.version) ?: return MusicSourceVersionChange.UNKNOWN
  val b=parse(candidate.version) ?: return MusicSourceVersionChange.UNKNOWN
  var comparison=0
  for(i in 0..2)if(comparison==0)comparison=b.first[i].compareTo(a.first[i])
  if(comparison==0) {
    if(a.second.isEmpty()!=b.second.isEmpty())comparison=if(b.second.isEmpty())1 else -1
    else {
      for(i in 0 until minOf(a.second.size,b.second.size)) {
        val x=b.second[i];val y=a.second[i]
        comparison=when {
          x.all(Char::isDigit)&&y.all(Char::isDigit)->x.toBigInteger().compareTo(y.toBigInteger())
          x.all(Char::isDigit)!=y.all(Char::isDigit)->if(x.all(Char::isDigit))-1 else 1
          else->x.compareTo(y)
        }
        if(comparison!=0)break
      }
      if(comparison==0)comparison=b.second.size.compareTo(a.second.size)
    }
  }
  return when {comparison>0->MusicSourceVersionChange.NEWER;comparison<0->MusicSourceVersionChange.OLDER;else->MusicSourceVersionChange.SAME_VERSION_CHANGED}
}

/** Immutable bytes are prepared first. The existing atomic configuration commit is the sole active pointer. */
internal class MusicSourceVersions(private val directory:File,val storage:MusicSourceStorage=MusicSourceStorage(directory)) {
  fun file(source:MusicSource):File=musicSourceSafePath(directory,path(directory,source))
  companion object {
  fun path(directory:File,source:MusicSource):File {
    requireMusicSourceId(source.id)
    if(!source.versionedFile)return File(directory,"${source.id}.js")
    require(source.digest.matches(Regex("[a-f0-9]{64}"))){"版本摘要无效"}
    return File(directory,"versions/${source.id}/${source.digest}.js")
  }
  }
  suspend fun read(source:MusicSource):ByteArray = file(source).inputStream().use {
    readMusicSourceBytes(it).also{bytes->
      strictMusicSourceText(bytes)
      require(source.digest.isBlank()||musicSourceDigest(bytes)==source.digest){"已安装文件与登记摘要不一致"}
    }
  }
  suspend fun prepare(source:MusicSource,bytes:ByteArray):MusicSource {
    require(musicSourceDigest(bytes)==source.digest){"版本内容不一致"}
    val version=source.copy(versionedFile=true,previousVersion=null)
    val target=file(version)
    if(target.exists()){require(read(version).contentEquals(bytes));return version}
    check(target.parentFile!!.isDirectory||target.parentFile!!.mkdirs()){"无法创建版本目录"}
    val part=File(target.parentFile,"${source.digest}.part")
    try {
      FileOutputStream(part).use{it.write(bytes);it.flush();it.fd.sync()}
      currentCoroutineContext().ensureActive()
      check(part.renameTo(target)){"无法保存版本文件"}
    }finally{part.delete()}
    return version
  }
  /** Startup repairs metadata only; never initializes JS or revives a revoked grant. */
  suspend fun recover(source:MusicSource):MusicSource {
    suspend fun valid(block:suspend()->Unit):Boolean=try{block();true}catch(e:CancellationException){throw e}catch(_:Exception){false}
    var result=source
    if(source.versionedFile && !valid{read(source)})
      result=result.copy(enabled=false,status="版本文件缺失或损坏，请恢复版本或重新导入")
    val previous=result.previousVersion
    if(previous!=null && (previous.id!=source.id || previous.previousVersion!=null ||
        !valid{previous.requireAuthorization();read(previous)}))result=result.copy(previousVersion=null)
    if(runCatching{result.requireAuthorization()}.isFailure)result=result.copy(previousVersion=null)
    return result
  }
}
