/* SPDX-License-Identifier: AGPL-3.0-or-later */
package app.infinity.mpvz.music

import java.text.Normalizer
import java.util.Locale
import kotlin.math.abs

/** An explicit originalSong reference. Keep repeated pointers; they are not multiple works. */
internal data class ORef(val id: String, val artist: String, val album: String)
internal data class OTrack(
    val id: String, val title: String, val artist: String, val album: String,
    val seconds: Double, val role: String = "",
    // Ordered display strings are separate from the full billing taken from native singer arrays.
    val billedArtists: List<String> = emptyList(),
)
internal data class OHint(val id: String, val title: String, val artist: String)
internal data class OEdge(val from: String, val to: String, val tag: Int)
/** Complete means the bounded, requested candidate pages/batches were inspectable, not the entire catalog. */
internal data class ODirectCatalog(val complete: Boolean, val relatedOfficialOrigins: List<OTrack> = emptyList())
internal data class OriginalEvidence(
    val title: String,
    val refs: List<ORef> = emptyList(), val wy: List<OTrack> = emptyList(),
    val qq: List<OTrack> = emptyList(), val primary: List<OHint> = emptyList(),
    val secondary: List<OHint> = emptyList(), val edges: List<OEdge> = emptyList(),
    val directCatalog: ODirectCatalog? = null,
)

/** A null wyId deliberately means that the QQ performance is not safe to merge across sources. */
internal data class ODecision(val qqId: String, val wyId: String?, val reason: String)

internal object OriginalRules {
    private val variant = Regex(
        """现场|演唱会|伴奏|重制|重录|重生版|翻唱|纯音乐|remaster|remix|\blive\b|\bdj\b|\binstrumental\b|\bkaraoke\b""",
        RegexOption.IGNORE_CASE,
    )
    private fun key(s: String) = Normalizer.normalize(s, Normalizer.Form.NFKC)
        .lowercase(Locale.ROOT).filterNot { it.isWhitespace() || Character.isSpaceChar(it) }
    private fun albumKey(s: String) = key(s).replace("十一月", "11月")
    private fun isVariant(s: String) = variant.containsMatchIn(Normalizer.normalize(s, Normalizer.Form.NFKC))
    private fun OTrack.complete() = id.isNotBlank() && artist.isNotBlank() && title.isNotBlank() &&
        album.isNotBlank() && seconds.isFinite() && seconds > 0 && !isVariant(album)
    private fun recordedTitle(t: String, requested: String) = key(t) == key(requested) && !isVariant(t)
    /** A suffix can warn of another official work; it never acts as positive title equivalence. */
    internal fun relatedTitle(t: String, requested: String): Boolean {
        val exact = key(requested)
        val form = key(t)
        if (exact.isBlank() || !form.startsWith(exact) || form == exact) return false
        val suffix = form.removePrefix(exact)
        return (suffix.startsWith("(") && suffix.endsWith(")")) ||
            (suffix.startsWith("[") && suffix.endsWith("]")) ||
            (suffix.startsWith("-") && isVariant(suffix))
    }
    private val versionLabel = Regex(
        """(?:现场|演唱会|伴奏|重制|重录|重生版|翻唱|纯音乐|dj版|不插电|清唱|cover|acoustic|unplugged|piano|orchestral|demo|radioedit|spedup|slowed|live|remix|remaster(?:ed)?|instrumental|karaoke)(?:版|version|edit|ver\.?)?""",
        RegexOption.IGNORE_CASE,
    )
    /** A declared suffix marks a non-original edition in this *new* proof channel only. */
    private val versionTail=Regex("""(?:\(([^()]*)\)|\[([^\[\]]*)\]|-([^-]+))$""")
    private fun declaredEdition(value:String):Boolean = versionTail.find(key(value))?.groupValues
        ?.drop(1)?.firstOrNull(String::isNotBlank)?.let(versionLabel::matches) == true

