package com.mediaspace.prototype

import androidx.compose.runtime.*

internal enum class TransferStatus(val label:String) { WAITING("等待中"), RUNNING("下载中"), PAUSED("已暂停"), FAILED("下载失败"), DONE("已完成") }
internal class DownloadTask(val songId:Int,val localImport:Boolean=false) {
  private var actualStatus by mutableStateOf(if(localImport)TransferStatus.DONE else TransferStatus.WAITING)
  var onStatus:((TransferStatus,TransferStatus)->Unit)?=null
  var status:TransferStatus
    get()=actualStatus
    set(value){val handler=onStatus;if(handler!=null&&value!=actualStatus)handler(actualStatus,value) else actualStatus=value}
  fun projectStatus(value:TransferStatus){actualStatus=value}
  var progress by mutableFloatStateOf(if(localImport)1f else 0f)
  var heartRevealed by mutableStateOf(false)
  var failureReason by mutableStateOf<String?>(null)
}
internal class TransferState(val connected:Boolean=false) {
  var onRemove:((Set<Int>)->Unit)?=null
  var onDownload:((Collection<Int>)->Unit)?=null
  var pickFiles:(()->Unit)?=null
  var pickFolder:(()->Unit)?=null
  var openTasks:()->Unit={}
  // One chronological collection includes local additions and in-flight/completed downloads.
  val tasks=mutableStateListOf<DownloadTask>()
  val localIds=mutableStateListOf(11,12,13)
  private fun archive(ids:Collection<Int>){ids.filter{it in onlineTrackIds&&it !in localIds}.forEach{localIds.add(it)}}
  fun addLocal(ids:Collection<Int>){
    archive(ids)
    ids.filter{it in onlineTrackIds}.forEach { id ->
      val existing=tasks.firstOrNull{it.songId==id}
      if(existing==null)tasks.add(0,DownloadTask(id,true))
      else {existing.progress=1f;existing.status=TransferStatus.DONE}
    }
  }
  fun enqueue(ids:Collection<Int>){if(connected){onDownload?.invoke(ids);return};ids.distinct().filter{it in onlineTrackIds&&tasks.none{t->t.songId==it}}.forEach{tasks.add(0,DownloadTask(it))}}
  fun removeRecords(ids:Set<Int>){if(connected){onRemove?.invoke(ids);return};tasks.removeAll{it.songId in ids}}
  fun tick() {
    if(connected)return
    val task=tasks.firstOrNull{it.status==TransferStatus.RUNNING}
      ?:tasks.lastOrNull{it.status==TransferStatus.WAITING}?.also{it.status=TransferStatus.RUNNING}
      ?:return
    task.progress=(task.progress+.005f).coerceAtMost(1f)
    if(task.progress>=1f){task.status=TransferStatus.DONE;archive(listOf(task.songId))}
  }
}
internal val LocalTransfers=staticCompositionLocalOf<TransferState>{error("TransferState missing")}
