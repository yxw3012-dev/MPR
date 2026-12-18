package app.infinity.mpvz.ui.player.controls

import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.IntRect
import androidx.compose.ui.unit.IntSize
import org.junit.Assert.assertEquals
import org.junit.Test

class PlayerControlBubblePositionTest {
  @Test fun prefersAboveAndCentersOnTheButton(){
    assertEquals(IntOffset(136,354),playerControlBubblePosition(
      IntRect(180,400,220,440),IntSize(400,800),IntSize(128,40),8,6))
  }
  @Test fun fallsBelowAndClampsAtEitherScreenEdge(){
    val window=IntSize(400,800);val bubble=IntSize(128,40)
    assertEquals(IntOffset(8,58),playerControlBubblePosition(IntRect(0,12,40,52),window,bubble,8,6))
    assertEquals(IntOffset(264,58),playerControlBubblePosition(IntRect(360,12,400,52),window,bubble,8,6))
  }
  @Test fun smallWindowDoesNotProduceInvalidClampBounds(){
    assertEquals(IntOffset.Zero,playerControlBubblePosition(
      IntRect(0,0,40,40),IntSize(80,36),IntSize(128,48),8,6))
  }
}
