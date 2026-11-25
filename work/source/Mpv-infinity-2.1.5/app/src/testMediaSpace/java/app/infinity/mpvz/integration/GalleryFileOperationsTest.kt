package app.infinity.mpvz.integration
import org.junit.Test
import org.junit.Assert.*
import java.io.*
import java.nio.file.Files
class GalleryFileOperationsTest{
  private fun fixture(block:(File)->Unit){val root=Files.createTempDirectory("gallery-fixture").toFile();try{block(root)}finally{root.deleteRecursively()}}
  @Test fun verifiedImportKeepsSource(){fixture{root->val source=File(root,"source.jpg").apply{writeBytes(ByteArray(200000){(it%251).toByte()})};val target=File(root,"copy.jpg");val hash=source.inputStream().use{GalleryFileOperations.copyVerified(it,target)};assertEquals(64,hash.length);assertArrayEquals(source.readBytes(),target.readBytes());assertTrue(source.exists())}}
  @Test fun failedReadKeepsSourceAndRemovesPartial(){fixture{root->val source=File(root,"source").apply{writeText("unchanged")};val target=File(root,"partial");try{GalleryFileOperations.copyVerified(object:InputStream(){override fun read():Int=throw IOException("fixture")},target);fail()}catch(_:IOException){};assertEquals("unchanged",source.readText());assertFalse(target.exists())}}
  @Test fun cancellationRemovesPartial(){fixture{root->val target=File(root,"partial");var count=0;try{GalleryFileOperations.copyVerified(ByteArray(150000).inputStream(),target){if(++count>1)throw java.util.concurrent.CancellationException()};fail()}catch(_:java.util.concurrent.CancellationException){};assertFalse(target.exists())}}
  @Test fun copyRefusesOverwrite(){fixture{root->val target=File(root,"existing").apply{writeText("keep")};try{GalleryFileOperations.copyVerified("new".byteInputStream(),target);fail()}catch(_:IllegalArgumentException){};assertEquals("keep",target.readText())}}
  @Test fun moveIsExclusiveAndPreservesBytes(){fixture{root->val source=File(root,"old").apply{writeText("image bytes")};val target=File(root,"new");GalleryFileOperations.move(source,target,listOf(root));assertFalse(source.exists());assertEquals("image bytes",target.readText())}}
  @Test fun moveRefusesCollision(){fixture{root->val source=File(root,"old").apply{writeText("source")};val target=File(root,"new").apply{writeText("destination")};try{GalleryFileOperations.move(source,target,listOf(root));fail()}catch(_:IllegalArgumentException){};assertEquals("source",source.readText());assertEquals("destination",target.readText())}}
  @Test fun moveRefusesOutsideRoot(){fixture{root->val source=File(root,"source").apply{writeText("keep")};val allowed=File(root,"inside").apply{mkdir()};try{GalleryFileOperations.move(source,File(allowed,"dest"),listOf(allowed));fail()}catch(_:IllegalArgumentException){};assertTrue(source.exists());assertFalse(File(allowed,"dest").exists())}}
}
