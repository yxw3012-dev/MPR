/* SPDX-License-Identifier: AGPL-3.0-or-later */
package app.infinity.mpvz.database.entities

import androidx.room.*

@Entity(tableName = "private_images", indices = [Index("folderId")])
data class PrivateImageEntity(
  @PrimaryKey(autoGenerate = true) val id: Long = 0,
  val path: String,
  val name: String,
  val mime: String,
  val size: Long,
  val importedAt: Long,
  val folderId: Long? = null,
)

@Entity(tableName = "image_folders", indices = [Index(value = ["name"], unique = true)])
data class ImageFolderEntity(@PrimaryKey(autoGenerate = true) val id: Long = 0, val name: String)
