/*
 * SPDX-License-Identifier: AGPL-3.0-or-later
 *
 * This program is free software: you can redistribute it and/or modify
 * it under the terms of the GNU Affero General Public License as published
 * by the Free Software Foundation, either version 3 of the License, or
 * (at your option) any later version.
 */

package app.infinity.mpvz.database.dao

import androidx.room.Dao
import androidx.room.Delete
import androidx.room.Insert
import androidx.room.OnConflictStrategy
import androidx.room.Query
import androidx.room.Transaction
import androidx.room.Update
import app.infinity.mpvz.database.entities.PlaylistEntity
import app.infinity.mpvz.database.entities.PlaylistItemEntity
import kotlinx.coroutines.flow.Flow

@Dao
interface PlaylistDao {
  @Query("""SELECT i.filePath FROM PlaylistItemEntity i
    INNER JOIN PlaylistEntity p ON p.id = i.playlistId
    WHERE p.isAudio = 1 AND p.name = 'Favorites' COLLATE NOCASE
    ORDER BY i.position ASC""")
  fun observeAudioFavoritePaths(): Flow<List<String>>

  @Query("""SELECT i.* FROM PlaylistItemEntity i
    INNER JOIN PlaylistEntity p ON p.id=i.playlistId
    WHERE p.isAudio=1 AND p.name='Favorites' COLLATE NOCASE
    ORDER BY i.addedAt DESC,i.id DESC""")
  fun observeMusicFavoriteEntries(): Flow<List<PlaylistItemEntity>>

  @Query("""SELECT i.* FROM PlaylistItemEntity i
    INNER JOIN PlaylistEntity p ON p.id=i.playlistId
    WHERE p.isAudio=1 AND p.name='Favorites' COLLATE NOCASE AND i.filePath=:path""")
  suspend fun musicFavoriteEntriesByPath(path:String):List<PlaylistItemEntity>

  @Query("""DELETE FROM PlaylistItemEntity WHERE filePath IN (:paths)
    AND playlistId IN (SELECT id FROM PlaylistEntity WHERE isAudio=1 AND name='Favorites' COLLATE NOCASE)""")
  suspend fun deleteMusicFavoritePaths(paths:List<String>):Int

  @Transaction
  suspend fun removeMusicFavoriteGroup(paths:List<String>,valid:()->Boolean = {true}) {
    check(valid()){"账号已变化，请重新打开列表"}
    val keys=paths.distinct()
    val current=musicFavoriteEntries().mapTo(hashSetOf()){it.filePath}
    // The caller selected actual rows; stale selection is not a successful deletion.
    check(keys.all(current::contains)){"收藏已变化，请重新选择"}
    // Keep below SQLite's bind-variable limit; a changed scope rolls back every chunk.
    keys.chunked(400).forEach {
      check(valid()){"账号已变化，请重新打开列表"}
      check(deleteMusicFavoritePaths(it)>=it.size){"收藏已变化，请重新选择"}
    }
    check(valid()){"账号已变化，请重新打开列表"}
  }

  @Query("""SELECT i.* FROM PlaylistItemEntity i INNER JOIN PlaylistEntity p ON p.id=i.playlistId
    WHERE p.isAudio=1 AND p.name='Favorites' COLLATE NOCASE ORDER BY i.addedAt DESC,i.id DESC""")
  suspend fun musicFavoriteEntries():List<PlaylistItemEntity>

  @Query("""SELECT MAX(i.addedAt) FROM PlaylistItemEntity i INNER JOIN PlaylistEntity p ON p.id=i.playlistId
    WHERE p.isAudio=1 AND p.name='Favorites' COLLATE NOCASE""")
  suspend fun latestMusicFavoriteTime():Long?

