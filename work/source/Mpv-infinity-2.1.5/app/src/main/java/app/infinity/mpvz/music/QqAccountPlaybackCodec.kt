/* SPDX-License-Identifier: AGPL-3.0-or-later */
package app.infinity.mpvz.music

import kotlinx.serialization.json.*
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull

/** First-party, normally authorized VKey requests; no encrypted-resource or preview fallback. */
internal object QqAccountPlaybackCodec {
  private fun JsonObject.text(key:String)=(get(key) as? JsonPrimitive)?.contentOrNull.orEmpty()
  fun requestQualities(song:OnlineSong,qualities:List<String>,uid:String,key:String,guid:String):JsonObject {
    require(qualities.isNotEmpty()&&qualities.size<=3)
    val requests=qualities.map{request(song,it,uid,key,guid)}
    val base=requests.first();val operation=base["req_0"]!!.jsonObject;val param=operation["param"]!!.jsonObject
    val combined=JsonObject(param+listOf("filename","songmid","songtype").associateWith{field->JsonArray(requests.flatMap{(it["req_0"]!!.jsonObject["param"]!!.jsonObject[field] as JsonArray).toList()})})
    return JsonObject(base+("req_0" to JsonObject(operation+("param" to combined))))
  }
  fun responseQualities(song:OnlineSong,qualities:List<String>,root:JsonObject):ResolvedMusic {
    val operation=root["req_0"] as? JsonObject?:error("QQ 未返回播放授权结果")
    val data=operation["data"] as? JsonObject?:error("QQ 未返回播放授权内容")
    val rows=(data["midurlinfo"] as? JsonArray).orEmpty();var failure:Exception?=null
    for((index,quality)in qualities.withIndex()){
      val prefix=when(quality){"flac"->"F000";"320k"->"M800";else->"M500"}
      val row=rows.firstOrNull{(it as? JsonObject)?.text("filename")?.startsWith(prefix)==true}
        ?: rows.getOrNull(index)?.takeIf{(it as? JsonObject)?.text("filename").isNullOrBlank()} ?: continue
      val singleData=JsonObject(data+("midurlinfo" to JsonArray(listOf(row))))
      val singleRoot=JsonObject(root+("req_0" to JsonObject(operation+("data" to singleData))))
      try{return response(song,quality,singleRoot)}
      catch(e:Exception){failure=e}
    }
    throw failure?:IllegalStateException("QQ 账号在请求音质及可降级音质均未获得播放授权")
  }
  fun request(song:OnlineSong,quality:String,uid:String,key:String,guid:String):JsonObject {
    require(song.platform=="tx"&&song.id.matches(Regex("[A-Za-z0-9]+"))) { "QQ 歌曲标识无效" }
    require(uid.matches(Regex("[0-9]+"))&&key.isNotBlank()){ "QQ 登录信息不完整，请重新登录" }
    val format=when(quality){"128k"->"M500" to ".mp3";"320k"->"M800" to ".mp3";"flac"->"F000" to ".flac";else->error("QQ 账号暂不支持请求的音质")}
    val media=(song.raw["file"] as? JsonObject)?.text("media_mid").orEmpty().ifBlank{song.raw.text("strMediaMid")}.ifBlank{song.raw.text("media_mid")}
    require(media.isBlank()||media.matches(Regex("[A-Za-z0-9]+"))){"QQ 媒体标识无效"}
    val filename=format.first+(media.ifBlank{song.id+song.id})+format.second
    return buildJsonObject {
      putJsonObject("comm"){put("ct",24);put("cv",0);put("format","json");put("uin",uid);put("authst",key);put("tmeLoginType",if(key.startsWith("W_X"))1 else 2)}
      putJsonObject("req_0"){
        put("module","music.vkey.GetVkey");put("method","UrlGetVkey")
        putJsonObject("param"){put("uin",uid);put("guid",guid);put("ctx",0);putJsonArray("songmid"){add(song.id)};putJsonArray("songtype"){add((song.raw["type"] as? JsonPrimitive)?.intOrNull ?: 0)};putJsonArray("filename"){add(filename)}}
      }
      putJsonObject("cdn"){put("module","music.audioCdnDispatch.cdnDispatch");put("method","GetCdnDispatch");putJsonObject("param"){put("guid",guid);put("uid","0");put("use_new_domain",1);put("use_ipv6",1)}}
    }
  }
  fun response(song:OnlineSong,quality:String,root:JsonObject,now:Long=System.currentTimeMillis()):ResolvedMusic {
    val reply=root["req_0"] as? JsonObject ?: error("QQ 未返回播放授权结果")
    require((root["code"] as? JsonPrimitive)?.intOrNull in listOf(null,0) && (reply["code"] as? JsonPrimitive)?.intOrNull==0){"QQ 播放授权失败，请检查账号状态及歌曲权限"}
    val data=reply["data"] as? JsonObject ?: error("QQ 播放授权内容无效")
    val row=(data["midurlinfo"] as? JsonArray)?.singleOrNull() as? JsonObject ?: error("QQ 未返回对应歌曲的播放地址")
    require((row["result"] as? JsonPrimitive)?.intOrNull==0 && (row.text("songmid").isBlank()||row.text("songmid")==song.id)){"QQ 账号未获得该歌曲的播放授权"}
    require(row["freeTrialInfo"] in listOf(null,JsonNull)&&row["trialInfo"] in listOf(null,JsonNull)){"QQ 账号仅提供试听片段"}
    val path=row.text("purl");require(path.isNotBlank()){ "QQ 账号未返回可用播放链接，请确认歌曲权限" }
    val cdn=(root["cdn"] as? JsonObject)?.get("data") as? JsonObject
    val nodes=((data["sip"] as? JsonArray).orEmpty()+(cdn?.get("sip") as? JsonArray).orEmpty()).mapNotNull{(it as? JsonPrimitive)?.contentOrNull}
    val urls=if(path.startsWith("https://")||path.startsWith("http://"))listOf(path) else nodes.mapNotNull{it.toHttpUrlOrNull()?.resolve(path)?.toString()}
    val url=urls.mapNotNull{it.toHttpUrlOrNull()}.filter{it.username.isEmpty()&&it.password.isEmpty()&&it.host.endsWith(".qq.com")}
      .map{if(!it.isHttps&&it.port==80)it.newBuilder().scheme("https").port(443).build() else it}
      .firstOrNull{it.isHttps&&it.port==443}
      ?: error("QQ 未提供安全可用的音频服务器地址")
    val expiry=(data["expiration"] as? JsonPrimitive)?.longOrNull?.takeIf{it>0}?.coerceAtMost(7200)?.let{now+it*1000}
    return ResolvedMusic(song,url.toString(),"account.tx",quality,headers=mapOf("Referer" to "https://y.qq.com/"),expiresAtMillis=expiry)
  }
}
