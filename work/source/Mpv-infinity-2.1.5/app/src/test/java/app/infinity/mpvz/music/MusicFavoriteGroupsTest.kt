/* SPDX-License-Identifier: AGPL-3.0-or-later */
package app.infinity.mpvz.music

import app.infinity.mpvz.integration.LocalAudioPolicy
import com.mediaspace.prototype.LocalAudioSnapshot
import com.mediaspace.prototype.LocalAudioTrack
import fi.iki.elonen.NanoHTTPD
import java.io.File
import java.lang.reflect.Proxy
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import org.junit.Assert.*
import org.junit.Test

class MusicFavoriteGroupsTest {
  // JVM fixtures use ASCII IDs and do not depend on the Android Uri implementation.
  private val OnlineSong.fixtureUri: String get() = "lxmusic://$platform/$id"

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

  @Test fun pairedTitleJoinsOriginalAndTranslationInAnyOrder() {
    val a=tx.copy(title="12월의 기적（十二月的奇迹）",artist="EXO",duration=275)
    val b=wy.copy(title="12월의 기적",artist="EXO",duration=274)
    val c=kg.copy(title="十二月的奇迹",artist="exo",duration=276)
    assertEquals(mapOf("wy" to b,"kg" to c),build(c,a,b).linked(a,5))
    assertTrue(build(b,c).rows.isEmpty())
    val snapshot=restored(listOf(row("kg","a",c.title,c.artist,276),
      row("wy","1",b.title,b.artist,274),row("tx","c",a.title,a.artist,275)))
    assertEquals(1,snapshot.favoriteTracks().size)
    assertEquals(3,snapshot.favorites.size)
  }

  @Test fun doNotGuessBetweenVersionsOrUnrelatedRecordings() {
    val song=tx.copy(title="삐딱하게 (Crooked)",artist="G-DRAGON")
    val english=wy.copy(title="Crooked",artist="G-DRAGON")
    assertEquals(2,build(song,english).rows.size)
    for (other in listOf(english.copy(artist="另一位"),english.copy(album="English Version"),
        english.copy(duration=0),english.copy(duration=280),english.copy(title="Crooked (Live)"))) {
      assertTrue(MusicFavoriteGroups.displayRows(listOf("a" to song,"b" to other)).isEmpty())
    }
    assertTrue(build(song,english,kg.copy(artist="G-DRAGON",title="다른 노래 (Crooked)")).rows.isEmpty())
    for (suffix in listOf("English Version","Live","Remix","feat. A","Korean Ver.","中文版")) {
      assertTrue(build(tx.copy(title="晴天 ($suffix)"),wy).rows.isEmpty())
    }
  }

  @Test fun refuseToMixExplicitLanguageEditions() {
    val a=tx.copy(title="Miracles in December (十二月的奇迹)",album="Korean Ver.")
    val b=wy.copy(title="十二月的奇迹",album="Chinese Ver.")
    assertTrue(build(a,b).rows.isEmpty())
    assertTrue(build(a,b.copy(title=a.title)).rows.isEmpty())
  }

  @Test fun incompleteThirdSourceDoesNotSplitVerifiedPair() {
    val a=tx.copy(title="Azure (天蓝)",artist="A、B",duration=202)
    val b=wy.copy(title="azure",artist="B / A",duration=201)
    val c=kg.copy(title="Azure",artist="A、B",duration=0)
    val group=build(a,b,c)
    assertEquals(3,group.family(c,5).size)
    assertEquals(listOf(b),group.routePeers(a,5))
    assertTrue(group.routePeers(c,5).isEmpty())
    assertTrue(group.family(c,6).isEmpty())
    assertTrue(group.linked(c,5).isEmpty())
    val snapshot=restored(listOf(row("tx","a",a.title,a.artist,202),row("wy","1",b.title,b.artist,201),
      row("kg","hash",c.title,c.artist)))
    assertEquals(1,snapshot.favoriteTracks().size)
    assertEquals(202000L,snapshot.favoriteTracks().single().durationMs)
    val ids=snapshot.favoriteOrder
    assertEquals(listOf(ids[1]),snapshot.favoriteQueue(ids,ids[1]))
    assertEquals(1,snapshot.filteredFavorites("天蓝 b").size)
    assertTrue(snapshot.filteredFavorites("not-found").isEmpty())
    assertEquals(2,restored(listOf(row("tx","a","Azure","A",200),row("wy","1","Azure","A",260))).favoriteTracks().size)
  }

