package app.infinity.mpvz.music

import kotlinx.serialization.json.*
import kotlinx.serialization.encodeToString
import org.junit.Assert.*
import org.junit.Test

class MusicMvPolicyTest {
  private val json=Json{ignoreUnknownKeys=true}
  private val song=OnlineSong("tx","song123","靛青宇宙","鸣潮先约电台、飞行雪绒",duration=147)
  @Test fun oldSongsRemainSongsAndMvIdentityIsSeparateAfterRestore(){
    val old=json.decodeFromString<OnlineSong>("""{"platform":"tx","id":"same","title":"title"}""")
    val mv=old.copy(kind="mv")
    assertEquals("tx:same",old.key);assertEquals("tx:mv:same",mv.key)
    assertEquals("mv",json.decodeFromString<OnlineSong>(json.encodeToString(mv)).kind)
  }
  @Test fun parsePlatformMetadataWithCorrectDurationUnits(){
    val wy=MusicMvCodec.item("wy",json.parseToJsonElement("""{"id":14541000,"name":"紫荆花盛开","duration":215000,"cover":"http://p1.music.126.net/a.jpg","artists":[{"name":"李荣浩"},{"name":"梁咏琪"}]}""").jsonObject)!!
    assertEquals(215,wy.duration);assertEquals("李荣浩、梁咏琪",wy.artist);assertEquals("mv",wy.kind);assertTrue(wy.cover.startsWith("https://"))
    val qq=MusicMvCodec.item("tx",json.parseToJsonElement("""{"vid":"abc123","name":"MV","duration":147,"singers":[{"name":"飞行雪绒"}]}""").jsonObject)!!
    assertEquals(147,qq.duration);assertEquals("飞行雪绒",qq.artist)
    val search=MusicMvCodec.item("tx",json.parseToJsonElement("""{"vid":"002Vy80p32XzSb","mvname":"靛青宇宙","duration":150,"singername":"鸣潮先约电台/飞行雪绒","pic":"http://y.gtimg.cn/mv.jpg"}""").jsonObject)!!
    assertEquals("靛青宇宙",search.title);assertEquals(150,search.duration);assertTrue(search.cover.startsWith("https://"))
  }
  @Test fun videoAddressesRemainFirstPartyAndUseHttps(){
    assertEquals("https://v.qq.com/a.mp4",MusicMvCodec.secureUrl("http://v.qq.com/a.mp4","tx"))
    assertNull(MusicMvCodec.secureUrl("https://qq.com.example.org/a.mp4","tx"))
    assertNull(MusicMvCodec.secureUrl("https://name:password@v.qq.com/a.mp4","tx"))
    assertNull(MusicMvCodec.secureUrl("https://v.qq.com:8443/a.mp4","tx"))
    assertNull(MusicMvCodec.secureUrl("https://v.qq.com/a.mp4","wy"))
  }
  @Test fun qqMvSelectsOnlySuccessfulMp4Resources(){
    val root=json.parseToJsonElement("""{"req_0":{"code":0,"data":{"abc":{"mp4":[{"code":1,"url":["https://v.qq.com/denied.mp4"]},{"code":0,"url":["https://evil.example/a","http://v.qq.com/mv.mp4"]}]}}}}""").jsonObject
    assertEquals("https://v.qq.com/mv.mp4",MusicMvCodec.qqUrls(root,"abc").first())
    assertThrows(MusicResolutionException::class.java){MusicMvCodec.qqUrls(root,"different")}
  }
  @Test fun accountQualityBatchDoesNotNeedSerialRequests(){
    val request=QqAccountPlaybackCodec.requestQualities(song,listOf("320k","128k"),"123","key","456")
    val param=request["req_0"]!!.jsonObject["param"]!!.jsonObject
    assertEquals(2,param["filename"]!!.jsonArray.size);assertEquals(2,param["songmid"]!!.jsonArray.size)
    val root=json.parseToJsonElement("""{"code":0,"req_0":{"code":0,"data":{"sip":["https://dl.stream.qqmusic.qq.com/"],"midurlinfo":[{"filename":"M800song123song123.mp3","result":100,"songmid":"song123","purl":""},{"filename":"M500song123song123.mp3","result":0,"songmid":"song123","purl":"full.mp3"}]}}}""").jsonObject
    val result=QqAccountPlaybackCodec.candidates(song,listOf("320k","128k"),root).first()
    assertEquals("128k",result.quality);assertTrue(result.url.endsWith("full.mp3"))
  }
  @Test fun qqCdnRootRequiresFilenameAndAuthorization(){
    val root=json.parseToJsonElement("""{"req_0":{"code":0,"data":{"abc":{"mp4":[{"code":0,"cn":"movie.f10.mp4","vkey":"test-authorization","url":["http://mv6.music.tc.qq.com/"]}]}}}}""").jsonObject
    assertEquals("https://mv6.music.tc.qq.com/movie.f10.mp4?vkey=test-authorization",MusicMvCodec.qqUrls(root,"abc").first())
    val missing=json.parseToJsonElement("""{"req_0":{"code":0,"data":{"abc":{"mp4":[{"code":0,"url":["https://mv6.music.tc.qq.com/"]}]}}}}""").jsonObject
    assertThrows(MusicResolutionException::class.java){MusicMvCodec.qqUrls(missing,"abc")}
  }
  @Test fun verifiedPublisherAliasStillRequiresTheActualArtistAndVersion(){
    assertTrue(MusicAlternativeMatch.matches(song,"《鸣潮》飞行雪绒EP——《靛青宇宙》","《鸣潮》飞行雪绒EP——《靛青宇宙》",159.0))
    assertFalse(MusicAlternativeMatch.matches(song,"靛青宇宙","鸣潮 靛青宇宙",147.0))
    assertFalse(MusicAlternativeMatch.matches(song,"靛青宇宙","鸣潮 飞行雪绒 中文填词 靛青宇宙",151.0))
  }
}
