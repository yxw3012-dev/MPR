package com.mediaspace.prototype

import kotlinx.coroutines.flow.StateFlow

data class OnlineTrackData(val id:String,val platform:Int,val title:String,val artist:String,val durationMs:Long,val artwork:String?=null,val kind:String="song")
data class OnlineEntityData(val id:String,val platform:Int,val name:String,val subtitle:String="",val kind:String="playlist",val artwork:String?=null,val owned:Boolean=false)
data class OnlinePageData(val tracks:List<String> = emptyList(),val entities:List<String> = emptyList(),val loading:Boolean=false,val more:Boolean=false,val error:String?=null)
data class OnlineAccountData(val nickname:String="",val loggedIn:Boolean=false,val verified:Boolean=false,val avatar:String?=null)
data class OnlineSourceData(val id:String,val name:String,val version:String,val digest:String,val origin:String,val enabled:Boolean,val authorized:Boolean,val internet:Boolean,val http:Boolean,val status:String="")
data class OnlineSourcePreview(val id:String,val name:String,val version:String,val digest:String,val origin:String,val bytes:Int,val update:Boolean=false)
data class OnlineDownloadData(val id:Long,val trackId:String,val status:String,val progress:Float,val error:String?=null)
data class OnlineSnapshot(val tracks:Map<String,OnlineTrackData> = emptyMap(),val entities:Map<String,OnlineEntityData> = emptyMap(),
  val pages:Map<String,OnlinePageData> = emptyMap(),val accounts:List<OnlineAccountData> = List(3){OnlineAccountData()},
  val sources:List<OnlineSourceData> = emptyList(),val fixedSource:String?=null,val favorites:Set<String> = emptySet(),
  val savedEntities:Set<String> = emptySet(),val downloads:List<OnlineDownloadData> = emptyList(),val searchHistory:List<String> = emptyList(),val heartbeat:Set<Int> = emptySet(),val accountRevision:Long=0,val error:String?=null,
  val activeTrackScopes:Set<String> = emptySet()){
  fun allowsTrackScope(id:String)=activeTrackScopes.any(id::startsWith)
}
fun onlinePageKey(platform:Int,section:String,id:String="")="$platform|$section|$id"
interface OnlineBackend {
  val state:StateFlow<OnlineSnapshot>
  suspend fun load(platform:Int,section:String,id:String="",more:Boolean=false)
  suspend fun search(query:String,platform:Int,more:Boolean=false,contentType:String="song")
  fun clearSearchHistory()
  fun heartbeat(platform:Int,enabled:Boolean)
  fun play(id:String,queue:List<String>)
  fun favorite(id:String)
  fun saveEntity(id:String)
  fun createPlaylist(platform:Int,name:String)
  fun addToPlaylist(entity:String,tracks:List<String>)
  fun removeEntities(ids:List<String>)
  fun download(ids:List<String>)
  fun transfer(id:Long,action:String)
  fun login(platform:Int,web:Boolean,onResult:(Boolean)->Unit)
  suspend fun refreshAccount(platform:Int)
  suspend fun logout(platform:Int)
  suspend fun previewSource(value:String,local:Boolean):OnlineSourcePreview
  suspend fun sourceAction(action:String,id:String,digest:String="",internet:Boolean=false,http:Boolean=false):OnlineSourcePreview?
  fun clearError()
}
internal val LocalConnectedOnline=androidx.compose.runtime.staticCompositionLocalOf<ConnectedOnlineBinding?>{null}
