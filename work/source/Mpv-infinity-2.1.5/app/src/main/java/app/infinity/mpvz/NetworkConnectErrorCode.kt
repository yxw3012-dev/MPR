/* SPDX-License-Identifier: AGPL-3.0-or-later */
package app.infinity.mpvz

/** Fixed codes keep raw share names, paths, URLs and exception details out of logcat. */
internal fun networkConnectErrorCode(error: Throwable): String {
  val causes = generateSequence(error) { it.cause }.take(8).toList()
  return when {
    causes.any { it is SecurityException } -> "permission"
    causes.any { it is java.net.UnknownHostException } -> "dns"
    causes.any { it is javax.net.ssl.SSLException } -> "tls"
    causes.any { it is java.net.SocketTimeoutException } -> "timeout"
    causes.any { it is java.net.ConnectException } -> "connect"
    causes.any { it is java.io.IOException } -> "io"
    else -> "unknown"
  }
}
