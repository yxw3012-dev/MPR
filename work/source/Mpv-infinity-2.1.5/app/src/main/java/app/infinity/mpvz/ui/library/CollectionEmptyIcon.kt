/* SPDX-License-Identifier: AGPL-3.0-or-later */
package app.infinity.mpvz.ui.library

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.layout.size
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.rotate
import androidx.compose.ui.graphics.drawscope.withTransform
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.unit.dp

internal enum class CollectionEmptyKind { Categories, Media, Recent, Books }

/** Four grayscale silhouettes traced as native shapes from the user's empty-state reference. */
@Composable internal fun CollectionEmptyIcon(kind: CollectionEmptyKind) {
  val dark = MaterialTheme.colorScheme.surface.luminance() < .5f
  val light = if (dark) Color(0xFF777777) else Color(0xFFC5C5C5)
  val middle = if (dark) Color(0xFFAAAAAA) else Color(0xFF959595)
  val strong = if (dark) Color(0xFFD2D2D2) else Color(0xFF646464)
  Canvas(Modifier.size(72.dp)) {
    withTransform({ scale(size.width / 96f, size.height / 96f, pivot = Offset.Zero) }) {
      fun shape(color: Color, build: Path.() -> Unit) = drawPath(Path().apply(build), color)
      when (kind) {
        CollectionEmptyKind.Categories -> {
          // Two offset album backs and four individual tiles in the foreground.
          shape(light) {
            moveTo(12f, 30f); quadraticTo(12f, 24f, 18f, 22f); lineTo(55f, 9f)
            quadraticTo(63f, 6f, 63f, 14f); lineTo(63f, 18f); lineTo(24f, 32f)
            lineTo(24f, 66f); quadraticTo(12f, 73f, 12f, 63f); close()
          }
          shape(light) {
            moveTo(31f, 40f); quadraticTo(31f, 34f, 37f, 32f); lineTo(74f, 19f)
            quadraticTo(82f, 16f, 82f, 24f); lineTo(82f, 28f); lineTo(43f, 42f)
            lineTo(43f, 78f); quadraticTo(31f, 85f, 31f, 75f); close()
          }
          for (row in 0..1) for (column in 0..1) {
            val x = 52f + column * 23f; val y = 48f + row * 24f - column * 8f
            shape(if (row == 1 && column == 1) strong else middle) {
              moveTo(x + 4f, y); lineTo(x + 15f, y - 4f); quadraticTo(x + 20f, y - 6f, x + 20f, y)
              lineTo(x + 20f, y + 12f); quadraticTo(x + 20f, y + 16f, x + 16f, y + 17f)
              lineTo(x + 5f, y + 21f); quadraticTo(x, y + 23f, x, y + 17f)
              lineTo(x, y + 5f); quadraticTo(x, y + 1f, x + 4f, y); close()
            }
          }
        }
        CollectionEmptyKind.Media -> {
          drawRoundRect(light, Offset(12f, 21f), Size(72f, 55f), CornerRadius(6f), style = Stroke(4f))
          drawCircle(strong, 6.5f, Offset(68f, 38f))
          shape(middle) {
            moveTo(16f, 66f); lineTo(33f, 48f); quadraticTo(37f, 44f, 41f, 48f)
            lineTo(67f, 72f); lineTo(18f, 72f); quadraticTo(16f, 72f, 16f, 70f); close()
          }
        }
        CollectionEmptyKind.Recent -> {
          shape(light) { moveTo(12f, 18f); lineTo(27f, 23f); lineTo(27f, 78f); lineTo(12f, 73f); close() }
          shape(strong) {
            moveTo(31f, 15f); lineTo(48f, 21f); quadraticTo(56f, 24f, 56f, 32f)
            lineTo(56f, 82f); lineTo(31f, 74f); close()
          }
          drawCircle(strong, 17f, Offset(77f, 63f))
          drawLine(if (dark) Color(0xFF333333) else Color.White, Offset(77f, 54f), Offset(77f, 63f), 2.6f)
          drawLine(if (dark) Color(0xFF333333) else Color.White, Offset(77f, 63f), Offset(83f, 68f), 2.6f)
        }
        CollectionEmptyKind.Books -> {
          drawRoundRect(middle, Offset(14f, 23f), Size(17f, 59f), CornerRadius(4f))
          drawRoundRect(strong, Offset(35f, 19f), Size(18f, 65f), CornerRadius(4f))
          rotate(-17f, Offset(72f, 53f)) {
            drawRoundRect(middle, Offset(63f, 23f), Size(18f, 59f), CornerRadius(4f))
          }
        }
      }
    }
  }
}
