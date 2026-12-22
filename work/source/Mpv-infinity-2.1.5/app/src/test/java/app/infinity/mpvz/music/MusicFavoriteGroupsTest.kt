/* SPDX-License-Identifier: AGPL-3.0-or-later */
package app.infinity.mpvz.music

import app.infinity.mpvz.integration.LocalAudioPolicy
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

  private fun row(platform:String,id:String,title:String,artist:String,seconds:Int=0,uid:String="1") =
    LocalAudioTrack(MusicTrackScope.trackId(platform,uid,"song",id),"lxmusic://$platform/$id",
      title,artist,seconds*1000L)

  private fun restored(rows:List<LocalAudioTrack>):LocalAudioSnapshot {
    val scopes=setOf("tx","wy","kg").map { MusicTrackScope.prefix(it,"1") }.toSet()
    val order=LocalAudioPolicy.orderedFavoriteTrackIds(rows,rows.map { it.id },scopes)
    return LocalAudioSnapshot(tracks=rows,favorites=order.toSet(),favoriteOrder=order,
      favoriteGroups=LocalAudioPolicy.favoriteRows(rows,order))
  }

  @Test fun screenshotTitlesCollapseWithoutAnyOnlineCatalog() {
    val rows=listOf(
      row("tx","a","12월의 기적 (十二月的奇迹)","EXO",273),
      row("kg","b","12월의 기적（十二月的奇迹）","EXO"),
      row("wy","11","1999","Charli xcx、Troye Sivan"),
      row("kg","d","1년 정거장 (1年停车场)","G-DRAGON"),
      row("wy","12","1년 정거장 (1年停车场)","G-DRAGON"),
      row("tx","f","Against the Tide (逆潮)","鸣潮先约电台、Forts、Obadiah Brown-Beach"),
      row("wy","13","Against the Tide (逆潮)","鸣潮先约电台 / Forts / Obadiah Brown-Beach"),
      row("kg","h","AIR","WINNER"),
      row("tx","i","All Falls Down","Alan Walker、Noah Cyrus、Digital Farm Animals",199),
      row("wy","14","All Falls Down\u200B","Alan Walker, Noah Cyrus, Digital Farm Animals",204)
    )
    val snapshot=restored(rows)
    assertEquals(10,snapshot.favorites.size)
    assertEquals(listOf(1,2,4,6,7,9).map { rows[it].id },snapshot.favoriteTracks().map { it.id })
    assertEquals(8,snapshot.favoriteGroups.size)
    assertEquals(6,snapshot.favoriteTracks().sortedBy { it.title }.size)
  }

  @Test fun samePlatformIdsDoNotPreventDisplayGroupingOrLeakOtherOwners() {
    val duplicates=(1..4).map { row("tx","id$it","All Falls Down","Alan Walker") }
    val hidden=row("tx","hidden","All Falls Down","Alan Walker",uid="2")
    val snapshot=restored(duplicates+hidden)
    assertEquals(duplicates.last(),snapshot.favoriteTracks().single())
    assertEquals(duplicates.map { it.id },snapshot.favoriteGroups[duplicates.last().id])
    assertFalse(hidden.id in snapshot.favorites)
    assertEquals(1,restored(duplicates.dropLast(1)).favoriteTracks().size)
  }

  @Test fun visualFoldDoesNotGrantPlaybackOrCollapseOtherVersions() {
    val a=row("tx","a","晴天","周杰伦")
    val b=row("kg","b","晴天","周杰伦")
    val other=listOf(b.copy(title="晴天 (Live)"),b.copy(artist="其他人"),b.copy(album="演唱会现场"))
    for (edition in other) assertEquals(2,restored(listOf(a,edition)).favoriteTracks().size)
    assertEquals(1,restored(listOf(a,b)).favoriteTracks().size)
    assertTrue(build(tx,kg.copy(duration=0)).linked(tx,5).isEmpty())
    assertTrue(build(tx,kg.copy(duration=290)).linked(tx,5).isEmpty())
  }

  @Test fun largeFavoriteListKeepsSourceRecordsAndQueueOrder() {
    val rows=(1..446).flatMap { i -> listOf(row("kg","k$i","曲目 $i","歌手"), row("wy","$i","曲目 $i","歌手",200)) }
    val snapshot=restored(rows)
    assertEquals(892,snapshot.favorites.size)
    assertEquals(rows.filterIndexed { index,_ -> index%2==1 },snapshot.favoriteTracks())
  }

  @Test fun sourceLabelFollowsWinningProviderAndClearsBetweenTickets() {
    val resolved=ResolvedMusic(tx,"https://example.invalid","account.wy","128k")
    assertEquals("网易云音乐",playbackPlatformName(resolved))
    assertEquals("QQ 音乐",playbackPlatformName(resolved.copy(source="account.tx")))
    assertEquals("酷狗音乐",playbackPlatformName(resolved.copy(source="script",song=kg)))
    assertNull(playbackPlatformName(null))
    assertNull(playbackPlatformName(resolved.copy(source="bilibili")))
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
