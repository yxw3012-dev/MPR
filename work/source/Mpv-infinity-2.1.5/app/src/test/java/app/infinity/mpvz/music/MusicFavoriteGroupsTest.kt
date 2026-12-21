/* SPDX-License-Identifier: AGPL-3.0-or-later */
package app.infinity.mpvz.music

import com.mediaspace.prototype.LocalAudioSnapshot
import com.mediaspace.prototype.LocalAudioTrack
import org.junit.Assert.*
import org.junit.Test

class MusicFavoriteGroupsTest {
  private val tx = OnlineSong("tx","a","晴天","周杰伦","叶惠美",duration=269)
  private val wy = tx.copy(platform="wy",id="123",title=" 晴天 ",album="精选",duration=272)
  private val kg = tx.copy(platform="kg",id="hash",duration=270)
  private fun build(vararg songs: OnlineSong) = MusicFavoriteGroups.build(5L,
    songs.map { "online:"+it.key to it })

  @Test fun projectionRetainsOriginalTracksAndOrdering() {
    val songs=listOf(kg,wy,tx)
    val groups=build(kg,wy,tx)
    val rows=songs.map { LocalAudioTrack("online:"+it.key,it.key,it.title,it.artist,it.duration*1000L) }
    val local=LocalAudioTrack("local","file:///local","晴天","周杰伦",269000)
    val order=listOf(rows.first().id,local.id,rows[1].id,rows.last().id)
    val snapshot=LocalAudioSnapshot(tracks=rows+local,favoriteOrder=order,favorites=order.toSet(),favoriteGroups=groups.rows)
    assertEquals(listOf(rows.last(),local),snapshot.favoriteTracks())
    assertEquals(4,snapshot.favorites.size)
    assertEquals(listOf(rows.first(),local),snapshot.copy(favorites=order.take(2).toSet()).favoriteTracks())
    assertEquals(mapOf("wy" to wy,"kg" to kg),groups.linked(tx,5))
    assertTrue(groups.linked(tx,6).isEmpty())
    assertTrue(groups.linked(tx.copy(title="变更"),5).isEmpty())
  }

  @Test fun normalizeWidthAndSingerDelimitersButKeepVersions() {
    val a=tx.copy(title="ＡＢＣ",artist="甲 / 乙")
    val b=wy.copy(title="abc",artist="甲、乙")
    assertEquals(2,build(a,b).rows.size)
    for (other in listOf(wy.copy(title="晴天 (Live)"),wy.copy(artist="其他人"),
        wy.copy(album="现场演唱会"),wy.copy(album="伴奏"),wy.copy(duration=0),
        wy.copy(duration=273),wy.copy(kind="video"),wy.copy(platform="bili"))) {
      assertTrue(build(tx,other).rows.isEmpty())
    }
    assertTrue(build(tx.copy(artist=""),wy.copy(artist="")).rows.isEmpty())
  }

  @Test fun rejectAmbiguousCandidatesAndTransitiveChains() {
    assertTrue(build(tx,wy,tx.copy(id="b")).rows.isEmpty())
    assertTrue(build(tx,wy,kg.copy(duration=266)).rows.isEmpty())
    assertEquals(2,build(tx,tx,wy).rows.size)
  }

  private fun routes(options:MusicOptions=MusicOptions(),playback:Boolean=true,
      accounts:Set<String> = setOf("tx","wy"),exclude:Set<String> = emptySet()) =
    MusicSourcePlan(MusicResolutionHealth(),MusicUpstreams()).routes(kg,
      MusicResolutionSnapshot(1,options,emptyList(),5),accounts,playback,null,exclude,setOf("tx","wy"))

  @Test fun linkedRoutesRequireCredentialsAndRespectExclusions() {
    assertEquals(setOf("account.tx","account.wy"),routes().map { it.source }.toSet())
    assertEquals("account.wy",routes(accounts=setOf("wy")).single().source)
    assertEquals("account.tx",routes(exclude=setOf("account.wy")).single().source)
    assertTrue(routes(accounts=emptySet()).isEmpty())
  }

  @Test fun disabledFamiliesAndDownloadsCannotActivateLinkedRoutes() {
    assertTrue(routes(MusicOptions(crossPlatform=false)).isEmpty())
    assertTrue(routes(MusicOptions(autoSwitch=false)).isEmpty())
    assertTrue(routes(MusicOptions(playbackFamilies=MusicPlaybackFamilies(false,false,false))).isEmpty())
    assertTrue(routes(playback=false).isEmpty())
  }
}
