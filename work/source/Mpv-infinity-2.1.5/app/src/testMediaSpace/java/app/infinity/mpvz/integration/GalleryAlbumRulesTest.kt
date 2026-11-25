package app.infinity.mpvz.integration
import com.mediaspace.prototype.GalleryAlbumRules as Rules
import org.junit.Test
import org.junit.Assert.*
class GalleryAlbumRulesTest{
  private val parents=mapOf(1 to null,2 to 1,3 to 2,4 to null,5 to 4)
  @Test fun parentCoverUsesTheOriginalDescendantPhoto(){assertEquals(22,Rules.coverMember(1,mapOf(1 to emptyList(),2 to listOf(11),3 to listOf(22)),parents,setOf(22)));assertEquals(22,Rules.coverMember(1,mapOf(3 to listOf(22)),parents,setOf(22)))}
  @Test fun coverLookupHandlesEmptyAlbumsAndCycles(){assertNull(Rules.coverMember(1,emptyMap(),mapOf(1 to 2,2 to 1),emptySet()));assertNull(Rules.coverMember(4,mapOf(4 to listOf(99)),parents,setOf(22)))}
  @Test fun moveRejectsSelfAndDescendants(){assertFalse(Rules.canMove(setOf(1),1,parents));assertFalse(Rules.canMove(setOf(1),3,parents));assertTrue(Rules.canMove(setOf(2),4,parents))}
  @Test fun batchMoveKeepsSelectedSubtreeTogether(){assertEquals(setOf(1),Rules.roots(setOf(1,2,3),parents));assertEquals(setOf(1,4),Rules.roots(setOf(1,3,4,5),parents))}
  @Test fun privateAndRecentCannotBeManaged(){assertFalse(Rules.selectable(Rules.PRIVATE));assertFalse(Rules.selectable(Rules.RECENT));assertFalse(Rules.canMove(setOf(Rules.PRIVATE),4,parents));assertFalse(Rules.canMove(setOf(1),Rules.PRIVATE,parents))}
  @Test fun nestedAlbumCanReturnToRoot(){assertTrue(Rules.canMove(setOf(2),null,parents))}
  @Test fun rejectsStaleSourceAndDestination(){assertFalse(Rules.canMove(setOf(99),4,parents));assertFalse(Rules.canMove(setOf(1),99,parents));assertFalse(Rules.canMove(emptySet(),4,parents))}
  @Test fun deleteReparentsSurvivingChildren(){assertEquals(1,Rules.survivingParent(2,setOf(2),parents));assertNull(Rules.survivingParent(2,setOf(1,2),parents));assertEquals(4,Rules.survivingParent(4,setOf(1,2),parents))}
  @Test fun descendantsIncludeEveryBranchAndTerminateOnCycle(){assertEquals(setOf(1,2,3),Rules.descendants(setOf(1),parents));assertEquals(setOf(1,2),Rules.descendants(setOf(1),mapOf(1 to 2,2 to 1)))}
}
