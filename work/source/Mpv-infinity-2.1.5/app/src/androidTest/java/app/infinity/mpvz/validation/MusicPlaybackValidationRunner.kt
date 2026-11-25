/* SPDX-License-Identifier: AGPL-3.0-or-later */
package app.infinity.mpvz.validation

import android.app.Activity
import android.app.Instrumentation
import android.content.Intent
import android.net.Uri
import android.os.Bundle
import app.infinity.mpvz.music.OnlineMusic
import app.infinity.mpvz.ui.player.PlaybackItem
import app.infinity.mpvz.ui.player.PlaybackPhase
import app.infinity.mpvz.ui.player.PlaybackSession
import app.infinity.mpvz.ui.player.PlayerActivity
import `is`.xyz.mpv.MPVLib
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.first
import java.io.File
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.util.UUID

/** Playback checks using a temporary local fixture and one saved online song. */
class MusicPlaybackValidationRunner:Instrumentation(){
  override fun onCreate(arguments:Bundle?){super.onCreate(arguments);start()}
  override fun onStart(){Thread{
    val result=Bundle()
    try{
      runBlocking{validate()}
      result.putString("stream","PASS V6.1: player intent routing, remote timeout, saved-song gateway, initial pause and MPV decoding\n")
      finish(Activity.RESULT_OK,result)
    }catch(e:Throwable){
      val message=(e.javaClass.simpleName+": "+e.message.orEmpty()).replace(Regex("(?:https?|lxmusic|file)://[^\\s]+"),"[address hidden]")
      result.putString("stream","FAIL V6.1: $message\n");finish(Activity.RESULT_CANCELED,result)
    }
  }.start()}

  private suspend fun validate(){
    val repo=OnlineMusic.get(targetContext)
    val song=repo.songs.value.firstOrNull() ?: error("No saved online song available")
    val item=PlaybackItem.fromUri(song.identity,mimeType="audio/*")
    var activity:PlayerActivity?=null
    runOnMainSync{activity=PlayerActivity()}
    val route=PlayerActivity::class.java.getDeclaredMethod("getPlayableUri",Intent::class.java).apply{isAccessible=true}
    val intent=Intent(Intent.ACTION_VIEW,Uri.parse(song.identity)).putExtra("internal_launch",true).putExtra("is_audio",true)
    check(route.invoke(activity,intent)==song.identity){"Player entry rejected stable music identity"}
    val timeout=PlayerActivity::class.java.getDeclaredMethod("playbackLoadTimeoutMs",PlaybackItem::class.java).apply{isAccessible=true}
    check((timeout.invoke(activity,item) as Long)>=60_000){"Online music incorrectly uses local-file timeout"}

    val directory=File(targetContext.cacheDir,"v61-playback-${UUID.randomUUID()}").apply{mkdirs()}
    try{
      PlaybackSession.initialize(targetContext,directory.absolutePath,directory.absolutePath,"v61-playback-check",
        initOptions={
          MPVLib.setOptionString("config","no")
          MPVLib.setOptionString("vo","null")
          MPVLib.setOptionString("ao","null")
          MPVLib.setOptionString("idle","yes")
        },postInitOptions={},observeProperties={}).getOrThrow()
      validatePausedLoadAndDefaultAutoplay(directory)
      val routed=PlaybackSession.resolvePlayableUriForNative(item)
      check(routed.startsWith("http://127.0.0.1:")||routed.startsWith("file://")){"Music identity was not routed"}
      check(PlaybackSession.load(item)>=0){"MPV load was rejected"}
      try{withTimeout(75_000){
        while(true){
          val duration=MPVLib.getPropertyDouble("duration")?:0.0
          val position=MPVLib.getPropertyDouble("time-pos")?:0.0
          if(duration>0&&position>.2)break
          delay(100)
        }
      }}catch(e:TimeoutCancellationException){error("MPV did not decode: ${repo.status.value.take(180)} / ${PlaybackSession.state.value.error.orEmpty()}")}
    }finally{
      PlaybackSession.destroy()
      check(directory.canonicalPath.startsWith(targetContext.cacheDir.canonicalPath+File.separator))
      directory.deleteRecursively()
    }
  }

  private suspend fun validatePausedLoadAndDefaultAutoplay(directory:File){
    val sampleRate=8_000
    val audioBytes=sampleRate*2*8
    val wav=File(directory,"initial-pause.wav")
    val header=ByteBuffer.allocate(44).order(ByteOrder.LITTLE_ENDIAN).apply{
      put("RIFF".toByteArray())
      putInt(36+audioBytes)
      put("WAVEfmt ".toByteArray())
      putInt(16)
      putShort(1)
      putShort(1)
      putInt(sampleRate)
      putInt(sampleRate*2)
      putShort(2)
      putShort(16)
      put("data".toByteArray())
      putInt(audioBytes)
    }
    wav.outputStream().use{it.write(header.array());it.write(ByteArray(audioBytes))}
    val item=PlaybackItem.fromUri(Uri.fromFile(wav).toString(),mimeType="audio/wav")

    suspend fun awaitLoaded(generation:Long){
      check(generation>=0){"MPV rejected the local fixture"}
      val state=withTimeout(5_000){PlaybackSession.state.first{
        it.generation==generation&&it.phase in setOf(PlaybackPhase.READY,PlaybackPhase.ERROR)
      }}
      check(state.phase==PlaybackPhase.READY){"MPV could not load the local fixture"}
    }

    awaitLoaded(PlaybackSession.load(item,initiallyPaused=true))
    check(PlaybackSession.getPropertyBoolean("pause")==true){"FILE_LOADED unpaused the replacement track"}
    delay(250)
    check(PlaybackSession.getPropertyBoolean("pause")==true){"The replacement track did not stay paused"}

    awaitLoaded(PlaybackSession.load(item))
    withTimeout(5_000){
      while((PlaybackSession.getPropertyDouble("time-pos")?:0.0)<0.2)delay(50)
    }
    check(PlaybackSession.getPropertyBoolean("pause")==false){"An ordinary load remained paused"}
  }
}
