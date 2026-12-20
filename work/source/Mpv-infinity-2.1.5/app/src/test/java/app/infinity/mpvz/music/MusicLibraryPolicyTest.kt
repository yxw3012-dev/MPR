package app.infinity.mpvz.music

import app.infinity.mpvz.integration.LocalAudioPolicy
import org.junit.Assert.*
import org.junit.Test

class MusicLibraryPolicyTest {
  @Test fun nativeSonglistFindsBothStableIdsAndExistingUris(){
    val id="online:tx:owner:song:123";val uri="lxmusic://tx/123"
    val index=LocalAudioPolicy.playlistTrackIndex(mapOf(id to uri))
    assertEquals(id,index[id]);assertEquals(id,index[uri]);assertNull(index["missing"])
  }
  @Test fun localFileAndContentReferencesKeepTheirOriginalIdentity(){
    val index=LocalAudioPolicy.playlistTrackIndex(mapOf("local:file" to "file:///Music/A%20B.mp3","local:saf" to "content://provider/document/123"))
    assertEquals("local:file",index["/Music/A B.mp3"])
    assertEquals("local:saf",index["content://provider/document/123"])
    assertNull(index["content://other/document/123"])
  }
  @Test fun ambiguousAccountUrisNeverSelectAnotherOwnersTrack(){
    val first="online:tx:one:song:123";val second="online:tx:two:song:123"
    val index=LocalAudioPolicy.playlistTrackIndex(mapOf(first to "lxmusic://tx/123",second to "lxmusic://tx/123"))
    assertEquals(first,index[first]);assertEquals(second,index[second]);assertNull(index["lxmusic://tx/123"])
  }
  @Test fun videoFallbacksDoNotClaimOriginalLosslessQuality(){
    assertEquals("平台音质",resolvedMusicQualityLabel("fixture-script","platform"))
    assertEquals("B站音轨",resolvedMusicQualityLabel("bilibili","flac"))
  }
  @Test fun grantedLowerQualityIsPresentedInsteadOfPreferredQuality(){
    assertEquals("128 kbps",resolvedMusicQualityLabel("account.tx","128k"))
    assertEquals("320 kbps",resolvedMusicQualityLabel("account.tx","320k"))
    assertEquals("FLAC",resolvedMusicQualityLabel("account.wy","flac"))
  }
  @Test fun unknownPlatformQualityDoesNotInventBitrate(){
    assertEquals("平台音质",resolvedMusicQualityLabel("source","unknown"))
  }
  @Test fun actualCodecAndBitrateTakePriorityWithoutGuessingUnknownValues(){
    assertEquals("AAC 126 kbps",musicAudioFormatLabel("aac",125600))
    assertEquals("FLAC",musicAudioFormatLabel("flac",900000))
    assertEquals("PCM",musicAudioFormatLabel("pcm_s16le",1411200))
    assertEquals("MP3",musicAudioFormatLabel("mp3",0))
    assertNull(musicAudioFormatLabel(null,320000))
  }
}
