/* SPDX-License-Identifier: AGPL-3.0-or-later */
package app.infinity.mpvz.music

import kotlinx.serialization.json.*
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import org.jsoup.Jsoup

internal object MusicMvCodec {
  private fun JsonObject.text(vararg keys:String)=keys.firstNotNullOfOrNull{(get(it) as? JsonPrimitive)?.contentOrNull?.takeIf(String::isNotBlank)}.orEmpty()
  fun item(platform:String,row:JsonObject):OnlineSong? {
    val id=row.text(if(platform=="tx")"vid"else"id","mv_id")
    if(!id.matches(if(platform=="tx")Regex("[A-Za-z0-9]+")else Regex("[0-9]+")))return null
    val artists=((row["artists"]?:row["singers"]?:row["singer"]) as? JsonArray).orEmpty().mapNotNull{(it as? JsonObject)?.text("name","singer_name")}.filter{it.isNotBlank()}.joinToString("、").ifBlank{row.text("artistName","singername","singer_name")}
    val seconds=row.text("duration","interval").toDoubleOrNull()?.let{if(platform=="wy")it/1000 else it}?.toInt()?:0
    val cover=row.text("cover","cover_pic","picurl","pic_url","mv_pic_url","pic").let{if(it.startsWith("http://"))"https://"+it.removePrefix("http://")else if(it.startsWith("//"))"https:$it"else it}
    val title=Jsoup.parse(row.text("name","title","mv_name","mvname","title_main")).text()
    if(title.isBlank())return null
    return OnlineSong(platform,id,title,artists,cover=cover,duration=seconds,raw=row,kind="mv")
  }
  fun secureUrl(raw:String,platform:String):String? {
    val url=raw.toHttpUrlOrNull()?:return null
    val allowed=if(platform=="tx")listOf("qq.com","gtimg.com")else listOf("126.net","163.com")
    if(url.username.isNotEmpty()||url.password.isNotEmpty()||allowed.none{url.host==it||url.host.endsWith(".$it")})return null
    return when {url.isHttps&&url.port==443->url.toString();url.scheme=="http"&&url.port==80->url.newBuilder().scheme("https").port(443).build().toString();else->null}
  }
  fun qqUrl(root:JsonObject,vid:String):String {
    val reply=root["req_0"] as? JsonObject ?: error("QQ 未返回MV地址")
    check(reply["code"]?.jsonPrimitive?.intOrNull==0){"QQ MV播放接口暂不可用"}
    val data=(reply["data"] as? JsonObject)?.get(vid) as? JsonObject ?: error("QQ 未提供对应MV内容")
    val streams=(data["mp4"] as? JsonArray).orEmpty().mapNotNull{it as? JsonObject}
    return streams.asSequence().filter{it["code"]?.jsonPrimitive?.intOrNull in listOf(null,0)}
      .flatMap{stream->(stream["url"] as? JsonArray).orEmpty().asSequence().mapNotNull{entry->
        val base=(entry as? JsonPrimitive)?.contentOrNull?.let{secureUrl(it,"tx")}?.toHttpUrlOrNull()?:return@mapNotNull null
        val filename=stream.text("cn");val key=stream.text("vkey")
        val media=if(base.encodedPath.endsWith('/')){
          if(!filename.matches(Regex("[A-Za-z0-9_.-]+"))||key.isBlank())return@mapNotNull null
          base.resolve(filename)?:return@mapNotNull null
        }else base
        val signed=media.newBuilder().apply{
          base.queryParameterNames.forEach{name->if(media.queryParameter(name)==null)base.queryParameterValues(name).forEach{addQueryParameter(name,it)}}
          if(key.isNotBlank()&&media.queryParameter("vkey")==null)addQueryParameter("vkey",key)
        }.build()
        secureUrl(signed.toString(),"tx")
      }}.firstOrNull() ?: error("QQ 未返回可用的完整MV地址")
  }
}
