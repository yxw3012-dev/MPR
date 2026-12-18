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
  fun qqUrls(root: JsonObject, vid: String, trace: MusicPlaybackTrace? = null): List<String> {
    val reply = root["req_0"] as? JsonObject ?: throw MusicResolutionException(MusicFailureKind.PARSE, "QQ 未返回 MV 授权")
    val code = reply.text("code")
    if (code != "0") throw musicBusinessError(code, "QQ MV 播放接口不可用", MusicFailureKind.PARSE)
    val data = (reply["data"] as? JsonObject)?.get(vid) as? JsonObject
      ?: throw MusicResolutionException(MusicFailureKind.NOT_FOUND, "QQ 未提供对应的 MV 内容")
    MusicGrantPolicy.check(data)
    val streams = (data["mp4"] as? JsonArray).orEmpty().filterIsInstance<JsonObject>()
    val urls = linkedSetOf<String>()
    var failure: MusicResolutionException? = null
    for ((index, stream) in streams.take(12).withIndex()) {
      val result = stream.text("code")
      try {
        if (result.isNotBlank() && result != "0") throw musicBusinessError(result, "QQ MV 未授予播放权限", MusicFailureKind.PERMISSION)
        MusicGrantPolicy.check(stream, result)
        val filename = stream.text("cn")
        val key = stream.text("vkey")
        val before = urls.size
        for (entry in (stream["url"] as? JsonArray).orEmpty().take(8)) {
          val base = (entry as? JsonPrimitive)?.contentOrNull?.let { secureUrl(it, "tx") }?.toHttpUrlOrNull() ?: continue
          val media = if (base.encodedPath.endsWith('/')) {
            if (!filename.matches(Regex("[A-Za-z0-9_.-]+")) || filename in setOf(".", "..") || key.isBlank()) continue
            base.resolve(filename) ?: continue
          } else base
          val signed = media.newBuilder().apply {
            base.queryParameterNames.forEach { name ->
              if (media.queryParameter(name) == null) base.queryParameterValues(name).forEach { addQueryParameter(name, it) }
            }
            if (key.isNotBlank() && media.queryParameter("vkey") == null) addQueryParameter("vkey", key)
          }.build()
          secureUrl(signed.toString(), "tx")?.let { urls.add(it) }
          if (urls.size >= 3 || urls.size - before >= 2) break
        }
        trace?.record(MusicPlaybackStage.AUDIO, if (urls.size > before) MusicPlaybackOutcome.OK else MusicPlaybackOutcome.REJECTED,
          detail = "mp4=$index", count = urls.size - before, code = result)
        if (urls.size >= 3) break
      } catch (e: MusicResolutionException) {
        failure = e
        trace?.error(MusicPlaybackStage.AUDIO, e, detail = "mp4=$index")
      }
    }
    if (urls.isEmpty()) throw failure ?: MusicResolutionException(MusicFailureKind.NOT_FOUND, "QQ 未返回可用的完整 MV 地址")
    return urls.toList()
  }
}
