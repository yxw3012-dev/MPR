/* SPDX-License-Identifier: AGPL-3.0-or-later */
package app.infinity.mpvz.music

import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.*
import org.junit.Assert.*
import org.junit.Test
import java.util.concurrent.CancellationException

class OriginalEvidenceTest {
    private operator fun JsonArray.get(index: Int, default: String) =
        getOrNull(index)?.jsonPrimitive?.contentOrNull ?: default
    private fun read(e: JsonObject): OriginalEvidence {
        fun <T> rows(name: String, map: (JsonArray) -> T) = e.getValue(name).jsonArray.map { map(it.jsonArray) }
        fun track(a: JsonArray) = OTrack(a[0,""], a[1,""], a[2,""], a[3,""], a[4,""].toDouble(), a[5,""])
        return OriginalEvidence(e.getValue("title").jsonPrimitive.content,
            rows("refs") { ORef(it[0,""], it[1,""], it[2,""]) }, rows("wy", ::track), rows("qq", ::track),
            rows("primary") { OHint(it[0,""], it[1,""], it[2,""]) },
            rows("secondary") { OHint(it[0,""], "", it[1,""]) },
            rows("edges") { OEdge(it[0,""], it[1,""], it[2,""].toInt()) })
    }

    @Test fun allHandoffV4Cases() = runBlocking {
        var count = 0; var cards = 0; var lookups = 0
        val raw = checkNotNull(javaClass.getResourceAsStream("/original/handoff-v4.jsonl"))
        raw.bufferedReader(Charsets.UTF_8).use { reader ->
            while (true) {
                val line = reader.readLine() ?: break
                val fixture = Json.parseToJsonElement(line).jsonObject
                val evidence = fixture.getValue("evidence").jsonObject
                val e = read(evidence)
                val credit = evidence.getValue("credits").jsonObject
                var reads = 0
                val result = OriginalRules.resolve(e) { p, id ->
                    reads++
                    val a = credit[(if (p == "tx") "qq" else p) + id] as? JsonArray
                    a?.get(0,"").orEmpty() to a?.get(1,"").orEmpty()
                }
                assertEquals(e.title, fixture.getValue("expect").jsonPrimitive.content, result?.qqId.orEmpty())
                assertEquals(e.title, fixture.getValue("reads").jsonPrimitive.int, reads)
                if (result != null) {
                    cards++
                    assertTrue(e.title, e.qq.any { it.id == result.qqId })
                    if (result.wyId != null) assertTrue(e.title, e.wy.any { it.id == result.wyId })
                }
                count++; lookups += reads
            }
        }
        assertEquals(100, count); assertEquals(68, cards); assertEquals(3, lookups)
    }

    private val ref = ORef("w", "artist", "A")
    private val w = OTrack("w", "Song", "artist", "A", 200.0, "ref")
    private val q = OTrack("q", "Song", "artist", "A", 201.5)
    private val cover = OTrack("c", "Song", "cover", "C", 197.0)
    private val edges = listOf(OEdge("c", "q", 11), OEdge("q", "c", 4))
    private val e = OriginalEvidence("Song", listOf(ref), listOf(w), listOf(q, cover),
        listOf(OHint("q", "Song", "artist")), listOf(OHint("q", "Song", "artist")), edges)

    @Test fun explicitReferenceAndValidatedRecording() = runBlocking {
        assertEquals(ODecision("q","w","cross_detail"), OriginalRules.resolve(e){ _,_ -> error("redundant credits") })
        assertNull(OriginalRules.resolve(e.copy(refs = listOf(ref, ORef("z","another","")))))
        assertNull(OriginalRules.resolve(e.copy(refs = emptyList(), edges = emptyList())))
        assertNull(OriginalRules.resolve(e.copy(qq = listOf(q.copy(title = "Song (Live)"),cover))))
        assertNull(OriginalRules.resolve(e.copy(qq = listOf(q.copy(seconds = Double.NaN),cover))))
        assertNull(OriginalRules.resolve(e.copy(wy = listOf(w.copy(id = "other")))))
        assertNull(OriginalRules.resolve(e.copy(primary = listOf(OHint("c","Song","cover")))))
        assertNull(OriginalRules.resolve(e.copy(qq = listOf(q, q.copy(artist="impostor"),cover))))
        // Two same-artist recordings both match a reference; an empirical edge to one is not decisive.
        val alt = q.copy(id = "otherQ")
        assertNull(OriginalRules.resolve(e.copy(qq = listOf(q, alt, cover),
            secondary = e.secondary + OHint(alt.id, alt.title, alt.artist))))
    }

    @Test fun reciprocalDoesNotMergeDifferentAlbums() = runBlocking {
        val distinctAlbum = e.copy(qq = listOf(q.copy(album = "Compilation"), cover))
        assertEquals(ODecision("q",null,"reciprocal_and_wy"), OriginalRules.resolve(distinctAlbum))
        assertNull(OriginalRules.resolve(distinctAlbum, allowVersionRelations=false))
        assertNull(OriginalRules.resolve(distinctAlbum.copy(edges=edges.take(1))))
        val flagged = e.copy(refs = emptyList(), wy = listOf(w.copy(role = "original")))
        assertEquals(ODecision("q","w","reciprocal_and_wy"), OriginalRules.resolve(flagged))
        assertNull(OriginalRules.resolve(flagged.copy(edges=emptyList())))
    }

    @Test fun creditFallbackIsNarrowAndCancellable() = runBlocking {
        val close = e.copy(qq = listOf(q.copy(seconds=202.5),cover))
        val ok = OriginalRules.resolve(close) { p,_ ->
            if (p=="wy") "甲 / 乙" to "JerryC" else "乙 / 甲" to "Jerry C"
        }
        assertEquals(ODecision("q","w","cross_credits"), ok)
        assertNull(OriginalRules.resolve(close) { p,_ ->
            if (p=="wy") "甲 / 乙" to "JerryC" else "乙" to "JerryC"
        })
        assertNull(OriginalRules.resolve(close) { p,_ ->
            check(p=="wy") { "QQ must not be asked with missing WY credit" }; "词" to ""
        })
        assertNull(OriginalRules.resolve(close.copy(qq=listOf(q.copy(seconds=203.01), cover))){ _,_ -> error("budget") })
        var cancelled = false
        try { OriginalRules.resolve(close) { _,_ -> throw CancellationException("stop") } }
        catch (_: CancellationException) { cancelled = true }
        assertTrue(cancelled)
    }

    @Test fun readsOnlyHeaderCredits() {
        val lines = "[00:00.10][00:00.70]作詞：甲、乙\n编曲：丙\n作曲:丁\n词曲:未知\n作词：甲"
        assertEquals("乙 / 甲" to "丁", OriginalRules.extractCredits(lines))
        assertEquals("A" to "A", OriginalRules.extractCredits("[00:01.00]词曲：A"))
        assertEquals("" to "", OriginalRules.extractCredits(("not a credit\n").repeat(36)+"作词：late"))
    }
}
