/* SPDX-License-Identifier: AGPL-3.0-or-later */
package app.infinity.mpvz.music

import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.*
import org.junit.Assert.*
import org.junit.Test

class PlatformV14RegressionTest {
  @Test fun createdAndSubscribedPlaylistsRemainSeparateEvenWhenNamesMatch() {
    fun row(creator:String,type:Int) = buildJsonObject { put("name","same title");put("list_create_userid",creator);put("type",type) }
    assertEquals(true,PlatformContentCodec.kugouOwned(row("123",0),"123"))
    assertEquals(false,PlatformContentCodec.kugouOwned(row("456",0),"123"))
    assertEquals(false,PlatformContentCodec.kugouOwned(buildJsonObject { put("type",1) },"123"))
    assertNull(PlatformContentCodec.kugouOwned(buildJsonObject { put("name","unknown") },"123"))
  }
  @Test fun aPageContainingOnlyOtherOwnersDoesNotHideLaterMatchingPlaylists() = runBlocking {
    val requested=mutableListOf<Int>()
    val store=PlatformPageStore({ page -> requested+=page
      if(page==1) PlatformPage(more=true,advanceWithoutItems=true)
      else PlatformPage(items=listOf(PlatformCollection("later","my playlist")))
    }, { it.message.orEmpty() })
    store.open(); assertTrue(store.state.value.more)
    store.next(); assertEquals(listOf(1,2),requested)
    assertEquals("later",store.state.value.collections.single().id)
    assertTrue(store.state.value.complete)
  }
}
