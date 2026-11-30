package app.infinity.mpvz.integration

import java.time.Instant
import java.time.ZoneId
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class GalleryCaptureDateTest {
  @Test fun exifKeepsCaptureDateInTheLocalCalendar() {
    assertEquals(
      Instant.parse("2019-07-06T17:05:00Z").toEpochMilli(),
      GalleryCaptureDate.photo("2019:07:07 01:05:00", ZoneId.of("Asia/Shanghai")),
    )
  }

  @Test fun videoHandlesCompactAndIsoDates() {
    val expected = Instant.parse("2019-07-07T12:30:00Z").toEpochMilli()
    assertEquals(expected, GalleryCaptureDate.video("20190707T123000.000Z"))
    assertEquals(expected, GalleryCaptureDate.video("2019-07-07T20:30:00+08:00"))
  }

  @Test fun missingAndInvalidDatesAllowAnImportTimeFallback() {
    assertNull(GalleryCaptureDate.photo(null))
    assertNull(GalleryCaptureDate.photo("2019:02:31 12:00:00"))
    assertNull(GalleryCaptureDate.video("19040101T000000.000Z"))
  }
}
