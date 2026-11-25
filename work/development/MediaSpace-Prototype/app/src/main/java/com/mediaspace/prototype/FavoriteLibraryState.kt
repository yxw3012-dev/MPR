package com.mediaspace.prototype

import androidx.compose.runtime.*
import org.json.JSONObject
import org.json.JSONArray
internal data class FavoriteEntity(val id:Int,val tab:Int,val name:String,val caption:String,val cover:Int,val route:OnlineRoute,val artwork:String?=null)
internal fun entityId(platform:Int,base:Int)=(platform+1)*10000+base
internal val favoriteEntities:List<FavoriteEntity> =(-1..5).flatMap{p->
  val source=if(p<0)"本地" else platformNames[p]
  playlistDemos.mapIndexed{index,item->FavoriteEntity(entityId(p,1000+index),1,item.name,"${item.count} 首 · $source",item.cover,OnlineRoute(p,"playlist",index))}+
    listOf(FavoriteEntity(entityId(p,2000),2,"周杰伦",source,R.drawable.ms_artist_photo,OnlineRoute(p,"artist")),FavoriteEntity(entityId(p,3000),3,"周杰伦精选","周杰伦 · $source",R.drawable.ms_cover_sea,OnlineRoute(p,"album")))
}
internal class FavoriteLibraryState(val connected:Boolean=false) {
  val connectedEntities=mutableStateListOf<FavoriteEntity>()
  var onToggle:((Int)->Unit)?=null
  var onCreate:((String,Int)->Unit)?=null
  var onRemove:((Set<Int>)->Unit)?=null
  var onAdd:((OnlineRoute,Set<Int>)->Unit)?=null
  private val archived=mutableStateListOf<FavoriteEntity>()
  val owned=mutableStateListOf<FavoriteEntity>()
  val entities get()=if(connected)connectedEntities.toList() else favoriteEntities+owned+archived
  fun restorePlaylist(name:String,p:Int,item:Int){val id=entityId(p,5000+item);if(owned.none{it.id==id})owned.add(FavoriteEntity(id,1,name,"自建歌单",R.drawable.ms_cover_square,OnlineRoute(p,"userlist",item)))}
  fun createPlaylist(name:String,p:Int){if(connected){onCreate?.invoke(name,p);return};val item=((owned+archived).maxOfOrNull{it.route.item}?:-1)+1;restorePlaylist(name,p,item);owned.add(0,owned.removeAt(owned.lastIndex));members[entityId(p,5000+item)]=emptyList()}
  var tab by mutableIntStateOf(0)
  val saved=mutableStateListOf<Int>()
  var localTracks:()->List<Int> = {localTrackIds}
  val members=mutableStateMapOf<Int,List<Int>>()
  fun idFor(route:OnlineRoute):Int?=if(connected)entities.firstOrNull{it.route==route}?.id else when(route.key){"playlist"->entityId(route.platform,1000+route.item);"userlist"->entityId(route.platform,5000+route.item);"artist"->entityId(route.platform,2000);"album"->entityId(route.platform,3000);else->null}
  fun json()=JSONObject().put("saved",JSONArray(saved)).put("tab",tab)
    .put("members",JSONObject().apply{members.forEach{(id,tracks)->put(id.toString(),JSONArray(tracks))}})
    .put("owned",JSONArray(owned.map{JSONObject().put("name",it.name).put("platform",it.route.platform).put("item",it.route.item)}))
  fun restore(j:JSONObject) {
    j.optJSONArray("owned")?.let{a->repeat(a.length()){val e=a.getJSONObject(it);val p=e.optInt("platform",-1);val item=e.optInt("item",-1);if(p in -1..5&&item>=0)restorePlaylist(e.optString("name"),p,item)}}
    saved.addAll(j.ints("saved").filter{id->entities.any{it.id==id}}.distinct());tab=j.optInt("tab").coerceIn(0,3)
    j.optJSONObject("members")?.let{m->m.keys().forEach{k->k.toIntOrNull()?.let{id->if(entities.any{it.id==id})members[id]=m.ints(k).filter{it in demo.indices}.distinct()}}}
  }
  fun contains(route:OnlineRoute)=idFor(route) in saved
  fun toggle(id:Int){if(connected){onToggle?.invoke(id);return};if(id in saved)saved.remove(id) else if(entities.any{it.id==id})saved.add(0,id)}
  fun remove(ids:Set<Int>){if(connected){onRemove?.invoke(ids);return};saved.removeAll(ids);archived.addAll(owned.filter{it.id in ids});owned.removeAll{it.id in ids};ids.forEach{members.remove(it)}}
  fun tracks(route:OnlineRoute):List<Int> = members[idFor(route)]?:if(connected)emptyList() else (if(route.platform<0)localTracks() else onlineTrackIds)
  fun addToPlaylist(route:OnlineRoute,requested:Set<Int>){if(connected){onAdd?.invoke(route,requested);return};val ids=requested.filter{it in (if(route.platform<0)localTracks() else onlineTrackIds)}.toSet();if(ids.isEmpty()||route.key !in listOf("playlist","userlist"))return;val key=idFor(route)?:return;members[key]=(tracks(route)+ids).distinct();if(key !in saved)saved.add(0,key)}
}
internal val LocalFavoriteLibrary=staticCompositionLocalOf<FavoriteLibraryState>{error("FavoriteLibraryState missing")}