  @Test fun routeHistoryRequiresTimingOnBothSides() {
    val list = kg.copy(title="Sample",artist="A",duration=0)
    val search = wy.copy(title="Sample",artist="A",duration=254)
    val known = list.copy(duration=254)
    val third = tx.copy(title="Sample",artist="A",duration=253)
    val partial = build(list,search,third)
    assertEquals(3,partial.family(list,5).size)
    assertTrue(partial.routePeers(list,5).isEmpty())
    assertEquals(listOf(third),partial.routePeers(search,5))
    assertEquals(listOf(search),partial.routePeers(third,5))
    assertTrue(partial.routePeers(known,5).isEmpty())
    assertEquals(listOf(search),build(known,search).routePeers(known,5))
    assertTrue(build(known,search).routePeers(known,6).isEmpty())
    for (other in listOf(search.copy(artist="B"),search.copy(title="Sample (Cover)"),
        search.copy(title="Sample (Live)"),search.copy(album="伴奏"),search.copy(duration=260))) {
      assertTrue(build(known,other).routePeers(known,5).isEmpty())
    }
    assertEquals(MusicPlaybackMemory.key("a",list),MusicPlaybackMemory.key("a",known))
    assertNotEquals(MusicPlaybackMemory.key("a",list),MusicPlaybackMemory.key("a",search))
    assertNotEquals(MusicPlaybackMemory.key("a",list),MusicPlaybackMemory.key("b",list))
  }

  @Test fun temporaryLinkRequiresUnchangedRecordingEvidence() {
    var now = 0L
    val state = MusicResolutionState({ now }, { now })
    val snapshot = state.snapshot({ MusicOptions() }, { emptyList() }, { 5L })
    val song = kg.copy(title="Sample",artist="A",duration=254)
    val value = ResolvedMusic(song,"https://example.invalid/sample","mock","128k",
      expiresAtMillis=60000L)
    val saved = state.remember(song,snapshot,value)
    assertEquals(saved,state.cached(song,snapshot))
    for (other in listOf(song.copy(duration=0),song.copy(artist="B"),song.copy(album="Live"),
        song.copy(title="Sample (Cover)"),song.copy(platform="wy"))) {
      assertNull(state.cached(other,snapshot))
    }
    assertNull(state.cached(song,snapshot,playback=false))
    assertNull(state.cached(song,snapshot.copy(accountRevision=6)))
    now = 45000L
    assertNull(state.cached(song,snapshot))
    val scope = MusicAudioCacheScope("a",1,"128k",false)
    assertNotEquals(scope.fileKey(song.fixtureUri),scope.fileKey(wy.fixtureUri))
    assertNotEquals(scope.fileKey(song.fixtureUri),scope.copy(accountEpoch="b").fileKey(song.fixtureUri))
    assertNull(scope.copy(locked=true).fileKey(song.fixtureUri))
    assertFalse(scope.allowsCapture(song,value.copy(song=wy)))
  }

  @Test fun cancelledOrFailedTicketCannotPublishToRetry() {
    val requests = MusicPlaybackRequests()
    val old = requests.select(kg.fixtureUri)
    old.failed(MusicFailureKind.NETWORK,MusicLayer.PLAYER)
    val retry = requests.select(kg.fixtureUri,manualRetry=true)
    assertNull(retry.failure)
    assertFalse(requests.ifCurrent(old) { fail("stale callback") })
    requests.cancel(old)
    assertTrue(requests.ifCurrent(retry) { retry.run.played=true })
    requests.cancel(retry)
    assertFalse(requests.ifCurrent(retry) { fail("cancelled callback") })
  }

