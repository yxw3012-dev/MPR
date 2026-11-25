package com.mediaspace.prototype

internal val platformNames=listOf("网易云音乐","QQ 音乐","酷狗音乐","酷我音乐","咪咕音乐","哔哩哔哩")
internal data class OnlineFeature(val label:String,val key:String,val word:String,val kind:String,val figma:String)
internal fun onlineFeatures(platform:Int):List<OnlineFeature> {
  val p=platform.coerceIn(0,2)
  val common=listOf(
    OnlineFeature("我的","liked","LIKED","tracks",listOf("637:23489","637:23491","637:23493")[p]),
    OnlineFeature("每日推荐","daily","DAILY","tracks",listOf("637:23490","637:23492","637:23494")[p]))
  return common+when(p) {
    0->listOf(OnlineFeature("心动模式","heartbeat","MIX","radio","637:21062"))
    1->listOf(OnlineFeature("推荐歌单","recommended","LISTS","collection","408:92224"))
    else->emptyList()
  }
}
internal data class OnlineRoute(val platform:Int,val key:String,val item:Int=0) {
  val name get()="o:$platform:$key:$item"
  val feature get()=onlineFeatures(platform.coerceIn(0,2)).firstOrNull{it.key==key}
  val kind get()=when(key){"playlist","userlist"->"tracks";"artist","album"->"detail";else->feature?.kind?:"tracks"}
  val showMini get()=kind!="radio"
  companion object {fun parse(name:String):OnlineRoute? {val p=name.split(':');return if(p.size==4&&p[0]=="o")OnlineRoute(p[1].toInt(),p[2],p[3].toInt()) else null}}
}
internal data class PlaylistDemo(val name:String,val count:Int,val cover:Int)
internal val playlistDemos=listOf(
  PlaylistDemo("夜航",10,R.drawable.ms_cover_sea),PlaylistDemo("沿海公路",10,R.drawable.ms_cover_sea),
  PlaylistDemo("雨天的慢镜头",10,R.drawable.ms_cover_sea),PlaylistDemo("没有名字的星期天",10,R.drawable.ms_cover_square),
  PlaylistDemo("长途旅行时，想一直听下去的旋律",10,R.drawable.ms_cover_sea),PlaylistDemo("安静的房间",10,R.drawable.ms_cover_sea))
internal val localTrackIds=listOf(11,12,13)
internal val onlineTrackIds=(11..20).toList()
internal val albumTrackIds=onlineTrackIds