    private fun markedAlternate(t:String, requested:String):Boolean {
        val exact=key(requested)
        val form=key(t)
        if (exact.isBlank() || !form.startsWith(exact)) return false
        val suffix=form.removePrefix(exact)
        val label=when {
            suffix.startsWith("(") && suffix.endsWith(")") -> suffix.substring(1,suffix.length-1)
            suffix.startsWith("[") && suffix.endsWith("]") -> suffix.substring(1,suffix.length-1)
            suffix.startsWith("-") -> suffix.drop(1)
            else -> return false
        }
        return versionLabel.matches(label)
    }
    private fun OTrack.billing(): Set<String>? = billedArtists.map(::key)
        .takeIf { it.isNotEmpty() && it.none(String::isBlank) }?.toSet()
    private fun sameAlbum(a: String, b: String) = a.isNotBlank() && b.isNotBlank() && albumKey(a) == albumKey(b)
    private fun OTrack.corroboratedBy(refs: List<ORef>) = role == "ref" && refs.any {
        it.id == id && key(it.artist) == key(artist) && (it.album.isBlank() || sameAlbum(it.album, album))
    }
    private fun OTrack.near(other: OTrack, secondsLimit: Double) =
        complete() && other.complete() && abs(seconds - other.seconds) <= secondsLimit

    private class Context(val e: OriginalEvidence) {
        val refs = e.refs.filter { it.id.isNotBlank() && it.artist.isNotBlank() }
        val artists = refs.map { key(it.artist) }.toSet()
        // Two conflicting metadata records for the same platform ID are not evidence.
        private fun tracks(rows: List<OTrack>): List<OTrack> = rows.groupBy { it.id }.values.flatMap { records ->
            if (records.map { it.copy(role = "") }.distinct().size == 1) records.distinct() else emptyList()
        }
        val qq = tracks(e.qq).filter { it.id.isNotBlank() }.distinctBy { it.id }.associateBy { it.id }
        val wy = tracks(e.wy).filter { recordedTitle(it.title, e.title) && it.complete() }
        val primaryArtists = e.primary.filter { key(it.title) == key(e.title) }.map { key(it.artist) }.toSet()
        val again = e.secondary.filter { it.title.isBlank() || key(it.title) == key(e.title) }
            .map { it.id to key(it.artist) }.toSet()
        fun blocked(): Boolean {
            if (e.title.isBlank() || isVariant(e.title) || artists.size > 1 || refs.size != e.refs.size) return true
            val first = e.primary.firstOrNull() ?: return false
            return refs.size == 1 && key(first.title) == key(e.title) && key(first.artist) !in artists
        }
        val mainPairs: Set<Pair<String, String>> by lazy {
            val matches = mutableSetOf<Pair<String, String>>()
            for (w in wy) {
                if (!w.corroboratedBy(refs) || (primaryArtists.isNotEmpty() && key(w.artist) !in primaryArtists)) continue
                for (q in qq.values) {
                    if (recordedTitle(q.title, e.title) && key(q.artist) == key(w.artist) &&
                        (q.id to key(q.artist)) in again && sameAlbum(q.album, w.album) && q.near(w, 2.0)) {
                        matches += (q.id to w.id)
                    }
                }
            }
            matches
        }
        fun mainMatch(): ODecision? = mainPairs.singleOrNull()?.let { ODecision(it.first, it.second, "cross_detail") }
        val directRows get() = e.wy.filter { it.role == "original" && recordedTitle(it.title, e.title) }
        fun officialOriginsConflict(): Boolean = refs.isEmpty() && e.directCatalog != null &&
            (directRows + e.directCatalog.relatedOfficialOrigins).mapNotNull { it.billing() }.distinct().size > 1

