package app.infinity.mpvz.integration

import app.infinity.mpvz.music.MusicArtworkCachePolicy
import org.junit.Assert.*
import org.junit.Test
import java.nio.file.Files

class ArtworkCacheEvictionTest {
  @Test fun fiveHundredMiBIsRetainedAndOnlyOldestImageIsEvictedAboveIt(){
    val directory=Files.createTempDirectory("artwork-budget-")
    val old=directory.resolve("old.image").toFile();val recent=directory.resolve("recent.image").toFile()
    val extra=directory.resolve("extra.image").toFile();val pending=directory.resolve("active.download").toFile()
    try{
      java.io.RandomAccessFile(old,"rw").use{it.setLength(100L*1024*1024)}
      java.io.RandomAccessFile(recent,"rw").use{it.setLength(400L*1024*1024)}
      old.setLastModified(1000);recent.setLastModified(2000);pending.writeBytes(byteArrayOf(1))
      MusicArtworkCachePolicy.trim(directory.toFile())
      assertTrue(old.isFile);assertTrue(recent.isFile)
      extra.writeBytes(byteArrayOf(1));extra.setLastModified(3000)
      MusicArtworkCachePolicy.trim(directory.toFile())
      assertFalse(old.exists());assertTrue(recent.isFile);assertTrue(extra.isFile);assertTrue(pending.isFile)
    }finally{listOf(old,recent,extra,pending).forEach{it.delete()};Files.deleteIfExists(directory)}
  }
  @Test fun persistedPathBecomesAMissAfterEvictionAndValidAgainAfterRefetch(){
    val directory=Files.createTempDirectory("artwork-eviction-");val image=directory.resolve("cover.image")
    try{
      val reference=image.toString();Files.write(image,byteArrayOf(1,2,3))
      assertEquals(reference,MusicArtworkCachePolicy.existing(reference))
      Files.delete(image);assertNull(MusicArtworkCachePolicy.existing(reference))
      Files.write(image,byteArrayOf(4,5));assertEquals(reference,MusicArtworkCachePolicy.existing(reference))
    }finally{Files.deleteIfExists(image);Files.deleteIfExists(directory)}
  }
  @Test fun emptyFileDirectoryAndMissingReferenceAreNotUsableImages(){
    val directory=Files.createTempDirectory("artwork-invalid-");val empty=Files.createFile(directory.resolve("empty.image"))
    try{assertNull(MusicArtworkCachePolicy.existing(null));assertNull(MusicArtworkCachePolicy.existing(directory.toString()));assertNull(MusicArtworkCachePolicy.existing(empty.toString()))}
    finally{Files.deleteIfExists(empty);Files.deleteIfExists(directory)}
  }
}
