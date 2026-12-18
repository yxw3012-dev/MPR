/* SPDX-License-Identifier: AGPL-3.0-or-later */
package app.infinity.mpvz.music

import java.security.MessageDigest

/** Check only format-declared duration; never guess from compressed file size or bitrate. */
internal object MusicAudioContentCheck {
  const val PREFIX_BYTES=4096
  private const val AD_PREFIX="aae960eff1815529c8ef91f66e39de38716d6713fe626ce5c5ce9bde46c99f96"
  fun readPrefix(input:java.io.InputStream):ByteArray {
    val bytes=ByteArray(PREFIX_BYTES);var count=0
    while(count<bytes.size){val n=input.read(bytes,count,bytes.size-count);if(n<0)break;if(n==0)break;count+=n}
    return bytes.copyOf(count)
  }
  fun reject(prefix:ByteArray,expectedSeconds:Int=0):Boolean {
    if (prefix.isEmpty() || prefix.all { it == 0.toByte() }) return true
    val start = prefix.copyOf(minOf(128, prefix.size)).toString(Charsets.UTF_8)
      .trimStart { it.isWhitespace() || it == '\uFEFF' }.lowercase(java.util.Locale.ROOT)
    if (start.startsWith("{") || start.startsWith("[") || start.startsWith("<") ||
      start.startsWith("#extm3u") || start.startsWith("# mpv edl") || start.startsWith("http")) return true
    // Some CDNs label short, plain-text gateway errors as audio/mpeg or octet-stream.
    if (prefix.size >= 12 && prefix.take(128).all { it.toInt() in 32..126 || it.toInt() in setOf(9, 10, 13) } &&
      !start.startsWith("id3") && !start.startsWith("flac")) return true
    if(prefix.size>=PREFIX_BYTES && MessageDigest.getInstance("SHA-256").digest(prefix.copyOf(PREFIX_BYTES)).joinToString(""){"%02x".format(it)}==AD_PREFIX)return true
    val duration=mp3Duration(prefix) ?: return false
    return expectedSeconds>=60 && duration in 0.1..20.0 && expectedSeconds-duration>=45
  }
  internal fun mp3Duration(bytes:ByteArray):Double? {
    fun u(i:Int)=bytes[i].toInt() and 255
    var offset=0
    if(bytes.size>=10 && String(bytes,0,3,Charsets.US_ASCII)=="ID3") {
      if((6..9).any{u(it)>=128})return null
      offset=10+(u(6) shl 21)+(u(7) shl 14)+(u(8) shl 7)+u(9)
      if(u(5) and 0x10 != 0)offset+=10
    }
    if(offset<0||offset+4>bytes.size || u(offset)!=255 || u(offset+1) and 224!=224)return null
    val version=(u(offset+1) shr 3) and 3
    if(version==1 || ((u(offset+1) shr 1) and 3)!=1)return null // MPEG Layer III only.
    val sampleIndex=(u(offset+2) shr 2) and 3
    if(sampleIndex==3)return null
    val sampleRate=intArrayOf(44100,48000,32000)[sampleIndex]/when(version){3->1;2->2;else->4}
    val mono=(u(offset+3) shr 6)==3
    val sideInfo=if(version==3){if(mono)17 else 32}else{if(mono)9 else 17}
    val crc=if(u(offset+1) and 1==0)2 else 0
    val xing=offset+4+crc+sideInfo
    if(xing+12>bytes.size)return null
    val marker=String(bytes,xing,4,Charsets.US_ASCII)
    if(marker!="Xing"&&marker!="Info")return null
    fun uint(i:Int)=(u(i).toLong() shl 24) or (u(i+1).toLong() shl 16) or (u(i+2).toLong() shl 8) or u(i+3).toLong()
    if(uint(xing+4) and 1L==0L)return null
    val frames=uint(xing+8)
    if(frames !in 1..10_000_000L)return null
    return frames*(if(version==3)1152.0 else 576.0)/sampleRate
  }
}
