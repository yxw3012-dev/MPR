package app.infinity.mpvz.integration

import com.mediaspace.prototype.OnlineBackend
import com.mediaspace.prototype.OnlineSnapshot
import com.mediaspace.prototype.OnlinePlaybackFamilies
import com.mediaspace.prototype.OnlinePlaybackFamily
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.MutableStateFlow
import org.junit.Assert.*
import org.junit.Test
import java.lang.reflect.Proxy

class DeferredOnlineBackendTest {
  private fun fake(state:MutableStateFlow<OnlineSnapshot>,played:MutableList<String>):OnlineBackend =
    Proxy.newProxyInstance(OnlineBackend::class.java.classLoader,arrayOf(OnlineBackend::class.java)) { _,method,args ->
      when(method.name){
        "getState" -> state
        "play" -> {played.add(args!![0] as String);null}
        "setPlaybackFamily" -> {
          val previous=state.value.playbackFamilies ?: OnlinePlaybackFamilies()
          state.value=state.value.copy(playbackFamilies=previous.with(args!![0] as OnlinePlaybackFamily,args[1] as Boolean))
          Unit
        }
        else -> null
      }
    } as OnlineBackend

  @Test fun pendingPlayWaitsForBindingAndStateRemainsStable() {
    val scope=CoroutineScope(SupervisorJob()+Dispatchers.Unconfined)
    try {
      val bridge=DeferredOnlineBackend(scope);val flow=bridge.state
      val played=mutableListOf<String>();val saved=MutableStateFlow(OnlineSnapshot(searchHistory=listOf("cached")))
      bridge.play("song",listOf("song"));assertTrue(played.isEmpty())
      bridge.bind(fake(saved,played))
      assertEquals(listOf("song"),played);assertSame(flow,bridge.state)
      assertEquals(listOf("cached"),bridge.state.value.searchHistory)
      saved.value=saved.value.copy(searchHistory=listOf("updated"))
      assertEquals(listOf("updated"),bridge.state.value.searchHistory)
    } finally { scope.cancel() }
  }
  @Test fun popupFamilyChangeSurvivesDeferredBindingWithoutResettingOtherSwitches()=runBlocking {
    val scope=CoroutineScope(SupervisorJob()+Dispatchers.Unconfined)
    try {
      val bridge=DeferredOnlineBackend(scope)
      val call=launch(start=CoroutineStart.UNDISPATCHED){bridge.setPlaybackFamily(OnlinePlaybackFamily.SCRIPTS,false)}
      assertFalse(call.isCompleted)
      val state=MutableStateFlow(OnlineSnapshot(playbackFamilies=OnlinePlaybackFamilies(official=false,bili=true)))
      bridge.bind(fake(state,mutableListOf()));call.join()
      assertEquals(OnlinePlaybackFamilies(false,false,true),state.value.playbackFamilies)
      assertEquals(state.value.playbackFamilies,bridge.state.value.playbackFamilies)
    } finally {scope.cancel()}
  }

  @Test fun destroyedHostDoesNotReplayQueuedPlayback() {
    val scope=CoroutineScope(SupervisorJob()+Dispatchers.Unconfined)
    val bridge=DeferredOnlineBackend(scope);val played=mutableListOf<String>()
    bridge.play("song",listOf("song"));scope.cancel()
    bridge.bind(fake(MutableStateFlow(OnlineSnapshot()),played))
    assertTrue(played.isEmpty())
  }
}
