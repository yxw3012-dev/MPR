/* SPDX-License-Identifier: AGPL-3.0-or-later */
package app.infinity.mpvz.music

import app.infinity.mpvz.network.awaitResponse
import java.security.MessageDigest
import java.util.concurrent.TimeUnit
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.*
import okhttp3.Cookie
import okhttp3.HttpUrl.Companion.toHttpUrl
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.Response
import org.jsoup.Jsoup

private enum class BiliHttpPhase(private val label: String) {
  VISITOR("B站访客初始化"), SEARCH("B站搜索接口"), VIDEO_API("B站视频接口");

  fun failure(response: Response): MusicResolutionException {
    val error = musicHttpError(response.code, response.header("Retry-After"))
    return when (response.code) {
      301, 302, 303, 307, 308 -> MusicResolutionException(error.kind,
        "$label：HTTP ${response.code}，未跟随跳转（${biliRedirectTarget(response).label}）",
        error.retryAfterMillis, httpStatus = error.httpStatus)
      else -> error
    }
  }
}

private enum class BiliRedirectTarget(val label: String) {
  NO_LOCATION("未提供跳转目标"), UNCLASSIFIED("目标无法归类"),
  SAME_ORIGIN("同一 HTTPS 源，用途未知"), OTHER_ORIGIN("不同 HTTPS 源，用途未知"),
}

/** Trace a closed category only. Do not retain the destination or use this to permit a request. */
private fun biliRedirectTarget(response: Response): BiliRedirectTarget {
  val values = response.headers.values("Location")
  if (values.isEmpty()) return BiliRedirectTarget.NO_LOCATION
  val raw = values.singleOrNull()?.takeIf { it.length <= 2048 } ?: return BiliRedirectTarget.UNCLASSIFIED
  if (raw.isBlank()) return BiliRedirectTarget.NO_LOCATION
  if (raw.any { it <= ' ' || it == '\u007f' || it == '\\' }) return BiliRedirectTarget.UNCLASSIFIED
  val origin = response.request.url
  val target = origin.resolve(raw) ?: return BiliRedirectTarget.UNCLASSIFIED
  if (!target.isHttps || target.encodedUsername.isNotEmpty() || target.encodedPassword.isNotEmpty())
    return BiliRedirectTarget.UNCLASSIFIED
  return if (origin.isHttps && target.host == origin.host && target.port == origin.port)
    BiliRedirectTarget.SAME_ORIGIN else BiliRedirectTarget.OTHER_ORIGIN
}

