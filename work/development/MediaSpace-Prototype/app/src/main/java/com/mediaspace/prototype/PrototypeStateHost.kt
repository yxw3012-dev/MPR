package com.mediaspace.prototype

import androidx.compose.runtime.*
import androidx.compose.ui.platform.LocalContext
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import org.json.JSONObject
import org.json.JSONArray
import kotlinx.coroutines.delay
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.coroutines.flow.conflate
import kotlinx.coroutines.flow.collect

internal class PrototypeStore(context:android.content.Context) {
  private val prefs=context.getSharedPreferences("prototype_ui_v1",0)
  fun read(key:String)=runCatching{JSONObject(prefs.getString(key,"{}")?:"{}")}.getOrDefault(JSONObject())
  fun write(key:String,value:String){if(prefs.getString(key,null)!=value)prefs.edit().putString(key,value).apply()}
}
@Composable internal fun Persist(store:PrototypeStore,key:String,json:String) {
  val latest by rememberUpdatedState(json)
  val owner=LocalLifecycleOwner.current
  LaunchedEffect(store,key){while(true){delay(500);store.write(key,latest)}}
  DisposableEffect(owner,store,key){val observer=LifecycleEventObserver{_,event->if(event==Lifecycle.Event.ON_STOP)store.write(key,latest)};owner.lifecycle.addObserver(observer);onDispose{owner.lifecycle.removeObserver(observer);store.write(key,latest)}}
}
@Composable internal fun PrototypeStateHost(content:@Composable ()->Unit) {
  val context=LocalContext.current
  val store=remember{PrototypeStore(context)}
  val online=remember{OnlineCollections(store.read("onlineCollections"))}
  Persist(store,"onlineCollections",online.json().toString())
  val playback=remember{PlaybackState(store.read("playback"))}
  val transfers=remember{TransferState().apply{val j=store.read("transfers");if(j.has("local")){localIds.clear();localIds.addAll(j.ints("local").filter{it in demo.indices})};j.optJSONArray("records")?.let{a->repeat(a.length()){val r=a.getJSONObject(it);val id=r.optInt("id",-1);if(id in demo.indices&&tasks.none{it.songId==id})tasks.add(DownloadTask(id,r.optBoolean("local")).apply{status=runCatching{TransferStatus.valueOf(r.getString("status"))}.getOrDefault(TransferStatus.PAUSED);progress=r.optDouble("progress").toFloat().coerceIn(0f,1f);heartRevealed=status==TransferStatus.DONE})}}}}
  val library=remember{FavoriteLibraryState().apply{localTracks={transfers.localIds.toList()};restore(store.read("library"))}}
  val accounts=remember{AccountDemoState().apply{val a=store.read("accounts").optJSONArray("loggedIn");if(a!=null)repeat(3){loggedIn[it]=a.optBoolean(it,false)}}}
  val sources=remember{SourceDemoState().apply{val j=store.read("sources");playbackFamilies=OnlinePlaybackFamilies(j.optBoolean("officialPlayback",true),j.optBoolean("scriptPlayback",true),j.optBoolean("biliPlayback",false));j.optJSONArray("items")?.let{a->sources.clear();repeat(a.length()){val r=a.getJSONObject(it);sources.add(SourceDemo(r.getInt("id"),r.getString("version"),r.optBoolean("enabled"),r.optBoolean("authorized"),r.optString("status"),r.optBoolean("internet"),r.optBoolean("http")))}};fixed=j.optInt("fixed",-1).takeIf{id->sources.any{it.id==id&&it.enabled&&it.authorized}}}}
  Persist(store,"playback",playback.json().toString())
  Persist(store,"transfers",JSONObject().put("local",JSONArray(transfers.localIds)).put("records",JSONArray(transfers.tasks.map{JSONObject().put("id",it.songId).put("local",it.localImport).put("status",it.status.name).put("progress",it.progress).put("heart",it.heartRevealed)})).toString())
  Persist(store,"library",library.json().toString())
  Persist(store,"accounts",JSONObject().put("loggedIn",JSONArray(accounts.loggedIn)).toString())
  Persist(store,"sources",JSONObject().put("officialPlayback",sources.playbackFamilies?.official).put("scriptPlayback",sources.playbackFamilies?.scripts).put("biliPlayback",sources.playbackFamilies?.bili).put("fixed",sources.fixed?:-1).put("items",JSONArray(sources.sources.map{JSONObject().put("id",it.id).put("version",it.version).put("enabled",it.enabled).put("authorized",it.authorized).put("status",it.status).put("internet",it.internet).put("http",it.http)})).toString())
  CompositionLocalProvider(LocalOnlineCollections provides online,LocalPlayback provides playback,LocalTransfers provides transfers,LocalFavoriteLibrary provides library,LocalAccountDemo provides accounts,LocalSourceState provides sources){content()}
}
internal val LocalSourceState=staticCompositionLocalOf<SourceDemoState>{error("Source state missing")}



/** Capture immutable list/map snapshots on Main. Serialize only changed projections.
 * A final dirty lifecycle flush must win over any earlier in-flight encoding. */
@Composable internal fun <T:Any> PersistProjection(
  store:PrototypeStore, key:String, capture:()->T, encode:(T)->String,
) {
  val owner=LocalLifecycleOwner.current
  val current by rememberUpdatedState(capture)
  val writes=remember(store,key){ProjectionWrites<T>()}
  LaunchedEffect(store,key) {
    snapshotFlow { current() }.conflate().collect { value ->
      if(value!=writes.saved) {
        val generation=writes.generation
        val json=withContext(Dispatchers.Default){encode(value)}
        if(generation==writes.generation){
          store.write(key,json)
          writes.saved=value
        }
      }
      delay(500)
    }
  }
  DisposableEffect(owner,store,key) {
    fun flush(){
      val value=current()
      writes.generation++
      if(value!=writes.saved){
        store.write(key,encode(value))
        writes.saved=value
      }
    }
    val observer=LifecycleEventObserver{_,event->if(event==Lifecycle.Event.ON_STOP)flush()}
    owner.lifecycle.addObserver(observer)
    onDispose{owner.lifecycle.removeObserver(observer);flush()}
  }
}
private class ProjectionWrites<T> {
  var saved:T?=null
  var generation=0L
}
