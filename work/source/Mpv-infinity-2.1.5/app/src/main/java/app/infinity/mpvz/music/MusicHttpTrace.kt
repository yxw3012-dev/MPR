/* SPDX-License-Identifier: AGPL-3.0-or-later */
package app.infinity.mpvz.music

import okhttp3.*
import java.net.InetAddress
import java.net.InetSocketAddress
import java.net.Proxy
import java.io.IOException

/** Only timings leave this listener. Addresses, headers, URLs and exception text are never logged. */
internal class MusicHttpTrace(private val trace: MusicPlaybackTrace?) : EventListener() {
  private var dns = 0L
  private var connect = 0L
  private var tls = 0L
  private fun start(stage: MusicPlaybackStage): Long {
    trace?.record(stage, MusicPlaybackOutcome.START, 0); return System.nanoTime()
  }
  private fun end(stage: MusicPlaybackStage, started: Long, outcome: MusicPlaybackOutcome = MusicPlaybackOutcome.OK) {
    if (started != 0L) trace?.record(stage, outcome, System.nanoTime() - started)
  }
  override fun dnsStart(call: Call, domainName: String) { dns = start(MusicPlaybackStage.HTTP_DNS) }
  override fun dnsEnd(call: Call, domainName: String, inetAddressList: List<InetAddress>) { end(MusicPlaybackStage.HTTP_DNS, dns); dns = 0 }
  override fun connectStart(call: Call, inetSocketAddress: InetSocketAddress, proxy: Proxy) { connect = start(MusicPlaybackStage.HTTP_CONNECT) }
  override fun secureConnectStart(call: Call) { tls = start(MusicPlaybackStage.HTTP_TLS) }
  override fun secureConnectEnd(call: Call, handshake: Handshake?) { end(MusicPlaybackStage.HTTP_TLS, tls); tls = 0 }
  override fun connectEnd(call: Call, inetSocketAddress: InetSocketAddress, proxy: Proxy, protocol: Protocol?) { end(MusicPlaybackStage.HTTP_CONNECT, connect); connect = 0 }
  override fun connectFailed(call: Call, inetSocketAddress: InetSocketAddress, proxy: Proxy, protocol: Protocol?, ioe: IOException) {
    end(MusicPlaybackStage.HTTP_CONNECT, connect, MusicPlaybackOutcome.ERROR); connect = 0
    end(MusicPlaybackStage.HTTP_TLS, tls, MusicPlaybackOutcome.ERROR); tls = 0
  }
  override fun callFailed(call: Call, ioe: IOException) {
    end(MusicPlaybackStage.HTTP_DNS, dns, MusicPlaybackOutcome.ERROR); dns = 0
  }
}
