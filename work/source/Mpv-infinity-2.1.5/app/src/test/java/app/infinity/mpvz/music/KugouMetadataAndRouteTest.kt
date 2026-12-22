/* SPDX-License-Identifier: AGPL-3.0-or-later */
package app.infinity.mpvz.music

import kotlinx.serialization.json.*
import org.junit.Assert.*
import org.junit.Test

class KugouMetadataAndRouteTest {
  private val hash="1234567890abcdef1234567890abcdef"
  private fun row(json:String) = Json.parseToJsonElement(json).jsonObject
  private val nested=row("""{"songname":"样本","authors":[{"author_name":"甲"},{"author_name":"乙"}],"duration":0,
    "audio_info":{"hash":"$hash","timelength":"215000"},"album_info":{"album_name":"专辑"}}""")

  @Test fun nativeMetadataAndLegacyFavorite() {
    val song=requireNotNull(KugouSongMetadata.normalize(nested,true))
    assertEquals(hash,song.id)
    assertEquals("甲、乙",song.artist)
    assertEquals("专辑",song.album)
    assertEquals(215,song.duration)
    val restored=KugouSongMetadata.restore(song.copy(duration=0,artist=""))
    assertEquals(song,restored)
    assertEquals(215,AccountSongMetadata.merge(song,song.copy(duration=0)).duration)
    assertEquals(0,KugouSongMetadata.restore(song.copy(id="other",duration=0)).duration)
  }

  @Test fun legacyHashWithIndependentIdAndDurationUnits() {
    val raw=row("""{"hash":"$hash","id":"backend-3","duration_ms":9800}""")
    val basic=OnlineSong("kg",hash,"Song","Artist",raw=raw)
    assertEquals(9,KugouSongMetadata.restore(basic).duration)
    assertEquals(0,KugouSongMetadata.restore(basic.copy(id="other")).duration)
    assertEquals(193,KugouSongMetadata.restore(basic.copy(raw=row("""{"hash":"$hash","TimeLength":"03:13"}"""))).duration)
  }

  @Test fun sdkKeepsAudioIdAndHash() {
    val song=requireNotNull(KugouSongMetadata.normalize(row("""{"songmid":123,"hash":"$hash","interval":"03:35","singer":"乙","name":"原名 - Live"}"""),false))
    assertEquals("123",song.id)
    assertEquals(hash,KugouSongMetadata.hash(song.raw))
    assertEquals(215,song.duration)
    assertEquals("原名 - Live",song.title)
  }

  @Test fun handlesDurationUnitsAndMissingMetadata() {
    for (duration in listOf("215","215000","215.0")) {
      val song=requireNotNull(KugouSongMetadata.normalize(row("""{"song_hash":"$hash","filename":"歌手 - 歌名","duration":"$duration"}"""),true))
      assertEquals(215,song.duration)
      assertEquals("歌名",song.title)
      assertEquals("歌手",song.artist)
    }
    assertNull(KugouSongMetadata.normalize(row("""{"name":"missing"}"""),true))
    assertEquals(0,KugouSongMetadata.normalize(row("""{"hash":"$hash","duration":{}}"""),true)?.duration)
  }

  @Test fun exportPublicKugouIdentityOnly() {
    val trace=MusicPlaybackTrace()
    trace.identify(requireNotNull(KugouSongMetadata.normalize(nested,true)))
    val report=trace.report(MusicResult.FAILED).safeForDiagnosticExport()
    assertEquals(hash,report.catalogId)
    assertEquals("样本",report.title)
    assertEquals("甲、乙",report.artist)
    assertEquals(215,report.durationSec)
    assertEquals("",diagnosticSongId("kg","search"))
    assertEquals("",diagnosticSongId("kg","https://example.invalid"))
  }

  private val song=OnlineSong("tx","one","一")
  private val qq=MusicRoute(MusicProvider.ACCOUNT,MusicResolutionRoute("tx","account.tx","1","128k"),100,"test")
  private val wy=MusicRoute(MusicProvider.ACCOUNT,MusicResolutionRoute("wy","account.wy","1","128k"),97,"test")
  private val script=MusicRoute(MusicProvider.SCRIPT,MusicResolutionRoute("tx","test","digest","128k"),90,"test")
  private var now=0L
  private val history=SongRouteHistory { now }
  private fun order(target:OnlineSong=song,revision:Long=1,first:MusicRoute=qq) =
    mutableListOf(first,wy).also { history.prioritize(target,emptyMap(),revision,it) }

  @Test fun accountDenialIsScopedAndExpires() {
    history.failed(song,qq,1,MusicResolutionException(MusicFailureKind.PERMISSION,"test",businessCode="104003"))
    assertEquals(listOf(wy,qq),order())
    assertEquals(qq,order(song.copy(id="two")).first())
    assertEquals(qq,order(revision=2).first())
    val higher=qq.copy(key=qq.key.copy(quality="320k"))
    assertEquals(higher,order(first=higher).first())
    now=300000
    assertEquals(qq,order().first())
  }

  @Test fun linkedDenialClearsOnGrant() {
    val other=OnlineSong("wy","two","一")
    val linked=mapOf("wy" to other)
    history.failed(other,wy,1,MusicResolutionException(MusicFailureKind.PERMISSION,"test",businessCode="-110"))
    val routes=mutableListOf(wy,qq)
    history.prioritize(song,linked,1,routes)
    assertEquals(listOf(qq,wy),routes)
    history.granted(other,wy,1)
    routes.reverse()
    history.prioritize(song,linked,1,routes)
    assertEquals(wy,routes.first())
  }

  @Test fun scriptErrorsAreTemporaryAndNeverRemoveOnlyChoice() {
    history.failed(song,script,1,MusicResolutionException(MusicFailureKind.NOT_FOUND,"test"))
    assertEquals(listOf(wy,script),order(first=script))
    val only=mutableListOf(script)
    history.prioritize(song,emptyMap(),1,only)
    assertEquals(script,only.single())
    now=60000
    assertEquals(script,order(first=script).first())
    history.failed(song,qq,1,MusicResolutionException(MusicFailureKind.NETWORK,"test"))
    assertEquals(qq,order().first())
  }
}
