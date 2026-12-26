package app.infinity.mpvz.domain.download

/**
 * Main-thread service start handshake. Every delivered Android start ID must receive a
 * queue observation; never let an older drain stop the service after a newer start.
 */
internal class DownloadDrainRequests {
  private var latestStartId:Int?=null

  fun recordStart(startId:Int){latestStartId=startId}

  suspend fun drainUntilCurrent(drain:suspend ()->Unit, stopIfCurrent:(Int)->Unit) {
    while(true){
      val startId=checkNotNull(latestStartId)
      drain()
      // A start delivered while drain was suspended may have inserted a later row.
      if(startId!=latestStartId)continue
      // Android also checks for a start registered by the OS but not yet delivered.
      stopIfCurrent(startId)
      return
    }
  }
}