  /** A single transaction for the entire ordered selection, even when SQLite binds are chunked. */
  @Transaction
  suspend fun addMusicFavorites(items:List<Pair<String,String>>,anchors:Map<String,String>,valid:()->Boolean):Int {
    check(valid()){"账号已变化，请重新打开列表"}
    val existing=musicFavoriteEntries()
    val byPath=existing.associateBy{it.filePath}
    val pending=items.distinctBy{it.first}.filter{it.first !in byPath}
    check(valid()){"账号已变化，请重新打开列表"}
    if(pending.isEmpty())return 0
    val now=maxOf(System.currentTimeMillis(),(existing.maxOfOrNull{it.addedAt}?:0L)+1)
    val playlistId=getAllPlaylists().firstOrNull{it.isAudio&&it.name.equals("Favorites",ignoreCase=true)}?.id
      ?:insertPlaylist(PlaylistEntity(name="Favorites",createdAt=now,updatedAt=now,isAudio=true)).toInt()
    val firstPosition=(getMaxPosition(playlistId)?:-1)+1
    val rows=pending.mapIndexed{index,(key,title)->
      val anchor=anchors[key]?.let(byPath::get)
      PlaylistItemEntity(playlistId=playlistId,filePath=key,fileName=title,
        position=firstPosition+index,addedAt=anchor?.addedAt?.let{if(it==Long.MIN_VALUE)it else it-1}?:now+pending.lastIndex-index)
    }
    rows.asReversed().chunked(400).forEach{ check(valid()){"账号已变化，请重新打开列表"};insertPlaylistItems(it) }
    check(valid()){"账号已变化，请重新打开列表"}
    return pending.size
  }

  @Transaction
  suspend fun changeMusicFavorite(path:String,title:String,desired:Boolean?,valid:()->Boolean = {true}):Boolean {
    check(valid()){"账号已变化，请重新打开列表"}
    val existing=musicFavoriteEntriesByPath(path)
    val liked=desired?:existing.isEmpty()
    check(valid()){"账号已变化，请重新打开列表"}
    if(!liked){
      if(existing.isNotEmpty()) deletePlaylistItems(existing)
      check(valid()){"账号已变化，请重新打开列表"}
      return false
    }
    if(existing.isNotEmpty()) return true
    val now=maxOf(System.currentTimeMillis(),(latestMusicFavoriteTime()?:0L)+1)
    val playlistId=getAllPlaylists().firstOrNull{
      it.isAudio&&it.name.equals("Favorites",ignoreCase=true)
    }?.id?:insertPlaylist(PlaylistEntity(name="Favorites",createdAt=now,updatedAt=now,isAudio=true)).toInt()
    insertPlaylistItem(PlaylistItemEntity(
      playlistId=playlistId,filePath=path,fileName=title,
      position=(getMaxPosition(playlistId)?:-1)+1,addedAt=now,
    ))
    check(valid()){"账号已变化，请重新打开列表"}
    return true
  }

  // Playlist operations
  @Insert(onConflict = OnConflictStrategy.REPLACE)
  suspend fun insertPlaylist(playlist: PlaylistEntity): Long

  @Update
  suspend fun updatePlaylist(playlist: PlaylistEntity)

  @Delete
  suspend fun deletePlaylist(playlist: PlaylistEntity)

  @Query("SELECT * FROM PlaylistEntity ORDER BY updatedAt DESC")
  fun observeAllPlaylists(): Flow<List<PlaylistEntity>>

  @Query("SELECT * FROM PlaylistEntity ORDER BY updatedAt DESC")
  suspend fun getAllPlaylists(): List<PlaylistEntity>

  @Query("SELECT * FROM PlaylistEntity WHERE isAudio = :isAudio ORDER BY updatedAt DESC")
  fun observePlaylistsByAudio(isAudio: Boolean): Flow<List<PlaylistEntity>>

  @Query("SELECT * FROM PlaylistEntity WHERE isAudio = :isAudio ORDER BY updatedAt DESC")
  suspend fun getPlaylistsByAudio(isAudio: Boolean): List<PlaylistEntity>

  @Query("SELECT * FROM PlaylistEntity WHERE id = :playlistId")
  suspend fun getPlaylistById(playlistId: Int): PlaylistEntity?

  @Query("SELECT * FROM PlaylistEntity WHERE isM3uPlaylist = 1 AND m3uSourceUrl = :sourceUrl LIMIT 1")
  suspend fun getRemotePlaylistBySourceUrl(sourceUrl: String): PlaylistEntity?

  @Query("SELECT * FROM PlaylistEntity WHERE id = :playlistId")
  fun observePlaylistById(playlistId: Int): Flow<PlaylistEntity?>

