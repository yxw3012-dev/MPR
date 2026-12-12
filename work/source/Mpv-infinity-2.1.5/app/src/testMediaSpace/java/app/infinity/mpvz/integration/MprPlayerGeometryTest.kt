package app.infinity.mpvz.integration

import androidx.compose.ui.unit.dp
import com.mediaspace.prototype.mprPlayerGeometry
import com.mediaspace.prototype.mprCoverDestination
import org.junit.Assert.*
import org.junit.Test

class MprPlayerGeometryTest {
  @Test fun defaultMetadataSlotsAndControlsRetainOriginalPlayerHeight() {
    val geometry=mprPlayerGeometry(24.dp,16.dp,16.dp)
    assertEquals(216.dp,geometry.height)
    assertEquals(80.dp,geometry.seekTop)
    assertEquals(160.dp,geometry.controlTop)
    assertTrue(geometry.seekTop+48.dp+geometry.time<=geometry.controlTop)
  }
  @Test fun largeTextCanGrowWithoutPlacingControlsOverMetadata() {
    val geometry=mprPlayerGeometry(48.dp,32.dp,32.dp)
    assertTrue(geometry.height>216.dp)
    assertTrue(geometry.seekTop+48.dp+geometry.time<=geometry.controlTop)
  }
  @Test fun horizontalDirectionAndRapidReversalStayRelativeToCoverAnchor() {
    assertEquals(1,mprCoverDestination(0,.7f,0f,600f))
    assertEquals(-1,mprCoverDestination(0,-.7f,0f,600f))
    assertEquals(0,mprCoverDestination(0,.2f,0f,600f))
    assertEquals(0,mprCoverDestination(1,.3f,700f,600f))
    assertEquals(1,mprCoverDestination(0,.1f,-700f,600f))
    assertEquals(-1,mprCoverDestination(0,-.1f,700f,600f))
  }
  @Test fun geometryDependsOnlyOnFontMetricsAndNotTrackOrArtworkState() {
    val geometry=mprPlayerGeometry(24.dp,16.dp,16.dp)
    // Repeated/rapid switches, async duration/artwork updates and empty metadata all
    // use exactly the same slots; no track or cover state is an input to this policy.
    repeat(10){assertEquals(geometry,mprPlayerGeometry(24.dp,16.dp,16.dp))}
  }
}
