/* SPDX-License-Identifier: AGPL-3.0-or-later */
package app.infinity.mpvz.music

import java.io.File
import java.net.HttpURLConnection
import java.net.Proxy
import java.net.URL
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout

/** Opt-in host soak. Every selection is deliberately retired before a player starts. This exercises
 * proxy lifetimes, range correctness and report rotation. It must never register a PLAY success. */
internal object MusicStabilityLab {
  @JvmStatic fun main(args: Array<String>) = runBlocking {
    val directory = File(requireNotNull(System.getenv("MPR_LAB_DIR"))).apply { mkdirs() }
    val count = System.getenv("MPR_SELECTIONS")?.toIntOrNull()?.coerceIn(100, 20_000) ?: 2_000
    val samples = File(directory, "stability.csv")
    samples.writeText("selections,elapsedMs,ok,failed,staleChecks,resolvers,origins,bytesRead,fds,threads,rssKiB,heapAfterGcKiB,files,reportBytes,dropped\n")
    val size = 64 * 1024
    val bytes = MusicMpvHost.data().copyOfRange(0, size)
    val reports = File(directory, "stability-reports")
    val store = MusicDiagnosticStore(reports)
    fun get(url: String, status: Int, range: String? = null): ByteArray {
      val connection = URL(url).openConnection(Proxy.NO_PROXY) as HttpURLConnection
      connection.readTimeout = 5_000
      connection.connectTimeout = 2_000
      if (range != null) connection.setRequestProperty("Range", range)
      return try {
        val code = connection.responseCode
        check(code == status) { "HTTP $code expected $status" }
        if (code in 200..299) connection.inputStream.use { it.readBytes() }
        else { connection.errorStream?.close(); ByteArray(0) }
      } finally { connection.disconnect() }
    }
    try {
      MusicFixtureOrigin(bytes).use { origin ->
        MusicFixtureBackend(origin, listOf("ok"), reports = store).use { fixture ->
          val started = System.nanoTime()
          var ok = 0
          var failed = 0
          var stale = 0
          var previous = ""
          fun sample(i: Int) {
            // Only the host lab requests a collection at measurement checkpoints.
            System.gc()
            val runtime = Runtime.getRuntime()
            val heap = (runtime.totalMemory() - runtime.freeMemory()) / 1024
            val status = File("/proc/self/status").readLines()
            fun value(name: String) = status.first { it.startsWith("$name:") }.substringAfter(':').trim().substringBefore(' ')
            val files = reports.listFiles().orEmpty().filter { it.extension == "json" }
            val row = listOf(i, (System.nanoTime() - started) / 1_000_000, ok, failed, stale, fixture.requested.get(),
              origin.calls.size, origin.bytesRead.get(), File("/proc/self/fd").list()!!.size, value("Threads"),
              value("VmRSS"), heap, files.size, files.sumOf { it.length() }, store.dropped.get()).joinToString(",")
            println("MPR-SOAK $row")
            samples.appendText(row + "\n")
          }
          for (i in 1..count) {
            val ticket = if (i == 1) fixture.ticket else {
              val trace = MusicPlaybackTrace(store)
              trace.identify(fixture.track)
              trace.bind(i.toLong(), 0, 1, "host-stress")
              fixture.requests.select(fixture.identity, run = MusicPlaybackRun(trace))
            }
            val url = fixture.gateway.url(fixture.identity, ticket)
            val failure = i % 10 == 0
            fixture.routes = when (i % 10) {
              0 -> listOf("auth", "document")
              1 -> listOf("document", "ok")
              2 -> listOf("auth", "ok")
              else -> listOf("ok")
            }
            if (failure) {
              get(previous, 410)
              stale++
              get(url, 503)
              val calls = origin.calls.size
              get(url, 503)
              check(calls == origin.calls.size && ticket.exhausted)
              ticket.trace.publish(MusicResult.FAILED)
              failed++
            } else {
              check(bytes.contentEquals(get(url, 200)))
              val calls = origin.calls.size
              check(get(url, 206, "bytes=512-1023").contentEquals(bytes.copyOfRange(512, 1024)))
              check(origin.calls.size == calls)
              check(ticket.source?.fallback == (i % 10 == 1 || i % 10 == 2))
              ok++
            }
            previous = url
            withTimeout(2_000) {
              while (synchronized(fixture.requests) { ticket.jobs.isNotEmpty() || ticket.streams.isNotEmpty() }) delay(2)
            }
            if (i in listOf(1, 100) || i % 500 == 0) sample(i)
          }
          fixture.requests.cancelPending()
          store.close()
          sample(count)
          check(fixture.health.snapshots().all { it.play.attempts == 0 && it.media.attempts <= 192 })
          check(fixture.selected.get() == ok)
          check(origin.calls.size == fixture.requested.get())
          val retained = store.read()
          check(retained.size in 1..64 && retained.none { it.played })
          check(reports.listFiles()!!.sumOf { it.length() } <= 4 * 1024 * 1024)
          check(retained.none { "fixtureSecret" in MusicDiagnosticStore.export(it) })
        }
      }
    } finally { store.close() }
  }
}
