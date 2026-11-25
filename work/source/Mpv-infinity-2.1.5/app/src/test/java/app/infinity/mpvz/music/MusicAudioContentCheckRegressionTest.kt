/* SPDX-License-Identifier: AGPL-3.0-or-later */
package app.infinity.mpvz.music
import org.junit.Assert.*
import org.junit.Test

class MusicAudioContentCheckRegressionTest {
  private fun header(second:Int,channel:Int,marker:Int,frames:Int)=ByteArray(4096).also {
    it[0]=255.toByte();it[1]=second.toByte();it[2]=0x90.toByte();it[3]=channel.toByte()
    "Xing".toByteArray().copyInto(it,marker);it[marker+7]=1
    for(i in 0..3)it[marker+8+i]=(frames ushr (24-8*i)).toByte()
  }
  @Test fun mpeg2MonoWithCrcUsesDeclaredFrameCount() {
    val bytes=header(0xf2,0xc0,15,442)
    assertEquals(442*576.0/22050,MusicAudioContentCheck.mp3Duration(bytes)!!,0.001)
    assertTrue(MusicAudioContentCheck.reject(bytes,210))
    assertFalse(MusicAudioContentCheck.reject(bytes,12))
  }
  @Test fun id3FooterIsSkippedBeforeReadingAudioHeader() {
    val audio=header(0xfb,0x64,36,8000)
    val bytes=ByteArray(20)+audio
    "ID3".toByteArray().copyInto(bytes);bytes[5]=16
    assertEquals(8000*1152.0/44100,MusicAudioContentCheck.mp3Duration(bytes)!!,0.001)
    assertFalse(MusicAudioContentCheck.reject(bytes,210))
  }
  @Test fun absentFrameCountAndOtherLayersHaveNoGuessedDuration() {
    val bytes=header(0xfb,0x64,36,442);bytes[43]=0
    assertNull(MusicAudioContentCheck.mp3Duration(bytes))
    bytes[43]=1;bytes[1]=0xfd.toByte()
    assertNull(MusicAudioContentCheck.mp3Duration(bytes))
  }
}
