/* SPDX-License-Identifier: AGPL-3.0-or-later */
package app.infinity.mpvz.music

import kotlinx.coroutines.*
import kotlinx.serialization.json.*
import okhttp3.Interceptor
import okhttp3.MediaType
import okhttp3.OkHttpClient
import okhttp3.Protocol
import okhttp3.Response
import okhttp3.ResponseBody
import okio.Buffer
import okio.BufferedSource
import okio.ForwardingSource
import okio.buffer
import org.junit.Assert.*
import org.junit.Test
import java.util.concurrent.ConcurrentLinkedQueue
import java.util.concurrent.CountDownLatch
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit

/** Real-shaped anonymous catalog fixtures. No external HTTP, accounts or media grants. */
class P165OriginalLookupRegressionTest {
    private val json=Json
    private val duetTitle="罗生门"
    private val followTitle="罗生门（Follow）"
    private val directTitle="独立原唱测试"
    private val wuTitle="我们俩"
    private val qqWu="003MASv802hpJ7"
    private val qqDuet="004O5mMp1lfqW5"
    private val qqFollowFixture="00FollowFixture"
    private val wuId=85571L
    private val duetId=33471531L
    private val followId=1456890009L
    private val directId=99002222L
    private val qqDirect="00DirectFixture"
    private val directArtist="甲歌手/乙歌手"
    private val wuArtist="郭顶"
    private val duetArtist="麦浚龙/谢安琪"
    private val followArtist="梨冻紧/Wiz_H张子豪"