        fun directMatch(): ODecision? {
            val coverage = e.directCatalog?.takeIf { it.complete } ?: return null
            if (refs.isNotEmpty() || officialOriginsConflict() ||
                directRows.map { it.id }.distinct().singleOrNull() == null) return null
            val artist = directRows.map { it.billing() }.distinct().singleOrNull() ?: return null
            if (declaredEdition(e.title) || directRows.any { !it.complete() || declaredEdition(it.album) } ||
                coverage.relatedOfficialOrigins.any { it.billing() != artist }) return null
            val hints = e.primary.filter { key(it.title) == key(e.title) }.map { it.id }.distinct()
            if (hints.isEmpty() || hints.any { it !in qq }) return null
            val details = hints.map { qq.getValue(it) }
            // An exact hint may carry a shortened title. Only a known version annotation makes
            // a disagreeing full title noncompetitive; localized names and unrelated details
            // cannot silently disappear from the candidate set.
            if (details.any { !recordedTitle(it.title, e.title) && !markedAlternate(it.title, e.title) }) return null
            val exact = details.filter { recordedTitle(it.title, e.title) }
            if (exact.isEmpty() || exact.any { !it.complete() || declaredEdition(it.album) || it.billing() != artist }) return null
            val pairs = linkedSetOf<Pair<String,String>>()
            for (w in wy) {
                if (w.role != "original" || w.billing() != artist) continue
                for (q in exact) if (sameAlbum(q.album,w.album) && q.near(w,2.0)) pairs += q.id to w.id
            }
            return pairs.singleOrNull()?.let { ODecision(it.first,it.second,"official_flag_and_cross_detail") }
        }

        fun reciprocal(): Set<String> {
            val edges = e.edges.toSet()
            return edges.mapNotNullTo(linkedSetOf()) { edge ->
                val a = qq[edge.from]
                val b = qq[edge.to]
                edge.to.takeIf { edge.tag == 11 && OEdge(edge.to, edge.from, 4) in edges &&
                    a != null && b != null && a.artist.isNotBlank() && b.artist.isNotBlank() &&
                    key(a.artist) != key(b.artist) }
            }
        }
    }

    /** Only these IDs could satisfy mainPairs: same artist as the unique official reference
     * and corroborated in the second search. Unknown metadata for other singers is irrelevant
     * to the primary decision, not evidence for a fallback decision. */
    fun primaryDetailIds(refs: List<ORef>, secondary: List<OHint>): Set<String> {
        val artist = refs.map { key(it.artist) }.distinct().singleOrNull()?.takeIf { it.isNotBlank() }
            ?: return emptySet()
        return secondary.filter { key(it.artist) == artist }.mapTo(linkedSetOf()) { it.id }
    }

    /** Calling this first lets the adapter skip relation and credit requests on a clean hit. */
    fun primary(e: OriginalEvidence): ODecision? = Context(e).run { if (blocked()) null else mainMatch() }

    fun directOriginal(e: OriginalEvidence): ODecision? = Context(e).run { if (blocked()) null else directMatch() }