  @Test fun effectiveEvidenceChangesWithoutChangingTheListItem() {
    val list = kg.copy(title="Fixture",artist="A",album="",duration=0)
    val search = wy.copy(title="Fixture",artist="A",album="Studio",duration=254)
    val state = MusicResolutionState({ 0L }, { 0L })
    val snapshot = state.snapshot({ MusicOptions() }, { emptyList() }, { 5L })
      .copy(groups=build(list,search))
    val frozen = requireNotNull(snapshot.groups).context(list,5)
    assertEquals(254,frozen.metadata.duration)
    assertTrue(frozen.peers.isEmpty())
    val value = ResolvedMusic(search,"https://example.invalid/mock","mock","128k",expiresAtMillis=60000L)
    val saved = state.remember(list,snapshot,value,context=frozen)
    assertEquals(saved,state.cached(list,snapshot,context=frozen))
    for (other in listOf(build(list),build(list,search.copy(duration=256)),
        build(list,search.copy(id="456")),build(list,search.copy(album="伴奏")))) {
      assertNull(state.cached(list,snapshot,context=other.context(list,5)))
    }
    assertNull(state.cached(search,snapshot,context=frozen))
    assertEquals(254,frozen.metadata.duration)
    assertEquals(0,list.duration)
  }

  @Test fun albumOnlyVersionsCannotShareHistoryOrTiming() {
    for (label in listOf("重录版","清唱版","慢放版","Live","Cover","伴奏","Sped Up")) {
      val other = wy.copy(album=label,duration=tx.duration)
      assertTrue(build(tx,other).context(tx,5).linked.isEmpty())
      val missing = tx.copy(duration=0)
      assertEquals(0,build(missing,other).context(missing,5).metadata.duration)
    }
  }

  @Test fun legacyFeedbackNeedsConfirmationAndManualBindingSurvives() {
    val key = MusicPlaybackMemory.key("epoch",kg)
    val oldKey = key.replaceFirst("song-routes-v2.","song-routes-v1.")
    val manual = VideoPart("BV123:1")
    val ambiguous = VideoPart("BV456:1")
    val old = SongRoutes(bound=manual,preferred=ambiguous,denied=setOf(VideoPart("BV789:1")),
      recent=listOf(PlayedRoute("kg","mock","v1")))
    val store = mutableMapOf(oldKey to Json.encodeToString(old))
    val memory = MusicPlaybackMemory(store::get) { k,v -> store[k]=v }
    assertEquals(SongRoutes(bound=manual,denied=old.denied),memory.get(key))
    assertFalse(store.containsKey(key))
    memory.change(key) { it.feedback(ambiguous,true) }
    assertEquals(ambiguous,memory.get(key).preferred)
    assertEquals(Json.encodeToString(old),store[oldKey])
    assertEquals(SongRoutes(),memory.get(MusicPlaybackMemory.key("other",kg)))
  }

  @Test fun publicationChecksBothTicketAndConfiguration() {
    val requests = MusicPlaybackRequests()
    val state = MusicResolutionState()
    val first = requests.select(kg.fixtureUri)
    val retry = requests.select(kg.fixtureUri,manualRetry=true)
    var updates = 0
    assertFalse(requests.publishCurrent(first,state,0L) { updates++ })
    assertTrue(requests.publishCurrent(retry,state,0L) { updates++ })
    state.change()
    assertFalse(requests.publishCurrent(retry,state,0L) { updates++ })
    requests.cancel(retry)
    assertFalse(requests.publishCurrent(retry,state,1L) { updates++ })
    assertEquals(1,updates)
  }

