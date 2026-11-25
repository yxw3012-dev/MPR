/*
 * SPDX-License-Identifier: AGPL-3.0-or-later
 *
 * This program is free software: you can redistribute it and/or modify
 * it under the terms of the GNU Affero General Public License as published
 * by the Free Software Foundation, either version 3 of the License, or
 * (at your option) any later version.
 */

package app.infinity.mpvz.database.dao

import androidx.room.Transaction
import app.infinity.mpvz.database.entities.PrivateFolderEntity
import androidx.room.Dao
import androidx.room.Insert
import androidx.room.OnConflictStrategy
import androidx.room.Query
import app.infinity.mpvz.database.entities.SecureMediaEntity
import kotlinx.coroutines.flow.Flow

@Dao
interface SecureMediaDao {
  @Query("UPDATE secure_media SET secureFilePath = :path WHERE id = :id")
  suspend fun updateManagedPath(id: Long, path: String)
  @Query("SELECT * FROM private_folders ORDER BY name COLLATE NOCASE")
  fun observeFolders(): Flow<List<PrivateFolderEntity>>

  @Query("SELECT COUNT(*) FROM private_folders WHERE id = :id")
  suspend fun folderExists(id: Long): Int

  @Insert(onConflict = OnConflictStrategy.ABORT)
  suspend fun createFolder(folder: PrivateFolderEntity): Long

  @Query("UPDATE private_folders SET name = :name WHERE id = :id")
  suspend fun renameFolder(id: Long, name: String)

  @Query("UPDATE secure_media SET folderId = NULL WHERE folderId = :id")
  suspend fun unclassifyFolder(id: Long)

  @Query("DELETE FROM private_folders WHERE id = :id")
  suspend fun deleteFolderRow(id: Long)

  @Transaction
  suspend fun deleteFolder(id: Long) {
    unclassifyFolder(id)
    deleteFolderRow(id)
  }

  @Query("UPDATE secure_media SET folderId = :folderId WHERE id IN (:ids)")
  suspend fun updateFolder(ids: List<Long>, folderId: Long?)

  @Transaction
  suspend fun moveToFolder(ids: List<Long>, folderId: Long?) {
    require(folderId == null || folderExists(folderId) > 0)
    updateFolder(ids, folderId)
  }

  @Transaction
  suspend fun insertInFolder(entity: SecureMediaEntity, folderId: Long?): Long =
    insert(entity.copy(folderId = folderId?.takeIf { folderExists(it) > 0 }))

  @Query("SELECT * FROM secure_media ORDER BY dateHidden DESC")
  fun observeAll(): Flow<List<SecureMediaEntity>>

  @Query("SELECT * FROM secure_media ORDER BY dateHidden DESC")
  suspend fun getAll(): List<SecureMediaEntity>

  @Query("SELECT * FROM secure_media WHERE id = :id LIMIT 1")
  suspend fun getById(id: Long): SecureMediaEntity?

  @Query("SELECT * FROM secure_media WHERE id IN (:ids)")
  suspend fun getByIds(ids: List<Long>): List<SecureMediaEntity>

  @Insert(onConflict = OnConflictStrategy.ABORT)
  suspend fun insert(entity: SecureMediaEntity): Long

  @Query("DELETE FROM secure_media WHERE id = :id")
  suspend fun deleteById(id: Long)

  @Query("DELETE FROM secure_media WHERE id IN (:ids)")
  suspend fun deleteByIds(ids: List<Long>)

  @Query("SELECT COUNT(*) FROM secure_media")
  suspend fun getCount(): Int

  @Query("SELECT COUNT(*) FROM secure_media")
  fun observeCount(): Flow<Int>
}

