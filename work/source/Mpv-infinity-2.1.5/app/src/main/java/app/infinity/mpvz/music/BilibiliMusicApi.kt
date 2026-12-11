/* SPDX-License-Identifier: AGPL-3.0-or-later */
package app.infinity.mpvz.music

import kotlinx.coroutines.*
import kotlinx.serialization.json.*
import okhttp3.HttpUrl.Companion.toHttpUrl
import okhttp3.OkHttpClient
import okhttp3.Request
import app.infinity.mpvz.network.awaitResponse
import org.jsoup.Jsoup
import java.security.MessageDigest
import okhttp3.Cookie
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import java.util.concurrent.TimeUnit

/** Public video metadata and audio streams. Protocol reference: yt-dlp's Bilibili extractor. */
class BilibiliMusicApi(private val client:OkHttpClient=OkHttpClient.Builder().callTimeout(20,TimeUnit.SECONDS).build()) {
  private val json=Json{ignoreUnknownKeys=true}
  private val visitorLock=Mutex()
  private var visitorCookies=""
  private var visitorUntil=0L
  @Volatile private var blockedUntil=0L
  private val details=object:LinkedHashMap<String,Pair<Long,JsonObject>>(16,.75f,true){override fun removeEldestEntry(e:MutableMap.MutableEntry<String,Pair<Long,JsonObject>>?)=size>24}
  private val matches=object:LinkedHashMap<String,Pair<Long,OnlineSong>>(32,.75f,true){override fun removeEldestEntry(e:MutableMap.MutableEntry<String,Pair<Long,OnlineSong>>?)=size>64}
  private suspend fun visitor():String=visitorLock.withLock {
    if(System.currentTimeMillis()<visitorUntil)return@withLock visitorCookies
    val url="https://www.bilibili.com/".toHttpUrl()
    client.newCall(Request.Builder().url(url).header("User-Agent",USER_AGENT).build()).awaitResponse().use{r->
      check(r.isSuccessful){"B站访客初始化失败"}
      val target="https://api.bilibili.com/".toHttpUrl()
      visitorCookies=Cookie.parseAll(url,r.headers).filter{it.matches(target)}.joinToString("; "){it.name+"="+it.value}
      visitorUntil=System.currentTimeMillis()+10*60_000
    };visitorCookies
  }
  private suspend fun detail(bvid:String):JsonObject {
    synchronized(details){details[bvid]}?.takeIf{System.currentTimeMillis()-it.first<30*60_000}?.let{return it.second}
    val response=request("x/web-interface/view",mapOf("bvid" to bvid))
    check(response["code"]?.jsonPrimitive?.intOrNull==0){"无法读取视频分集"}
    return response["data"]!!.jsonObject.also{synchronized(details){details[bvid]=System.currentTimeMillis() to it}}
  }
  private var signingKey:Pair<Long,String>?=null
  private suspend fun request(path:String,query:Map<String,String> = emptyMap()):JsonObject {
    if(System.currentTimeMillis()<blockedUntil)throw MusicResolutionException(MusicFailureKind.RATE_LIMIT,"B站暂时限流，请稍后重试")
    val cookie=visitor()
    val url=("https://api.bilibili.com/"+path).toHttpUrl().newBuilder().apply{query.forEach{(k,v)->addQueryParameter(k,v)}}.build()
    val call=client.newCall(Request.Builder().url(url).header("Referer","https://www.bilibili.com/").header("User-Agent",USER_AGENT).header("Cookie",cookie).build())
    return withMusicRequestCancellation(call::cancel){call.awaitResponse().use{r->
      if(r.code in setOf(412,429))blockedUntil=System.currentTimeMillis()+(musicHttpFailure(r.code,r.header("Retry-After"))?.retryAfterMillis ?: 60_000)
      if(!r.isSuccessful)throw (musicHttpFailure(r.code,r.header("Retry-After")) ?: MusicResolutionException(when(r.code){412->MusicFailureKind.RATE_LIMIT;404,410->MusicFailureKind.UNAVAILABLE;else->MusicFailureKind.SCRIPT},"哔哩哔哩请求失败（HTTP ${r.code}）"))
      val bytes=r.body.byteStream().use{input->val out=java.io.ByteArrayOutputStream();val buffer=ByteArray(8192);while(true){currentCoroutineContext().ensureActive();val n=input.read(buffer);if(n<0)break;check(out.size()+n<=4*1024*1024){"平台响应过大"};out.write(buffer,0,n)};out.toByteArray()}
      json.parseToJsonElement(bytes.toString(Charsets.UTF_8)).jsonObject
    }}
  }
  private fun JsonObject.text(key:String)=(this[key] as? JsonPrimitive)?.contentOrNull.orEmpty()
  suspend fun search(keyword:String,page:Int):MusicPage=withContext(Dispatchers.IO){
    val response=request("x/web-interface/search/type",mapOf("search_type" to "video","keyword" to keyword,"page" to page.toString(),"page_size" to "20","highlight" to "0"))
    check(response["code"]?.jsonPrimitive?.intOrNull==0){"哔哩哔哩搜索暂不可用：${response.text("message").take(80)}"}
    val data=response["data"]!!.jsonObject
    val rows=(data["result"] as? JsonArray).orEmpty().mapNotNull{entry->
      val row=entry.jsonObject;val id=row.text("bvid");if(!Regex("BV[0-9A-Za-z]+").matches(id))return@mapNotNull null
      val duration=row.text("duration").split(':').fold(0){n,v->n*60+(v.toIntOrNull()?:0)}
      val cover=row.text("pic").let{if(it.startsWith("//"))"https:$it" else it}
      OnlineSong("bili",id,Jsoup.parse(row.text("title")).text(),row.text("author"),cover=cover,duration=duration,raw=buildJsonObject{put("bvid",id);put("aid",row.text("aid"))})
    }
    MusicPage(rows,page<(data["numPages"]?.jsonPrimitive?.intOrNull?:page))
  }
  suspend fun parts(song:OnlineSong):List<OnlineSong> {
    val bv=song.id.substringBefore(':');require(Regex("BV[0-9A-Za-z]+").matches(bv))
    val data=detail(bv)
    return (data["pages"] as? JsonArray).orEmpty().take(1000).map{entry->val p=entry.jsonObject
      song.copy(id="$bv:${p.text("cid")}",title=if((data["pages"] as JsonArray).size>1)"${song.title} · ${p.text("part")}" else song.title,
        duration=p["duration"]?.jsonPrimitive?.intOrNull?:song.duration,raw=buildJsonObject{put("bvid",bv);put("cid",p.text("cid"));put("page",p.text("page"));put("partTitle",p.text("part"))})
    }
  }
  private suspend fun sign(parameters:Map<String,String>):Map<String,String> {
    val cached=signingKey
    val key=if(cached!=null&&System.currentTimeMillis()-cached.first<30*60_000)cached.second else {
      val nav=request("x/web-interface/nav")["data"]!!.jsonObject["wbi_img"]!!.jsonObject
      val seed=(nav.text("img_url").substringAfterLast('/').substringBefore('.')+nav.text("sub_url").substringAfterLast('/').substringBefore('.'))
      val permutation=intArrayOf(46,47,18,2,53,8,23,32,15,50,10,31,58,3,45,35,27,43,5,49,33,9,42,19,29,28,14,39,12,38,41,13,37,48,7,16,24,55,40,61,26,17,0,1,60,51,30,4,22,25,54,21,56,59,6,63,57,62,11,36,20,34,44,52)
      require(seed.length>=64){"无法取得平台签名信息"}
      permutation.take(32).map{seed[it]}.joinToString("").also{signingKey=System.currentTimeMillis() to it}
    }
    val params=(parameters+("wts" to (System.currentTimeMillis()/1000).toString())).toSortedMap().mapValues{(_,v)->v.filter{it !in "!'()*"}}
    val query=params.entries.joinToString("&"){(k,v)->java.net.URLEncoder.encode(k,"UTF-8")+"="+java.net.URLEncoder.encode(v,"UTF-8")}
    val digest=MessageDigest.getInstance("MD5").digest((query+key).toByteArray()).joinToString(""){"%02x".format(it)}
    return params+("w_rid" to digest)
  }
  suspend fun resolve(song:OnlineSong):ResolvedMusic=withContext(Dispatchers.IO){
    val part=if(song.raw["cid"]?.jsonPrimitive?.contentOrNull.isNullOrBlank())parts(song).firstOrNull()?:throw MusicResolutionException(MusicFailureKind.UNAVAILABLE,"视频没有可播放分集") else song
    val query=sign(mapOf("bvid" to part.id.substringBefore(':'),"cid" to part.raw["cid"]!!.jsonPrimitive.content,"fnval" to "4048","fnver" to "0","fourk" to "0"))
    val response=request("x/player/wbi/playurl",query)
    check(response["code"]?.jsonPrimitive?.intOrNull==0){"哔哩哔哩播放解析失败：${response.text("message").take(80)}"}
    val data=response["data"]!!.jsonObject
    if(data["is_preview"]?.jsonPrimitive?.booleanOrNull==true)throw MusicResolutionException(MusicFailureKind.UNAVAILABLE,"B站仅提供预览")
    val audio=(data["dash"] as? JsonObject)?.get("audio") as? JsonArray
    val best=audio?.map{it.jsonObject}?.maxByOrNull{it["bandwidth"]?.jsonPrimitive?.longOrNull?:0}
      ?: throw MusicResolutionException(MusicFailureKind.UNAVAILABLE,"此视频暂无可用的独立音轨")
    val url=best.text("baseUrl").ifBlank{best.text("base_url")};if(!(url.startsWith("https://")||url.startsWith("http://")))throw MusicResolutionException(MusicFailureKind.UNAVAILABLE,"B站未返回可用音频地址")
    ResolvedMusic(part,url,"bilibili","平台可用音质",mapOf("Referer" to "https://www.bilibili.com/","User-Agent" to USER_AGENT),
      clipStartSeconds=part.raw["clipStart"]?.jsonPrimitive?.doubleOrNull,clipEndSeconds=part.raw["clipEnd"]?.jsonPrimitive?.doubleOrNull)
  }
  suspend fun fallback(song:OnlineSong):ResolvedMusic?=withContext(Dispatchers.IO){
    val key=song.key+"/"+song.title+"/"+song.artist+"/"+song.duration
    val attempts=MusicStrictCandidateAttempts<Triple<String,Double?,Double?>>()
    suspend fun resolveSelected(selected:OnlineSong):ResolvedMusic? {
      val identity=Triple(selected.id,selected.raw["clipStart"]?.jsonPrimitive?.doubleOrNull,selected.raw["clipEnd"]?.jsonPrimitive?.doubleOrNull)
      return attempts.resolve(identity){resolve(selected)}?.also{synchronized(matches){matches[key]=System.currentTimeMillis() to selected}}
    }
    val cached=synchronized(matches){matches[key]}?.takeIf{System.currentTimeMillis()-it.first<30*60_000}
    if(cached!=null){
      resolveSelected(cached.second)?.let{return@withContext it}
      synchronized(matches){if(matches[key]==cached)matches.remove(key)}
    }
    suspend fun select(candidate:OnlineSong):OnlineSong? {
      val data=detail(candidate.id.substringBefore(':'))
      val allParts=parts(candidate);val context=candidate.title+" "+data.text("title")
      if(allParts.size==1&&MusicAlternativeMatch.matches(song,candidate.title,context,allParts[0].duration.toDouble()))return allParts[0]
      for(part in allParts.take(200))if(MusicAlternativeMatch.matches(song,part.raw.text("partTitle"),context+" "+part.title,part.duration.toDouble()))return part
      for(part in allParts.take(1)){
        if(part.duration<song.duration*1.5)continue
        val info=request("x/player/wbi/v2",sign(mapOf("aid" to data.text("aid"),"cid" to part.raw.text("cid"))))
        val points=((info["data"] as? JsonObject)?.get("view_points") as? JsonArray).orEmpty().mapNotNull{entry->val p=entry as? JsonObject?:return@mapNotNull null;val a=p["from"]?.jsonPrimitive?.doubleOrNull?:return@mapNotNull null;val b=p["to"]?.jsonPrimitive?.doubleOrNull?:return@mapNotNull null;Triple(p.text("content"),a,b)}
        val segments=points+MusicAlternativeMatch.descriptionSegments(data.text("desc"),part.duration.toDouble())
        for((title,start,end)in segments)if(start>=0&&end>start&&end<=part.duration+1&&MusicAlternativeMatch.matches(song,title,context+" "+title,end-start)){
          return part.copy(title=title,duration=(end-start).toInt(),raw=JsonObject(part.raw+mapOf("clipStart" to JsonPrimitive(start),"clipEnd" to JsonPrimitive(end))))
        }
      };return null
    }
    for(query in listOf(song.title,song.title+" "+song.artist).distinct()){
      val initial=search(query,1).songs.take(8)
      for(candidate in initial.sortedWith(compareByDescending<OnlineSong>{MusicAlternativeMatch.matches(song,it.title,it.title,it.duration.toDouble())}.thenBy{if(song.duration>0)kotlin.math.abs(it.duration-song.duration)else it.duration})){
        if(!candidate.title.contains(song.title,true)&&candidate.duration<song.duration*1.5)continue
        val selected=select(candidate)?:continue;resolveSelected(selected)?.let{return@withContext it}
      }
    }
    for(candidate in search(song.artist+" 歌曲合集",1).songs.take(2)){val selected=select(candidate)?:continue;resolveSelected(selected)?.let{return@withContext it}}
    attempts.requireNoFailure()
    null
  }
  companion object{private const val USER_AGENT="Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 Chrome/131.0.0.0 Safari/537.36"}
}