    suspend fun resolve(
        e: OriginalEvidence,
        allowVersionRelations: Boolean = true,
        credits: suspend (String, String) -> Pair<String, String> = { _, _ -> "" to "" },
    ): ODecision? {
        val c = Context(e)
        if (c.blocked()) return null
        c.mainMatch()?.let { return it }
        c.directMatch()?.let { return it }
        // Without explicit reference evidence, don't let an empirical link choose between
        // different known official works under the same requested or associated title.
        if (c.officialOriginsConflict()) return null
        // An empirical edge must never break a tie between two independently matched QQ recordings.
        if (c.mainPairs.map { it.first }.distinct().size > 1) return null
        val linked = if (allowVersionRelations) c.reciprocal() else emptySet()
        // Tags are empirical evidence, never a standalone claim of original performance.
        val target = linked.singleOrNull()?.let { c.qq[it] }
        if (target != null) {
            if (!target.complete() || !recordedTitle(target.title, e.title) ||
                (c.artists.isNotEmpty() && key(target.artist) !in c.artists)) return null
            val sameArtist = c.wy.filter { key(it.artist) == key(target.artist) && it.near(target, 2.0) }
            val backed = sameArtist.filter {
                it.corroboratedBy(c.refs) || (it.role == "original" && sameAlbum(it.album, target.album))
            }
            if (backed.isNotEmpty()) {
                val wyId = backed.filter { sameAlbum(it.album, target.album) }.map { it.id }.distinct().singleOrNull()
                return ODecision(target.id, wyId, "reciprocal_and_wy")
            }
        }
        if (c.artists.size != 1 || linked.size > 1) return null
        val pairs = mutableSetOf<Pair<OTrack, OTrack>>()
        for (w in c.wy) {
            if (!w.corroboratedBy(c.refs)) continue
            for (q in c.qq.values) {
                if (!recordedTitle(q.title, e.title) || key(q.artist) != key(w.artist) || !sameAlbum(w.album, q.album)) continue
                if (((q.id to key(q.artist)) in c.again && q.near(w, 2.0)) || (q.id in linked && q.near(w, 3.0))) {
                    pairs += (q to w)
                }
            }
        }
        val mid = pairs.map { it.first.id }.distinct().singleOrNull() ?: return null
        val memo = mutableMapOf<Pair<String, String>, Pair<Set<String>, Set<String>>>()
        suspend fun load(platform: String, id: String): Pair<Set<String>, Set<String>> {
            val k = platform to id
            memo[k]?.let { return it }
            val (words, music) = credits(platform, id) // Cancellation and transport errors propagate.
            return (people(words) to people(music)).also { memo[k] = it }
        }
        val wyIds = mutableSetOf<String>()
        for ((_, w) in pairs) {
            val wc = load("wy", w.id)
            if (wc.first.isNotEmpty() && wc.second.isNotEmpty() && wc == load("tx", mid)) wyIds += w.id
        }
        return if (wyIds.isEmpty()) null else ODecision(mid, wyIds.singleOrNull(), "cross_credits")
    }

    private val aliases = mapOf(
        "vincentchow" to "周炳辉", "周炳輝" to "周炳辉",
        "christopherchak" to "泽日生", "澤日生" to "泽日生",
        "五月天阿信" to "阿信", "弹头(宋健彰)" to "宋健彰",
    )
    private val separators = Regex("""[/、,，;；&]+""")
    private fun people(names: String): Set<String> = names.split(separators).map(::key)
        .filter(String::isNotEmpty).mapTo(linkedSetOf()) { aliases[it] ?: it }
    private val timeTag = Regex("""^(?:\s*\[[\d:.]+])+""")
    private val roles = Regex(
        """(作[詞词]|[詞词]|填[詞词]|作曲|曲|[詞词]曲|作[詞词]作曲|lyrics? by|composed by|composer|lyricist)\s*[:：]\s*(.{1,100})""",
        RegexOption.IGNORE_CASE,
    )
    private val unknown = Regex("""[:：]|未知|佚名|不详|^无$|unknown""", RegexOption.IGNORE_CASE)
    /** Only credit lines are accepted. The transport should HTML-decode the platform's lyric first. */
    fun extractCredits(lyric: String): Pair<String, String> {
        val writers = sortedSetOf<String>()
        val composers = sortedSetOf<String>()
        for (line in lyric.lineSequence().take(36)) {
            val match = roles.matchEntire(line.replaceFirst(timeTag, "").trim()) ?: continue
            val role = match.groupValues[1].lowercase(Locale.ROOT)
            val value = match.groupValues[2].trim()
            if (unknown.containsMatchIn(value)) continue
            val names = value.split(separators).map { it.trim() }.filter { it.isNotEmpty() }
            when (role) {
                "词曲", "詞曲", "作词作曲", "作詞作曲" -> { writers.addAll(names); composers.addAll(names) }
                "作曲", "曲", "composed by", "composer" -> composers.addAll(names)
                else -> writers.addAll(names)
            }
        }
        return writers.joinToString(" / ") to composers.joinToString(" / ")
    }
}
