package app.infinity.mpvz.integration

import com.mediaspace.prototype.*
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.*
import androidx.compose.runtime.getValue
import androidx.compose.runtime.setValue
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier

/** Stable frontend binding: commands wait for restoration instead of replacing the UI tree. */
internal class DeferredOnlineBackend(private val scope:CoroutineScope):OnlineBackend {
  private var ready by androidx.compose.runtime.mutableStateOf<OnlineBackend?>(null)
  private val backend=CompletableDeferred<OnlineBackend>()
  private val mutable=MutableStateFlow(OnlineSnapshot())
  override val state=mutable.asStateFlow()
  fun bind(value:OnlineBackend) {
    check(!backend.isCompleted)
    ready=value
    mutable.value=value.state.value
    backend.complete(value)
    scope.launch { value.state.collect { mutable.value=it } }
  }
  fun failed() {
    mutable.update { it.copy(error="在线功能初始化失败，请重新打开应用重试") }
    backend.completeExceptionally(IllegalStateException("在线功能初始化失败"))
  }
  private fun enqueue(action:suspend (OnlineBackend)->Unit) { scope.launch {
    try { action(backend.await()) } catch(e:CancellationException){throw e}
    catch(_:Exception){mutable.update{it.copy(error="在线操作暂未完成，请重试")}}
  } }
  override suspend fun load(platform:Int,section:String,id:String,more:Boolean)=backend.await().load(platform,section,id,more)
  override suspend fun search(query:String,platform:Int,more:Boolean,contentType:String)=backend.await().search(query,platform,more,contentType)
  override fun cancelSearch(){ready?.cancelSearch()}
  override suspend fun requestSearchArtwork(id:String){ready?.requestSearchArtwork(id)}
  @Composable override fun SearchOriginalCard(value:OnlineOriginalData,selected:String?,onChoose:(String)->Unit,
    onPlay:(String)->Unit,onLike:(String)->Unit,favorites:Set<String>,brand:@Composable (Int,Modifier)->Unit){
    ready?.SearchOriginalCard(value,selected,onChoose,onPlay,onLike,favorites,brand)
  }
  override fun clearSearchHistory()=enqueue{it.clearSearchHistory()}
  override fun heartbeat(platform:Int,enabled:Boolean)=enqueue{it.heartbeat(platform,enabled)}
  override fun play(id:String,queue:List<String>)=enqueue{it.play(id,queue)}
  override fun playFrom(id:String,queue:List<String>,entry:String)=enqueue{it.playFrom(id,queue,entry)}
  override suspend fun addFavoritesOrdered(ids:List<String>)=backend.await().addFavoritesOrdered(ids)
  override suspend fun addAllFavorites(platform:Int,section:String,id:String,sort:Int,excluded:Set<String>)=backend.await().addAllFavorites(platform,section,id,sort,excluded)
  override fun favorite(id:String)=enqueue{it.favorite(id)}
  override fun removeFavorites(ids:List<String>,onResult:(Boolean)->Unit){scope.launch{
    try{backend.await().removeFavorites(ids,onResult)}catch(e:CancellationException){throw e}
    catch(_:Exception){mutable.update{it.copy(error="在线操作暂未完成，请重试")};onResult(false)}
  }}
  override fun saveEntity(id:String)=enqueue{it.saveEntity(id)}
  override fun createPlaylist(platform:Int,name:String)=enqueue{it.createPlaylist(platform,name)}
  override fun addToPlaylist(entity:String,tracks:List<String>)=enqueue{it.addToPlaylist(entity,tracks)}
  override fun removeEntities(ids:List<String>)=enqueue{it.removeEntities(ids)}
  override fun download(ids:List<String>)=enqueue{it.download(ids)}
  override fun transfer(id:Long,action:String)=enqueue{it.transfer(id,action)}
  override fun login(platform:Int,web:Boolean,onResult:(Boolean)->Unit)=enqueue{it.login(platform,web,onResult)}
  override suspend fun refreshAccount(platform:Int)=backend.await().refreshAccount(platform)
  override suspend fun logout(platform:Int)=backend.await().logout(platform)
  override suspend fun previewSource(value:String,local:Boolean)=backend.await().previewSource(value,local)
  override suspend fun setPlaybackFamily(family:OnlinePlaybackFamily,enabled:Boolean) =
    backend.await().setPlaybackFamily(family,enabled)
  override suspend fun sourceAction(action:String,id:String,digest:String,internet:Boolean,http:Boolean)=backend.await().sourceAction(action,id,digest,internet,http)
  override fun clearError(){mutable.update{it.copy(error=null)};if(backend.isCompleted&&!backend.isCancelled)enqueue{it.clearError()}}
}