    private fun artist(name:String)=buildJsonArray { name.split("/").forEach { add(buildJsonObject{put("name",it)}) } }
    private fun wy(id:Long,title:String,singer:String,album:String,seconds:Long,ref:Boolean=false)=buildJsonObject{
        put("id",id); put("name",title); put("ar",artist(singer)); put("dt",seconds*1000)
        put("originCoverType",1)
        put("al",buildJsonObject{put("id",11);put("name",album);put("picUrl","https://fixture.invalid/cover")})
        put("privilege", buildJsonObject{put("id",id);put("st",-100);put("pl",0)})
        if(ref)put("originSongSimpleData",buildJsonObject{
            put("songId",id);put("name",title);put("artists",artist(singer));put("albumMeta",buildJsonObject{put("name",album)})
        })
    }
    private fun qq(mid:String,title:String,singer:String,album:String,seconds:Int,pay:Int)=buildJsonObject{
        put("id",33888);put("mid",mid);put("name",title);put("title",title);put("singer",artist(singer));put("status",0)
        put("album",buildJsonObject{put("name",album);put("mid","00ALBUMMOCK1")});put("interval",seconds)
        put("file",buildJsonObject{put("media_mid",mid);put("size_320mp3",1111)})
        put("pay",buildJsonObject{put("pay_play",pay)})
    }
    private fun hint(mid:String,title:String,singer:String)=buildJsonObject { put("mid",mid);put("name",title);put("singer",singer) }
    private data class Probe(val path:String,val thread:String)
    private fun fixture(query:String,io:CoroutineDispatcher,seen:ConcurrentLinkedQueue<Probe>,
                        pay:Int=0, delayedBatches:CountDownLatch?=null, failedSibling:String?=null, siblingNeeded:Boolean=false,
                        truncatedHint:Boolean=false, missingDetail:Boolean=false, omitOriginalFlag:Boolean=false):OriginalMetadata{
        val netease = when(query){
            wuTitle->wy(wuId,wuTitle,wuArtist,"微微",193,true)
            followTitle->wy(followId,followTitle,followArtist,"罗生门（Follow）",212,true)
            directTitle->wy(directId,directTitle,directArtist,"初版专辑",207).let {
                if(omitOriginalFlag) JsonObject(it.filterKeys{key->key!="originCoverType"}) else it
            }
            else->wy(duetId,duetTitle,duetArtist,"Addendum",262)
        }
        val mid=when(query){wuTitle->qqWu;followTitle->qqFollowFixture;directTitle->qqDirect;else->qqDuet}
        val singer=when(query){wuTitle->wuArtist;followTitle->followArtist;directTitle->directArtist;else->duetArtist}
        val album=when(query){wuTitle->"微微";followTitle->"罗生门（Follow）";directTitle->"初版专辑";else->"Addendum"}
        val duration=when(query){wuTitle->193;followTitle->212;directTitle->207;else->262}
        val competitors=if(delayedBatches!=null)(1..6).map{"00AltFixture${it}"} else listOfNotNull(failedSibling)
        val anonymous=OkHttpClient.Builder().followRedirects(false).followSslRedirects(false)
            .addInterceptor(Interceptor { chain->
                val request=chain.request()
                val url=request.url
                assertNull(request.header("Cookie"));assertNull(request.header("Authorization"))
                var status=200
                val response=when(url.encodedPath){
                    "/api/cloudsearch/pc"->buildJsonObject{
                        assertEquals(query,url.queryParameter("s"))
                        put("code",200); put("result",buildJsonObject{
                            put("songCount",if(query==wuTitle||query==duetTitle)2 else 1)
                            put("songs",buildJsonArray {
                                add(if(query==wuTitle)JsonObject(netease.filterKeys{it!="originSongSimpleData"}) else netease)
                                if(query==wuTitle)add(buildJsonObject {
                                    wy(99223311L,wuTitle,"翻唱测试","覆盖专辑",194).forEach{(key,value)->put(key,value)}
                                    put("originCoverType",2)
                                    put("originSongSimpleData",netease.getValue("originSongSimpleData"))
                                })
                                if(query==duetTitle)add(wy(followId,followTitle,followArtist,"罗生门（Follow）",212))
                            })
                        })
                    }
                    "/api/v3/song/detail"->buildJsonObject{
                        put("code",200);put("songs",buildJsonArray{add(netease)})
                        put("privileges",buildJsonArray{add(netease.getValue("privilege"))})
                    }
                    "/splcloud/fcgi-bin/smartbox_new.fcg"->buildJsonObject{
                        put("code",0);put("data",buildJsonObject{
                            put("song",buildJsonObject{
                                put("count",1+competitors.size+(if(query==duetTitle)1 else 0)+(if(truncatedHint)1 else 0))
                                put("itemlist",buildJsonArray {
                                    add(hint(mid,query,singer))
                                    if(query==duetTitle)add(hint("00DifferentMix2",duetTitle,"艾比利"))
                                    competitors.forEach {
                                        add(hint(it,query,if(siblingNeeded || delayedBatches!=null)singer else "另一位歌手"))
                                    }
                                })
                            })
                        })
                    }
                    "/cgi-bin/musicu.fcg"-> {
                        val payload=json.parseToJsonElement(requireNotNull(url.queryParameter("data"))).jsonObject
                        assertTrue(payload.size<=5)
                        val detail=payload.values.first().jsonObject.getValue("method").jsonPrimitive.content=="get_song_detail_yqq"
                        if(detail && failedSibling!=null && payload.values.any{
                            it.jsonObject.getValue("param").jsonObject["song_mid"]?.jsonPrimitive?.content==failedSibling
                        }) status=503
                        if(detail && delayedBatches!=null){
                            delayedBatches.countDown()
                            // Without bounded concurrent batches, the first one times out here
                            // waiting for the second, without involving a real network or service.
                            if(!delayedBatches.await(4,TimeUnit.SECONDS)) throw java.io.IOException("batch guard")
                        }
                        buildJsonObject{
                            put("code",0)
                            payload.forEach{(key,value)->
                                val params=value.jsonObject.getValue("param").jsonObject
                                val id=params.getValue(if(detail)"song_mid" else "songmid").jsonPrimitive.content
                                put(key,buildJsonObject{
                                    put("code",0);put("data",buildJsonObject{
                                        if(detail) {
                                            if(!missingDetail)put("track_info",qq(id,query,
                                                if(id!=mid)"另一位歌手" else if(query==directTitle)"乙歌手/甲歌手" else singer,
                                                if(id==mid)album else "合集",duration,pay))
                                        } else {put("versionList",JsonArray(emptyList()));put("extras",JsonArray(emptyList()))}
                                    })
                                })
                            }
                        }
                    }
                    else->error(url.encodedPath)
                }.toString()
                val bytes=Buffer().writeUtf8(response)
                val stream=object:ForwardingSource(bytes){
                    override fun read(sink:Buffer,byteCount:Long):Long{
                        seen.add(Probe(url.encodedPath,Thread.currentThread().name))
                        return super.read(sink,byteCount)
                    }
                }.buffer()
                Response.Builder().request(request).protocol(Protocol.HTTP_1_1).code(status).message("fixture")
                    .body(object:ResponseBody(){
                        override fun contentType():MediaType?=null
                        override fun contentLength():Long=response.toByteArray().size.toLong()
                        override fun source():BufferedSource=stream
                    }).build()
            }).build()
        return OriginalMetadata(json,{p,raw->
            OnlineSong(p,raw.getValue("songmid").jsonPrimitive.content,raw.getValue("name").jsonPrimitive.content,
                raw.getValue("singer").jsonPrimitive.content,raw.getValue("albumName").jsonPrimitive.content,raw=raw)
        },client=anonymous,ioDispatcher=io)
    }

