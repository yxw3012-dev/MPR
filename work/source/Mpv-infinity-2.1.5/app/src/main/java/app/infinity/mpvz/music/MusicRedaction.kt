/* SPDX-License-Identifier: AGPL-3.0-or-later */
package app.infinity.mpvz.music

import java.security.MessageDigest
import java.util.Locale

/** The exporter never receives a request, cookie jar, response body, player URI or JS program. */
internal object MusicRedaction {
  private val link = Regex(
    """(?i)(?:\b(?:https?|rtsp|rtmp|file|content|lxmusic)(?::|%3a|%253a)(?:(?:\\?/|%2f){2})?|(?:127\.0\.0\.1|localhost|\[::1])(?::\d+)?/)[^\s"'<>]*""",
  )
  private val privateHeader = Regex(
    """(?i)(?:^|[\s"',;{])(?:set-cookie|cookie|proxy-authorization|authorization|x-api-key|x-auth-token|x-access-token|x-authorization|x-auth|referer|http-header-fields)["']?\s*[:=].*""",
  )
  private val secret = Regex(
    """(?i)(?:\b|_)(?:[a-z0-9_-]*(?:token|cookie|passwd|password|secret|session[_-]?id|signature|credential|api[_-]?key|access[_-]?key)|sign|sig|key|auth|authst|vkey|purl|w_rid|wts|wsSecret|wsTime|deadline|expir(?:y|es|ation|esatmillis)|csrf|csrf_token|music_u|music_a|qqmusic_key|qm_keyst|uin|wxuin|uid|user[_-]?id|account[_-]?id|guid|phone|email|sid|buvid\w*)["']?\s*(?::|=|%3[dDaA])\s*.*""",
  )
  private val opaque = Regex(
    """(?i)\b(?:bearer|basic)\s+\S+|(?:^|/)[a-z0-9_-]{24,}/(?:play|download)/[^\s]+|[a-z0-9_+/=-]{40,}|\b[\w.+-]+@[\w.-]+\.\w+\b|(?<!\d)\d{10,}(?!\d)""",
  )
  private val headerName = Regex("""(?i)(?:set-cookie|cookie|authorization|proxy-authorization|x-auth-token|x-api-key)""")
  private val control = Regex("""[\u0000-\u001f\u007f\u202a-\u202e\u2066-\u2069]+""")

  fun clean(raw: String?, max: Int = 180): String {
    if (raw.isNullOrBlank()) return ""
    // Limit untrusted error work before regex matching. A sensitive header owns the rest of a line.
    val text = control.replace(raw.take(2048), " ")
    val safe = privateHeader.replace(text, " [凭证已隐藏]")
    val stripped = secret.replace(link.replace(safe, "[地址已隐藏]"), "[参数已隐藏]")
    return opaque.replace(stripped, "[已隐藏]").trim().take(max)
  }

  /** Crash dumps and logcat may split a folded header into separately prefixed lines. */
  class Lines {
    private var waiting = false
    private var header = false

    fun next(raw: String, tag: String = ""): String {
      val text = raw.take(2048)
      val continuation = waiting || header && text.firstOrNull()?.isWhitespace() == true
      val sensitive = privateHeader.containsMatchIn(text) || headerName.matches(tag)
      header = sensitive || continuation && text.isNotBlank()
      waiting = sensitive && text.trimEnd().lastOrNull() in listOf(':', '=')
      return if (continuation || headerName.matches(tag)) "[凭证已隐藏]" else clean(text, 2048)
    }
  }

  fun lines(text: String): String {
    val cleaner = Lines()
    return text.lineSequence().joinToString("\n") { cleaner.next(it) }
  }

  fun id(value: String): String = MessageDigest.getInstance("SHA-256")
    .digest(value.toByteArray()).take(6).joinToString("") { "%02x".format(Locale.ROOT, it) }

  fun source(value: String, version: String = ""): String = when {
    musicSourceUsesBuiltinTransport(value) || value in setOf("cache", "download", "library", "catalog", "local") -> value
    value.isEmpty() -> ""
    else -> "js." + id("$value/$version")
  }
}
