/* SPDX-License-Identifier: AGPL-3.0-or-later */
package app.infinity.mpvz.database.dao

import androidx.room.*
import app.infinity.mpvz.database.entities.*
import kotlinx.coroutines.flow.Flow

@Dao
interface PrivateImageDao {
  @Query("UPDATE private_images SET path = :path WHERE id = :id")
  suspend fun updateManagedPath(id: Long, path: String)
  @Query("SELECT * FROM private_images ORDER BY importedAt DESC, id DESC")
  fun observeImages(): Flow<List<PrivateImageEntity>>
  @Query("SELECT * FROM image_folders ORDER BY name COLLATE NOCASE")
  fun observeFolders(): Flow<List<ImageFolderEntity>>
  @Query("SELECT COUNT(*) FROM image_folders WHERE id = :id")
  suspend fun folderExists(id: Long): Int
  @Insert suspend fun insert(image: PrivateImageEntity): Long
  @Insert suspend fun createFolder(folder: ImageFolderEntity): Long
  @Query("UPDATE image_folders SET name = :name WHERE id = :id")
  suspend fun renameFolder(id: Long, name: String)
  @Query("UPDATE private_images SET folderId = NULL WHERE folderId = :id")
  suspend fun unclassify(id: Long)
  @Query("DELETE FROM image_folders WHERE id = :id")
  suspend fun deleteFolderRow(id: Long)
  @Transaction suspend fun deleteFolder(id: Long) { unclassify(id); deleteFolderRow(id) }
  @Query("UPDATE private_images SET folderId = :folderId WHERE id IN (:ids)")
  suspend fun updateFolder(ids: List<Long>, folderId: Long?)
  @Transaction suspend fun move(ids: List<Long>, folderId: Long?) {
    require(folderId == null || folderExists(folderId) > 0)
    updateFolder(ids, folderId)
  }
  @Transaction suspend fun insertInFolder(image: PrivateImageEntity, folderId: Long?): Long =
    insert(image.copy(folderId = folderId?.takeIf { folderExists(it) > 0 }))
  @Query("DELETE FROM private_images WHERE id = :id") suspend fun delete(id: Long)
}

