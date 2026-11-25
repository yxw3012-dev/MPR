/*
 * SPDX-License-Identifier: AGPL-3.0-or-later
 */

package app.infinity.mpvz.ui.browser.music

import android.net.Uri
import androidx.compose.runtime.Immutable

@Immutable
data class MusicSong(
  val id: Long,
  val title: String,
  val artist: String,
  val album: String,
  val albumId: Long,
  val durationMs: Long,
  val path: String,
  val uri: Uri,
  val dateAdded: Long,
  val trackNumber: Int = 0,
  val year: Int = 0,
  val albumArtUri: Uri? = null,
  val size: Long = 0L
)

@Immutable
enum class MusicSortField(val displayName: String) {
  TITLE("Title"),
  ARTIST("Artist"),
  ALBUM("Album"),
  DURATION("Duration"),
  DATE_ADDED("Date Added"),
  TRACK_COUNT("Track Count"),
  YEAR("Year")
}

@Immutable
enum class MusicSortOrder {
  ASCENDING,
  DESCENDING
}

@Immutable
enum class MusicViewMode {
  LIST,
  GRID
}
