/* SPDX-License-Identifier: AGPL-3.0-or-later */
package app.infinity.mpvz.music

import okhttp3.HttpUrl.Companion.toHttpUrlOrNull

internal object MusicMediaUrl {
  fun secureUrl(raw:String,platform:String):String? {
    val url=raw.toHttpUrlOrNull()?:return null
    val allowed=if(platform=="tx")listOf("qq.com","gtimg.com")else listOf("126.net","163.com")
    if(url.username.isNotEmpty()||url.password.isNotEmpty()||allowed.none{url.host==it||url.host.endsWith(".$it")})return null
    return when {url.isHttps&&url.port==443->url.toString();url.scheme=="http"&&url.port==80->url.newBuilder().scheme("https").port(443).build().toString();else->null}
  }
}
