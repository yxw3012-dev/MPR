package app.infinity.mpvz.integration

import app.infinity.mpvz.music.MusicHttpRateLimit
import org.junit.Assert.*
import org.junit.Test

class MusicHttpRateLimitTest {
  @Test fun crossPlatformAndRepeatedClicksShareOneServerCooldown(){
    var time=0L;val limiter=MusicHttpRateLimit{time}
    limiter.limited("source",null)
    repeat(20){assertEquals(60_000L,limiter.remaining("source"))}
    time=59_999;assertEquals(1L,limiter.remaining("source"))
    time=60_000;assertEquals(0L,limiter.remaining("source"))
  }
  @Test fun serverRetryAfterIsHonoredWithoutBlockingOtherServers(){
    var time=10L;val limiter=MusicHttpRateLimit{time}
    limiter.limited("a",180_000)
    assertEquals(180_000L,limiter.remaining("a"));assertEquals(0L,limiter.remaining("b"))
    time+=60_000;assertEquals(120_000L,limiter.remaining("a"))
  }
  @Test fun concurrentLateResponsesCannotShortenExistingCooldown(){
    val limiter=MusicHttpRateLimit{0L}
    limiter.limited("a",180_000);limiter.limited("a",2_000)
    assertEquals(180_000L,limiter.remaining("a"))
  }
  @Test fun cooldownDoesNotExceedExistingTenMinuteTransportLimit(){
    val limiter=MusicHttpRateLimit{0L}
    limiter.limited("a",Long.MAX_VALUE)
    assertEquals(600_000L,limiter.remaining("a"))
    limiter.limited("b",0);assertEquals(1_000L,limiter.remaining("b"))
  }
}
