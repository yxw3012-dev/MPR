package app.infinity.mpvz.music

import kotlinx.serialization.json.*
import kotlinx.serialization.encodeToString
import org.junit.Assert.*
import org.junit.Test

class MusicMediaIdentityTest {
  private val json=Json{ignoreUnknownKeys=true}
  private val song=OnlineSong("tx","song123","靛青宇宙","鸣潮先约电台、飞行雪绒",duration=147)
  @Test fun oldSongsRemainSongsAndMvIdentityIsSeparateAfterRestore(){
    val old=json.decodeFromString<OnlineSong>("""{"platform":"tx","id":"same","title":"title"}""")
    val mv=old.copy(kind="mv")
    assertEquals("tx:same",old.key);assertEquals("tx:mv:same",mv.key)
    assertEquals("mv",json.decodeFromString<OnlineSong>(json.encodeToString(mv)).kind)
  }
  @Test fun onlyScopedSongsWithOneUnambiguousIdentitySurvive() {
    val prefix = MusicTrackScope.prefix("tx", "a")
    val id = prefix + "song:123"
    val stable = "lxmusic://tx/123"
    val token = java.util.Base64.getUrlEncoder().withoutPadding().encodeToString(stable.toByteArray())
    for (uri in listOf(stable, "http://127.0.0.1:88/key/$token", "http://127.0.0.1:88/key/play/1/$token",
      "http://127.0.0.1:88/key/download/$token")) assertTrue(MusicTrackScope.validTrack(id, uri))
    for (uri in listOf("lxmusic://tx/mv:123", "lxmusic://tx/mv%3A123", "lxmusic://tx/mv%253A123",
      "lxmusic://wy/123", "lxmusic://tx/124", "lxmusic://tx/other%3A123"))
      assertFalse(MusicTrackScope.validTrack(id, uri))
    assertFalse(MusicTrackScope.validTrack(prefix + "mv:123", stable))
    assertFalse(MusicTrackScope.validTrack(prefix + "unknown:123", stable))
    assertTrue(MusicTrackScope.validTrack("local:mv:123", "file:///mv/test.mp3"))
    val plan = MusicSourcePlan(MusicResolutionHealth(), MusicUpstreams())
    val snapshot = MusicResolutionSnapshot(1, MusicOptions(), emptyList(), 1)
    for (kind in listOf("mv", "unknown"))
      assertTrue(plan.routes(song.copy(kind = kind), snapshot, setOf("tx"), true, null).isEmpty())
    assertTrue(plan.routes(song, snapshot, setOf("tx"), true, null).none { it.provider == MusicProvider.BILIBILI })
  }

  @Test fun mediaAddressesRemainFirstPartyAndUseHttps(){
    assertEquals("https://v.qq.com/a.mp4",MusicMediaUrl.secureUrl("http://v.qq.com/a.mp4","tx"))
    assertNull(MusicMediaUrl.secureUrl("https://qq.com.example.org/a.mp4","tx"))
    assertNull(MusicMediaUrl.secureUrl("https://name:password@v.qq.com/a.mp4","tx"))
    assertNull(MusicMediaUrl.secureUrl("https://v.qq.com:8443/a.mp4","tx"))
    assertNull(MusicMediaUrl.secureUrl("https://v.qq.com/a.mp4","wy"))
  }
  @Test fun accountQualityBatchDoesNotNeedSerialRequests(){
    val song=song.copy(raw=buildJsonObject { put("media_mid","song123song123") })
    val request=QqAccountPlaybackCodec.requestQualities(song,listOf("320k","128k"),"123","key","456")
    val param=request["req_0"]!!.jsonObject["param"]!!.jsonObject
    assertEquals(2,param["filename"]!!.jsonArray.size);assertEquals(2,param["songmid"]!!.jsonArray.size)
    val root=json.parseToJsonElement("""{"code":0,"req_0":{"code":0,"data":{"sip":["https://dl.stream.qqmusic.qq.com/"],"midurlinfo":[{"filename":"M800song123song123.mp3","result":100,"songmid":"song123","purl":""},{"filename":"M500song123song123.mp3","result":0,"songmid":"song123","purl":"full.mp3"}]}}}""").jsonObject
    val result=QqAccountPlaybackCodec.candidates(song,listOf("320k","128k"),root).first()
    assertEquals("128k",result.quality);assertTrue(result.url.endsWith("full.mp3"))
  }
  @Test fun verifiedPublisherAliasStillRequiresTheActualArtistAndVersion(){
    assertTrue(MusicAlternativeMatch.matches(song,"《鸣潮》飞行雪绒EP——《靛青宇宙》","《鸣潮》飞行雪绒EP——《靛青宇宙》",159.0))
    assertFalse(MusicAlternativeMatch.matches(song,"靛青宇宙","鸣潮 靛青宇宙",147.0))
    assertFalse(MusicAlternativeMatch.matches(song,"靛青宇宙","鸣潮 飞行雪绒 中文填词 靛青宇宙",151.0))
  }
}
