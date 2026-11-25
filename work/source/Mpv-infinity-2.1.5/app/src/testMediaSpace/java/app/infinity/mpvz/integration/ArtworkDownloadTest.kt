package app.infinity.mpvz.integration

import app.infinity.mpvz.music.MusicArtworkDownloadPolicy
import org.junit.Assert.*
import org.junit.Test
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.InputStream
import java.io.OutputStream

class ArtworkDownloadTest {
  private class SizedInput(var remaining:Long):InputStream(){
    override fun read():Int=if(remaining-- > 0) 7 else -1
    override fun read(b:ByteArray,off:Int,len:Int):Int {
      if(remaining<=0)return -1
      val count=minOf(remaining,len.toLong()).toInt()
      b.fill(7,off,off+count);remaining-=count;return count
    }
  }
  private class Counter:OutputStream(){
    var size=0L
    override fun write(b:Int){size++}
    override fun write(b:ByteArray,off:Int,len:Int){size+=len}
  }
  @Test fun actualZijingCoverSizePassesTheOldFiveMiBLimit(){
    val output=Counter()
    assertEquals(5_637_565L,MusicArtworkDownloadPolicy.copy(SizedInput(5_637_565),output,5_637_565))
    assertEquals(5_637_565L,output.size)
  }
  @Test fun twentyMiBBoundaryIsAcceptedEvenWithoutContentLength(){
    val output=Counter();val limit=MusicArtworkDownloadPolicy.MAX_IMAGE_BYTES
    assertEquals(limit,MusicArtworkDownloadPolicy.copy(SizedInput(limit),output,-1))
    assertEquals(limit,output.size)
  }
  @Test fun unknownOrLyingLengthCannotWriteBeyondTheLimit(){
    for(length in listOf(-1L,1L)){
      val output=Counter()
      assertThrows(IllegalArgumentException::class.java){MusicArtworkDownloadPolicy.copy(SizedInput(MusicArtworkDownloadPolicy.MAX_IMAGE_BYTES+1),output,length)}
      assertTrue(output.size<=MusicArtworkDownloadPolicy.MAX_IMAGE_BYTES)
    }
  }
  @Test fun declaredOversizeIsRejectedBeforeReading(){
    val input=SizedInput(1);val output=Counter()
    assertThrows(IllegalArgumentException::class.java){MusicArtworkDownloadPolicy.copy(input,output,MusicArtworkDownloadPolicy.MAX_IMAGE_BYTES+1)}
    assertEquals(1L,input.remaining);assertEquals(0L,output.size)
  }
  @Test fun bytesArePreservedAndEmptyResponseIsRejected(){
    val bytes=ByteArray(31_337){(it%251).toByte()};val output=ByteArrayOutputStream()
    MusicArtworkDownloadPolicy.copy(ByteArrayInputStream(bytes),output,-1)
    assertArrayEquals(bytes,output.toByteArray())
    assertThrows(IllegalArgumentException::class.java){MusicArtworkDownloadPolicy.copy(ByteArrayInputStream(byteArrayOf()),Counter(),-1)}
  }
}
