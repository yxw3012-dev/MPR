/* SPDX-License-Identifier: AGPL-3.0-or-later */
package app.infinity.mpvz.music

import okhttp3.HttpUrl
import okhttp3.Interceptor
import okhttp3.Response
import java.io.IOException

/** Application interceptor: close every intermediate response and validate before each new hop. */
internal class MusicSourceRedirectInterceptor(
  private val validate:(String)->HttpUrl,
  private val onRedirect:()->Unit={},
) : Interceptor {
  override fun intercept(chain:Interceptor.Chain):Response {
    var request=chain.request()
    val visited=mutableSetOf<String>()
    var redirects=0
    while(true){
      if(chain.call().isCanceled())throw IOException("音源请求已取消")
      validate(request.url.toString())
      if(!visited.add(request.url.toString()))throw IOException("音源地址发生循环跳转")
      val response=chain.proceed(request)
      if(response.code !in setOf(301,302,303,307,308))return response
      try {
        val location=response.header("Location") ?: return response
        if(redirects++>=5)throw IOException("音源地址跳转次数过多")
        val target=request.url.resolve(location) ?: throw IOException("音源跳转地址无效")
        validate(target.toString())
        val builder=request.newBuilder().url(target)
        val method=if(response.code==303&&request.method!="HEAD" || response.code in setOf(301,302)&&request.method=="POST")"GET" else request.method
        if(method!=request.method){
          builder.method(method,null).removeHeader("Content-Type").removeHeader("Content-Length").removeHeader("Transfer-Encoding")
        }else if(request.body?.isOneShot()==true)throw IOException("音源请求内容不能重复发送")
        val sameOrigin=request.url.scheme==target.scheme&&request.url.host==target.host&&request.url.port==target.port
        if(!sameOrigin){
          val allowed=setOf("accept","accept-encoding","user-agent","range","if-range")
          request.headers.names().filter{it.lowercase(java.util.Locale.ROOT) !in allowed}.forEach(builder::removeHeader)
        }
        onRedirect()
        request=builder.build()
      }catch(e:IllegalArgumentException){response.close();throw IOException("音源跳转目标未获授权",e)}
       catch(e:Throwable){response.close();throw e}
      response.close()
    }
  }
}
