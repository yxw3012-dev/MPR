/* SPDX-License-Identifier: AGPL-3.0-or-later */
package app.infinity.mpvz.music

import kotlinx.serialization.json.*

internal object AccountSongMetadata {
  private fun JsonObject.field(vararg keys: String) = keys.firstNotNullOfOrNull {
    (get(it) as? JsonPrimitive)?.contentOrNull?.takeIf { value -> value.isNotBlank() && value != "null" }
  }.orEmpty()

  fun mediaIds(row: JsonObject) = listOf((row["file"] as? JsonObject)?.field("media_mid").orEmpty(),
    row.field("strMediaMid"), row.field("media_mid")).filter(String::isNotBlank).distinct()

  fun songType(row: JsonObject) = (row["type"] as? JsonPrimitive)?.intOrNull

  fun normalize(platform: String, row: JsonObject, native: Boolean): OnlineSong? {
    val qq = platform == "tx"
    val id = when {
      qq -> row.field("songmid", "mid")
      native -> row.field("id", "songId")
      else -> row.field("songmid", "songId", "id")
    }
    if (id.isEmpty()) return null
    if (qq && row.field("mid").let { it.isNotBlank() && it != id }) return null
    val album = (row["al"] ?: row["album"]) as? JsonObject
    val albumMid = album?.field("mid").orEmpty().ifBlank { row.field("albumMid", "albummid") }
    val artist = row.field("singer", "artist").ifBlank {
      ((row["ar"] ?: row["artists"] ?: row["singer"]) as? JsonArray).orEmpty()
        .filterIsInstance<JsonObject>().map { it.field("name") }.filter(String::isNotBlank).joinToString("、")
    }
    val cover = row.field("img","cover","picUrl","picurl","pic_url","artwork","albumPic","pic")
      .takeIf { qq || it.startsWith("http://") || it.startsWith("https://") || it.startsWith("//") }.orEmpty()
      .ifBlank { album?.field("picUrl","picurl","cover").orEmpty() }
      .ifBlank { if (qq && albumMid.isNotBlank()) "https://y.gtimg.cn/music/photo_new/T002R500x500M000$albumMid.jpg" else "" }
      .let { if (it.startsWith("//")) "https:$it" else it }
    val seconds = if (!qq && native) ((row.field("dt","duration").toLongOrNull() ?: 0L) / 1000).toInt()
      else musicDurationSeconds(row.field("interval","duration"))
    val raw = row.toMutableMap()
    raw["songmid"] = JsonPrimitive(id)
    if (qq) mediaIds(row).singleOrNull()?.let { raw["strMediaMid"] = JsonPrimitive(it) }
    return OnlineSong(platform, id, row.field("title","name","songName","songname"), artist,
      row.field("albumName","albumname","album").ifBlank { album?.field("name").orEmpty() },
      if (qq) cover else MusicArtworkCachePolicy.requestUrl(cover), seconds, JsonObject(raw))
  }

  fun completeFromBatch(song: OnlineSong, rows: List<OnlineSong>): OnlineSong {
    val exact = rows.singleOrNull { it.platform == song.platform && it.kind == song.kind && it.id == song.id }
    return merge(exact, song)
  }

  // Never transfer account-specific fields or playback URLs between snapshots.
  fun merge(previous: OnlineSong?, incoming: OnlineSong): OnlineSong {
    if (previous == null || incoming.platform !in setOf("tx","wy","kg") || previous.platform != incoming.platform ||
        incoming.id.isBlank() || previous.id != incoming.id || previous.kind != incoming.kind) return incoming
    if (incoming.platform == "kg") {
      val hashes = listOf(previous.raw,incoming.raw).map(KugouSongMetadata::hash)
        .filter(String::isNotBlank).map { it.lowercase() }.distinct()
      if (hashes.size > 1) return incoming
      return incoming.copy(title=incoming.title.ifBlank { previous.title },
        artist=incoming.artist.ifBlank { previous.artist },album=incoming.album.ifBlank { previous.album },
        duration=incoming.duration.takeIf { it > 0 } ?: previous.duration)
    }
    val raw = incoming.raw.toMutableMap()
    if (incoming.platform == "tx") {
      val rows = listOf(previous.raw, incoming.raw)
      val media = rows.flatMap(::mediaIds).distinct()
      val types = rows.mapNotNull(::songType).distinct()
      val ids = rows.flatMap { listOf(it.field("id"), it.field("songId")) }.filter { it.toLongOrNull() != null }.distinct()
      if (media.size > 1 || types.size > 1 || ids.size > 1 ||
          rows.any { row -> listOf(row.field("songmid"), row.field("mid")).any { it.isNotBlank() && it != incoming.id } ||
            (row.field("type").isNotEmpty() && songType(row) == null) }) return incoming
      media.singleOrNull()?.takeIf { it.matches(Regex("[a-zA-Z0-9]+")) }?.let { raw["strMediaMid"] = JsonPrimitive(it) }
      types.singleOrNull()?.let { raw["type"] = JsonPrimitive(it) }
      ids.singleOrNull()?.let { raw["songId"] = JsonPrimitive(it.toLong()) }
    }
    raw["songmid"] = JsonPrimitive(incoming.id)
    return incoming.copy(raw = JsonObject(raw), title = incoming.title.ifBlank { previous.title },
      artist = incoming.artist.ifBlank { previous.artist }, album = incoming.album.ifBlank { previous.album },
      duration = incoming.duration.takeIf { it > 0 } ?: previous.duration)
  }
}
