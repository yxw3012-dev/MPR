/* SPDX-License-Identifier: AGPL-3.0-or-later */
package app.infinity.mpvz.music

import org.junit.Assert.*
import org.junit.Test

class MusicTerminalMessageTest {
  @Test fun distinguishesLoginFromAccessDenialWithoutChangingTransportPolicy() {
    val auth = musicHttpError(401)
    val forbidden = musicHttpError(403)
    // Preserve backoff rules; the UI must not turn this into proof of an expired login.
    assertEquals(MusicFailureKind.AUTH, forbidden.kind)
    assertTrue(musicTerminalMessage(auth.kind, httpStatus = auth.httpStatus).contains("账号验证失败"))
    val denied = musicTerminalMessage(forbidden.kind, httpStatus = forbidden.httpStatus)
    assertTrue(denied.contains("访问受限"))
    assertFalse(denied.contains("账号验证失败"))
  }
  @Test fun providesSafeAdviceForTerminalCategories() {
    val examples = mapOf(
      MusicFailureKind.PERMISSION to "未获授权", MusicFailureKind.PREVIEW to "试听",
      MusicFailureKind.RATE_LIMIT to "频繁", MusicFailureKind.NETWORK to "网络",
      MusicFailureKind.TIMEOUT to "超时", MusicFailureKind.DECODE to "解码",
      MusicFailureKind.AUDIO_OUTPUT to "输出设备", MusicFailureKind.NO_ROUTE to "音源管理"
    )
    for ((kind, hint) in examples) {
      val text = musicTerminalMessage(kind, "abc12345-secret-marker")
      assertTrue(text, text.contains(hint))
      assertTrue(text, text.contains("abc12345"))
      assertFalse(text, text.contains("secret-marker"))
    }
    assertFalse(musicTerminalMessage(MusicFailureKind.PROXY, "smb://secret").contains("smb:"))
  }
  @Test fun httpEvidenceDoesNotLeakToAnotherTicketOrKind() {
    val requests = MusicPlaybackRequests()
    val first = requests.select("fixture-one")
    first.failed(MusicFailureKind.AUTH, MusicLayer.UPSTREAM, 403)
    assertEquals(403, first.failureHttpStatus(MusicFailureKind.AUTH))
    assertNull(first.failureHttpStatus(MusicFailureKind.DECODE))
    val second = requests.select("fixture-two")
    assertNull(second.failureHttpStatus(MusicFailureKind.AUTH))
    assertFalse(requests.ifCurrent(first) { fail("superseded") })
  }
}
