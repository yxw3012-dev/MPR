package app.infinity.mpvz.music

import app.infinity.mpvz.domain.download.DownloadSources
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNull
import org.junit.Test

class MusicDownloadOwnershipTest {
  private val accountA = MusicTrackScope.trackId("bili", "alice", "song", "BV123:42")
  private val accountB = MusicTrackScope.trackId("bili", "bob", "song", "BV123:42")

  @Test fun persistedOwnerWinsAndDoesNotCollideAcrossAccounts() {
    val tagged = MusicDownloadOwnership.source(accountA)
    assertEquals(accountA, MusicDownloadOwnership.trackId(tagged, accountB))
    assertNotEquals(accountA, accountB)
    assertNotEquals(MusicDownloadOwnership.fileKey(accountA), MusicDownloadOwnership.fileKey(accountB))
  }

  @Test fun onlyExistingLegacyOwnershipCanBeRecovered() {
    assertEquals(accountA, MusicDownloadOwnership.trackId(DownloadSources.LINK, accountA))
    assertNull(MusicDownloadOwnership.trackId(DownloadSources.LINK))
    assertNull(MusicDownloadOwnership.trackId(DownloadSources.JELLYFIN, accountA))
    assertNull(MusicDownloadOwnership.trackId("online_music:broken", accountA))
  }
}
