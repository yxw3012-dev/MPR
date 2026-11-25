/* SPDX-License-Identifier: AGPL-3.0-or-later */
package app.infinity.mpvz.ui.library

import android.content.Context
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.serialization.Serializable
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import java.util.UUID

/** UI metadata only. Keys are stable media identities, never display names. */
class LibraryMetadata private constructor(context: Context) {
  private val prefs = context.getSharedPreferences("library_organization_v8", 0)
  private val json = Json { ignoreUnknownKeys = true }
  val revision = MutableStateFlow(0)
  private fun changed() { revision.update { it + 1 } }
  private fun key(module: String, kind: String, id: String) = "$module:$kind:$id"
  fun name(module: String, id: String, fallback: String) = prefs.getString(key(module, "name", id), null) ?: fallback
  fun rename(module: String, id: String, name: String) {
    require(name.isNotBlank() && name.length <= 120)
    prefs.edit().putString(key(module, "name", id), name.trim()).apply(); changed()
  }
  fun grid(module: String) = prefs.getBoolean("$module:grid", true)
  fun setGrid(module: String, grid: Boolean) { prefs.edit().putBoolean("$module:grid", grid).apply(); changed() }
  fun unifiedGrid() = prefs.getBoolean("display:unified:grid", groupGrid("album", "files", true))
  /** One settings action updates existing layout keys; content, sorting and membership are untouched. */
  fun setUnifiedGrid(grid: Boolean) {
    val edit = prefs.edit().putBoolean("display:unified:grid", grid)
    listOf("music", "album", "book", "video", "image").forEach { module ->
      edit.putBoolean("$module:grid", grid)
      listOf("folders", "files", "recent").forEach { group -> edit.putBoolean("$module:$group:grid", grid) }
    }
    listOf("playlist-details", "platform-my", "platform-sub", "platform-albums", "platform-artists", "platform-new", "platform-recommend")
      .forEach { group -> edit.putBoolean("music:$group:grid", grid) }
    edit.apply()
    changed()
  }
  fun groupGrid(module: String, group: String, default: Boolean = true) = prefs.getBoolean("$module:$group:grid", default)
  fun setGroupGrid(module: String, group: String, grid: Boolean) { prefs.edit().putBoolean("$module:$group:grid", grid).apply(); changed() }
  fun groupSort(module: String, group: String) = prefs.getString("$module:$group:sort", "manual") ?: "manual"
  fun setGroupSort(module: String, group: String, value: String) { prefs.edit().putString("$module:$group:sort", value).apply(); changed() }
  fun collectionSort(module: String, group: String): CollectionSort {
    val options = collectionSortOptions(module, group)
    val basis = prefs.getString("$module:$group:basis_v10", null)?.takeIf { value -> options.any { it.key == value } } ?: options.first().key
    return CollectionSort(basis, prefs.getBoolean("$module:$group:descending_v10", true))
  }
  fun setCollectionSort(module: String, group: String, sort: CollectionSort) {
    require(collectionSortOptions(module, group).any { it.key == sort.basis })
    prefs.edit().putString("$module:$group:basis_v10", sort.basis).putBoolean("$module:$group:descending_v10", sort.descending)
      .putInt("$module:$group:sort_epoch_v10", prefs.getInt("$module:$group:sort_epoch_v10", 0) + 1).apply(); changed()
  }
  fun markManualOrder(module: String, group: String, scope: String) {
    prefs.edit().putInt("$module:manual_epoch_v10:$scope", prefs.getInt("$module:$group:sort_epoch_v10", 0)).apply(); changed()
  }
  fun manualOrderActive(module: String, group: String, scope: String) =
    prefs.getInt("$module:manual_epoch_v10:$scope", -1) == prefs.getInt("$module:$group:sort_epoch_v10", 0)
  fun order(module: String, scope: String): List<String> = runCatching {
    json.decodeFromString<List<String>>(prefs.getString(key(module, "order", scope), "[]") ?: "[]")
  }.getOrDefault(emptyList())
  fun saveOrder(module: String, scope: String, ids: List<String>) {
    prefs.edit().putString(key(module, "order", scope), json.encodeToString(ids.distinct())).apply(); changed()
  }
  fun <T> sorted(module: String, scope: String, items: List<T>, id: (T) -> String): List<T> {
    val positions = order(module, scope).withIndex().associate { it.value to it.index }
    return items.sortedBy { positions[id(it)] ?: Int.MAX_VALUE }
  }
  fun folders(module: String): List<LibraryFolder> = runCatching {
    json.decodeFromString<List<LibraryFolder>>(prefs.getString("$module:folders", "[]") ?: "[]")
  }.getOrDefault(emptyList())
  fun saveFolder(module: String, id: String?, name: String) {
    val list = folders(module).toMutableList(); val index = list.indexOfFirst { it.id == id }
    val folder = LibraryFolder(id ?: UUID.randomUUID().toString(), name.trim())
    if (index < 0) list.add(folder) else list[index] = folder
    prefs.edit().putString("$module:folders", json.encodeToString(list)).apply(); changed()
  }
  fun folder(module: String, id: String): String? = prefs.getString(key(module, "folder", id), null)
  fun move(module: String, ids: Set<String>, folder: String?) {
    val edit = prefs.edit(); ids.forEach { edit.putString(key(module, "folder", it), folder) }; edit.apply(); changed()
  }
  fun deleteFolder(module: String, id: String) {
    val edit = prefs.edit().putString("$module:folders", json.encodeToString(folders(module).filterNot { it.id == id }))
    prefs.all.filter { it.key.startsWith("$module:folder:") && it.value == id }.keys.forEach { edit.remove(it) }
    edit.apply(); changed()
  }
  companion object {
    @Volatile private var instance: LibraryMetadata? = null
    fun get(context: Context): LibraryMetadata = instance ?: synchronized(this) {
      instance ?: LibraryMetadata(context.applicationContext).also { instance = it }
    }
  }
}

@Serializable data class LibraryFolder(val id: String, val name: String, val fixed: Boolean = false, val kind: String = "folder",
  val reorderable: Boolean = true, val orderHint: String = "")
data class LibraryFile(val id: String, val name: String, val subtitle: String = "", val folder: String? = null,
  val artwork: Any? = null, val kind: String = "file", val exportable: Boolean = true,
  val sourceModule: String? = null, val sourceId: String? = null, val timestamp: Long = 0,
  val progress: Float? = null, val duration: String = "", val sizeBytes: Long = -1,
  val addedAt: Long = 0, val readAt: Long = 0, val author: String = "")
