/* SPDX-License-Identifier: AGPL-3.0-or-later */
package app.infinity.mpvz.ui.library

import java.text.Collator
import java.util.Locale

data class CollectionSort(val basis: String, val descending: Boolean = true)
data class CollectionSortOption(val key: String, val label: String)

fun collectionSortOptions(module: String, group: String): List<CollectionSortOption> = when {
  module == "album" && group == "folders" -> listOf("updated" to "更新时间", "name" to "名称", "count" to "媒体数量")
  module == "album" -> listOf("date" to "日期", "name" to "名称", "size" to "文件大小")
  group == "recent" -> listOf("read" to "阅读时间", "progress" to "阅读进度", "name" to "书名")
  else -> listOf("added" to "添加时间", "name" to "书名", "author" to "作者")
}.map { CollectionSortOption(it.first, it.second) }

private fun <T> stableCollectionSort(items: List<T>, sort: CollectionSort, id: (T) -> String,
  value: (T) -> Comparable<*>?): List<T> {
  val collator = Collator.getInstance(Locale.getDefault())
  return items.sortedWith { a, b ->
    val av = value(a); val bv = value(b)
    // Unknown dates/authors/progress remain at the end in both directions.
    val compared = when {
      av == null && bv == null -> 0
      av == null -> return@sortedWith 1
      bv == null -> return@sortedWith -1
      av is String && bv is String -> collator.compare(av, bv)
      av is Long && bv is Long -> av.compareTo(bv)
      av is Float && bv is Float -> av.compareTo(bv)
      else -> 0
    }
    val directed = if (sort.descending) -compared.sign() else compared.sign()
    if (directed != 0) directed else id(a).compareTo(id(b))
  }
}
private fun Int.sign() = when { this < 0 -> -1; this > 0 -> 1; else -> 0 }

fun sortCollectionFiles(files: List<LibraryFile>, sort: CollectionSort): List<LibraryFile> =
  stableCollectionSort(files, sort, LibraryFile::id) { file -> when(sort.basis) {
    "name" -> file.name
    "author" -> file.author.trim().takeIf { it.isNotBlank() }
    "size" -> file.sizeBytes.takeIf { it >= 0 }
    "read" -> file.readAt.takeIf { it > 0 }
    "progress" -> file.progress
    "added" -> file.addedAt.takeIf { it > 0 }
    else -> file.timestamp.takeIf { it > 0 }
  } }

fun sortCollectionFolders(folders: List<LibraryFolder>, contents: Map<String, List<LibraryFile>>, sort: CollectionSort): List<LibraryFolder> =
  stableCollectionSort(folders, sort, LibraryFolder::id) { folder -> when(sort.basis) {
    "name" -> folder.name
    "count" -> contents[folder.id].orEmpty().size.toLong()
    else -> contents[folder.id].orEmpty().maxOfOrNull { it.timestamp }?.takeIf { it > 0 }
  } }

data class CollectionPopupPoint(val x: Int, val y: Int)
fun collectionPopupPoint(left: Int, top: Int, right: Int, bottom: Int, width: Int, height: Int,
  windowWidth: Int, windowHeight: Int, topInset: Int, bottomInset: Int, margin: Int, rtl: Boolean, expandDownwards: Boolean = false): CollectionPopupPoint {
  val safeTop = topInset + margin
  val safeBottom = (windowHeight - bottomInset - margin).coerceAtLeast(safeTop)
  val below = safeBottom - bottom; val above = top - safeTop
  val y = if (expandDownwards) bottom + margin else if (below >= height || below >= above) bottom else top - height
  val x = if (rtl) left else right - width
  return CollectionPopupPoint(x.coerceIn(margin, (windowWidth - width - margin).coerceAtLeast(margin)),
    // A downward menu must never be pushed back over its own anchor. Its measured
    // height is constrained separately after the provider reports available space.
    if (expandDownwards) y.coerceAtLeast(safeTop)
    else y.coerceIn(safeTop, (safeBottom - height).coerceAtLeast(safeTop)))
}

/** A downward-only menu scrolls in the space below its anchor instead of flipping above it. */
internal fun collectionPopupMaxHeight(windowHeight: Int, topInset: Int, bottomInset: Int, margin: Int,
  anchorBottom: Int? = null): Int {
  val safeTop = topInset + margin
  val safeBottom = (windowHeight - bottomInset - margin).coerceAtLeast(safeTop)
  return (safeBottom - (anchorBottom?.plus(margin)?.coerceAtLeast(safeTop) ?: safeTop)).coerceAtLeast(1)
}
