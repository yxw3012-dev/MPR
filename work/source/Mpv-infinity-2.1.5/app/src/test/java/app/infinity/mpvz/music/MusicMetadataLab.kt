/* SPDX-License-Identifier: AGPL-3.0-or-later */
package app.infinity.mpvz.music

import java.io.File
import kotlinx.coroutines.runBlocking

/** Identical response fixtures and judgments on the original and candidate implementations. */
internal object MusicMetadataLab {
  @JvmStatic fun main(args: Array<String>) = runBlocking {
    val version = args.single()
    require(version == "baseline" || version == "candidate")
    val directory = File(requireNotNull(System.getenv("MPR_LAB_DIR"))).apply { mkdirs() }
    val match = File(directory, "pairs-$version.csv")
    val video = File(directory, "bilibili-$version.csv")
    var hits = 0
    var count = 0
    match.bufferedWriter().use { out ->
      out.appendLine("type,name,expected,actual")
      MusicMatchCorpusTest().classify { type, name, expected, actual ->
        if (expected == actual) hits++
        count++
        out.appendLine("$type,$name,$expected,$actual")
      }
    }
    video.bufferedWriter().use { out ->
      out.appendLine("condition,first,second,http,search,resolveAudio")
      MusicSourceReplayTest().observations { condition, values, http, search, audio ->
        out.appendLine("$condition,${values.first()},${values.last()},$http,$search,$audio")
      }
    }
    println("MPR-PAIRS $version correct=$hits/$count")
  }
}
