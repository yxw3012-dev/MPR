package app.infinity.mpvz.integration

import app.infinity.mpvz.music.MusicTrackScope
import com.mediaspace.prototype.OnlineSnapshot
import org.junit.Assert.*
import org.junit.Test

class OnlineScopePolicyTest {
  @Test fun savedFavoriteDoesNotNeedTransientTracksButStillNeedsItsOwnAccount(){
    val a=OnlineScopePolicy.prefix("wy","A")
    val b=OnlineScopePolicy.prefix("wy","B")
    val restored=OnlineSnapshot(activeTrackScopes=setOf(a))
    assertTrue(restored.tracks.isEmpty())
    assertEquals(a+"song:7",MusicTrackScope.trackId("wy","A","song","7"))
    assertTrue(restored.allowsTrackScope(a+"song:7"))
    assertFalse(restored.allowsTrackScope(b+"song:7"))
    assertFalse(OnlineSnapshot().allowsTrackScope(a+"song:7"))
  }
  @Test fun repeatedChecksReuseOwnerWithoutHashingTheUidAgain(){
    var calls=0;val cache=OnlineOwnerCache{uid->calls++;OnlineScopePolicy.owner(uid)}
    val owner=cache.owner(0,"100");repeat(1000){assertEquals(owner,cache.owner(0,"100"))};assertEquals(1,calls)
  }
  @Test fun cachedOwnerIsReplacedImmediatelyOnAccountSwitchAndLogout(){
    val cache=OnlineOwnerCache();val old=cache.owner(1,"old")
    assertNotEquals(old,cache.owner(1,"new"));assertEquals(OnlineScopePolicy.owner(null),cache.owner(1,null))
    assertEquals(cache.owner(1,null),cache.owner(1,""));assertNotEquals(cache.owner(1,null),cache.owner(1,"public"))
  }
  @Test fun changingOnePlatformAccountKeepsTheOtherPlatformsOwner(){
    var calls=0;val cache=OnlineOwnerCache{uid->calls++;OnlineScopePolicy.owner(uid)}
    val qq=cache.owner(1,"qq");cache.owner(0,"wy1");cache.owner(0,"wy2")
    assertEquals(qq,cache.owner(1,"qq"));assertEquals(3,calls)
  }
  @Test fun sameSongInDifferentAccountsDoesNotShareFavorites(){assertNotEquals(OnlineScopePolicy.prefix("wy","100")+"song:7",OnlineScopePolicy.prefix("wy","200")+"song:7")}
  @Test fun sameServerIdAcrossPlatformsIsDistinct(){assertNotEquals(OnlineScopePolicy.prefix("wy","100")+"song:7",OnlineScopePolicy.prefix("tx","100")+"song:7")}
  @Test fun publicCatalogCannotCollideWithAnAccountNamedPublic(){assertNotEquals(OnlineScopePolicy.prefix("wy",null),OnlineScopePolicy.prefix("wy","public"))}
  @Test fun reauthenticationOfSameUidRestoresItsCollectionScope(){assertEquals(OnlineScopePolicy.prefix("kg","42"),OnlineScopePolicy.prefix("kg","42"))}
  @Test fun accountReplacementRejectsAnOldAsyncResult(){val old=OnlineScopePolicy.prefix("wy","old")+"playlist:7";assertFalse(OnlineScopePolicy.current(old,"wy","new"));assertTrue(OnlineScopePolicy.current(old,"wy","old"))}
  @Test fun ownerKeyDoesNotExposeUserIdentifier(){val uid="sensitive-user-12345";val key=OnlineScopePolicy.owner(uid);assertFalse(key.contains(uid));assertTrue(key.matches(Regex("[0-9a-f]{64}")))}
}
