/* SPDX-License-Identifier: AGPL-3.0-or-later */
package app.infinity.mpvz.ui.library

import app.infinity.mpvz.database.entities.ImageFolderEntity
import app.infinity.mpvz.database.entities.PrivateFolderEntity

internal fun collectionGridSpan(kind: String, reading: Boolean, width: Int): Int = 12 / when {
  reading -> if (width >= 600) 6 else if (width >= 360) 4 else 3
  else -> if (width < 260) 2 else 3
}

internal fun categoryGridColumns(width: Int): Int = ((width - 24 + 8) / (74 + 8)).coerceIn(1, 3)

internal fun albumCategories(videoFolders: List<PrivateFolderEntity>, imageFolders: List<ImageFolderEntity>, link: (String) -> Long?): List<AlbumCategory> {
  val remaining = imageFolders.associateBy { it.id }.toMutableMap()
  val result = videoFolders.map { folder ->
    val imageId = link("v:${folder.id}")?.takeIf { remaining.containsKey(it) }
    if (imageId != null) remaining.remove(imageId)
    AlbumCategory("v:${folder.id}", folder.name, folder.id, imageId)
  }.toMutableList()
  remaining.values.forEach { folder ->
    val videoId = link("i:${folder.id}")?.takeIf { id -> videoFolders.any { it.id == id } }
    if (videoId == null) result += AlbumCategory("i:${folder.id}", folder.name, null, folder.id)
    else {
      result.removeAll { it.videoId == videoId }
      result += AlbumCategory("i:${folder.id}", folder.name, videoId, folder.id)
    }
  }
  return result
}
