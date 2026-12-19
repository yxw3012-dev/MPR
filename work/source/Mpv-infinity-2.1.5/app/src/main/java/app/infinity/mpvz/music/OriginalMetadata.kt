/* SPDX-License-Identifier: AGPL-3.0-or-later */
package app.infinity.mpvz.music

import app.infinity.mpvz.network.awaitResponse
import kotlinx.coroutines.*
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit
import kotlinx.serialization.json.*
import okhttp3.HttpUrl.Companion.toHttpUrl
import okhttp3.OkHttpClient
import okhttp3.Request
import org.jsoup.parser.Parser
import java.io.ByteArrayOutputStream
import java.io.IOException
import java.text.Normalizer
import java.util.Locale
import java.util.concurrent.TimeUnit

/**
 * Anonymous catalog metadata only. Never imports account headers, follows redirects, or resolves
 * audio. Platform failures propagate to the independent resolver; they are not negative evidence.
 */
internal class OriginalMetadata(
    private val json: Json,
    private val normalize: (String, JsonObject) -> OnlineSong?,
    private val allowVersionRelations: Boolean = true,
    private val client: OkHttpClient = OkHttpClient.Builder().callTimeout(6, TimeUnit.SECONDS)
        .followRedirects(false).followSslRedirects(false).retryOnConnectionFailure(false).build(),
    private val ioDispatcher: CoroutineDispatcher = Dispatchers.IO,
) {
    private data class Track(
        val evidence: OTrack, val raw: JsonObject, val availability: OriginalAvailability,
        val portrait: String = "",
    )
    private data class WySearch(val refs: List<ORef>, val originals: List<Track>,
        val relatedOfficialOrigins: List<OTrack>, val directComplete: Boolean)
    private data class HintPage(val rows: List<OHint>, val directComplete: Boolean)

    companion object {
        private val permits = Semaphore(2)
        private val midFormat = Regex("[A-Za-z0-9]{8,32}")
        private val idFormat = Regex("[1-9][0-9]{0,18}")
        private const val WY = "https://music.163.com"
        private const val QQ_SEARCH = "https://c.y.qq.com/splcloud/fcgi-bin/smartbox_new.fcg"
        private const val QQ_MUSIC = "https://u.y.qq.com/cgi-bin/musicu.fcg"
        private const val QQ_LYRIC = "https://c.y.qq.com/lyric/fcgi-bin/fcg_query_lyric_new.fcg"
        private const val LIMIT = 2 * 1024 * 1024
    }

    private fun str(o: JsonObject?, k: String): String =
        (o?.get(k) as? JsonPrimitive)?.contentOrNull?.trim().orEmpty()
    private fun obj(o: JsonObject?, k: String) = o?.get(k) as? JsonObject
    private fun arr(o: JsonObject?, k: String) = o?.get(k) as? JsonArray
    private fun jsonObject(e: JsonElement) = e as? JsonObject
    private fun norm(s: String) = Normalizer.normalize(s, Normalizer.Form.NFKC)
        .filterNot(Char::isWhitespace).lowercase(Locale.ROOT)
    private fun members(a: JsonArray?): List<String> =
        a.orEmpty().map { str(it as? JsonObject, "name") }.takeUnless { it.any(String::isEmpty) }.orEmpty()
    private fun names(a: JsonArray?): String = members(a).joinToString("/")
    private fun interval(seconds: Double): String {
        val t=seconds.toInt()
        return "%d:%02d".format(Locale.ROOT,t/60,t%60)
    }
    private fun schema(): Nothing = throw IOException("Original metadata: unexpected response")
    private fun data(o: JsonObject, code: Int): JsonObject {
        if (str(o, "code").toIntOrNull() != code) throw IOException("Original metadata: platform unavailable")
        return o
    }

    private suspend fun get(endpoint: String, vararg query: Pair<String, String>): JsonObject =
        permits.withPermit { withContext(ioDispatcher) {
            val url = endpoint.toHttpUrl().newBuilder()
                .apply { query.forEach { (key, value) -> addQueryParameter(key, value) } }.build()
            val origin = "${url.scheme}://${url.host}:${url.port}"
            if (musicSharedHttpRateLimits.remaining(origin) > 0)
                throw IOException("Original metadata: rate limited")
            val ref = if (url.host == "music.163.com") "$WY/" else "https://y.qq.com/"
            val call = client.newCall(Request.Builder().url(url).header("Referer", ref).get().build())
            withMusicRequestCancellation(call::cancel) {
                call.awaitResponse().use { response ->
                    if (response.code == 429) {
                        val failure = musicHttpFailure(429, response.header("Retry-After"))
                        musicSharedHttpRateLimits.limited(origin, failure?.retryAfterMillis)
                        throw IOException("Original metadata: rate limited")
                    }
                    if (!response.isSuccessful) throw IOException("Original metadata: HTTP ${response.code}")
                    if (response.body.contentLength() > LIMIT) schema()
                    val bytes = ByteArrayOutputStream()
                    val buffer = ByteArray(8192)
                    val stream = response.body.byteStream()
                    while (true) {
                        currentCoroutineContext().ensureActive()
                        val n = stream.read(buffer)
                        if (n < 0) break
                        if (bytes.size() + n > LIMIT) schema()
                        bytes.write(buffer, 0, n)
                    }
                    json.parseToJsonElement(bytes.toString("UTF-8")) as? JsonObject ?: schema()
                }
            }
        } }

    private fun wyTrack(song: JsonObject, role: String, privilege: JsonObject?): Track? {
        val id = str(song, "id").takeIf(idFormat::matches) ?: return null
        val title = str(song,"name")
        val artists = arr(song,"ar") ?: arr(song,"artists")
        val billing = members(artists)
        val singer = billing.joinToString("/")
        val album = obj(song, "al") ?: obj(song,"album")
        val sec = (str(song, "dt").ifEmpty { str(song, "duration") }.toDoubleOrNull() ?: return null) / 1000
        if (title.isEmpty() || singer.isEmpty() || sec !in 0.001..86400.0) return null
        val albumName = str(album, "name"); val cover = str(album,"picUrl")
        val raw = buildJsonObject {
            put("source","wy");put("songmid",id.toLong());put("songId",id.toLong())
            put("name",title);put("singer",singer);put("artists",artists ?: JsonArray(emptyList()))
            put("interval",interval(sec));put("albumName",albumName);put("img",cover)
            album?.get("id")?.let {put("albumId",it)}
            song["fee"]?.let {put("fee",it)}
            put("alias",((arr(song,"alia") ?: arr(song,"alias"))?.firstOrNull() as? JsonPrimitive)?.contentOrNull.orEmpty());put("lrc",JsonNull)
            val sizes = buildJsonObject {
                for ((field,quality) in listOf("l" to "128k","m" to "128k","h" to "320k","sq" to "flac","hr" to "hires")) {
                    val size = str(obj(song,field),"size").toLongOrNull() ?: continue
                    if (size > 0) put(quality,buildJsonObject {put("size",size.toString())})
                }
            }
            val types = buildJsonArray { sizes.forEach { (type,entry) ->
                add(buildJsonObject { put("type",type); put("size",entry.jsonObject["size"]!!) })
            } }
            put("_types",sizes);put("types",types);put("typeUrl",buildJsonObject {})
            put("meta",buildJsonObject {
                put("songId",id.toLong());put("picUrl",cover);put("albumName",albumName)
                album?.get("id")?.let {put("albumId",it)}
                song["fee"]?.let {put("fee",it)};song["mv"]?.let{put("mv",it)}
                song["originCoverType"]?.let {put("originCoverType",it)}
                put("qualitys",types);put("_qualitys",sizes)
            })
        }
        // A restriction in anonymous metadata is not proof about the signed-in app account.
        // Keep the verified ID, but do not expose playback without a positive qualifying result.
        val st = str(privilege,"st").toIntOrNull()
        val pl = str(privilege,"pl").toLongOrNull()
        val availability = when {
            st != null && st < 0 || pl != null && pl <= 0L -> OriginalAvailability.UNAVAILABLE
            st != null && pl != null -> OriginalAvailability.PLAYABLE
            else -> OriginalAvailability.UNVERIFIED
        }
        return Track(OTrack(id,title,singer,albumName,sec,role,billing),raw,availability)
    }

    private suspend fun searchWy(title: String): WySearch {
        val root = data(get("$WY/api/cloudsearch/pc","s" to title,"type" to "1","limit" to "20","offset" to "0"),200)
        val result = obj(root,"result") ?: schema()
        val songs = arr(result,"songs") ?: if (str(result,"songCount")=="0") JsonArray(emptyList()) else schema()
        val refs = mutableListOf<ORef>(); val originals = mutableListOf<Track>()
        val related = mutableListOf<OTrack>()
        var directComplete = str(result,"songCount").toIntOrNull()?.takeIf { it >= 0 }
            ?.let { songs.size == minOf(it,20) } == true
        songs.take(20).forEach { entry ->
            val song = jsonObject(entry) ?: schema()
            val r = obj(song,"originSongSimpleData")
            if (r != null && norm(str(r,"name")) == norm(title)) {
                val id = str(r,"songId"); val artist = names(arr(r,"artists"))
                if (!idFormat.matches(id) || artist.isBlank()) schema() // incomplete ambiguity is not confirmation
                refs += ORef(id,artist,str(obj(r,"albumMeta"),"name"))
            }
            if (str(song,"originCoverType") == "1") {
                val name=str(song,"name")
                val exact=norm(name)==norm(title)
                val adjacent=OriginalRules.relatedTitle(name,title)
                if(exact || adjacent) {
                    val track=wyTrack(song,"original",obj(song,"privilege"))
                    if(track==null) directComplete=false
                    else if(exact) originals+=track
                    else related+=track.evidence
                }
            }
        }
        return WySearch(refs,originals,related,directComplete)
    }

    private suspend fun detailWy(refs: List<ORef>, title: String): List<Track> {
        val ids = refs.map { it.id }.distinct()
        if (ids.isEmpty()) return emptyList()
        // v3 returns the same catalog detail plus separate privileges keyed by ID.
        val payload = buildJsonArray { ids.forEach { add(buildJsonObject {put("id",it.toLong())}) } }
        val root = data(get("$WY/api/v3/song/detail","c" to payload.toString()),200)
        val privileges = arr(root,"privileges").orEmpty().mapNotNull(::jsonObject).associateBy{str(it,"id")}
        val rows = arr(root,"songs") ?: schema()
        return rows.mapNotNull(::jsonObject).mapNotNull { song ->
            val id = str(song,"id")
            if (id !in ids || norm(str(song,"name")) != norm(title) || str(song,"originCoverType")=="2") null
            else wyTrack(song,"ref",privileges[id])
        }.filter { t -> refs.any { r -> r.id==t.evidence.id && norm(r.artist)==norm(t.evidence.artist) &&
                     (r.album.isEmpty() || norm(r.album)==norm(t.evidence.album)) } }
    }

    private suspend fun hints(key: String): HintPage {
        val root = data(get(QQ_SEARCH,"format" to "json","key" to key),0)
        val group = obj(obj(root,"data"),"song") ?: schema()
        val count = str(group,"count").toIntOrNull()
        val rows = arr(group,"itemlist") ?: if (count==0) JsonArray(emptyList()) else schema()
        val hints = rows.mapNotNull(::jsonObject).mapNotNull { s ->
            val id=str(s,"mid"); val title=str(s,"name"); val artist=str(s,"singer")
            if (!midFormat.matches(id) || title.isEmpty() || artist.isEmpty()) null
            else OHint(id,title,artist)
        }
        return HintPage(hints,count==rows.size && hints.size==rows.size)
    }

    private fun qqTrack(s: JsonObject, expectedTitle: String): Track? {
        val id = str(s,"mid").takeIf(midFormat::matches) ?: return null
        val name=str(s,"name"); val title=str(s,"title")
        if (name.isEmpty() || title.isEmpty()) return null
        // Keep alternate versions as evidence for a graph edge but never clean their suffix off.
        // If the two title fields disagree, do not let a sanitised short field qualify as original.
        val effective=if(norm(title)==norm(expectedTitle) && norm(name)!=norm(expectedTitle)) name else title
        val billing=members(arr(s,"singer"))
        val artist=billing.joinToString("/")
        val album=obj(s,"album"); val albumName=str(album,"name"); val albumMid=str(album,"mid")
        val seconds=str(s,"interval").toDoubleOrNull() ?: return null
        if (artist.isBlank() || seconds !in 0.001..86400.0) return null
        val file=obj(s,"file");val media=str(file,"media_mid")
        val sid=str(s,"id").toLongOrNull()
        val cover=if(midFormat.matches(albumMid)) "https://y.gtimg.cn/music/photo_new/T002R500x500M000${albumMid}.jpg" else ""
        val raw=buildJsonObject {
            put("source","tx");put("songmid",id);if(sid!=null)put("songId",sid)
            put("singer",artist);put("name",effective);put("albumName",albumName);put("albumId",albumMid)
            put("albumMid",albumMid);put("strMediaMid",media);put("interval",interval(seconds));put("img",cover)
            put("vid",str(obj(s,"mv"),"vid"))
            val sizes=buildJsonObject {
                for((key,quality) in listOf("size_128mp3" to "128k","size_320mp3" to "320k","size_flac" to "flac","size_hires" to "hires")) {
                    val size=str(file,key).toLongOrNull() ?: continue
                    if(size>0)put(quality,buildJsonObject {put("size",size.toString())})
                }
                val more=arr(file,"size_new")
                for((index,quality) in listOf(1 to "atmos", 2 to "atmos_plus", 0 to "master")) {
                    val size=(more?.getOrNull(index) as? JsonPrimitive)?.longOrNull ?: continue
                    if(size>0)put(quality,buildJsonObject {put("size",size.toString())})
                }
            }
            put("_types",sizes);put("types",buildJsonArray {sizes.forEach {(key,entry)->
                add(buildJsonObject {put("type",key);put("size",entry.jsonObject["size"]!!)})
            }})
            put("typeUrl",buildJsonObject {})
        }
        // An album, file size or visible search row does not grant playback.
        val paid=str(obj(s,"pay"),"pay_play").toIntOrNull()
        val status=str(s,"status").toIntOrNull()
        val availability=when {
            status != null && status != 0 || paid != null && paid != 0 -> OriginalAvailability.UNAVAILABLE
            sid != null && sid > 0 && midFormat.matches(media) && status == 0 && paid == 0 -> OriginalAvailability.PLAYABLE
            else -> OriginalAvailability.UNVERIFIED
        }
        val artistMid=str(arr(s,"singer")?.singleOrNull() as? JsonObject,"mid")
        val portrait=if(midFormat.matches(artistMid))
            "https://y.gtimg.cn/music/photo_new/T001R500x500M000${artistMid}.jpg" else ""
        return Track(OTrack(id,effective,artist,albumName,seconds,billedArtists=billing),raw,availability,portrait)
    }

    private suspend fun rpc(ids: List<String>, versions: Boolean): Map<String,JsonObject> = coroutineScope {
        // Batches complete concurrently under the existing process-wide two-call HTTP cap.
        // Await in seed order; an incomplete batch is not evidence that its candidates lost.
        val batches=ids.distinct().chunked(5).map { batch -> async {
            val payload=buildJsonObject {
                batch.forEachIndexed { index, mid ->
                    put("s$index",buildJsonObject {
                        put("module",if(versions)"music.musichallSong.OtherVersionServer" else "music.pf_song_detail_svr")
                        put("method",if(versions)"GetOtherVersionSongs" else "get_song_detail_yqq")
                        put("param",buildJsonObject {put(if(versions)"songmid" else "song_mid",mid)})
                    })
                }
            }
            val reply=data(get(QQ_MUSIC,"data" to payload.toString()),0)
            batch.mapIndexed { index, mid ->
                val row=data(obj(reply,"s$index") ?: schema(),0)
                mid to (obj(row,"data") ?: schema())
            }
        } }.awaitAll()
        batches.flatten().toMap(LinkedHashMap())
    }

    private suspend fun detailQq(ids: List<String>, title: String): List<Track> =
        rpc(ids,false).mapNotNull { (requested,row) ->
            val s=obj(row,"track_info") ?: return@mapNotNull null
            if (str(s,"mid")!=requested) null else qqTrack(s,title)
        }

    private suspend fun edges(ids: List<String>): List<OEdge> = buildList {
        for ((mid,row) in rpc(ids,true)) {
            val tracks=arr(row,"versionList") ?: schema()
            val extras=arr(row,"extras") ?: if(tracks.isEmpty()) JsonArray(emptyList()) else schema()
            if (tracks.size!=extras.size) schema()
            tracks.forEachIndexed { i,item ->
                val other=str(item as? JsonObject,"mid");val tag=str(extras[i] as? JsonObject,"tag").toIntOrNull()
                if(midFormat.matches(other) && tag in setOf(4,11)) add(OEdge(mid,other,tag!!))
            }
        }
    }

    private suspend fun credits(platform: String, id: String): Pair<String,String> {
        val lyric=when(platform) {
            "wy" -> str(obj(data(get("$WY/api/song/lyric","id" to id,"lv" to "-1","kv" to "-1","tv" to "-1"),200),"lrc"),"lyric")
            "tx" -> str(data(get(QQ_LYRIC,"songmid" to id,"format" to "json","nobase64" to "1"),0),"lyric")
            else -> return "" to ""
        }
        // Only the first 36 credit lines go to the policy. Never persist lyrics or log responses.
        return OriginalRules.extractCredits(Parser.unescapeEntities(lyric,false).lineSequence().take(36).joinToString("\n"))
    }

    suspend fun resolve(query: String, platform: String): OriginalMatch? = coroutineScope {
        val title=query.trim().takeIf{it.isNotEmpty() && it.length<=200} ?: return@coroutineScope null
        if(platform !in setOf("all","wy","tx")) return@coroutineScope null
        val wyTask=async {searchWy(title)}
        val primaryPage=hints(title)
        val primary=primaryPage.rows
        val wy=wyTask.await()
        val artists=wy.refs.distinctBy{norm(it.artist)}.map{it.artist}
        if(artists.size>1) return@coroutineScope null
        if(wy.refs.size==1 && primary.firstOrNull()?.let{norm(it.title)==norm(title) && norm(it.artist)!=norm(wy.refs[0].artist)}==true)
            return@coroutineScope null
        val detail=async {detailWy(wy.refs,title)}
        val secondary=artists.singleOrNull()?.let { hints("$title $it").rows.filter{h->norm(h.title)==norm(title)} }.orEmpty()
        val seed=(primary.filter{norm(it.title)==norm(title)}+secondary).map{it.id}.distinct()
        if(seed.isEmpty()) return@coroutineScope null
        if(seed.size>15) throw IOException("Original metadata: candidate budget exceeded")
        val primaryIds=OriginalRules.primaryDetailIds(wy.refs,secondary)
        val first=seed.filter{it in primaryIds}.ifEmpty{seed}
        val qq=detailQq(first,title).associateByTo(linkedMapOf()) {it.evidence.id}
        val wyList=(detail.await()+wy.originals)
        fun evidence(graph: List<OEdge> = emptyList())=OriginalEvidence(title,wy.refs,
            wyList.map{it.evidence},qq.values.map{it.evidence},primary,secondary,graph,
            ODirectCatalog(wy.directComplete && primaryPage.directComplete && qq.keys.containsAll(seed),
                wy.relatedOfficialOrigins))
        fun result(d: ODecision): OriginalMatch? {
            val verified = buildList<OriginalSource> {
                fun addTrack(provider: String, track: Track) {
                    normalize(provider, track.raw)?.takeIf { it.kind == "song" && it.id == track.evidence.id }
                        ?.let { add(OriginalSource(it, track.availability)) }
                }
                if(platform!="tx" && d.wyId!=null) {
                    val candidates = wyList.filter { it.evidence.id == d.wyId }
                    // Do not turn a denial into a grant by choosing the other anonymous response.
                    val track = candidates.firstOrNull { it.availability == OriginalAvailability.UNAVAILABLE }
                        ?: candidates.firstOrNull { it.availability == OriginalAvailability.PLAYABLE }
                        ?: candidates.firstOrNull()
                    if (track != null) addTrack("wy", track)
                }
                if(platform!="wy") qq[d.qqId]?.let { addTrack("tx", it) }
            }
            val qqRecording = qq[d.qqId]
            val recording = qqRecording?.evidence?.let { OriginalRecording(it.title, it.artist) }
            val playable = verified.filter { it.availability == OriginalAvailability.PLAYABLE }.map { it.song }
            return OriginalMatch(playable, qqRecording?.portrait.orEmpty(), recording,
                verified.filter { it.availability != OriginalAvailability.PLAYABLE })
        }
        OriginalRules.primary(evidence())?.let {return@coroutineScope result(it)}
        // Only pay for other exact-title candidates if the strict primary check did not decide.
        // Any failure among still-necessary candidates leaves the whole decision unconfirmed.
        if(first.size!=seed.size){
            detailQq(seed.filterNot { it in first },title).forEach { qq[it.evidence.id]=it }
            OriginalRules.primary(evidence())?.let {return@coroutineScope result(it)}
        }
        OriginalRules.directOriginal(evidence())?.let {return@coroutineScope result(it)}
        val forward=if(allowVersionRelations) edges(seed) else emptyList()
        // Only a tag-11 target absent from the seed needs its own reverse edge and full detail.
        val extra=forward.filter{it.tag==11 && it.to !in seed}.map{it.to}.distinct()
        if(extra.size>10) throw IOException("Original metadata: relation budget exceeded") // don't silently truncate competing candidates
        val reverse=async {edges(extra)}
        detailQq(extra,title).forEach {qq[it.evidence.id]=it}
        OriginalRules.resolve(evidence((forward+reverse.await()).distinct()),allowVersionRelations,credits=::credits)?.let(::result)
    }
}
