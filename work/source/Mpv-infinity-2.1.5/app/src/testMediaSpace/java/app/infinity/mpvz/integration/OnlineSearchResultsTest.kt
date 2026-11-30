package app.infinity.mpvz.integration

import com.mediaspace.prototype.OnlinePageData
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Test

class OnlineSearchResultsTest {
  @Test fun appendingAPageKeepsEarlierTracksAndEntitiesInOrder() {
    val first = OnlinePageData(
      tracks = listOf("track1", "track2"),
      entities = listOf("artist1", "album1"),
      more = true,
    )
    val second = first.appendSearchResults(listOf("track2", "track3"), listOf("artist1", "album2"), false)
    assertEquals(listOf("track1", "track2", "track3"), second.tracks)
    assertEquals(listOf("artist1", "album1", "album2"), second.entities)
    assertFalse(second.more)
  }
}
