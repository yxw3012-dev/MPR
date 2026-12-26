package app.infinity.mpvz.integration
import org.junit.Test
import org.junit.Assert.*
import java.io.*
import java.nio.file.Files
import kotlinx.coroutines.runBlocking
class GalleryFileOperationsTest{
  private fun fixture(block:(File)->Unit){val root=Files.createTempDirectory("gallery-fixture").toFile();try{block(root)}finally{root.deleteRecursively()}}
  @Test fun verifiedImportKeepsSource(){fixture{root->val source=File(root,"source.jpg").apply{writeBytes(ByteArray(200000){(it%251).toByte()})};val target=File(root,"copy.jpg");val hash=source.inputStream().use{GalleryFileOperations.copyVerified(it,target)};assertEquals(64,hash.length);assertArrayEquals(source.readBytes(),target.readBytes());assertTrue(source.exists())}}
  @Test fun failedReadKeepsSourceAndRemovesPartial(){fixture{root->val source=File(root,"source").apply{writeText("unchanged")};val target=File(root,"partial");try{GalleryFileOperations.copyVerified(object:InputStream(){override fun read():Int=throw IOException("fixture")},target);fail()}catch(_:IOException){};assertEquals("unchanged",source.readText());assertFalse(target.exists())}}
  @Test fun cancellationRemovesPartial(){fixture{root->val target=File(root,"partial");var count=0;try{GalleryFileOperations.copyVerified(ByteArray(150000).inputStream(),target){if(++count>1)throw java.util.concurrent.CancellationException()};fail()}catch(_:java.util.concurrent.CancellationException){};assertFalse(target.exists())}}
  @Test fun copyRefusesOverwrite(){fixture{root->val target=File(root,"existing").apply{writeText("keep")};try{GalleryFileOperations.copyVerified("new".byteInputStream(),target);fail()}catch(_:IllegalArgumentException){};assertEquals("keep",target.readText())}}
  @Test fun moveIsExclusiveAndPreservesBytes(){fixture{root->val source=File(root,"old").apply{writeText("image bytes")};val target=File(root,"new");GalleryFileOperations.move(source,target,listOf(root));assertFalse(source.exists());assertEquals("image bytes",target.readText())}}
  @Test fun moveRefusesCollision(){fixture{root->val source=File(root,"old").apply{writeText("source")};val target=File(root,"new").apply{writeText("destination")};try{GalleryFileOperations.move(source,target,listOf(root));fail()}catch(_:IllegalArgumentException){};assertEquals("source",source.readText());assertEquals("destination",target.readText())}}
  @Test fun changedUriRequiresNewVerifiedManagedCopy(){fixture{root->
    val source=File(root,"source").apply{writeText("version A")}
    val oldCopy=File(root,"old")
    val oldDigest=source.inputStream().use{GalleryFileOperations.copyVerified(it,oldCopy)}
    source.writeText("version B")
    val newCopy=File(root,"new")
    val newDigest=source.inputStream().use{GalleryFileOperations.copyVerified(it,newCopy)}
    assertFalse(GalleryImportPolicy.hasVerifiedCopy(oldDigest,oldDigest,newDigest))
    assertTrue(GalleryImportPolicy.hasVerifiedCopy(newDigest,newDigest,newDigest))
    assertEquals("version A",oldCopy.readText());assertEquals("version B",newCopy.readText());assertTrue(source.exists())
    source.writeText("version C")
    val latestCopy=File(root,"latest")
    val latestDigest=source.inputStream().use{GalleryFileOperations.copyVerified(it,latestCopy)}
    assertFalse(GalleryImportPolicy.hasVerifiedCopy(newDigest,newDigest,latestDigest))
  }}
  @Test fun sourceChangedDuringPermissionDialogCannotBeDeleted(){fixture{root->
    val source=File(root,"source").apply{writeText("before permission")}
    val managed=File(root,"managed")
    val expected=source.inputStream().use{GalleryFileOperations.copyVerified(it,managed)}
    source.writeText("changed during permission")
    var deleted=false
    val result=runBlocking{GalleryFileOperations.deleteVerifiedAfterPermission(
      granted=true,
      verify={val readback=File(root,"readback");val current=source.inputStream().use{GalleryFileOperations.copyVerified(it,readback)};GalleryImportPolicy.hasVerifiedCopy(expected,expected,current)},
      delete={deleted=true;source.delete()}
    )}
    assertFalse(result);assertFalse(deleted);assertEquals("changed during permission",source.readText())
    assertEquals("before permission",managed.readText())
  }}
  @Test fun deniedPermissionDoesNotVerifyOrDelete(){
    val result=runBlocking{GalleryFileOperations.deleteVerifiedAfterPermission(
      granted=false,verify={error("must not verify after denial")},delete={error("must never delete after denial")}
    )}
    assertFalse(result)
  }
  @Test fun publishOneRowButPendingStillTrueDoesNotCompleteRestore(){fixture{root->
    val managed=File(root,"managed").apply{writeText("verified source")}
    val pending=File(root,"pending")
    var verified=false
    try{runBlocking{GalleryFileOperations.publishRestoredCopy(
      copy={pending.writeText(managed.readText())},publish={1},pending={true},
      verifyPublished={verified=true;true},cleanupPending={pending.delete()}
    )};fail("pending row is not a published restore")}catch(_:IllegalArgumentException){}
    assertEquals("verified source",managed.readText());assertFalse(pending.exists());assertFalse(verified)
  }}
  @Test fun publishZeroRowsRetainsManagedSourceAndCleansPendingCopy(){fixture{root->
    val managed=File(root,"managed").apply{writeText("verified source")}
    val pending=File(root,"pending")
    var verified=false
    try{runBlocking{GalleryFileOperations.publishRestoredCopy(
      copy={pending.writeText(managed.readText())},publish={0},pending={true},
      verifyPublished={verified=true;true},cleanupPending={pending.delete()}
    )};fail("zero row publish must fail")}catch(_:IllegalArgumentException){}
    assertEquals("verified source",managed.readText());assertFalse(pending.exists());assertFalse(verified)
  }}
  @Test fun publishFailureAndCleanupFailureRetainManagedSource(){fixture{root->
    val managed=File(root,"managed").apply{writeText("verified source")}
    val pending=File(root,"pending")
    try{runBlocking{GalleryFileOperations.publishRestoredCopy(
      copy={pending.writeText(managed.readText())},publish={throw IOException("publish failed")},pending={true},
      verifyPublished={true},cleanupPending={throw IOException("cleanup failed")}
    )};fail("publish failure must propagate")}catch(e:IOException){assertEquals("publish failed",e.message)}
    assertEquals("verified source",managed.readText());assertEquals("verified source",pending.readText())
  }}
  @Test fun unconfirmedOrPublishedDestinationIsNeverCleanedUp(){fixture{root->
    for(state in listOf(false,null)){
      val managed=File(root,"managed").apply{writeText("verified source")}
      val destination=File(root,"destination")
      var cleaned=false
      try{runBlocking{GalleryFileOperations.publishRestoredCopy(
        copy={destination.writeText(managed.readText())},publish={1},pending={state},
        verifyPublished={false},cleanupPending={cleaned=true;destination.delete()}
      )};fail("restore verification must fail")}catch(_:IllegalArgumentException){}
      assertFalse(cleaned);assertTrue(managed.exists());assertTrue(destination.exists())
    }
  }}
  @Test fun successfulPublishRequiresReadbackBeforeReturning(){fixture{root->
    val managed=File(root,"managed").apply{writeText("verified source")}
    val destination=File(root,"destination")
    var stillPending=true
    val events=mutableListOf<String>()
    runBlocking{GalleryFileOperations.publishRestoredCopy(
      copy={events+="copy";destination.writeText(managed.readText())},
      publish={events+="publish";stillPending=false;1},pending={stillPending},
      verifyPublished={events+="verify";managed.readBytes().contentEquals(destination.readBytes())},
      cleanupPending={fail("successful publish must not be cleaned")}
    )}
    assertEquals(listOf("copy","publish","verify"),events);assertTrue(managed.exists())
  }}
  @Test fun moveRefusesOutsideRoot(){fixture{root->val source=File(root,"source").apply{writeText("keep")};val allowed=File(root,"inside").apply{mkdir()};try{GalleryFileOperations.move(source,File(allowed,"dest"),listOf(allowed));fail()}catch(_:IllegalArgumentException){};assertTrue(source.exists());assertFalse(File(allowed,"dest").exists())}}
}
