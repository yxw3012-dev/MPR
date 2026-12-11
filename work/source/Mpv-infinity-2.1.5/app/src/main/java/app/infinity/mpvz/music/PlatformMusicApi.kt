/* SPDX-License-Identifier: AGPL-3.0-or-later
 * Read-only endpoint references: LX-X Music (Apache-2.0), QQMusicApi (GPL-3.0),
 * MakcRe/KuGouMusicApi (MIT). See assets/music/PLATFORM-NOTICE.txt.
 */
package app.infinity.mpvz.music

import app.infinity.mpvz.network.awaitResponse
import kotlinx.coroutines.*
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.*
import okhttp3.*
import okhttp3.HttpUrl.Companion.toHttpUrl
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.RequestBody.Companion.toRequestBody
import org.jsoup.Jsoup
import java.util.concurrent.TimeUnit

@Serializable data class MusicAccount(val uid:String="",val nickname:String="",val avatar:String="",val verified:Boolean=false)
@Serializable data class PlatformCollection(val id:String,val title:String,val cover:String="",val subtitle:String="",val kind:String="playlist")
@Serializable data class PlatformPage(val songs:List<OnlineSong> = emptyList(),val items:List<PlatformCollection> = emptyList(),val more:Boolean=false,val advanceWithoutItems:Boolean=false)