    @Test fun explicitAllDoesNotDependOnPlaybackPreferenceOrExpandDisabledSingleScope(){
        assertTrue(originalLookupAllowed("all",false))
        for(p in listOf("wy","tx")){
            assertFalse(originalLookupAllowed(p,false))
            assertTrue(originalLookupAllowed(p,true))
        }
        for(p in listOf("kg","bili","bad")){
            assertFalse(originalLookupAllowed(p,true))
            assertFalse(originalLookupAllowed(p,false))
        }
    }

    @Test fun exactWumenLiaUsesBodyIoAndKeepsOnlyEligibleQqAction(){
        Executors.newSingleThreadExecutor{Thread(it,"original-fake-main")}.asCoroutineDispatcher().use{caller->
            Executors.newFixedThreadPool(2){Thread(it,"original-body-io")}.asCoroutineDispatcher().use{io->
                val observed=ConcurrentLinkedQueue<Probe>()
                val found=runBlocking(caller){fixture(wuTitle,io,observed).resolve(wuTitle,"all")}
                assertEquals(OriginalRecording(wuTitle,wuArtist),found?.recording)
                assertEquals(listOf("tx:$qqWu"),found?.songs?.map{it.key})
                val metadata=requireNotNull(found).metadataOnly.single()
                assertEquals("wy:85571",metadata.song.key)
                assertEquals(wuArtist,metadata.song.artist)
                assertEquals(OriginalAvailability.UNAVAILABLE,metadata.availability)
                assertTrue(observed.size>=4)
                assertTrue(observed.all{it.thread.startsWith("original-body-io")})
            }
        }
    }

    @Test fun confirmationWithoutAnEligibleNativeSourceCannotMasqueradeAsPlayback() = runBlocking<Unit> {
        val result=fixture(wuTitle,Dispatchers.IO,ConcurrentLinkedQueue(),pay=1).resolve(wuTitle,"all")
        assertEquals(OriginalRecording(wuTitle,wuArtist),result?.recording)
        assertTrue(result!!.songs.isEmpty())
        assertEquals(setOf("wy:85571","tx:$qqWu"),result.metadataOnly.map{it.song.key}.toSet())
        assertTrue(result.metadataOnly.all{it.availability==OriginalAvailability.UNAVAILABLE})
    }

    @Test fun exactOriginalSourceKeepsItsIdentityWithoutBecomingPlayable() = runBlocking<Unit> {
        val observed=ConcurrentLinkedQueue<Probe>()
        val match=requireNotNull(fixture(wuTitle,Dispatchers.IO,observed).resolve(wuTitle,"all"))
        val cover=OnlineSong("wy","99223311",wuTitle,"翻唱测试")
        val sameName=OnlineSong("tx","00OtherWork1",wuTitle,"同名歌曲歌手")
        val wy=match.metadataOnly.single().song
        val qq=match.songs.single()
        val ui=OriginalUi(1L,wuTitle,"all",match.songs,match.portrait,metadataOnly=match.metadataOnly)
        assertEquals(listOf(wy.key,qq.key),ui.sourceOptions.map{it.song.key})
        assertEquals(qq.key,ui.current.key)
        assertTrue(ui.canPlayCurrent)
        assertEquals(setOf(qq.key),ui.keys)
        val rows=listOf(cover,wy,sameName,qq)
        assertEquals(listOf(qq,cover,sameName),ui.queue(rows))
        val selected=ui.copy(chosen="wy").withNativeRows(rows)
        assertEquals("wy:85571",selected.current.key)
        assertFalse(selected.canPlayCurrent)
        assertTrue(selected.keys.isEmpty())
        assertEquals(rows,selected.queue(rows))
        val qqOnly=requireNotNull(fixture(wuTitle,Dispatchers.IO,observed).resolve(wuTitle,"tx"))
        assertTrue(qqOnly.metadataOnly.isEmpty())
    }

