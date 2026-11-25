package com.mediaspace.prototype
import androidx.compose.runtime.*
import org.json.JSONObject
import org.json.JSONArray
internal class OnlineCollectionState(connected:Boolean=false) {
  val hidden=mutableStateOf(setOf<Int>())
  val heartbeat=mutableStateOf(false)
  val songs=mutableStateOf(setOf<Int>())
  val library=FavoriteLibraryState(connected)
}
internal class OnlineCollections(saved:JSONObject=JSONObject(),connected:Boolean=false) {
  private val platforms=List(6){p->OnlineCollectionState(connected).apply {
    val j=saved.optJSONObject(p.toString())?:JSONObject()
    hidden.value=j.ints("hidden").filter{it in onlineTrackIds}.toSet()
    heartbeat.value=j.optBoolean("heartbeat",false)
    songs.value=j.ints("songs").filter{it in demo.indices}.toSet()
    library.saved.addAll(j.ints("entities"));library.tab=j.optInt("tab").coerceIn(0,3)
    j.optJSONObject("members")?.let{m->m.keys().forEach{k->k.toIntOrNull()?.let{id->library.members[id]=m.ints(k)}}}
    j.optJSONArray("owned")?.let{a->repeat(a.length()){val e=a.getJSONObject(it);library.restorePlaylist(e.optString("name"),p,e.optInt("item"))}}
  }}
  fun get(platform:Int)=platforms[platform.coerceIn(0,5)]
  fun json()=JSONObject().apply{platforms.forEachIndexed{p,s->put(p.toString(),JSONObject().put("hidden",JSONArray(s.hidden.value.toList())).put("heartbeat",s.heartbeat.value).put("songs",JSONArray(s.songs.value.toList())).put("entities",JSONArray(s.library.saved)).put("tab",s.library.tab).put("members",JSONObject().apply{s.library.members.forEach{(id,tracks)->put(id.toString(),JSONArray(tracks))}}).put("owned",JSONArray(s.library.owned.map{JSONObject().put("name",it.name).put("item",it.route.item)})))}}
}
internal val LocalOnlineCollections=staticCompositionLocalOf<OnlineCollections>{error("Online collections missing")}

