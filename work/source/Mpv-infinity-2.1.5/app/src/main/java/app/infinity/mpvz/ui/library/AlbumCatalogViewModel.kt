/* SPDX-License-Identifier: AGPL-3.0-or-later */
package app.infinity.mpvz.ui.library

import android.app.Application
import android.net.Uri
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import androidx.room.withTransaction
import app.infinity.mpvz.database.MpvInfinityDatabase
import app.infinity.mpvz.database.entities.ImageFolderEntity
import app.infinity.mpvz.database.entities.PrivateFolderEntity
import app.infinity.mpvz.ui.images.PrivateImageViewModel
import app.infinity.mpvz.ui.securefolder.SecureFolderViewModel
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.flow.*
import kotlinx.coroutines.launch
import org.koin.java.KoinJavaComponent.inject

data class AlbumCategory(val key: String, val name: String, val videoId: Long?, val imageId: Long?)

/** Presentation bridge. Existing folder rows, IDs, media paths and DAOs stay authoritative. */
class AlbumCatalogViewModel(application: Application) : AndroidViewModel(application) {
  private val database by inject<MpvInfinityDatabase>(MpvInfinityDatabase::class.java)
  private val videos get() = database.secureMediaDao()
  private val images get() = database.privateImageDao()
  private val links = application.getSharedPreferences("album_category_links_v9", 0)
  private val revision = MutableStateFlow(0)
  val busy = MutableStateFlow(false)
  val message = MutableStateFlow<String?>(null)
  private var importCategory: String? = null
  val categories = combine(videos.observeFolders(), images.observeFolders(), revision) { videoFolders, imageFolders, _ ->
    albumCategories(videoFolders, imageFolders) { key -> links.getLong(key, -1).takeIf { it > 0 } }
  }.stateIn(viewModelScope, SharingStarted.Eagerly, emptyList())

  private fun operation(block: suspend () -> Unit) {
    if (busy.value) return
    busy.value = true
    viewModelScope.launch {
      try { block() }
      catch (e: CancellationException) { throw e }
      catch (_: Exception) { message.value = "分类操作失败，请重试" }
      finally { busy.value = false; revision.value++ }
    }
  }
  fun saveCategory(key: String?, name: String) = operation {
    require(name.isNotBlank() && name.length <= 80)
    val category = categories.value.firstOrNull { it.key == key }
    if (key == null) {
      val ids = database.withTransaction {
        videos.createFolder(PrivateFolderEntity(name = name.trim())) to images.createFolder(ImageFolderEntity(name = name.trim()))
      }
      links.edit().putLong("v:${ids.first}", ids.second).apply()
    } else {
      requireNotNull(category)
      database.withTransaction {
        category.videoId?.let { videos.renameFolder(it, name.trim()) }
        category.imageId?.let { images.renameFolder(it, name.trim()) }
      }
    }
  }
  fun deleteCategory(key: String) = operation {
    val category = requireNotNull(categories.value.firstOrNull { it.key == key })
    database.withTransaction {
      category.videoId?.let { videos.deleteFolder(it) }
      category.imageId?.let { images.deleteFolder(it) }
    }
    links.edit().remove(key).apply()
  }
  private suspend fun destination(key: String?, needVideo: Boolean, needImage: Boolean): Pair<Long?, Long?> {
    if (key == null || key == ":all") return null to null
    val category = requireNotNull(categories.value.firstOrNull { it.key == key })
    var videoId = category.videoId; var imageId = category.imageId
    database.withTransaction {
      if (needVideo && videoId == null) videoId = videos.createFolder(PrivateFolderEntity(name = category.name))
      if (needImage && imageId == null) imageId = images.createFolder(ImageFolderEntity(name = category.name))
    }
    if (videoId != null && imageId != null) {
      links.edit().putLong(key, if (key.startsWith("v:")) imageId!! else videoId!!).apply()
      revision.value++
    }
    return videoId to imageId
  }
  fun move(ids: Set<String>, key: String?) = operation {
    val videoIds = ids.filter { it.startsWith("v:") }.map { it.substringAfter(':').toLong() }
    val imageIds = ids.filter { it.startsWith("i:") }.map { it.substringAfter(':').toLong() }
    val target = destination(key, videoIds.isNotEmpty(), imageIds.isNotEmpty())
    database.withTransaction {
      if (videoIds.isNotEmpty()) videos.moveToFolder(videoIds, target.first)
      if (imageIds.isNotEmpty()) images.move(imageIds, target.second)
    }
  }
  fun prepareImport(key: String?) { importCategory = key }
  fun importDocuments(uris: List<Uri>, video: SecureFolderViewModel, image: PrivateImageViewModel) {
    if (uris.isEmpty()) return
    val key = importCategory
    operation {
      val imageUris = uris.filter { getApplication<Application>().contentResolver.getType(it)?.startsWith("image/") == true }
      val videoUris = uris - imageUris.toSet()
      val target = destination(key, videoUris.isNotEmpty(), imageUris.isNotEmpty())
      video.openFolder(target.first); video.prepareImport()
      image.openFolder(target.second); image.prepareImport()
      if (videoUris.isNotEmpty()) video.importDocuments(videoUris)
      if (imageUris.isNotEmpty()) image.importDocuments(imageUris)
    }
  }
}