    @Test fun officialOriginalFlagPlusIndependentFullDetailsCanConfirmASeparateRecording() = runBlocking<Unit> {
        val seen=ConcurrentLinkedQueue<Probe>()
        val found=fixture(directTitle,Dispatchers.IO,seen).resolve(directTitle,"all")
        assertEquals("tx:$qqDirect",found?.songs?.single()?.key)
        assertEquals("wy:$directId",found?.metadataOnly?.single()?.song?.key)
        assertEquals(OriginalAvailability.UNAVAILABLE,found?.metadataOnly?.single()?.availability)
        for(parameter in listOf("partialList","missingDetail","missingFlag")) {
            val unresolved=fixture(directTitle,Dispatchers.IO,ConcurrentLinkedQueue(),
                truncatedHint=parameter=="partialList",missingDetail=parameter=="missingDetail",
                omitOriginalFlag=parameter=="missingFlag").resolve(directTitle,"all")
            assertNull(parameter,unresolved)
        }
    }

    @Test fun bareTitleDoesNotPromoteFollowAndKeepsCompetingOriginalsDistinct() = runBlocking<Unit> {
        val uncertain=fixture(duetTitle,Dispatchers.IO,ConcurrentLinkedQueue()).resolve(duetTitle,"all")
        assertNull(uncertain)
        val explicit=fixture(followTitle,Dispatchers.IO,ConcurrentLinkedQueue()).resolve(followTitle,"all")
        assertEquals(OriginalRecording(followTitle,followArtist),explicit?.recording)
        assertEquals(listOf("tx:$qqFollowFixture"),explicit?.songs?.map{it.key})
        assertTrue(explicit?.songs.orEmpty().none{it.id==qqDuet || it.artist==duetArtist})
    }

    @Test fun stalledFirstDetailBatchDoesNotPreventTheSecondFromStarting() = runBlocking<Unit> {
        val barrier=CountDownLatch(2)
        val result=withTimeout(8000){fixture(wuTitle,Dispatchers.IO,ConcurrentLinkedQueue(),delayedBatches=barrier)
            .resolve(wuTitle,"all")}
        assertEquals(0L,barrier.count)
        assertEquals(listOf("tx:$qqWu"),result?.songs?.map{it.key})
    }

    @Test fun irrelevantSiblingFailureDoesNotEraseACompletePrimaryMatch() = runBlocking<Unit> {
        val sibling="00OfflineCoverFixture"
        val irrelevant=fixture(wuTitle,Dispatchers.IO,ConcurrentLinkedQueue(),failedSibling=sibling).resolve(wuTitle,"all")
        assertEquals(listOf("tx:$qqWu"),irrelevant?.songs?.map{it.key})
        val necessary=fixture(wuTitle,Dispatchers.IO,ConcurrentLinkedQueue(),failedSibling=sibling,siblingNeeded=true)
        val fail=runCatching{necessary.resolve(wuTitle,"all")}.exceptionOrNull()
        assertTrue(fail is java.io.IOException)
    }

    @Test fun ordinaryPartialFailuresAreNotReportedAsAConfirmedEmptyCatalog(){
        val empty=MusicPage(emptyList(),false)
        val incomplete=empty.copy(warnings=listOf("fixture unavailable"))
        assertFalse(empty.incompleteWithoutResults)
        assertTrue(incomplete.incompleteWithoutResults)
        assertFalse(incomplete.copy(songs=listOf(OnlineSong("wy","85571",wuTitle,wuArtist))).incompleteWithoutResults)
    }
}
