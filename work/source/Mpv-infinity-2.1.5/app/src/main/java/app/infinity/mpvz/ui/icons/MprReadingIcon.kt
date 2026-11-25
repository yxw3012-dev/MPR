package app.infinity.mpvz.ui.icons

import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.graphics.vector.path
import androidx.compose.ui.unit.dp

/** Open pages and a central reading crease, matching the small monochrome controls. */
val MprReadingIcon = AppIcon(ImageVector.Builder("MprReading",24.dp,24.dp,24f,24f).apply {
  path(fill=null,stroke=SolidColor(Color.Black),strokeLineWidth=1.6f,strokeLineCap=StrokeCap.Round,strokeLineJoin=StrokeJoin.Round) {
    moveTo(12f,6f);curveTo(9f,3.8f,5.6f,3.5f,2.5f,4.5f);lineTo(2.5f,18.5f)
    curveTo(6f,17.5f,9f,18f,12f,20f);curveTo(15f,18f,18f,17.5f,21.5f,18.5f)
    lineTo(21.5f,4.5f);curveTo(18.4f,3.5f,15f,3.8f,12f,6f);lineTo(12f,20f)
    moveTo(5.5f,8.5f);lineTo(8.8f,9.5f);moveTo(5.5f,12f);lineTo(8.8f,13f)
    moveTo(15.2f,9.5f);lineTo(18.5f,8.5f);moveTo(15.2f,13f);lineTo(18.5f,12f)
  }
}.build())