/** Public video metadata and audio streams. Protocol reference in assets/music/PLATFORM-NOTICE.txt. */
class BilibiliMusicApi(
  private val client: OkHttpClient = OkHttpClient.Builder().callTimeout(15, TimeUnit.SECONDS)
    .followRedirects(false).followSslRedirects(false).retryOnConnectionFailure(false).build(),
) {
  private val json = Json { ignoreUnknownKeys = true }
  private val visitorLock = Mutex()
  private val signingLock = Mutex()
  private var visitorCookies = ""
  private var visitorUntil = 0L
  private var signingKey: Pair<Long, String>? = null
  @Volatile private var blockedUntil = 0L
  private val details = MusicTimedCache<String, JsonObject>(24, 15 * 60_000L)
  private val matches = MusicTimedCache<String, OnlineSong>(64, 20 * 60_000L)

  private fun now() = System.nanoTime() / 1_000_000

  private suspend fun visitor(trace: MusicPlaybackTrace?): String = visitorLock.withLock {
    if (now() < visitorUntil) return@withLock visitorCookies
    val url = "https://www.bilibili.com/".toHttpUrl()
    val request = Request.Builder().url(url).header("User-Agent", USER_AGENT).build()
    val call = client.musicCall(request, trace?.httpRequest(url.host))
    call.timeout().timeout(if (trace == null) 10 else 3, TimeUnit.SECONDS)
    call.awaitResponse().use { r ->
      if (!r.isSuccessful) throw BiliHttpPhase.VISITOR.failure(r)
      val target = "https://api.bilibili.com/".toHttpUrl()
      val wallTime = System.currentTimeMillis()
      val allowed = Cookie.parseAll(url, r.headers).filter { it.matches(target) && it.expiresAt > wallTime }
      visitorCookies = allowed.joinToString("; ") { it.name + "=" + it.value }
      visitorUntil = now() + minOf(600_000L, allowed.minOfOrNull { it.expiresAt - wallTime } ?: 600_000L)
    }
    visitorCookies
  }

  private suspend fun request(
    path: String, query: Map<String, String>, trace: MusicPlaybackTrace?,
    phase: BiliHttpPhase = BiliHttpPhase.VIDEO_API,
  ): JsonObject {
    if (now() < blockedUntil) throw MusicResolutionException(MusicFailureKind.RATE_LIMIT, "B站限流冷却中")
    try {
      val url = ("https://api.bilibili.com/" + path).toHttpUrl().newBuilder()
        .apply { query.forEach { (key, value) -> addQueryParameter(key, value) } }.build()
      val request = Request.Builder().url(url).header("Referer", "https://www.bilibili.com/")
        .header("User-Agent", USER_AGENT).header("Cookie", visitor(trace)).build()
      val result = client.musicJson(request, json, trace, if (trace == null) 15_000 else 3500, phase::failure)
      val code = result.biliText("code")
      // nav can provide the public visitor key without a signed-in account.
      if (code != "0" && !(path.endsWith("/nav") && code == "-101" && result["data"] is JsonObject)) {
        throw musicBusinessError(code, result.biliText("message").ifBlank { "B站接口响应无效" },
          if (path.contains("search")) MusicFailureKind.SEARCH_FAILED else MusicFailureKind.PARSE)
      }
      return result["data"] as? JsonObject
        ?: throw MusicResolutionException(MusicFailureKind.PARSE, "B站未返回 data 对象")
    } catch (error: MusicResolutionException) {
      if (error.kind == MusicFailureKind.RATE_LIMIT) blockedUntil = now() + (error.retryAfterMillis ?: 60_000)
      throw error
    }
  }

  suspend fun search(keyword: String, page: Int, trace: MusicPlaybackTrace? = null): MusicPage = withContext(Dispatchers.IO) {
    require(keyword.isNotBlank() && page > 0)
    val data = request("x/web-interface/search/type", mapOf(
      "search_type" to "video", "keyword" to keyword.trim().take(200), "page" to page.toString(),
      "page_size" to "20", "highlight" to "0",
    ), trace, BiliHttpPhase.SEARCH)
    val results = data["result"]
    if (results !is JsonArray && !(results in listOf(null, JsonNull) && data.biliText("numResults") == "0")) {
      throw MusicResolutionException(MusicFailureKind.PARSE, "B站搜索结果结构异常")
    }
    val rows = (results as? JsonArray).orEmpty().take(30).mapNotNull { entry ->
      val row = entry as? JsonObject ?: return@mapNotNull null
      val id = row.biliText("bvid")
      if (!VIDEO_ID.matches(id)) return@mapNotNull null
      val title = Jsoup.parse(row.biliText("title")).text().take(512).ifBlank { return@mapNotNull null }
      val seconds = musicDurationSeconds(row.biliText("duration"))
      val cover = row.biliText("pic").let { if (it.startsWith("//")) "https:$it" else it }
      OnlineSong("bili", id, title, row.biliText("author").take(200),
        cover = cover, duration = seconds, raw = buildJsonObject { put("bvid", id); put("aid", row.biliText("aid")) })
    }.distinctBy { it.id }
    if (rows.isEmpty() && results is JsonArray && results.isNotEmpty()) {
      throw MusicResolutionException(MusicFailureKind.PARSE, "未解析到有效的视频标识及标题")
    }
    MusicPage(rows, page < (data.biliText("numPages").toIntOrNull() ?: page))
  }

  private suspend fun detail(bvid: String, trace: MusicPlaybackTrace?): JsonObject {
    require(VIDEO_ID.matches(bvid))
    val revision = details.revision()
    details.get(bvid) { trace?.record(MusicPlaybackStage.CACHE, MusicPlaybackOutcome.EXPIRED, detail = "video-detail") }?.let {
      trace?.record(MusicPlaybackStage.CACHE, MusicPlaybackOutcome.CACHE_HIT, detail = "video-detail")
      return it
    }
    return trace.measure(MusicPlaybackStage.DETAIL, detail = "video=${MusicRedaction.id(bvid)}") {
      request("x/web-interface/view", mapOf("bvid" to bvid), trace).also { data ->
        if (data.biliText("bvid").isNotEmpty() && data.biliText("bvid") != bvid) {
          throw MusicResolutionException(MusicFailureKind.MATCH_REJECTED, "分集归属不一致")
        }
        val pages = data["pages"] as? JsonArray ?: throw MusicResolutionException(MusicFailureKind.PARSE, "缺少视频分集")
        if (pages.isEmpty() || pages.none { ((it as? JsonObject)?.biliText("cid")?.toLongOrNull() ?: 0) > 0 }) {
          throw MusicResolutionException(MusicFailureKind.NOT_FOUND, "视频没有可用的分集")
        }
        // Keep only the data used for matching. Never retain a full view payload (comments,
        // owner data, arbitrary nested metadata) or an unbounded list of pages.
        if (pages.size <= 200) {
          val compact = buildJsonObject {
            put("title", data.biliText("title").take(512))
            put("desc", data.biliText("desc").take(32_768))
            put("aid", data.biliText("aid").take(24))
            putJsonArray("pages") {
              for (entry in pages.filterIsInstance<JsonObject>()) add(buildJsonObject {
                for (field in listOf("cid", "page", "duration")) put(field, entry.biliText(field).take(24))
                put("part", entry.biliText("part").take(512))
              })
            }
          }
          currentCoroutineContext().ensureActive()
          details.put(bvid, compact, revision)
        }
      }
    }
  }

  suspend fun parts(song: OnlineSong): List<OnlineSong> = withContext(Dispatchers.IO) {
    parts(song, detail(song.id.substringBefore(':'), null))
  }

  internal suspend fun selectableParts(song: OnlineSong): List<OnlineSong> = withContext(Dispatchers.IO) {
    val data = detail(song.id.substringBefore(':'), null)
    val entry = song.copy(title = data.biliText("title").take(512).ifBlank { song.title })
    val pages = parts(entry, data)
    pages + chapters(pages, data)
  }

  private fun chapters(pages: List<OnlineSong>, data: JsonObject): List<OnlineSong> {
    val part = pages.singleOrNull() ?: return emptyList()
    if (part.duration <= 0) return emptyList()
    return MusicAlternativeMatch.descriptionSegments(data.biliText("desc"), part.duration.toDouble())
      .take(300).mapNotNull { (title, start, end) ->
        if (!(start >= 0 && end > start && end <= part.duration + 1)) return@mapNotNull null
        part.copy(title = title, duration = (end - start).toInt(), raw = JsonObject(part.raw +
          mapOf("clipStart" to JsonPrimitive(start), "clipEnd" to JsonPrimitive(end))))
      }
  }

  private fun parts(song: OnlineSong, data: JsonObject): List<OnlineSong> {
    val bv = song.id.substringBefore(':')
    val pages = (data["pages"] as? JsonArray).orEmpty()
    return pages.take(1000).mapNotNull { entry ->
      val part = entry as? JsonObject ?: return@mapNotNull null
      val cid = part.biliText("cid")
      if (cid.toLongOrNull()?.let { it > 0 } != true) return@mapNotNull null
      val title = part.biliText("part").take(512)
      song.copy(id = "$bv:$cid", title = if (pages.size > 1) "${song.title} · $title" else song.title,
        duration = part.biliText("duration").toIntOrNull() ?: song.duration, raw = buildJsonObject {
          put("bvid", bv); put("cid", cid); put("page", part.biliText("page")); put("partTitle", title)
        })
    }
  }

  private suspend fun sign(parameters: Map<String, String>, trace: MusicPlaybackTrace?): Map<String, String> = signingLock.withLock {
    val cached=signingKey
    val key=if(cached!=null&&now()-cached.first<30*60_000)cached.second else {
      val nav = request("x/web-interface/nav", emptyMap(), trace)["wbi_img"] as? JsonObject
        ?: throw MusicResolutionException(MusicFailureKind.PARSE, "未返回访客播放接口信息")
      val seed=(nav.biliText("img_url").substringAfterLast('/').substringBefore('.')+nav.biliText("sub_url").substringAfterLast('/').substringBefore('.'))
      val permutation=intArrayOf(46,47,18,2,53,8,23,32,15,50,10,31,58,3,45,35,27,43,5,49,33,9,42,19,29,28,14,39,12,38,41,13,37,48,7,16,24,55,40,61,26,17,0,1,60,51,30,4,22,25,54,21,56,59,6,63,57,62,11,36,20,34,44,52)
      require(seed.length>=64){"无法取得平台签名信息"}
      permutation.take(32).map{seed[it]}.joinToString("").also{signingKey=now() to it}
    }
    val params=(parameters+("wts" to (System.currentTimeMillis()/1000).toString())).toSortedMap().mapValues{(_,v)->v.filter{it !in "!'()*"}}
    val query=params.entries.joinToString("&"){(k,v)->java.net.URLEncoder.encode(k,"UTF-8")+"="+java.net.URLEncoder.encode(v,"UTF-8")}
    val digest=MessageDigest.getInstance("MD5").digest((query+key).toByteArray()).joinToString(""){"%02x".format(it)}
    params+("w_rid" to digest)
  }

  private suspend fun audio(song: OnlineSong, trace: MusicPlaybackTrace?): List<ResolvedMusic> {
    val bv = song.id.substringBefore(':')
    require(VIDEO_ID.matches(bv))
    val part = if (song.raw.biliText("cid").isEmpty()) {
      val parts = parts(song, detail(bv, trace))
      if (':' in song.id) parts.firstOrNull { it.id == song.id } else parts.firstOrNull()
    } else song
    if (part == null) throw MusicResolutionException(MusicFailureKind.NOT_FOUND, "视频没有对应的可播放分集")
    val cid = part.raw.biliText("cid")
    require(cid.toLongOrNull()?.let { it > 0 } == true && (':' !in part.id || part.id.substringAfter(':') == cid))
    return trace.measure(MusicPlaybackStage.AUDIO, detail = "video=${MusicRedaction.id(part.key)}") {
      val query = sign(mapOf("bvid" to bv, "cid" to cid, "fnval" to "4048", "fnver" to "0", "fourk" to "0"), trace)
      BilibiliAudio.candidates(part, request("x/player/wbi/playurl", query, trace), USER_AGENT)
        .also { trace?.record(MusicPlaybackStage.AUDIO, MusicPlaybackOutcome.OK, count = it.size) }
    }
  }

  suspend fun resolve(song: OnlineSong): ResolvedMusic = withContext(Dispatchers.IO) { audio(song, null).first() }

  internal suspend fun direct(song: OnlineSong, trace: MusicPlaybackTrace?, offer: MusicOffer) {
    for (link in audio(song, trace)) if (offer.offer(link)) return
  }

  suspend fun fallback(song: OnlineSong): ResolvedMusic? {
    var result: ResolvedMusic? = null
    fallbackCandidates(song, null, null) { result = it; true }
    return result
  }

  internal suspend fun fallbackCandidates(
    song: OnlineSong, trace: MusicPlaybackTrace?, health: MusicResolutionHealth?, offer: MusicOffer,
  ) = fallbackCandidates(song, trace, health, offer, SongRoutes())

  internal suspend fun fallbackCandidates(
    song: OnlineSong, trace: MusicPlaybackTrace?, health: MusicResolutionHealth?, offer: MusicOffer,
    history: SongRoutes,
  ) = withContext(Dispatchers.IO) {
    fun reject(stage: MusicPlaybackStage, kind: MusicFailureKind, message: String): Nothing {
      val error = MusicResolutionException(kind, message)
      trace?.error(stage, error)
      throw error
    }
    if (history.bound == null && (song.artist.isBlank() || song.title.isBlank())) {
      reject(MusicPlaybackStage.MATCH, MusicFailureKind.MATCH_REJECTED, "缺少歌名或歌手，不能可靠匹配视频")
    }
    val revision = matches.revision()
    val key = listOf(song.key, song.title, song.artist, song.album, song.duration).joinToString("\u0000")
    val visited = hashSetOf<String>()
    var last: Exception? = null
    var matched = false
    var found = false
    var inspected = 0
    var streams = 0
    var mediaRejected = false
    val tried = hashSetOf<VideoPart>()
    suspend fun tryPart(part: OnlineSong): Boolean {
      val identity = VideoPart(part.id, part.raw.biliText("clipStart").toDoubleOrNull(),
        part.raw.biliText("clipEnd").toDoubleOrNull())
      if (identity in history.denied || !tried.add(identity)) return false
      matched = true
      streams++
      val candidates = audio(part, trace)
      for ((index, link) in candidates.take(2).withIndex()) {
        trace?.record(MusicPlaybackStage.AUDIO, MusicPlaybackOutcome.START,
          detail = "video=${MusicRedaction.id(part.key)} node=${index + 1}")
        if (offer.offer(link)) {
          currentCoroutineContext().ensureActive()
          matches.put(key, part, revision)
          return true
        }
        mediaRejected = true
        trace?.record(MusicPlaybackStage.CONNECT, MusicPlaybackOutcome.REJECTED,
          detail = "video=${MusicRedaction.id(part.key)} node=${index + 1}")
      }
      return false
    }
    fun failed(e: Exception, stage: MusicPlaybackStage) {
      if (e is CancellationException) throw e
      if (musicFailure(e) in setOf(MusicFailureKind.RATE_LIMIT, MusicFailureKind.AUTH, MusicFailureKind.BUDGET)) throw e
      trace?.error(stage, e, detail = "candidate")
      last = e
    }
    for (saved in listOfNotNull(history.bound, history.preferred).distinct()) {
      if (!saved.valid() || saved in history.denied) continue
      try {
        val bv = saved.id.substringBefore(':')
        val data = detail(bv, trace)
        val video = OnlineSong("bili", bv, data.biliText("title").ifBlank { song.title }, song.artist)
        val pages = parts(video, data)
        val entry = pages.firstOrNull { it.id == saved.id } ?: continue
        fun sameClip(clip: OnlineSong) = clip.id == saved.id &&
          clip.raw.biliText("clipStart").toDoubleOrNull() == saved.from &&
          clip.raw.biliText("clipEnd").toDoubleOrNull() == saved.until
        val verified = if (saved.from == null) entry
          else chapters(pages, data).firstOrNull(::sameClip)
            ?: matchingPart(song, video, trace)?.takeIf(::sameClip)
        if (verified != null && tryPart(verified)) return@withContext
      } catch (e: Exception) { failed(e, MusicPlaybackStage.AUDIO) }
    }
    if (song.artist.isBlank() || song.title.isBlank())
      reject(MusicPlaybackStage.MATCH, MusicFailureKind.MATCH_REJECTED, "缺少歌名或歌手，不能自动匹配")
    matches.get(key) { trace?.record(MusicPlaybackStage.CACHE, MusicPlaybackOutcome.EXPIRED, detail = "video-match") }?.let { cached ->
      trace?.record(MusicPlaybackStage.CACHE, MusicPlaybackOutcome.CACHE_HIT, detail = "video-match")
      if (history.denied.isEmpty()) visited.add(cached.id.substringBefore(':'))
      try {
        if (tryPart(cached)) return@withContext
      } catch (e: Exception) { failed(e, MusicPlaybackStage.AUDIO) }
      matches.remove(key, cached)
      trace?.record(MusicPlaybackStage.CACHE, MusicPlaybackOutcome.EXPIRED, detail = "video-match")
    }
    val names = MusicFavoriteGroups.titles(song.title)
    val queries = names.flatMap { listOf("$it ${song.artist}", it) }.distinct()
    val rounds = queries.map { it to 1 }.toMutableList()
    if (song.duration > 0) rounds.add("${song.artist} 歌曲合集" to 1)
    var more = false
    val previews = linkedMapOf<String, OnlineSong>()
    for ((index, round) in (rounds + (queries.first() to 2)).withIndex()) {
      val (query, page) = round
      if (streams >= 3 || inspected >= 10) break
      if (page == 2 && !more) continue
      if (index >= queries.size && (matched || previews.isNotEmpty())) break
      val limit = minOf(10, inspected + if (index < 2) 3 else 2)
      val mode = when {
        page == 2 -> "next-page"
        index >= queries.size -> "collection"
        index == 0 -> "title-artist"
        index == 1 -> "title-only"
        else -> "alias"
      }
      val rows = try {
        trace.measure(MusicPlaybackStage.SEARCH, kind = MusicFailureKind.SEARCH_FAILED, detail = query) {
          search(query, page, trace).also { if (index == 0) more = it.hasMore }.songs
        }
      } catch (e: Exception) {
        if (e is CancellationException) throw e
        health?.record("bili", "bilibili", MusicMetric.SEARCH, false)
        // A redirect or access decision ends this attempt, including visitor initialization.
        // Only a transient server failure warrants a second request after an exception.
        val status = (e as? MusicResolutionException)?.httpStatus
        if (status == null || status !in 500..599 || musicFailure(e) != MusicFailureKind.SERVER) throw e
        failed(e, MusicPlaybackStage.SEARCH)
        if (index == 0) continue
        break
      }
      health?.record("bili", "bilibili", MusicMetric.SEARCH, rows.isNotEmpty())
      trace?.record(MusicPlaybackStage.SEARCH, if (rows.isEmpty()) MusicPlaybackOutcome.EMPTY else MusicPlaybackOutcome.OK,
        count = rows.size, detail = mode)
      if (rows.isNotEmpty()) found = true
      val matchStart = System.nanoTime()
      val ranked = rows.asSequence().distinctBy { it.id }.filter { it.id !in visited }.take(30).map { row ->
        val match = MusicRecordingMatch.candidate(song, row.title, row.title, row.duration.toDouble())
        trace?.match(row, match)
        row to match
      }.sortedByDescending { it.second.score + if (it.second.accepted) 100 else 0 }.toList()
      if (rows.isNotEmpty()) trace?.record(MusicPlaybackStage.MATCH, MusicPlaybackOutcome.OK,
        System.nanoTime() - matchStart, detail = "shortlist", count = ranked.size)
      for ((candidate, score) in ranked) {
        if (streams >= 3 || inspected >= limit) break
        val long = song.duration > 0 && candidate.duration >= song.duration * 1.5
        if (score.reason == "version" || (!long && score.reason in setOf("title", "title-boundary", "duration"))) continue
        if (!visited.add(candidate.id)) continue
        inspected++
        val part = try {
          matchingPart(song, candidate, trace, history.denied) { preview ->
            previews[preview.id] = preview
          }
        } catch (e: Exception) { failed(e, MusicPlaybackStage.DETAIL); null } ?: continue
        try {
          if (tryPart(part)) {
            health?.record("bili", "bilibili", MusicMetric.MATCH, true)
            return@withContext
          }
        } catch (e: Exception) { failed(e, MusicPlaybackStage.AUDIO) }
      }
    }
    for (preview in previews.values) {
      if (streams >= 3) break
      try {
        if (tryPart(preview)) {
          health?.record("bili", "bilibili", MusicMetric.MATCH, true)
          return@withContext
        }
      } catch (e: Exception) { failed(e, MusicPlaybackStage.AUDIO) }
    }
    if (found || matched) health?.record("bili", "bilibili", MusicMetric.MATCH, matched)
    // An actual media failure has more information than a subsequent unsuccessful metadata probe.
    if (!mediaRejected) last?.let { throw it }
    if (!found && !matched) reject(MusicPlaybackStage.SEARCH, MusicFailureKind.SEARCH_EMPTY, "B站搜索无结果")
    if (!matched) reject(MusicPlaybackStage.MATCH, MusicFailureKind.MATCH_REJECTED, "视频标题、版本、歌手或时长不匹配")
    // A matched candidate whose media was rejected is classified by the consumer.
  }

  private suspend fun matchingPart(song: OnlineSong, candidate: OnlineSong, trace: MusicPlaybackTrace?,
    denied: Set<VideoPart> = emptySet(), preview: ((OnlineSong) -> Unit)? = null): OnlineSong? {
    val data = detail(candidate.id, trace)
    val parts = parts(candidate, data)
    val context = candidate.title + " " + data.biliText("title")
    val ranked = parts.take(200).mapNotNull { part ->
      if (VideoPart(part.id) in denied) return@mapNotNull null
      val label = if (parts.size == 1) data.biliText("title").ifBlank { candidate.title } else part.raw.biliText("partTitle")
      val score = MusicRecordingMatch.candidate(song, label, "$context $label", part.duration.toDouble())
      if (score.accepted || parts.size < 8) trace?.match(part, score)
      if (score.reason.startsWith("preview-")) {
        if (parts.size == 1) preview?.invoke(part)
        null
      } else if (score.accepted) part to score.score else null
    }
    ranked.maxByOrNull { it.second }?.let { return it.first }
    val first = parts.singleOrNull() ?: return null
    if (song.duration <= 0 || first.duration < song.duration * 1.5) return null
    fun chapter(segments: List<Triple<String, Double, Double>>): OnlineSong? {
      for ((title, start, end) in segments) {
        if (!(start >= 0 && end > start && end <= first.duration + 1)) continue
        val score = MusicRecordingMatch.video(song, title, "$context $title", end - start)
        if (!score.accepted) continue
        if (VideoPart(first.id, start, end) in denied) continue
        val clip = first.copy(title = title, duration = (end - start).toInt(),
          raw = JsonObject(first.raw + mapOf("clipStart" to JsonPrimitive(start), "clipEnd" to JsonPrimitive(end))))
        trace?.match(clip, score)
        return clip
      }
      return null
    }
    val described = chapter(MusicAlternativeMatch.descriptionSegments(data.biliText("desc"), first.duration.toDouble()))
    val aid = data.biliText("aid").takeIf { it.toLongOrNull() != null } ?: return null
    val params = sign(mapOf("aid" to aid, "cid" to first.raw.biliText("cid")), trace)
    val info = request("x/player/wbi/v2", params, trace)
    val points = (info["view_points"] as? JsonArray).orEmpty().take(300).mapNotNull { entry ->
      val row = entry as? JsonObject ?: return@mapNotNull null
      val start = row.biliText("from").toDoubleOrNull() ?: return@mapNotNull null
      val end = row.biliText("to").toDoubleOrNull() ?: return@mapNotNull null
      Triple(row.biliText("content"), start, end)
    }
    if (points.any { (_, a, b) -> !(a >= 0 && b > a && b <= first.duration) } ||
        points.zipWithNext().any { (a, b) -> a.third > b.second }) return null
    val structured = chapter(points)
    if (described != null && points.isNotEmpty() &&
        (structured == null || listOf("clipStart", "clipEnd").any { described.raw[it] != structured.raw[it] })) return null
    return structured ?: described
  }

  internal fun clear() { matches.clear(); details.clear() }

  companion object {
    private val VIDEO_ID = Regex("BV[0-9A-Za-z]{1,32}")
    private const val USER_AGENT = "Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 Chrome/131.0.0.0 Safari/537.36"
  }
}
