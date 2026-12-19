/* SPDX-License-Identifier: AGPL-3.0-or-later */
package app.infinity.mpvz.music

import java.io.File
import java.security.MessageDigest
import java.util.concurrent.TimeUnit
import kotlin.concurrent.thread

/** Shared unchanged by the baseline and candidate runs. Only machine-readable MPV observations leave this driver. */
internal object MusicMpvHost {
  val format = System.getenv("MPR_FORMAT")?.takeIf { it in setOf("mp3", "flac", "vorbis") } ?: "vorbis"

  fun data(): ByteArray {
    val original = File(requireNotNull(System.getenv("MPR_OGG")))
    val data = original.readBytes()
    check(MessageDigest.getInstance("SHA-256").digest(data).joinToString("") { "%02x".format(it) } ==
      "6c23aed3dd5aa57f2b1652ecab68d15d9b82ad257f54e639eb2880ca09bc118a")
    if (format == "vorbis") return data
    // Derive a larger representation of the same licensed sample. No download and no source change.
    val output = File.createTempFile("mpr-audio-fixture", ".$format")
    return try {
      val encoding = if (format == "mp3") listOf("-codec:a", "libmp3lame", "-b:a", "320k")
        else listOf("-codec:a", "flac", "-compression_level", "5")
      val process = ProcessBuilder(listOf("ffmpeg", "-nostdin", "-y", "-v", "error", "-i", original.absolutePath,
        "-map_metadata", "-1", "-map", "0:a:0", "-ac", "2", "-ar", "44100") + encoding +
        listOf("-fflags", "+bitexact", "-flags:a", "+bitexact", output.absolutePath)).inheritIO().start()
      if (!process.waitFor(30, TimeUnit.SECONDS)) process.destroyForcibly()
      check(process.exitValue() == 0)
      output.readBytes().also { println("MPR media=$format bytes=${it.size}") }
    } finally {
      output.delete()
    }
  }

  fun rounds() = System.getenv("MPR_REPEATS")?.toIntOrNull()?.coerceIn(1, 100) ?: 5

  data class Sample(
    val event: String, val seconds: Double, val ao: String, val sampleRate: Int,
    val codec: String, val format: String, val bitrate: Int, val duration: Double,
  )
  data class Result(
    val status: Int, val loadedMs: Long?, val playedMs: Long?, val peakRssKiB: Long, val lastPosition: Double,
    val startedNs: Long, val nativeError: String?, val initialPosition: Double?,
  ) {
    fun firstByteMs(origin: MusicFixtureOrigin) =
      origin.firstAudio.get().takeIf { it >= startedNs }?.let { (it - startedNs) / 1_000_000 }
  }
  fun play(
    uri: String, lua: String, startSeconds: Double = 0.0, lengthSeconds: Int = 1, callback: (Sample) -> Unit = {},
  ): Result {
    val executable = System.getenv("MPR_MPV") ?: "mpv"
    val builder = ProcessBuilder(executable, "--no-config", "--no-ytdl", "--vid=no", "--vo=null",
      "--audio-display=no", "--audio-buffer=0.2", "--ao=sdl", "--network-timeout=5",
      "--length=$lengthSeconds", "--script=$lua", "--msg-level=all=warn,mpv_observe=info", uri).redirectErrorStream(true)
    if (startSeconds > 0) builder.command().add(1, "--start=$startSeconds")
    builder.environment()["SDL_AUDIODRIVER"] = "dummy"
    System.getenv("MPR_MPV_LIBS")?.let { builder.environment()["LD_LIBRARY_PATH"] = it }
    val started = System.nanoTime()
    fun elapsed() = (System.nanoTime() - started) / 1_000_000
    val process = builder.start()
    // Android stubs used at compile time lack the host JDK Process.pid method.
    val pid = Process::class.java.getMethod("pid").invoke(process) as Long
    val timeout = thread(isDaemon = true, name = "mpv-test-deadline") {
      if (!process.waitFor(lengthSeconds + 20L, TimeUnit.SECONDS)) process.destroyForcibly().waitFor()
    }
    var loaded: Long? = null
    var played: Long? = null
    var peak = 0L
    var last = 0.0
    var error: String? = null
    var initial: Double? = null
    try {
      process.inputStream.bufferedReader().useLines { lines ->
        lines.forEach { line ->
          val fields = line.substringAfter("] MPR ", "").split(' ')
          if (fields.firstOrNull() == "error") {
            error = fields.drop(1).joinToString(" ")
          } else if (fields.firstOrNull() == "start") {
            callback(Sample("start", 0.0, "", 0, "", "", 0, 0.0))
          } else if (fields.size >= 8 && fields[0] in setOf("loaded", "restart", "tick", "periodic")) {
            val sample = Sample(fields[0], fields[1].toDouble(), fields[2], fields[3].toInt(), fields[4],
              fields[5], fields[6].toDouble().toInt(), fields[7].toDouble())
            if (sample.event == "loaded") loaded = elapsed()
            if (initial == null && sample.ao == "sdl") initial = sample.seconds
            if (sample.seconds >= startSeconds + .1 && sample.ao == "sdl" && sample.sampleRate > 0 && sample.codec == format &&
              sample.seconds > last && played == null) played = elapsed()
            last = sample.seconds
            callback(sample)
            val proc = File("/proc/$pid/status")
            val highWater = runCatching {
              proc.useLines { rows ->
                rows.first { it.startsWith("VmHWM:") }.substringAfter(':').trim().substringBefore(' ').toLong()
              }
            }.getOrNull()
            if (highWater != null) peak = maxOf(peak, highWater)
          }
        }
      }
      timeout.join()
      return Result(process.exitValue(), loaded, played, peak, last, started, error, initial)
    } finally {
      if (process.isAlive) process.destroyForcibly()
    }
  }
}