  // Playlist item operations
  @Insert(onConflict = OnConflictStrategy.REPLACE)
  suspend fun insertPlaylistItem(item: PlaylistItemEntity)

  @Insert(onConflict = OnConflictStrategy.REPLACE)
  suspend fun insertPlaylistItems(items: List<PlaylistItemEntity>)

  /** Inserts a potentially large item batch in one transaction without exceeding bind limits. */
  @Transaction
  suspend fun insertPlaylistItemsAtomically(items: List<PlaylistItemEntity>) {
    items.chunked(PLAYLIST_WRITE_CHUNK_SIZE).forEach { chunk -> insertPlaylistItems(chunk) }
  }

  /** Inserts playlist metadata and every item atomically, assigning the generated parent id. */
  @Transaction
  suspend fun insertPlaylistWithItems(
    playlist: PlaylistEntity,
    items: List<PlaylistItemEntity>,
  ): Long {
    val playlistId = insertPlaylist(playlist)
    items
      .map { item -> item.copy(playlistId = playlistId.toInt()) }
      .chunked(PLAYLIST_WRITE_CHUNK_SIZE)
      .forEach { chunk -> insertPlaylistItems(chunk) }
    return playlistId
  }

  /** Replaces a parsed playlist without exposing the old list to partial-delete failures. */
  @Transaction
  suspend fun replacePlaylistItems(
    playlist: PlaylistEntity,
    items: List<PlaylistItemEntity>,
  ) {
    deleteAllItemsFromPlaylist(playlist.id)
    items.chunked(PLAYLIST_WRITE_CHUNK_SIZE).forEach { chunk -> insertPlaylistItems(chunk) }
    updatePlaylist(playlist)
  }

  @Update
  suspend fun updatePlaylistItem(item: PlaylistItemEntity)

  @Delete
  suspend fun deletePlaylistItem(item: PlaylistItemEntity)

  @Delete
  suspend fun deletePlaylistItems(items: List<PlaylistItemEntity>)

  @Query("DELETE FROM PlaylistItemEntity WHERE id = :itemId")
  suspend fun deletePlaylistItemById(itemId: Int)

  @Query("DELETE FROM PlaylistItemEntity WHERE id IN (:itemIds)")
  suspend fun deletePlaylistItemsByIds(itemIds: List<Int>)

  @Query("SELECT * FROM PlaylistItemEntity WHERE playlistId = :playlistId ORDER BY position ASC")
  fun observePlaylistItems(playlistId: Int): Flow<List<PlaylistItemEntity>>

  @Query("SELECT * FROM PlaylistItemEntity WHERE playlistId = :playlistId ORDER BY position ASC")
  suspend fun getPlaylistItems(playlistId: Int): List<PlaylistItemEntity>

  @Query("SELECT COUNT(*) FROM PlaylistItemEntity WHERE playlistId = :playlistId")
  suspend fun getPlaylistItemCount(playlistId: Int): Int

  @Query("SELECT COUNT(*) FROM PlaylistItemEntity WHERE playlistId = :playlistId")
  fun observePlaylistItemCount(playlistId: Int): Flow<Int>

  @Query("DELETE FROM PlaylistItemEntity WHERE playlistId = :playlistId")
  suspend fun deleteAllItemsFromPlaylist(playlistId: Int)

  @Query("UPDATE PlaylistItemEntity SET position = :newPosition WHERE id = :itemId")
  suspend fun updateItemPosition(
    itemId: Int,
    newPosition: Int,
  )

  @Transaction
  suspend fun reorderPlaylistItems(
    playlistId: Int,
    newOrder: List<Int>,
  ) {
    newOrder.forEachIndexed { index, itemId ->
      updateItemPosition(itemId, index)
    }
  }

  @Query("SELECT MAX(position) FROM PlaylistItemEntity WHERE playlistId = :playlistId")
  suspend fun getMaxPosition(playlistId: Int): Int?

  // Play history operations
  @Query(
    """
    UPDATE PlaylistItemEntity 
    SET lastPlayedAt = :timestamp, playCount = playCount + 1, lastPosition = :position
    WHERE playlistId = :playlistId AND filePath = :filePath
    """,
  )
  suspend fun updatePlayHistory(
    playlistId: Int,
    filePath: String,
    timestamp: Long,
    position: Long,
  )

