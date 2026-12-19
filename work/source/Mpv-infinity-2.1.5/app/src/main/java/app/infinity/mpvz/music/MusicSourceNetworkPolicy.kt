/* SPDX-License-Identifier: AGPL-3.0-or-later */
package app.infinity.mpvz.music

import okhttp3.*
import okhttp3.HttpUrl.Companion.toHttpUrl
import java.net.InetAddress
import java.net.Proxy
import java.util.concurrent.atomic.AtomicInteger

internal fun musicSourceUsesBuiltinTransport(source: String) = source in setOf("account.wy", "account.tx", "bilibili", "mv.wy", "mv.tx")

/** Extension-only transport. Bounded, validated redirects; no proxy or private destinations. */
internal class MusicSourceNetworkPolicy(private val permissions: MusicSourcePermissions, private val resolver: Dns = Dns.SYSTEM) {
  fun validate(raw: String): HttpUrl {
    require(permissions.publicInternet) { "未授权音源访问网络" }
    require(raw.length <= 16_384) { "音源地址过长" }
    val url = raw.toHttpUrl()
    require(url.username.isEmpty() && url.password.isEmpty()) { "音源地址不允许包含身份信息" }
    require((url.scheme == "https" && url.port == 443) ||
      (permissions.insecureHttp && url.scheme == "http" && url.port == 80)) { "音源只允许已授权的标准 HTTP(S) 端口" }
    if(url.host.contains(':') || url.host.all { it.isDigit() || it=='.' }) require(musicSourcePublicAddress(InetAddress.getByName(url.host))){"音源不能访问内网、回环或保留地址"}
    return url
  }
  fun client(base: OkHttpClient, onRedirect: () -> Unit = {}): OkHttpClient {
    val system = resolver === Dns.SYSTEM
    return base.newBuilder()
      .proxy(Proxy.NO_PROXY)
      .dns(if (system) publicDns else checkedDns(resolver))
      .followRedirects(false).followSslRedirects(false).retryOnConnectionFailure(false)
      .protocols(listOf(Protocol.HTTP_1_1))
      .connectionPool(if (system) publicPool else ConnectionPool(0, 1L, java.util.concurrent.TimeUnit.SECONDS))
      .addInterceptor(MusicSourceRedirectInterceptor(::validate, onRedirect)).build()
  }

  private companion object {
    // Only already checked public HTTP/1.1 connections. No sharing with the account or download
    // clients, or with a different DNS implementation. URL permissions still run on every hop.
    val publicPool = ConnectionPool(4, 30L, java.util.concurrent.TimeUnit.SECONDS)
    val publicDns = checkedDns(Dns.SYSTEM)
    fun checkedDns(resolver: Dns) = Dns { host ->
      resolver.lookup(host).also { addresses ->
        if (addresses.isEmpty() || !addresses.all(::musicSourcePublicAddress)) {
          throw java.net.UnknownHostException("音源不能访问内网、回环或保留地址")
        }
      }
    }
  }
}

internal fun musicSourcePublicAddress(address: InetAddress): Boolean {
  if (address.isAnyLocalAddress || address.isLoopbackAddress || address.isLinkLocalAddress || address.isSiteLocalAddress || address.isMulticastAddress) return false
  val b = address.address.map { it.toInt() and 255 }
  if (b.size == 4) {
    val a=b[0];val c=b[1]
    return a !in listOf(0,10,127) && a < 224 && !(a==100 && c in 64..127) &&
      !(a==169 && c==254) && !(a==172 && c in 16..31) && !(a==192 && (c==168 || c==0 && b[2] in listOf(0,2))) &&
      !(a==192 && c==88 && b[2]==99) && !(a==198 && (c in 18..19 || c==51 && b[2]==100)) && !(a==203 && c==0 && b[2]==113)
  }
  // Only global unicast; reject special/documentation/tunnel blocks within it too.
  return b.size==16 && (b[0] and 0xe0)==0x20 &&
    !(b[0]==0x20 && b[1]==0x01 && (b[2]<2 || (b[2]==0x0d && b[3]==0xb8))) &&
    !(b[0]==0x20 && b[1]==0x02) && !(b[0]==0x3f && b[1]>=0xf0)
}

internal class MusicSourceNetworkBudget {
  private val requests=AtomicInteger()
  private var received=0L
  fun request(data: String, headers: String) {
    require(requests.incrementAndGet() <= 8) { "音源网络请求次数超限" }
    require(data.length <= 256*1024 && headers.length <= 16*1024) { "音源请求内容超限" }
  }
  @Synchronized fun received(bytes: Int) {
    received += bytes
    require(received <= 8L*1024*1024) { "音源响应总量超限" }
  }
}
