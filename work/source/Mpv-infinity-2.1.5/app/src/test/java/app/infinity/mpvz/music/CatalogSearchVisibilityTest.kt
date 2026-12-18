package app.infinity.mpvz.music

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class CatalogSearchVisibilityTest {
  @Test fun retiredProvidersStayAvailableForExistingTrackResolution() {
    for (platform in listOf("kw", "mg")) {
      assertTrue(platform in musicPlatforms)
      assertFalse(platform in musicSearchPlatforms)
      assertFalse(platform in musicSearchTargets("all"))
      assertEquals(musicSearchTargets("all"), musicSearchTargets(platform))
      assertEquals(listOf(platform), musicSearchTargets(platform, forResolution = true))
    }
    assertEquals(listOf("wy", "tx", "kg", "bili"), musicSearchTargets("all"))
  }

  @Test fun neteaseArtworkUsesBoundedSecureVariantWithoutChangingOtherOrigins() {
    assertEquals("https://p2.music.126.net/pic.jpg?param=500y500",
      MusicArtworkCachePolicy.requestUrl("http://p2.music.126.net/pic.jpg"))
    assertEquals("https://p1.music.126.net/pic.jpg?x=one&param=200y200",
      MusicArtworkCachePolicy.requestUrl("//p1.music.126.net/pic.jpg?x=one&param=200y200"))
    assertEquals("http://p1.music.126.net.example.com/pic.jpg",
      MusicArtworkCachePolicy.requestUrl("http://p1.music.126.net.example.com/pic.jpg"))
    assertEquals("http://p2.music.126.net@other.example/pic.jpg",
      MusicArtworkCachePolicy.requestUrl("http://p2.music.126.net@other.example/pic.jpg"))
    assertEquals("https://img1.kuwo.cn/example.jpg",
      MusicArtworkCachePolicy.requestUrl("https://img1.kuwo.cn/example.jpg"))
  }
}