  @Test fun localProxyRejectsRetiredUrlAndReopenedCacheRejectsTruncation() {
    val root = java.nio.file.Files.createTempDirectory("mpr-fixture").toFile()
    try {
      val bytes = ByteArray(512) { it.toByte() }
      val downloads = File(root,"user.bin").apply { writeBytes(bytes) }
      val directory = File(root,"auto")
      fun cache() = MusicAudioCache(directory,{ 1000L }) { 4096L }
      val admission = MusicCacheAdmission()
      val writer = cache()
      writer.capture(kg.fixtureUri,bytes.inputStream(),bytes.size.toLong(),admission).use { it.readBytes() }
      admission.decide(true)
      val file = requireNotNull(cache().find(kg.fixtureUri))
      assertNull(cache().find(wy.fixtureUri))
      val backend = object : MusicProxyBackend {
        override val requests = MusicPlaybackRequests()
        override fun song(identity: String) = listOf(kg,wy).firstOrNull { it.fixtureUri == identity }
        override suspend fun prepare(request: MusicProxyRequest): MusicProxyMedia {
          val local = requireNotNull(cache().find(request.song.fixtureUri))
          return MusicProxyMedia(MusicPlayingSource(request.trace,local=local))
        }
        override fun selected(request: MusicProxyRequest, source: MusicPlayingSource) = Unit
        override fun failed(error: Throwable) { throw error }
      }
      val proxy = MusicMediaProxy(backend)
      fun get(ticket: MusicPlaybackRequests.Ticket): Int {
        val url = proxy.url(ticket.identity,ticket)
        val session = Proxy.newProxyInstance(javaClass.classLoader,
          arrayOf(NanoHTTPD.IHTTPSession::class.java)) { _,method,_ ->
          when (method.name) {
            "getMethod" -> NanoHTTPD.Method.GET
            "getUri" -> "/" + url.substringAfter("://").substringAfter("/")
            "getHeaders","getParameters" -> emptyMap<String,String>()
            else -> error(method.name)
          }
        } as NanoHTTPD.IHTTPSession
        return proxy.serve(session).use { response ->
          if (response.status.requestStatus == 200) assertArrayEquals(bytes,response.data.readBytes())
          response.status.requestStatus
        }
      }
      val list = backend.requests.select(kg.fixtureUri)
      assertEquals(200,get(list))
      val search = backend.requests.select(wy.fixtureUri)
      assertEquals(410,get(list))
      backend.requests.cancel(search)
      file.writeBytes(bytes.copyOf(256))
      assertNull(cache().find(kg.fixtureUri))
      assertFalse(file.exists())
      assertTrue(validMusicDownload(downloads,512L))
      downloads.writeBytes(bytes.copyOf(256))
      assertFalse(validMusicDownload(downloads,512L))
      assertTrue(downloads.exists())
    } finally { root.deleteRecursively() }
  }

  @Test fun partialEvidenceOnlyQualifiesForInteraction() {
    val source=kg.copy(duration=0)
    assertFalse(MusicRecordingMatch.video(source,"周杰伦《晴天》","周杰伦《晴天》",269.0).accepted)
    assertEquals("preview-duration",MusicRecordingMatch.candidate(source,"周杰伦《晴天》","周杰伦《晴天》",269.0).reason)
    assertFalse(MusicRecordingMatch.candidate(source,"其他人《晴天》","其他人《晴天》",269.0).accepted)
    assertFalse(MusicRecordingMatch.candidate(source,"周杰伦《晴天》翻唱","周杰伦《晴天》翻唱",269.0).accepted)
    assertEquals("preview-artist",MusicRecordingMatch.candidate(tx,"晴天","晴天 晴天 晴天",269.0).reason)
    assertTrue(MusicRecordingMatch.candidate(tx.copy(title="Azure (天蓝)"),"周杰伦《天蓝》","周杰伦《天蓝》",269.0).accepted)
  }

  @Test fun sharedFeedbackRespectsRejectionsAndConflicts() {
    val part=VideoPart("BV123:4")
    val peer=SongRoutes(preferred=part)
    assertEquals(part,SongRoutes().withPeers(listOf(peer)).preferred)
    assertNull(SongRoutes(denied=setOf(part)).withPeers(listOf(peer)).preferred)
    assertNull(SongRoutes().withPeers(listOf(peer,SongRoutes(preferred=VideoPart("BV321:5")))).preferred)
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
