/* SPDX-License-Identifier: AGPL-3.0-or-later */
package app.infinity.mpvz.music

import kotlinx.serialization.json.*

internal object KugouSongMetadata {
  private fun JsonObject?.field(vararg keys: String) = keys.firstNotNullOfOrNull {
    (this?.get(it) as? JsonPrimitive)?.contentOrNull?.trim()?.takeIf { s -> s.isNotEmpty() && s != "null" }
  }.orEmpty()

  fun hash(row: JsonObject) = (row["audio_info"] as? JsonObject).field("hash","audio_hash")
    .ifBlank { row.field("hash","song_hash","audio_hash","FileHash") }

  private fun seconds(value: String): Int? {
    if (':' in value) return musicDurationSeconds(value).takeIf { it > 0 }
    val amount = value.toDoubleOrNull()?.takeIf { it.isFinite() && it > 0 } ?: return null
    return (if (amount > 10000) amount / 1000 else amount).toInt().takeIf { it > 0 }
  }

  fun normalize(row: JsonObject, native: Boolean): OnlineSong? {
    val audio = row["audio_info"] as? JsonObject
    val album = row["album_info"] as? JsonObject
    val base = row["base"] as? JsonObject
    val hash = hash(row)
    // Preserve both SDK audio IDs and playlist hash identities, including old favorites.
    val id = if (native) hash else row.field("songmid","songId","id").ifBlank { hash }
    if (id.isEmpty()) return null
    val full = row.field("songname","song_name","SongName","name","title","filename","file_name")
      .ifBlank { base.field("songname","song_name","name") }.ifBlank { audio.field("songname","filename") }
    val artist = row.field("author_name","singername","singer","artist","author","singer_name")
      .ifBlank { base.field("author_name","singername","singer_name") }
      .ifBlank {
        listOf(row["authors"],row["singer"],row["Singers"],base?.get("authors")).filterIsInstance<JsonArray>()
          .firstNotNullOfOrNull { list -> list.filterIsInstance<JsonObject>()
            .map { it.field("author_name","name","singername") }.filter(String::isNotEmpty)
            .joinToString("、").takeIf(String::isNotEmpty) }.orEmpty()
      }
    val split = " - " in full && (artist.isBlank() || artist.equals(full.substringBefore(" - "),true))
    val title = if (split) full.substringAfter(" - ").trim() else full
    val duration = sequenceOf(row.field("_interval"),row.field("interval"),row.field("duration"),
      audio.field("timelength"),audio.field("duration"),row.field("timelength"),row.field("Duration"),
      base.field("duration"),base.field("timelength"),row.field("timeLength"),row.field("TimeLength"),
      row.field("duration_ms","durationMs").toDoubleOrNull()?.div(1000)?.toString().orEmpty(),
      audio.field("duration_ms","durationMs").toDoubleOrNull()?.div(1000)?.toString().orEmpty(),
      (row["audioInfo"] as? JsonObject).field("duration","timelength"),
      (row["info"] as? JsonObject).field("duration","timelength")).firstNotNullOfOrNull(::seconds) ?: 0
    val cover = row.field("cover","cover_url","sizable_cover","img","album_sizable_cover","imgurl","Image")
      .ifBlank { album.field("sizable_cover","cover","cover_url") }.replace("{size}","400")
      .let { if (it.startsWith("//")) "https:$it" else it }
    val raw = if (native) JsonObject(row + mapOf("hash" to JsonPrimitive(hash),"songmid" to JsonPrimitive(id))) else row
    return OnlineSong("kg",id,title,artist.ifBlank { full.substringBefore(" - ","").trim() },
      row.field("albumName","album_name","album","AlbumName").ifBlank { album.field("album_name","name") },
      cover,duration,raw)
  }

  fun restore(song: OnlineSong): OnlineSong {
    if (song.platform != "kg" || song.kind != "song" ||
        (song.duration > 0 && song.title.isNotBlank() && song.artist.isNotBlank())) return song
    val found = normalize(song.raw,false)?.takeIf {
      it.id == song.id || hash(song.raw).equals(song.id,true)
    } ?: return song
    return song.copy(title=song.title.ifBlank { found.title },artist=song.artist.ifBlank { found.artist },
      album=song.album.ifBlank { found.album },duration=song.duration.takeIf { it > 0 } ?: found.duration)
  }
}
