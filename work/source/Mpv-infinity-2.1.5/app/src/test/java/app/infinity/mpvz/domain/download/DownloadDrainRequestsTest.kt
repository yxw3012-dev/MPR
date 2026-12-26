package app.infinity.mpvz.domain.download

import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Test

class DownloadDrainRequestsTest {
  @Test fun lateStartAfterEmptyQueryReceivesAnotherDrainBeforeStop() = runBlocking {
    val requests=DownloadDrainRequests()
    requests.recordStart(10)
    var passes=0
    val stopped=mutableListOf<Int>()
    requests.drainUntilCurrent(drain={
      passes++
      // Simulate a row enqueued immediately after the service's final empty query.
      if(passes==1)requests.recordStart(11)
    },stopIfCurrent={stopped.add(it)})
    assertEquals(2,passes)
    assertEquals(listOf(11),stopped)
  }

  @Test fun stableStartDrainsExactlyOnce() = runBlocking {
    val requests=DownloadDrainRequests()
    requests.recordStart(20)
    var passes=0
    val stopped=mutableListOf<Int>()
    requests.drainUntilCurrent(drain={passes++},stopIfCurrent={stopped.add(it)})
    assertEquals(1,passes)
    assertEquals(listOf(20),stopped)
  }

  @Test fun repeatedStartsAreIteratedWithoutRecursiveGrowth() = runBlocking {
    val requests=DownloadDrainRequests()
    requests.recordStart(1)
    var passes=0
    val stopped=mutableListOf<Int>()
    requests.drainUntilCurrent(drain={
      passes++
      if(passes<1000)requests.recordStart(passes+1)
    },stopIfCurrent={stopped.add(it)})
    assertEquals(1000,passes)
    assertEquals(listOf(1000),stopped)
  }
}
