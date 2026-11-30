package app.infinity.mpvz.integration

import java.time.LocalDateTime
import java.time.OffsetDateTime
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.time.format.ResolverStyle

internal object GalleryCaptureDate {
  private val exif = DateTimeFormatter.ofPattern("uuuu:MM:dd HH:mm:ss").withResolverStyle(ResolverStyle.STRICT)
  private val compactVideo = DateTimeFormatter.ofPattern("uuuuMMdd'T'HHmmss.SSSX").withResolverStyle(ResolverStyle.STRICT)

  fun photo(value: String?, zone: ZoneId = ZoneId.systemDefault()): Long? = value?.let {
    runCatching { LocalDateTime.parse(it.trim(), exif).atZone(zone).toInstant().toEpochMilli() }
      .getOrNull()?.takeIf { it > 0 }
  }

  fun video(value: String?): Long? = value?.let {
    val date = it.trim()
    val time = runCatching { OffsetDateTime.parse(date) }.getOrNull()
      ?: runCatching { OffsetDateTime.parse(date, compactVideo) }.getOrNull()
    time?.toInstant()?.toEpochMilli()?.takeIf { millis -> millis > 0 }
  }
}
