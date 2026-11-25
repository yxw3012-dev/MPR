/* SPDX-License-Identifier: AGPL-3.0-or-later */
package app.infinity.mpvz.ui.library

import org.junit.Assert.*
import org.junit.Test

class CollectionSortingTest {
  private fun media(id: String, date: Long, size: Long, name: String = id, kind: String = "image") = LibraryFile(id, name, kind = kind, timestamp = date, sizeBytes = size)
  @Test fun onlyThreeApprovedChoicesExistForEachGroup() {
    assertEquals(listOf("updated", "name", "count"), collectionSortOptions("album", "folders").map { it.key })
    assertEquals(listOf("date", "name", "size"), collectionSortOptions("album", "files").map { it.key })
    assertEquals(listOf("read", "progress", "name"), collectionSortOptions("book", "recent").map { it.key })
    assertEquals(listOf("added", "name", "author"), collectionSortOptions("book", "files").map { it.key })
  }
  @Test fun mixedVideoAndPhotoUseOneDateAndSizeRule() {
    val files = listOf(media("v:1", 200, 30, kind = "video"), media("i:1", 300, 10), media("i:2", 100, 20))
    assertEquals(listOf("i:1", "v:1", "i:2"), sortCollectionFiles(files, CollectionSort("date")).map { it.id })
    assertEquals(listOf("i:2", "v:1", "i:1"), sortCollectionFiles(files, CollectionSort("date", false)).map { it.id })
    assertEquals(listOf("v:1", "i:2", "i:1"), sortCollectionFiles(files, CollectionSort("size")).map { it.id })
  }
  @Test fun categoryUpdateIsLatestActualMemberDateAndEmptyHasNoInventedDate() {
    val folders = listOf(LibraryFolder("empty", "Empty"), LibraryFolder("older", "Older"), LibraryFolder("newer", "Newer"))
    val contents = mapOf("older" to listOf(media("a", 10, 2), media("b", 20, 3)), "newer" to listOf(media("c", 30, 4)))
    assertEquals(listOf("newer", "older", "empty"), sortCollectionFolders(folders, contents, CollectionSort("updated")).map { it.id })
    assertEquals(listOf("older", "newer", "empty"), sortCollectionFolders(folders, contents, CollectionSort("updated", false)).map { it.id })
    assertEquals(listOf("older", "newer", "empty"), sortCollectionFolders(folders, contents, CollectionSort("count")).map { it.id })
  }
  @Test fun shelfAddedDateAndRecentReadingDateNeverShareAField() {
    val a = LibraryFile("a", "A", addedAt = 100, readAt = 900, progress = .2f, author = "Beta")
    val b = LibraryFile("b", "B", addedAt = 200, readAt = 500, progress = .8f, author = "Alpha")
    assertEquals(listOf("b", "a"), sortCollectionFiles(listOf(a,b), CollectionSort("added")).map { it.id })
    assertEquals(listOf("a", "b"), sortCollectionFiles(listOf(a,b), CollectionSort("read")).map { it.id })
    assertEquals(listOf("b", "a"), sortCollectionFiles(listOf(a,b), CollectionSort("progress")).map { it.id })
    assertEquals(listOf("b", "a"), sortCollectionFiles(listOf(a,b), CollectionSort("author", false)).map { it.id })
  }
  @Test fun equalSortValuesHaveStableIdentityOrderAcrossInputRefresh() {
    val a = media("a", 100, 1, "Same"); val b = media("b", 100, 1, "Same")
    for (descending in listOf(true,false)) {
      val sort = CollectionSort("date", descending)
      assertEquals(listOf("a","b"), sortCollectionFiles(listOf(b,a), sort).map { it.id })
      assertEquals(sortCollectionFiles(listOf(a,b), sort), sortCollectionFiles(listOf(b,a), sort))
    }
  }
  @Test fun unknownAuthorsAndDatesStayAtEndInBothDirections() {
    val unknown = LibraryFile("unknown", "Unknown")
    val known = LibraryFile("known", "Known", author = "Real Author", timestamp = 123)
    for (direction in listOf(true,false)) for (basis in listOf("author","date"))
      assertEquals(listOf("known","unknown"), sortCollectionFiles(listOf(unknown,known), CollectionSort(basis,direction)).map { it.id })
  }
  @Test fun sortingOnlyChangesOrderAndDoesNotChangeOperationIdentity() {
    val a = media("v:7", 100, 20).copy(sourceModule = "video", sourceId = "7", folder = "v:9")
    val b = media("i:7", 200, 10).copy(sourceModule = "image", sourceId = "7", folder = "i:9")
    val result = sortCollectionFiles(listOf(a,b), CollectionSort("date"))
    assertSame(b, result[0]); assertSame(a, result[1]); assertEquals("7", a.sourceId); assertEquals("v:9", a.folder)
  }
  @Test fun popupFlipsAboveAndClearsBottomNavigation() {
    val p = collectionPopupPoint(300, 500, 348, 548, 120, 168, 400, 700, 24, 100, 8, false)
    assertEquals(228, p.x); assertEquals(332, p.y); assertTrue(p.y + 168 <= 592)
  }
  @Test fun popupHandlesBothScreenEdgesRtlAndShortWindows() {
    for (rtl in listOf(true,false)) for (height in listOf(320,700)) {
      val p = collectionPopupPoint(0, 40, 48, 88, 140, 140, 320, height, 24, 88, 8, rtl)
      assertTrue(p.x >= 8); assertTrue(p.x + 140 <= 312)
      assertTrue(p.y >= 32); assertTrue(p.y + 140 <= height - 96)
    }
  }
  @Test fun shelfMenuStaysBelowEvenWhenThereIsMoreRoomAbove() {
    val height = collectionPopupMaxHeight(700, 24, 100, 8, 548).coerceAtMost(172)
    val p = collectionPopupPoint(300, 500, 348, 548, 120, height, 400, 700, 24, 100, 8, false, true)
    assertEquals(556, p.y)
    assertEquals(36, height)
    assertTrue(p.y + height <= 592)
  }
  @Test fun shelfMenuUsesAllAvailableSpaceBelowAndClearsMiniPlayer() {
    for (bottomInset in listOf(88, 184)) for (rtl in listOf(true, false)) {
      val height = collectionPopupMaxHeight(800, 24, bottomInset, 8, 420).coerceAtMost(172)
      val p = collectionPopupPoint(300, 372, 348, 420, 120, height, 400, 800, 24, bottomInset, 8, rtl, true)
      assertEquals(428, p.y)
      assertTrue(p.x >= 8 && p.x + 120 <= 392)
      assertTrue(p.y + height <= 800 - bottomInset - 8)
    }
  }
  @Test fun popupHeightIsBoundedInLandscapeAndWithLargeText() {
    assertEquals(200, collectionPopupMaxHeight(320, 24, 80, 8))
    assertEquals(104, collectionPopupMaxHeight(320, 24, 80, 8, 120))
    assertEquals(1, collectionPopupMaxHeight(160, 24, 88, 8, 120))
  }
}
