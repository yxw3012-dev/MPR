package app.infinity.mpvz.integration

import com.mediaspace.prototype.MprLayoutPolicy
import org.junit.Assert.*
import org.junit.Test

class MprAdaptiveLayoutPolicyTest {
  @Test fun homeNavigationStacksAtNarrowWidthOrLargeText() {
    assertTrue(MprLayoutPolicy.useColumns(312f,2,128f,12f,1f))
    assertFalse(MprLayoutPolicy.useColumns(252f,2,128f,12f,1f))
    assertFalse(MprLayoutPolicy.useColumns(312f,2,128f,12f,1.4f))
    assertTrue(MprLayoutPolicy.useColumns(392f,2,128f,12f,1.4f))
    assertFalse(MprLayoutPolicy.useColumns(Float.NaN,2,128f,12f,1f))
  }
  @Test fun moduleStripStacksInsteadOfClippingLabels() {
    assertTrue(MprLayoutPolicy.useColumns(312f,3,86f,8f,1f))
    assertFalse(MprLayoutPolicy.useColumns(260f,3,86f,8f,1f))
    assertFalse(MprLayoutPolicy.useColumns(312f,3,86f,8f,1.3f))
    assertTrue(MprLayoutPolicy.useColumns(360f,3,86f,8f,1.3f))
  }
  @Test fun fittingChoosesLargestMeasuredSizeWithoutOverflow() {
    assertEquals(80,MprLayoutPolicy.fittedHeadingSize(80,1000){it*6})
    assertEquals(52,MprLayoutPolicy.fittedHeadingSize(80,315){it*6})
    // Font scaling may not be proportional: use actual measurements of candidate sizes.
    val measure:(Int)->Int={it*6 + it*it/30}
    val picked=MprLayoutPolicy.fittedHeadingSize(80,315,measure)
    assertTrue(measure(picked)<=315)
    assertTrue(measure(picked+1)>315)
    assertEquals(1,MprLayoutPolicy.fittedHeadingSize(80,0){it*6})
  }
}