  @Query(
    """
    SELECT * FROM PlaylistItemEntity 
    WHERE playlistId = :playlistId 
    ORDER BY lastPlayedAt DESC
    LIMIT :limit
    """,
  )
  suspend fun getRecentlyPlayedInPlaylist(
    playlistId: Int,
    limit: Int,
  ): List<PlaylistItemEntity>

  @Query(
    """
    SELECT * FROM PlaylistItemEntity 
    WHERE playlistId = :playlistId 
    ORDER BY lastPlayedAt DESC
    LIMIT :limit
    """,
  )
  fun observeRecentlyPlayedInPlaylist(
    playlistId: Int,
    limit: Int,
  ): Flow<List<PlaylistItemEntity>>

  @Query(
    """
    SELECT * FROM PlaylistItemEntity 
    WHERE playlistId = :playlistId AND filePath = :filePath
    """,
  )
  suspend fun getPlaylistItemByPath(
    playlistId: Int,
    filePath: String,
  ): PlaylistItemEntity?

  // Pagination support for large playlists
  @Query(
    """
    SELECT * FROM PlaylistItemEntity
    WHERE playlistId = :playlistId
    ORDER BY position ASC
    LIMIT :limit OFFSET :offset
    """,
  )
  suspend fun getPlaylistItemsWindow(
    playlistId: Int,
    offset: Int,
    limit: Int,
  ): List<PlaylistItemEntity>

  @Query(
    """
    SELECT * FROM PlaylistItemEntity
    WHERE playlistId = :playlistId AND position >= :startPosition AND position < :endPosition
    ORDER BY position ASC
    """,
  )
  suspend fun getPlaylistItemsInRange(
    playlistId: Int,
    startPosition: Int,
    endPosition: Int,
  ): List<PlaylistItemEntity>

  // M3U category / group support
  @Query(
    """
    SELECT DISTINCT groupTitle FROM PlaylistItemEntity
    WHERE playlistId = :playlistId AND groupTitle IS NOT NULL AND groupTitle != ''
    ORDER BY groupTitle ASC
    """,
  )
  fun observeDistinctCategories(playlistId: Int): kotlinx.coroutines.flow.Flow<List<String>>

  @Query(
    """
    SELECT DISTINCT groupTitle FROM PlaylistItemEntity
    WHERE playlistId = :playlistId AND groupTitle IS NOT NULL AND groupTitle != ''
    ORDER BY groupTitle ASC
    """,
  )
  suspend fun getDistinctCategories(playlistId: Int): List<String>

  @Query(
    """
    SELECT * FROM PlaylistItemEntity
    WHERE playlistId = :playlistId AND groupTitle = :category
    ORDER BY position ASC
    """,
  )
  fun observeItemsByCategory(
    playlistId: Int,
    category: String,
  ): kotlinx.coroutines.flow.Flow<List<PlaylistItemEntity>>

  // Favorites
  @Query(
    """
    SELECT * FROM PlaylistItemEntity
    WHERE playlistId = :playlistId AND isFavorite = 1
    ORDER BY position ASC
    """,
  )
  fun observeFavoriteItems(playlistId: Int): kotlinx.coroutines.flow.Flow<List<PlaylistItemEntity>>

  @Query(
    """
    UPDATE PlaylistItemEntity SET isFavorite = CASE WHEN isFavorite = 0 THEN 1 ELSE 0 END
    WHERE id = :itemId
    """,
  )
  suspend fun toggleFavorite(itemId: Int)

  @Query("UPDATE PlaylistItemEntity SET isFavorite = :isFavorite WHERE id = :itemId")
  suspend fun setFavorite(
    itemId: Int,
    isFavorite: Boolean,
  )

  // Get favorite filePaths for a playlist (used to preserve favorites on refresh)
  @Query(
    """
    SELECT filePath FROM PlaylistItemEntity
    WHERE playlistId = :playlistId AND isFavorite = 1
    """,
  )
  suspend fun getFavoriteFilePaths(playlistId: Int): List<String>

  companion object {
    private const val PLAYLIST_WRITE_CHUNK_SIZE = 500
  }
}