class PlatformMusicApi(private val repo:OnlineMusicRepository, private val readCookie:(String)->String = repo::cookie){
  private val client=OkHttpClient.Builder().callTimeout(20,TimeUnit.SECONDS).followRedirects(false).followSslRedirects(false).build()
  private fun JsonObject.text(vararg keys:String)=PlatformContentCodec.text(this,*keys)
  private fun cookies(p:String)=if(p=="kg")repo.kugou.credentials() else readCookie(p).split(';').mapNotNull{v->val x=v.trim().split('=',limit=2);if(x.size==2)x[0] to x[1]else null}.toMap()
  private suspend fun http(platform:String,url:String,params:Map<String,String> = emptyMap(),body:JsonObject?=null,headers:Map<String,String> = emptyMap(),postEmpty:Boolean=false):JsonObject {
    val target=url.toHttpUrl();val expected=when(platform){"tx"->"qq.com";"wy"->"music.163.com";else->"kugou.com"}
    require(target.isHttps&&(target.host==expected||target.host.endsWith(".$expected")))
    val origin="${target.scheme}://${target.host}:${target.port}"
    musicSharedHttpRateLimits.remaining(origin).takeIf{it>0}?.let{throw MusicResolutionException(MusicFailureKind.RATE_LIMIT,"平台服务限流，请稍后重试",it)}
    val request=Request.Builder().url(target.newBuilder().apply{params.forEach{(k,v)->addQueryParameter(k,v)}}.build())
      .header("Cookie",readCookie(platform)).header("Referer",when(platform){"tx"->"https://y.qq.com/";"wy"->"https://music.163.com/";else->"https://www.kugou.com/"}).header("User-Agent","Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 Chrome/131.0.0.0 Safari/537.36")
    headers.forEach{(k,v)->request.header(k,v)}
    if(body!=null)request.post(body.toString().toRequestBody("application/json; charset=utf-8".toMediaType()))
    else if(postEmpty)request.post("".toRequestBody("application/json".toMediaType()))
    val call=client.newCall(request.build())
    return withMusicRequestCancellation(call::cancel){call.awaitResponse().use{r->
      if(r.code==429){val error=musicHttpFailure(429,r.header("Retry-After"));musicSharedHttpRateLimits.limited(origin,error?.retryAfterMillis);throw error ?: java.io.IOException("平台服务限流")}
      check(r.isSuccessful){"平台请求失败（HTTP ${r.code}），可稍后重试"}
      val bytes=r.body.byteStream().use{input->val out=java.io.ByteArrayOutputStream();val b=ByteArray(8192);while(true){currentCoroutineContext().ensureActive();val n=input.read(b);if(n<0)break;check(out.size()+n<=4*1024*1024){"平台返回内容过大"};out.write(b,0,n)};out.toByteArray()}
      val raw=bytes.toString(Charsets.UTF_8).trim();repo.json.parseToJsonElement(raw.removePrefix("MusicJsonCallback(").removeSuffix(");")).jsonObject
    }}
  }
  private val wySongIds = java.util.Collections.synchronizedMap(object : LinkedHashMap<String, List<JsonElement>>(8,.75f,true) {
    override fun removeEldestEntry(eldest: MutableMap.MutableEntry<String,List<JsonElement>>?) = size > 8
  })
  private suspend fun wy(kind:String,page:Int=1,id:String=""):JsonObject {
    val cookie = readCookie("wy")
    val owner = java.security.MessageDigest.getInstance("SHA-256").digest(cookie.toByteArray()).joinToString("") { "%02x".format(it) }
    suspend fun execute(expression:String) = repo.runtime.run("",expression,30,true,cookie).jsonObject
    if (kind == "liked" || kind == "playlist") {
      val key = "$owner:$kind:$id"
      // A fresh JS context used to reload UID + every liked ID for each 30 songs.
      // Keep only metadata in this account-keyed native session, never a playback URL.
      if (page == 1 || !wySongIds.containsKey(key)) {
        val data = if (kind == "liked") execute("(async()=>{const a=__lxAccount();const uid=await a.getUid(__accountCookie);return {ids:await a.getLikedSongList(uid,__accountCookie)};})()")
        else execute("(async()=>{const r=(await __wyRequest('v3/playlist/detail',{id:${JsonPrimitive(id)},n:0,s:0})).body;return {ids:r.playlist?.trackIds?.map(t=>t.id)};})()")
        val ids = data["ids"] as? JsonArray ?: error("网易云未返回歌单歌曲编号，请重试")
        wySongIds[key] = ids.toList()
      }
      val all = wySongIds[key] ?: error("账号已切换，请重新打开歌单")
      val ids = all.drop((page-1)*30).take(30)
      if (ids.isEmpty()) return buildJsonObject { put("songs",JsonArray(emptyList()));put("more",false) }
      val batch = JsonArray(ids)
      val detail = execute("(async()=>{const ids=$batch;return (await __wyRequest('v3/song/detail',{c:JSON.stringify(ids.map(id=>({id}))),ids:JSON.stringify(ids)})).body;})()")
      val returned = (detail["songs"] as? JsonArray).orEmpty().mapNotNull { it as? JsonObject }.associateBy { it.text("id") }
      return buildJsonObject {
        put("songs",JsonArray(ids.mapNotNull { returned[(it as? JsonPrimitive)?.content] }))
        put("more",page*30 < all.size)
        put("advanceWithoutItems",returned.isEmpty())
      }
    }
    return execute("__wyContent(${JsonPrimitive(kind)},$page,${JsonPrimitive(id)})")
  }
  private var qqOwner:Pair<String,String>?=null
  private suspend fun qqMvCall(module:String,method:String,param:JsonObject,search:Boolean=false):JsonObject = http("tx","https://u.y.qq.com/cgi-bin/musicu.fcg",body=buildJsonObject{
    putJsonObject("comm"){put("ct",if(search)11 else 24);put("cv",if(search)13020508 else 0);put("format","json");runCatching{qqUid()}.getOrNull()?.let{put("uin",it)}}
    putJsonObject("req_0"){put("module",module);put("method",method);put("param",param)}
  })
  suspend fun searchMvs(query:String,platform:String,page:Int=1):MusicPage=supervisorScope {
    require(query.trim().isNotEmpty());require(page>0)
    val targets=if(platform=="all")listOf("wy","tx")else listOf(platform)
    require(targets.all{it in listOf("wy","tx")}){"当前MV搜索支持网易云和QQ音乐，请切换平台"}
    val results=targets.map{p->async{try{
      withTimeout(15_000){
        if(p=="wy"){
          val response=http("wy","https://music.163.com/api/search/get",mapOf("s" to query.trim().take(200),"type" to "1004","limit" to "20","offset" to ((page-1)*20).toString()))
          check(response["code"]?.jsonPrimitive?.intOrNull==200){"网易云MV搜索暂不可用"}
          val data=response["result"] as? JsonObject ?: buildJsonObject{}
          val rows=(data["mvs"] as? JsonArray).orEmpty().mapNotNull{(it as? JsonObject)?.let{r->MusicMvCodec.item(p,r)}}
          MusicPage(rows,(data["mvCount"]?.jsonPrimitive?.intOrNull?:0)>page*20)
        }else{
          val data=repo.runtime.run("","__lxQqMvSearch(${JsonPrimitive(query.trim().take(200))},$page)",15,true,readCookie("tx"),"tx").jsonObject
          val body=data["body"] as? JsonObject?:data
          val rows=((body["mv"] as? JsonObject)?.get("list") as? JsonArray?:body["item_mv"] as? JsonArray).orEmpty().mapNotNull{(it as? JsonObject)?.let{r->MusicMvCodec.item(p,r)}}
          if(rows.isNotEmpty())MusicPage(rows,((data["meta"] as? JsonObject)?.get("nextpage")?.jsonPrimitive?.intOrNull?:-1)!=-1)
          else {
            // Some account/API versions return an empty MV tab. Reuse validated song-to-VID associations.
            val songs=repo.search(query,"tx",page).songs
            val associated=songs.mapNotNull{song->song.raw.text("vid").takeIf{it.matches(Regex("[A-Za-z0-9]+"))}?.let{vid->song.copy(id=vid,kind="mv")}}.distinctBy{it.id}.take(6)
            MusicPage(associated.map{mv->async{runCatching{mvDetail(mv)}.getOrDefault(mv)}}.awaitAll(),songs.size>=30)
          }
        }
      } to null
    }catch(e:TimeoutCancellationException){currentCoroutineContext().ensureActive();MusicPage(emptyList(),false) to "${musicPlatforms[p]}：MV搜索超时"}
    catch(e:CancellationException){throw e}catch(e:Exception){MusicPage(emptyList(),false) to "${musicPlatforms[p]}：${OnlineMusicRepository.safeMessage(e)}"}}}.awaitAll()
    val songs=results.flatMap{it.first.songs}.distinctBy{it.key};val errors=results.mapNotNull{it.second}
    if(songs.isEmpty()&&errors.isNotEmpty())error(errors.joinToString("；"))
    MusicPage(songs,results.any{it.first.hasMore})
  }
  private suspend fun mvDetail(song:OnlineSong):OnlineSong {
    require(song.kind=="mv"&&song.platform in listOf("wy","tx"))
    if(song.platform=="wy"){
      require(song.id.matches(Regex("[0-9]+")))
      val response=http("wy","https://music.163.com/api/mv/detail",mapOf("id" to song.id,"type" to "mp4"))
      check(response["code"]?.jsonPrimitive?.intOrNull==200){"网易云MV详情暂不可用"}
      return MusicMvCodec.item("wy",response["data"]!!.jsonObject)?:error("MV详情无效")
    }
    require(song.id.matches(Regex("[A-Za-z0-9]+")))
    val response=qqMvCall("video.VideoDataServer","get_video_info_batch",buildJsonObject{putJsonArray("vidlist"){add(song.id)};putJsonArray("required"){listOf("vid","name","duration","singers","cover_pic","related_songs").forEach{add(it)}}})
    val reply=response["req_0"]!!.jsonObject;check(reply["code"]?.jsonPrimitive?.intOrNull==0){"QQ MV详情暂不可用"}
    return MusicMvCodec.item("tx",reply["data"]!!.jsonObject[song.id]!!.jsonObject)?:error("QQ MV详情无效")
  }
  internal suspend fun resolveMv(song:OnlineSong):ResolvedMusic {
    val detail=mvDetail(song)
    check(detail.id==song.id){"平台返回了其他MV，已拒绝播放"}
    val url=if(song.platform=="wy"){
      val r=http("wy","https://music.163.com/api/song/enhance/play/mv/url",mapOf("id" to song.id,"r" to "480"))
      check(r["code"]?.jsonPrimitive?.intOrNull==200){"网易云MV播放暂不可用"}
      val data=r["data"]!!.jsonObject;check(data["freeTrialInfo"] in listOf(null,JsonNull)){"此MV仅提供试听"}
      MusicMvCodec.secureUrl(data.text("url"),"wy")?:error("网易云未提供可用MV地址")
    }else MusicMvCodec.qqUrl(qqMvCall("music.stream.MvUrlProxy","GetMvUrls",buildJsonObject{putJsonArray("vids"){add(song.id)};put("request_type",10003);put("guid",java.security.SecureRandom().nextLong().ushr(1).toString());put("videoformat",1);put("format",264);put("dolby",0);put("use_new_domain",1);put("use_ipv6",0)}),song.id)
    return ResolvedMusic(detail,url,"mv.${song.platform}","MV平台可用画质",mapOf("Referer" to if(song.platform=="tx")"https://y.qq.com/"else"https://music.163.com/"))
  }
  private fun qqUid()=cookies("tx").let{it["uin"]?:it["web_uin"]?:it["wxuin"]?:""}.removePrefix("o").also{require(it.matches(Regex("[0-9]+"))){"请先登录 QQ 音乐"}}
  internal suspend fun qqAccountPlayback(song:OnlineSong,quality:String):ResolvedMusic {
    val c=cookies("tx")
    val key=c["qqmusic_key"]?.takeIf{it.isNotBlank()} ?: c["qm_keyst"].orEmpty()
    val guid=java.security.SecureRandom().nextLong().ushr(1).toString()
    val qualities=if(repo.options.value.downgrade)when(quality){"flac"->listOf("flac","320k","128k");"320k"->listOf("320k","128k");else->listOf(quality)}else listOf(quality)
    val request=QqAccountPlaybackCodec.requestQualities(song,qualities,qqUid(),key,guid)
    return QqAccountPlaybackCodec.responseQualities(song,qualities,http("tx","https://u.y.qq.com/cgi-bin/musicu.fcg",body=request))
  }
  internal suspend fun fallbackMv(song:OnlineSong):ResolvedMusic? {
    var directFailure:MusicResolutionException?=null
    fun miss():ResolvedMusic? { directFailure?.let{throw it};return null }
    if(song.platform=="tx"){
      val vid=song.raw.text("vid")
      if(vid.matches(Regex("[A-Za-z0-9]+"))){
        val resolved=try{
          withTimeoutOrNull(4000){resolveMv(song.copy(id=vid,kind="mv"))}.also{
            if(it==null)directFailure=MusicResolutionException(MusicFailureKind.TIMEOUT,"直接关联MV取流超时")
          }
        }catch(e:CancellationException){throw e}catch(e:Exception){
          directFailure=MusicResolutionException(musicFailure(e),"直接关联MV取流失败")
          null
        }
        if(resolved!=null&&musicLinkedMvMatches(song,vid,resolved.song))return resolved
      }
    }
    val canonical=if(song.platform=="wy")song else {
      val raw=repo.runtime.run("","__lxSearch(\"wy\",${JsonPrimitive(song.title+" "+song.artist)},1)",8,true,readCookie("wy")).jsonObject
      (raw["list"] as? JsonArray).orEmpty().mapNotNull{(it as? JsonObject)?.let{row->repo.normalize("wy",row)}}.firstOrNull{OnlineMusicRepository.sameRecording(song,it)} ?: return miss()
    }
    require(canonical.id.matches(Regex("[0-9]+"))){"MV关联歌曲标识无效"}
    val detail=http("wy","https://music.163.com/api/song/detail/",mapOf("ids" to "[${canonical.id}]"))
    val track=(detail["songs"] as? JsonArray)?.singleOrNull() as? JsonObject ?: return miss()
    if(track.text("id")!=canonical.id)return miss()
    val mvId=track.text("mv","mvid").toLongOrNull()?.takeIf{it>0} ?: return miss()
    val mv=http("wy","https://music.163.com/api/mv/detail",mapOf("id" to mvId.toString(),"type" to "mp4"))
    check(mv["code"]?.jsonPrimitive?.intOrNull==200){"对应MV不可播放"}
    val data=mv["data"] as? JsonObject ?: return miss()
    val matched=MusicMvCodec.item("wy",data) ?: return miss()
    if(!musicLinkedMvMatches(song,mvId.toString(),matched))return miss()
    val playback=http("wy","https://music.163.com/api/song/enhance/play/mv/url",mapOf("id" to mvId.toString(),"r" to "480"))
    check(playback["code"]?.jsonPrimitive?.intOrNull==200){"对应MV未返回播放权限"}
    val media=playback["data"] as? JsonObject ?: return miss()
    if(media["freeTrialInfo"] !in listOf(null,JsonNull))return miss()
    val url=media.text("url").toHttpUrl()
    require(url.isHttps&&url.port==443&&url.username.isEmpty()&&url.password.isEmpty()&&(url.host.endsWith(".126.net")||url.host.endsWith(".163.com"))){"MV未返回可信音频服务器"}
    val actual=canonical.copy(platform="mv",id="wy:$mvId",duration=matched.duration)
    return ResolvedMusic(actual,url.toString(),"mv.wy","MV音轨",mapOf("Referer" to "https://music.163.com/"))
  }
  private fun qqParams():Map<String,String>{
    val c=cookies("tx");val key=c["qqmusic_key"]?.takeIf{it.isNotBlank()}?:c["qm_keyst"].orEmpty();var hash=5381
    key.forEach{hash+=(hash shl 5)+it.code}
    return mapOf("format" to "json","inCharset" to "utf8","outCharset" to "utf-8","platform" to "yqq.json","g_tk" to (hash and 0x7fffffff).toString())
  }
  private suspend fun qqList(id:String,page:Int):PlatformPage {
    if(id.startsWith("dir:"))return qqDirectory(id.removePrefix("dir:"),page)
    val result=http("tx","https://c.y.qq.com/qzone/fcg-bin/fcg_ucc_getcdinfo_byids_cp.fcg",qqParams()+mapOf("disstid" to id,"type" to "1","json" to "1","utf8" to "1","onlysong" to "0","nosign" to "1","song_begin" to ((page-1)*30).toString(),"song_num" to "30"))
    check(result["code"]?.jsonPrimitive?.intOrNull==0){"QQ 歌单暂不可用或登录已过期"}
    val list=(result["cdlist"] as? JsonArray)?.firstOrNull()?.jsonObject?:return PlatformPage()
    val songs=(list["songlist"] as? JsonArray).orEmpty().mapNotNull{song("tx",it.jsonObject)}
    return PlatformPage(songs=songs,more=(list["total_song_num"]?.jsonPrimitive?.intOrNull?:0)>page*30)
  }
  private suspend fun qqDirectory(directory:String,page:Int):PlatformPage {
    require(directory.toLongOrNull()!=null){"QQ 歌单目录标识无效"}
    val uid=qqUid();val key=cookies("tx")["qqmusic_key"]?:cookies("tx")["qm_keyst"].orEmpty()
    val owner=qqOwner?.takeIf{it.first==uid}?.second?:run{
      val profile=http("tx","https://c.y.qq.com/rsc/fcgi-bin/fcg_user_created_diss",qqParams()+mapOf("hostuin" to uid,"sin" to "0","size" to "1"))
      ((profile["data"] as? JsonObject)?.text("encrypt_uin").orEmpty()).also{qqOwner=uid to it}
    }
    val module="music.srfDissInfo.DissInfo"
    val payload=buildJsonObject{
      putJsonObject("comm"){put("ct",24);put("cv",0);put("uin",uid);put("authst",key)}
      putJsonObject(module){put("module",module);put("method","CgiGetDiss");putJsonObject("param"){
        if(owner.isNotBlank())put("enc_host_uin",owner);put("disstid",0);put("dirid",directory.toLong());put("song_begin",(page-1)*30);put("song_num",30);put("tag",true);put("userinfo",true);put("orderlist",true)
      }}
    }
    val response=http("tx","https://u.y.qq.com/cgi-bin/musicu.fcg",body=payload)
    val result=response[module] as? JsonObject?:error("QQ 未返回歌单内容")
    check((result["code"]?.jsonPrimitive?.intOrNull?:0)==0){"QQ 歌单需要有效登录状态"}
    val data=result["data"] as? JsonObject?:error("QQ 未返回歌单内容")
    val rows=(data["songlist"] as? JsonArray).orEmpty().mapNotNull{it as? JsonObject}.mapNotNull{song("tx",it)}
    val total=data["total_song_num"]?.jsonPrimitive?.intOrNull
    return PlatformPage(songs=rows,more=if(total!=null)page*30<total else data["hasmore"]?.jsonPrimitive?.intOrNull==1||rows.size==30)
  }
  private suspend fun kg(path:String,extra:Map<String,String> = emptyMap(),body:JsonObject?=null,router:String?=null,postEmpty:Boolean=false):JsonObject =
    repo.kugou.request(path,extra,body,router,postEmpty)
  private fun array(root:JsonElement?,predicate:(JsonObject)->Boolean,depth:Int=0):List<JsonObject>{
    if(depth>6||root==null)return emptyList()
    if(root is JsonArray){val objects=root.mapNotNull{it as? JsonObject};if(objects.any(predicate))return objects.filter(predicate);for(v in root){val found=array(v,predicate,depth+1);if(found.isNotEmpty())return found}}
    if(root is JsonObject)for((_,v) in root){val found=array(v,predicate,depth+1);if(found.isNotEmpty())return found}
    return emptyList()
  }
  private fun song(platform:String,row:JsonObject):OnlineSong? {
    if(platform=="wy"){
      val id=row.text("id","songId");if(id.isBlank())return null
      val artist=(row["ar"]?:row["artists"]) as? JsonArray
      val album=(row["al"]?:row["album"]) as? JsonObject
      val raw=JsonObject(row+mapOf("songmid" to JsonPrimitive(id)))
      return OnlineSong("wy",id,row.text("name","songName"),artist.orEmpty().joinToString("、"){it.jsonObject.text("name")},album?.text("name").orEmpty(),album?.text("picUrl").orEmpty(),((row["dt"]?:row["duration"])?.jsonPrimitive?.longOrNull?:0).div(1000).toInt(),raw)
    }
    if(platform=="tx"){
      val id=row.text("mid","songmid");if(id.isBlank())return null
      val album=row["album"] as? JsonObject
      val albumMid=album?.text("mid")?.ifBlank{row.text("albummid")}.orEmpty().ifBlank{row.text("albummid")}
      val singers=(row["singer"] as? JsonArray).orEmpty().joinToString("、"){it.jsonObject.text("name")}
      val raw=JsonObject(row+mapOf("songmid" to JsonPrimitive(id),"strMediaMid" to JsonPrimitive((row["file"] as? JsonObject)?.text("media_mid").orEmpty().ifBlank{row.text("strMediaMid","media_mid")})))
      val cover=row.text("picUrl","picurl","cover","img").ifBlank{album?.text("picUrl","picurl","cover").orEmpty()}
        .ifBlank{if(albumMid.isBlank())"" else "https://y.gtimg.cn/music/photo_new/T002R500x500M000$albumMid.jpg"}.let{if(it.startsWith("//"))"https:$it" else it}
      return OnlineSong("tx",id,row.text("title","songname","name"),singers,album?.text("name").orEmpty().ifBlank{row.text("albumname")},cover,row["interval"]?.jsonPrimitive?.intOrNull?:0,raw)
    }
    val nested=(row["audio_info"] as? JsonObject)?:row
    val id=nested.text("hash","audio_hash").ifBlank{row.text("hash","song_hash")};if(id.isBlank())return null
    val full=row.text("name","songname","song_name","filename").ifBlank{(row["base"] as? JsonObject)?.text("songname").orEmpty()}
    val artist=row.text("author_name","singername","singer","author").ifBlank{full.substringBefore(" - ","")}
    val title=if(full.contains(" - "))full.substringAfter(" - ")else full
    val cover=row.text("cover","cover_url","sizable_cover","img").replace("{size}","400")
    return OnlineSong("kg",id,title,artist,cover=cover,duration=(row["duration"]?.jsonPrimitive?.longOrNull?:0).let{if(it>10000)it/1000 else it}.toInt(),raw=JsonObject(row+mapOf("hash" to JsonPrimitive(id),"songmid" to JsonPrimitive(id))))
  }
  suspend fun profile(platform:String):MusicAccount=withContext(Dispatchers.IO){
    when(platform){
      "wy"->{val p=wy("profile");MusicAccount(p.text("userId"),p.text("nickname"),p.text("avatarUrl"),p.text("userId").isNotBlank())}
      "tx"->{
        val uid=qqUid()
        val r=http("tx","https://c.y.qq.com/rsc/fcgi-bin/fcg_get_profile_homepage.fcg",qqParams()+mapOf("cid" to "205360838","userid" to uid,"reqfrom" to "1"))
        check(r["code"]?.jsonPrimitive?.intOrNull!=1000){"QQ 登录已失效，请重新登录"}
        check(r["code"]?.jsonPrimitive?.intOrNull==0){"QQ 账号信息暂不可用"}
        val data=r["data"] as? JsonObject?:error("QQ 未返回账号信息")
        val creator=data["creator"] as? JsonObject?:data
        val avatar=creator.text("headpic","headurl","avatar","picurl").ifBlank{data.text("headpic","headurl","avatar")}
          .let{if(it.startsWith("//"))"https:$it" else it.replaceFirst(Regex("^http://"),"https://")}
        MusicAccount(uid,Jsoup.parse(creator.text("nick","nickname","hostname")).text(),avatar,true)
      }
      else->repo.kugou.profile()
    }
  }
  suspend fun load(platform:String,section:String,page:Int=1,id:String=""):PlatformPage=withContext(Dispatchers.IO){
    var attempt=0
    while(true) {
      try { return@withContext loadPage(platform,section,page,id) }
      catch(e:CancellationException) { throw e }
      catch(e:Exception) {
        val transient=e is java.io.IOException || e.message.orEmpty().contains("超时")
        if(platform!="wy" || !transient || attempt++ >= 1) throw e
        delay(800)
      }
    }
    @Suppress("UNREACHABLE_CODE") error("unreachable")
  }
  private suspend fun loadPage(platform:String,section:String,page:Int,id:String):PlatformPage=try { withTimeout(75_000){
    require(platform in listOf("wy","tx","kg"))
    if(platform=="wy"){
      val raw=wy(section,page,id)
      val songs=(raw["songs"] as? JsonArray).orEmpty().mapNotNull{if(raw["normalized"]?.jsonPrimitive?.booleanOrNull==true)repo.normalize("wy",it.jsonObject)else song("wy",it.jsonObject)}
      val kind=raw.text("itemKind").ifBlank{"playlist"}
      val items=(raw["items"] as? JsonArray).orEmpty().map{val r=it.jsonObject;PlatformCollection(r.text("id"),r.text("name"),r.text("coverImgUrl","picUrl","img1v1Url"),r.text("description"),kind)}
      return@withTimeout PlatformPage(songs,items,raw["more"]?.jsonPrimitive?.booleanOrNull?:false,raw["advanceWithoutItems"]?.jsonPrimitive?.booleanOrNull?:false)
    }
    if(platform=="tx"){
      if(section=="playlist")return@withTimeout qqList(id,page)
      if(section=="artist"){
        require(id.matches(Regex("[A-Za-z0-9]+"))){"QQ 歌手标识无效，请重新搜索歌手"}
        val request=buildJsonObject{
          putJsonObject("comm"){put("ct",24);put("cv",0)}
          putJsonObject("singer"){put("module","music.web_singer_info_svr");put("method","get_singer_detail_info")
            putJsonObject("param"){put("singermid",id);put("sort",5);put("sin",(page-1)*30);put("num",30)}}
        }
        val result=http("tx","https://u.y.qq.com/cgi-bin/musicu.fcg",mapOf("data" to request.toString()))
        val response=result["singer"] as? JsonObject?:error("QQ 未返回歌手内容")
        check(response["code"]?.jsonPrimitive?.intOrNull==0){"QQ 歌手接口暂不可用，请稍后重试"}
        val data=response["data"] as? JsonObject?:error("QQ 歌手内容格式无效")
        val rows=data["songlist"] as? JsonArray?:error("QQ 未返回歌手歌曲列表")
        return@withTimeout PlatformPage(songs=rows.mapNotNull{row->(row as? JsonObject)?.let{song("tx",it)}},more=(data["total_song"]?.jsonPrimitive?.intOrNull?:rows.size)>page*30)
      }
      if(section=="daily"){
        qqUid()
        val request=Request.Builder().url("https://c.y.qq.com/node/musicmac/v6/index.html").header("Cookie",readCookie("tx")).header("Referer","https://y.qq.com/").header("User-Agent","Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 Chrome/131.0.0.0 Safari/537.36").build()
        val html=client.newCall(request).awaitResponse().use{r->
          check(r.isSuccessful){"QQ 每日推荐暂不可用"}
          r.body.byteStream().use{input->val out=java.io.ByteArrayOutputStream();val b=ByteArray(8192);while(true){currentCoroutineContext().ensureActive();val n=input.read(b);if(n<0)break;check(out.size()+n<=4*1024*1024);out.write(b,0,n)};out.toString("UTF-8")}
        }
        val tile=Jsoup.parse(html).select(".mod_for_u .playlist__item").firstOrNull{it.select(".playlist__name").text().trim()=="今日私享"}
        val listId=tile?.selectFirst(".playlist__link")?.attr("data-rid").orEmpty()
        check(listId.matches(Regex("[0-9]+"))){"QQ 没有返回每日推荐，请重新登录或稍后重试"}
        return@withTimeout qqList(listId,page)
      }
      if(section=="recommend"){
        val data=buildJsonObject{putJsonObject("comm"){put("ct",24)};putJsonObject("playlist"){put("module","playlist.PlayListPlazaServer");put("method","get_playlist_by_category");putJsonObject("param"){put("id",3317);put("curPage",page);put("size",20);put("order",5);put("titleid",3317)}}}
        val r=http("tx","https://u.y.qq.com/cgi-bin/musicu.fcg",mapOf("data" to data.toString()))
        val rows=(r["playlist"] as? JsonObject)?.get("data")?.jsonObject?.get("v_playlist") as? JsonArray?:error("QQ 推荐歌单暂不可用")
        return@withTimeout PlatformPage(items=rows.map{val v=it.jsonObject;PlatformCollection(v.text("tid","dissid"),v.text("title","dissname"),v.text("cover_url_big","cover_url_medium"))},more=rows.size>=20)
      }
      val uid=qqUid()
      if(section=="artists"){
        val result=http("tx","https://c.y.qq.com/rsc/fcgi-bin/fcg_order_singer_getlist.fcg",qqParams()+mapOf("utf8" to "1","uin" to uid,"page" to page.toString(),"perpage" to "30"))
        check(result["code"]?.jsonPrimitive?.intOrNull==0){"QQ 关注歌手读取失败，请检查登录状态"}
        val rows=result["list"] as? JsonArray?:error("QQ 未返回关注歌手列表")
        val items=rows.mapNotNull{it as? JsonObject}.mapNotNull{row->
          val mid=PlatformContentCodec.id(row,"singermid","singer_mid","mid");if(mid.isBlank())null else
            PlatformCollection(mid,row.text("singername","singer_name","name"),"https://y.gtimg.cn/music/photo_new/T001R500x500M000$mid.jpg",kind="artist")
        }
        return@withTimeout PlatformPage(items=items,more=(result["num"]?.jsonPrimitive?.intOrNull?:rows.size)>page*30)
      }
      if(section in listOf("my","liked")){
        val r=http("tx","https://c.y.qq.com/rsc/fcgi-bin/fcg_user_created_diss",qqParams()+mapOf("hostuin" to uid,"sin" to "0","size" to "200"))
        check(r["code"]?.jsonPrimitive?.intOrNull==0){"无法读取 QQ 歌单，请检查账号状态"}
        qqOwner=uid to (r["data"] as? JsonObject)?.text("encrypt_uin").orEmpty()
        val rows=((r["data"] as? JsonObject)?.get("disslist") as? JsonArray).orEmpty().map{it.jsonObject}
        if(section=="liked"){
          val liked=rows.firstOrNull{it.text("dirid")=="201"||it.text("diss_name").contains("喜欢")}?:return@withTimeout qqDirectory("201",page)
          return@withTimeout qqList(PlatformContentCodec.qqCollection(liked,own=true)?.id?:"dir:201",page)
        }
        return@withTimeout PlatformPage(items=PlatformContentCodec.distinctCollections(rows.mapNotNull{PlatformContentCodec.qqCollection(it,own=true)}))
      }
      if(section in listOf("sub","albums")){
        val r=http("tx","https://c.y.qq.com/fav/fcgi-bin/fcg_get_profile_order_asset.fcg",qqParams()+mapOf("ct" to "20","cid" to "205360956","userid" to uid,"reqtype" to if(section=="sub")"3" else "2","sin" to ((page-1)*30).toString(),"ein" to (page*30-1).toString()))
        check(r["code"]?.jsonPrimitive?.intOrNull==0){"QQ 收藏内容暂不可用"}
        val data=r["data"]!!.jsonObject;val rows=(data[if(section=="sub")"cdlist" else "albumlist"] as? JsonArray).orEmpty()
        return@withTimeout PlatformPage(items=PlatformContentCodec.distinctCollections(rows.mapNotNull{(it as? JsonObject)?.let{v->PlatformContentCodec.qqCollection(v,album=section=="albums")}}),more=(data[if(section=="sub")"totaldiss" else "totalalbum"]?.jsonPrimitive?.intOrNull?.let{page*30<it}?: (rows.size>=30)))
      }
      if(section=="album"){
        val r=http("tx","https://c.y.qq.com/v8/fcg-bin/fcg_v8_album_info_cp.fcg",qqParams()+mapOf("albummid" to id));val rows=(r["data"] as? JsonObject)?.get("list") as? JsonArray?:error("QQ 专辑暂不可用")
        return@withTimeout PlatformPage(songs=rows.mapNotNull{song("tx",it.jsonObject)})
      }
      error("该平台暂不支持此内容")
    }
    // Kugou read-only signed requests; no cloud writes, source plugin access, or account mutations.
    val result=when(section){
      "my","sub","liked"->{val c=cookies("kg");require(c["userid"].orEmpty().isNotBlank()&&c["token"].orEmpty().isNotBlank()){"请先登录酷狗或导入有效登录信息"};kg("/v7/get_all_list",mapOf("plat" to "1"),buildJsonObject{put("userid",c["userid"]!!.toLongOrNull()?:0);put("token",c["token"]!!);put("total_ver",979);put("type",2);put("page",if(section=="liked")1 else page);put("pagesize",30)},"cloudlist.service.kugou.com")}
      "playlist"->kg("/pubsongs/v2/get_other_list_file_nofilt",mapOf("area_code" to "1","begin_idx" to ((page-1)*30).toString(),"plat" to "1","type" to "1","mode" to "1","personal_switch" to "1","pagesize" to "30","global_collection_id" to id))
      "daily"->kg("/everyday_song_recommend",mapOf("platform" to "ios"),null,"everydayrec.service.kugou.com",postEmpty=true)
      else->error("该平台暂不支持此内容")
    }
    if(section in listOf("my","sub","liked")){
      val rows=array(result,{it.text("global_collection_id","list_create_listid").isNotBlank()})
      fun collection(v:JsonObject)=PlatformCollection(v.text("global_collection_id","list_create_listid"),v.text("name","listname","list_name"),v.text("cover","cover_url").replace("{size}","400"))
      if(section=="liked"){
        val liked=rows.firstOrNull{it.text("is_def")=="2"} ?: rows.firstOrNull{it.text("name","listname","list_name").contains("喜欢")}
          ?:error("酷狗未返回喜欢歌单，请检查登录状态")
        return@withTimeout load("kg","playlist",page,collection(liked).id)
      }
      val owner=cookies("kg")["userid"].orEmpty()
      val classified=rows.map { row -> row to PlatformContentCodec.kugouOwned(row,owner) }
      check(classified.none { it.second==null }) { "酷狗未返回明确的歌单归属，请刷新后重试" }
      val items=classified.filter { (_,own) -> own==(section=="my") }.map { collection(it.first) }
      // A raw page may contain only the other category. It must not terminate pagination.
      return@withTimeout PlatformPage(items=items,more=rows.size>=30,advanceWithoutItems=items.isEmpty()&&rows.isNotEmpty())
    }
    val rows=array(result,{it.text("hash","song_hash").isNotBlank()||(it["audio_info"] as? JsonObject)?.text("hash").isNullOrBlank().not()})
    val songs=rows.mapNotNull{song("kg",it)}
    PlatformPage(songs=songs,more=section=="playlist"&&songs.size>=30)
  } } catch(e:TimeoutCancellationException) {
    currentCoroutineContext().ensureActive()
    throw java.io.IOException("平台歌单请求超时，可重试继续加载",e)
  }
}
