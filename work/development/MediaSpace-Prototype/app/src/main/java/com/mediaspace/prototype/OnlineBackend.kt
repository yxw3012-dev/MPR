package com.mediaspace.prototype

import kotlinx.coroutines.flow.StateFlow
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier

data class OnlineSearchRequest(val query:String,val platform:Int,val type:String)
enum class OnlineOriginalReason { NOT_VERIFIED, NO_AVAILABLE_SOURCE, TIMED_OUT, TEMPORARILY_UNAVAILABLE, SOURCE_SCOPE }
data class OnlineOriginalNotice(val request:OnlineSearchRequest,val reason:OnlineOriginalReason,
  val title:String="",val artist:String=""){
  fun appliesTo(current:OnlineSearchRequest,page:OnlinePageData):Boolean =
    current==request && current.type=="song" && !page.loading && page.error==null
}
enum class OnlineOriginalMetadataAccess { UNAVAILABLE, UNVERIFIED }
data class OnlineOriginalData(val request:OnlineSearchRequest,val epoch:Long,val ids:List<String>,val portrait:String="",
  val accountRevision:Long=0,val configRevision:Long=0,
  /** Owner-scoped exact source identities that may be selected and saved locally, not played here. */
  val metadataOnly:Map<String,OnlineOriginalMetadataAccess> = emptyMap()) {
  val selectableIds:List<String> get() = (ids+metadataOnly.keys).distinct()
  fun canPlay(id:String?):Boolean = id in ids
  fun hidesRow(id:String,selected:String?):Boolean = canPlay(selected) && canPlay(id)
  fun admittedFor(current:OnlineSearchRequest,page:OnlinePageData):Boolean =
    // A verified card is independent of the ordinary provider outcome. Preserve visible
    // rows/error controls and allow it only after rows arrive or the first attempt ends.
    request==current && current.type=="song" && (page.tracks.isNotEmpty() || !page.loading)
  fun selected(chosen:String?,tracks:Map<String,OnlineTrackData>):String? =
    chosen?.takeIf{it in selectableIds} ?: listOf(1,0,2).firstNotNullOfOrNull{p->ids.firstOrNull{tracks[it]?.platform==p}}
  fun playbackQueue(selected:String,rows:List<String>):List<String> =
    if(!canPlay(selected))rows else listOf(selected)+rows.filterNot{it in selectableIds}.distinct()
}
data class OnlineTrackData(val id:String,val platform:Int,val title:String,val artist:String,val durationMs:Long,val artwork:String?=null,val kind:String="song")
data class OnlineEntityData(val id:String,val platform:Int,val name:String,val subtitle:String="",val kind:String="playlist",val artwork:String?=null,val owned:Boolean=false)
data class OnlinePageData(val tracks:List<String> = emptyList(),val entities:List<String> = emptyList(),val loading:Boolean=false,val more:Boolean=false,val error:String?=null,val completedPages:Int=0,val warning:String?=null)
data class OnlineAccountData(val nickname:String="",val loggedIn:Boolean=false,val verified:Boolean=false,val avatar:String?=null)
data class OnlineSourceData(val id:String,val name:String,val version:String,val digest:String,val origin:String,val enabled:Boolean,val authorized:Boolean,val internet:Boolean,val http:Boolean,val status:String="")
enum class OnlinePlaybackFamily { OFFICIAL, SCRIPTS, BILI }
data class OnlinePlaybackFamilies(val official:Boolean=true,val scripts:Boolean=true,val bili:Boolean=false) {
  fun with(family:OnlinePlaybackFamily,enabled:Boolean)=when(family) {
    OnlinePlaybackFamily.OFFICIAL -> copy(official=enabled)
    OnlinePlaybackFamily.SCRIPTS -> copy(scripts=enabled)
    OnlinePlaybackFamily.BILI -> copy(bili=enabled)
  }
}
data class OnlineSourcePreview(val id:String,val name:String,val version:String,val digest:String,val origin:String,val bytes:Int,val update:Boolean=false)
data class OnlineDownloadData(val id:Long,val trackId:String,val status:String,val progress:Float,val error:String?=null)
data class OnlineSnapshot(val tracks:Map<String,OnlineTrackData> = emptyMap(),val entities:Map<String,OnlineEntityData> = emptyMap(),
  val pages:Map<String,OnlinePageData> = emptyMap(),val accounts:List<OnlineAccountData> = List(3){OnlineAccountData()},
  val sources:List<OnlineSourceData> = emptyList(),val fixedSource:String?=null,val favorites:Set<String> = emptySet(),
  val savedEntities:Set<String> = emptySet(),val downloads:List<OnlineDownloadData> = emptyList(),val searchHistory:List<String> = emptyList(),val heartbeat:Set<Int> = emptySet(),val accountRevision:Long=0,val error:String?=null,
  val activeTrackScopes:Set<String> = emptySet(),val searchRequest:OnlineSearchRequest?=null,
  val original:OnlineOriginalData?=null,val originalNotice:OnlineOriginalNotice?=null,
  val playbackFamilies:OnlinePlaybackFamilies?=null){
  fun allowsTrackScope(id:String)=activeTrackScopes.any(id::startsWith)
}
fun onlinePageKey(platform:Int,section:String,id:String="")="$platform|$section|$id"
interface OnlineBackend {
  val state:StateFlow<OnlineSnapshot>
  suspend fun load(platform:Int,section:String,id:String="",more:Boolean=false)
  suspend fun search(query:String,platform:Int,more:Boolean=false,contentType:String="song")
  fun cancelSearch() {}
  suspend fun requestSearchArtwork(id:String) {}
  @Composable fun SearchOriginalCard(value:OnlineOriginalData,selected:String?,onChoose:(String)->Unit,
    onPlay:(String)->Unit,onLike:(String)->Unit,favorites:Set<String>,brand:@Composable (Int,Modifier)->Unit) {}
  fun clearSearchHistory()
  fun heartbeat(platform:Int,enabled:Boolean)
  fun play(id:String,queue:List<String>)
  fun playFrom(id:String,queue:List<String>,entry:String) = play(id,queue)
  fun favorite(id:String)
  fun removeFavorites(ids:List<String>,onResult:(Boolean)->Unit)
  suspend fun addFavoritesOrdered(ids:List<String>):BulkFavoriteResult = error("批量收藏暂不可用")
  suspend fun addAllFavorites(platform:Int,section:String,id:String,sort:Int,excluded:Set<String>):BulkFavoriteResult = error("批量收藏暂不可用")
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
  suspend fun setPlaybackFamily(family:OnlinePlaybackFamily,enabled:Boolean)
  suspend fun sourceAction(action:String,id:String,digest:String="",internet:Boolean=false,http:Boolean=false):OnlineSourcePreview?
  fun clearError()
}
internal val LocalConnectedOnline=androidx.compose.runtime.staticCompositionLocalOf<ConnectedOnlineBinding?>{null}
