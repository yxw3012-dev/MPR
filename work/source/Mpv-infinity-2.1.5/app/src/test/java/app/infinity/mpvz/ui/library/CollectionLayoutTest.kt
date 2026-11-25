/* SPDX-License-Identifier: AGPL-3.0-or-later */
package app.infinity.mpvz.ui.library

import app.infinity.mpvz.database.entities.ImageFolderEntity
import app.infinity.mpvz.database.entities.PrivateFolderEntity
import org.junit.Assert.*
import org.junit.Test

class CollectionLayoutTest {
  @Test fun existingSameNamedFoldersAndIdsStaySeparate() {
    val categories = albumCategories(listOf(PrivateFolderEntity(id = 7, name = "旅行")), listOf(ImageFolderEntity(id = 7, name = "旅行"))) { null }
    assertEquals(listOf("v:7", "i:7"), categories.map { it.key })
    assertEquals(listOf("旅行", "旅行"), categories.map { it.name })
    assertEquals(7L, categories[0].videoId); assertNull(categories[0].imageId)
    assertNull(categories[1].videoId); assertEquals(7L, categories[1].imageId)
  }
  @Test fun explicitCompanionCombinesTypesWithoutReplacingOriginalIds() {
    val categories = albumCategories(listOf(PrivateFolderEntity(id = 9, name = "生活")), listOf(ImageFolderEntity(id = 3, name = "生活"))) { if (it == "v:9") 3 else null }
    assertEquals(1, categories.size); assertEquals("v:9", categories.single().key)
    assertEquals(9L, categories.single().videoId); assertEquals(3L, categories.single().imageId)
  }
  @Test fun imageOriginCompanionKeepsItsStableCategoryKey() {
    val categories = albumCategories(listOf(PrivateFolderEntity(id = 11, name = "收藏")), listOf(ImageFolderEntity(id = 2, name = "收藏"))) { if (it == "i:2") 11 else null }
    assertEquals(1, categories.size); assertEquals("i:2", categories.single().key)
    assertEquals(11L, categories.single().videoId)
  }
  @Test fun missingCompanionNeverHidesExistingFolder() {
    val categories = albumCategories(listOf(PrivateFolderEntity(id = 4, name = "原名")), listOf(ImageFolderEntity(id = 5, name = "照片"))) { 999 }
    assertEquals(2, categories.size); assertEquals("原名", categories[0].name)
  }
  @Test fun phoneAndTabletGridsKeepValidSpans() {
    assertEquals(4, collectionGridSpan("video", false, 393))
    assertEquals(4, collectionGridSpan("image", false, 393))
    assertEquals(3, collectionGridSpan("book", true, 393))
    assertEquals(4, collectionGridSpan("book", true, 320))
    assertEquals(4, collectionGridSpan("image", false, 720))
    assertEquals(3, categoryGridColumns(320)); assertEquals(3, categoryGridColumns(393)); assertEquals(3, categoryGridColumns(720))
    assertEquals(2, categoryGridColumns(240))
    for (width in listOf(280,320,360,393,600,840)) for (kind in listOf("video","image","book")) {
      val span = collectionGridSpan(kind, kind == "book", width)
      assertTrue(span in 1..12); assertEquals(0, 12 % span)
    }
  }
}
