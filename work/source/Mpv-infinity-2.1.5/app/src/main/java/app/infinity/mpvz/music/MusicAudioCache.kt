/* SPDX-License-Identifier: AGPL-3.0-or-later */
package app.infinity.mpvz.music

import java.io.File
import java.io.InputStream
import java.io.FilterInputStream
import java.io.FileOutputStream
import java.util.UUID

/** Only a complete response is committed. User downloads live outside this disposable directory. */
class MusicAudioCache(private val directory:File,private val capacity:()->Long){
  private var generation=0L
  @Synchronized internal fun find(scope:MusicAudioCacheScope,identity:String,expectedSeconds:Int=0):File? {
    val key=scope.fileKey(identity) ?: return null
    if(capacity()<=0)return null
    val file=File(directory,key+".audio").takeIf{it.isFile&&it.length()>0} ?: return null
    val rejected=runCatching{file.inputStream().use{MusicAudioContentCheck.reject(MusicAudioContentCheck.readPrefix(it),expectedSeconds)}}.getOrNull() ?: return null
    if(rejected) {
      file.delete();return null // Disposable cache only; user downloads are outside this directory.
    }
    return file.also{it.setLastModified(System.currentTimeMillis())}
  }
  @Synchronized fun clear(){generation++;directory.listFiles().orEmpty().filter{it.extension=="audio"||it.extension=="part"}.forEach{it.delete()}}
  @Synchronized fun trim(){
    val maximum=capacity().coerceAtLeast(0)
    var total=directory.listFiles().orEmpty().filter{it.extension=="audio"}.sumOf{it.length()}
    for(file in directory.listFiles().orEmpty().filter{it.extension=="audio"}.sortedBy{it.lastModified()}){
      if(total<=maximum)break;val size=file.length();if(file.delete())total-=size
    }
    directory.listFiles().orEmpty().filter{it.extension=="part"&&System.currentTimeMillis()-it.lastModified()>10*60_000}.forEach{it.delete()}
  }
  @Synchronized internal fun capture(scope:MusicAudioCacheScope,identity:String,input:InputStream,expectedLength:Long,
    publishIfCurrent: (()->Unit)->Unit = {it()}):InputStream{
    val key=scope.fileKey(identity) ?: return input
    val max=capacity();if(max<=0||expectedLength>max)return input
    if(!directory.isDirectory&&!directory.mkdirs())return input
    val openedGeneration=generation
    val stage=File(directory,"${UUID.randomUUID()}.part")
    val output=runCatching{FileOutputStream(stage)}.getOrNull() ?: return input
    return object:FilterInputStream(input){
      private var count=0L;private var complete=false;private var caching=true;private var closed=false
      private fun record(data:ByteArray,offset:Int,size:Int){
        if(size<0){complete=true;return};if(!caching)return
        count+=size
        try{if(count>max||count>capacity())throw java.io.IOException();output.write(data,offset,size)}catch(_:Exception){caching=false;runCatching{output.close()};stage.delete()}
      }
      override fun read():Int{val b=`in`.read();if(b<0)complete=true else record(byteArrayOf(b.toByte()),0,1);return b}
      override fun read(b:ByteArray,off:Int,len:Int):Int{val n=`in`.read(b,off,len);record(b,off,n);return n}
      override fun close(){
        if(closed)return;closed=true
        try{super.close()}finally{
          runCatching{output.close()}
          try {
            if(caching&&(complete||(expectedLength>0&&count==expectedLength))&&count>0&&(expectedLength<0||count==expectedLength)){
              // Gate before taking the cache lock: callers hold the configuration/ticket locks
              // during publication, so a superseded stream cannot publish into a current scope.
              publishIfCurrent {
                synchronized(this@MusicAudioCache){
                  if(generation==openedGeneration&&capacity()>0&&stage.isFile&&stage.length()==count){
                    val target=File(directory,key+".audio")
                    if(!target.exists())stage.renameTo(target)
                    trim()
                  }
                }
              }
            }
          } finally { stage.delete() }
        }
      }
    }
  }
}
