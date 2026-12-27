/* SPDX-License-Identifier: AGPL-3.0-or-later */
package app.infinity.mpvz.ui.theme

import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Shapes
import androidx.compose.material3.Typography
import androidx.compose.material3.lightColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.ExperimentalTextApi
import androidx.compose.ui.text.font.Font
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontVariation
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.text.TextStyle
import com.mediaspace.prototype.MprDesign
import com.mediaspace.prototype.ProvideMprDesign
import com.mediaspace.prototype.mprReadableAccent

/** Settings follow the connected frontend's white, ink and quiet gray palette. */
@Composable
@OptIn(ExperimentalTextApi::class)
fun MprSettingsTheme(content: @Composable () -> Unit) {
  val ink = MprDesign.ink
  val secondary = MprDesign.secondary
  val paper = Color.White
  val muted = Color(0xFFF7F7F7)
  val type = Typography().run {
    copy(headlineLarge = headlineLarge.copy(fontFamily = FontFamily(Font(
      com.mediaspace.prototype.R.font.mediaspace_inter,
      weight = FontWeight.ExtraBold,
      variationSettings = FontVariation.Settings(FontVariation.weight(MprDesign.headingWeight)),
    ))))
  }
  fun body(size:Int,line:Int,weight:FontWeight=FontWeight.Normal)=TextStyle(fontFamily=FontFamily.SansSerif,fontSize=size.sp,lineHeight=line.sp,fontWeight=weight)
  val unified = type.copy(
    titleLarge=body(28,36,FontWeight.SemiBold), titleMedium=body(16,24,FontWeight.Medium), titleSmall=body(14,21,FontWeight.Medium),
    bodyLarge=body(16,24), bodyMedium=body(14,21), bodySmall=body(13,20),
    labelLarge=body(14,20,FontWeight.Medium), labelMedium=body(12,18,FontWeight.Medium), labelSmall=body(11,16),
    headlineSmall=body(18,26), headlineMedium=body(24,32),
  )
  val emphasized = EmphasizedTypography(
    unified.displayLarge, unified.displayMedium, unified.displaySmall,
    unified.headlineLarge, unified.headlineMedium, unified.headlineSmall,
    unified.titleLarge, unified.titleMedium, unified.titleSmall,
    unified.bodyLarge, unified.bodyMedium, unified.bodySmall,
    unified.labelLarge, unified.labelMedium, unified.labelSmall,
  )
  ProvideMprDesign {
  CompositionLocalProvider(LocalEmphasizedTypography provides emphasized) {
    MaterialTheme(
      colorScheme = lightColorScheme(
        primary = mprReadableAccent(), onPrimary = paper, primaryContainer = muted, onPrimaryContainer = ink,
        secondary = secondary, onSecondary = paper, secondaryContainer = muted, onSecondaryContainer = ink,
        tertiary = secondary, onTertiary = paper, tertiaryContainer = muted, onTertiaryContainer = ink,
        background = paper, onBackground = ink, surface = paper, onSurface = ink,
        surfaceVariant = muted, onSurfaceVariant = secondary,
        surfaceContainerLowest = paper, surfaceContainerLow = paper, surfaceContainer = muted,
        surfaceContainerHigh = muted, surfaceContainerHighest = Color(0xFFEEEEEE),
        surfaceTint = Color.Transparent, outline = MprDesign.auxiliary, outlineVariant = MprDesign.divider,
        inverseSurface = ink, inverseOnSurface = paper, inversePrimary = paper,
      ),
      typography = unified,
      shapes = Shapes(
        extraSmall = RoundedCornerShape(4.dp), small = RoundedCornerShape(8.dp),
        medium = RoundedCornerShape(12.dp), large = RoundedCornerShape(16.dp),
        extraLarge = RoundedCornerShape(20.dp),
      ),
      content = content,
    )
  }
}
}
