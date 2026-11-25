package app.infinity.mpvz.integration

import app.infinity.mpvz.music.musicSourcePlaybackHeaders
import kotlinx.serialization.json.*
import org.junit.Assert.*
import org.junit.Test

class MusicSourcePlaybackHeadersTest {
  @Test fun pluginRefererAndUserAgentReachPlaybackUnchanged(){
    val value=buildJsonObject{put("Referer","https://example.invalid/");put("User-Agent","Plugin Player")}
    assertEquals(mapOf("Referer" to "https://example.invalid/","User-Agent" to "Plugin Player"),musicSourcePlaybackHeaders(value))
    assertTrue(musicSourcePlaybackHeaders(null).isEmpty())
  }
  @Test fun connectionOverridesAndHeaderInjectionAreRejected(){
    for(key in listOf("Host","proxy-authorization","Range","Content-Length","Bad Header"))assertThrows(IllegalArgumentException::class.java){musicSourcePlaybackHeaders(buildJsonObject{put(key,"bad")})}
    assertThrows(IllegalArgumentException::class.java){musicSourcePlaybackHeaders(buildJsonObject{put("Referer","safe\r\nInjected: true")})}
  }
  @Test fun malformedOrOversizedHeadersAreRejected(){
    assertThrows(IllegalStateException::class.java){musicSourcePlaybackHeaders(buildJsonObject{put("Referer",1)})}
    assertThrows(IllegalArgumentException::class.java){musicSourcePlaybackHeaders(buildJsonObject{put("Referer","x".repeat(17*1024))})}
  }
}
