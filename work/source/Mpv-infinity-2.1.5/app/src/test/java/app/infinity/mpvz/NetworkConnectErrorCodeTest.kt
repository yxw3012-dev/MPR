/* SPDX-License-Identifier: AGPL-3.0-or-later */
package app.infinity.mpvz

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Test

class NetworkConnectErrorCodeTest {
  @Test fun logsOnlyFixedCategoriesEvenForWrappedExceptions() {
    val privateMarker = "private-fixture-share/smb://fixture.invalid/token"
    val fixtures = listOf(
      SecurityException(privateMarker) to "permission",
      java.net.UnknownHostException(privateMarker) to "dns",
      javax.net.ssl.SSLException(privateMarker) to "tls",
      java.net.SocketTimeoutException(privateMarker) to "timeout",
      java.net.ConnectException(privateMarker) to "connect",
      java.io.IOException(privateMarker) to "io",
      IllegalStateException(privateMarker) to "unknown",
    )
    for ((error, expected) in fixtures) {
      val code = networkConnectErrorCode(IllegalStateException(privateMarker, error))
      assertEquals(expected, code)
      assertFalse(code.contains(privateMarker))
    }
  }
}
