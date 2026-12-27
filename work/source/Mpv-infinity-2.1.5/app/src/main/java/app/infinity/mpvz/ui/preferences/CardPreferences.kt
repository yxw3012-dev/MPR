/*
 * SPDX-License-Identifier: AGPL-3.0-or-later
 *
 * This program is free software: you can redistribute it and/or modify
 * it under the terms of the GNU Affero General Public License as published
 * by the Free Software Foundation, either version 3 of the License, or
 * (at your option) any later version.
 */

package app.infinity.mpvz.ui.preferences

import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import androidx.compose.foundation.shape.RoundedCornerShape
import app.infinity.mpvz.BuildConfig
import app.infinity.mpvz.ui.theme.LocalEmphasizedTypography
import com.mediaspace.prototype.MprDesign
import com.mediaspace.prototype.MprSectionLabel
import me.zhanghai.compose.preference.ProvidePreferenceTheme
import me.zhanghai.compose.preference.preferenceTheme

/**
 * A card container for grouping related preferences, mimicking modern Android settings UI.
 */
@Composable
fun PreferenceCard(
  modifier: Modifier = Modifier,
  content: @Composable ColumnScope.() -> Unit,
 ) {
  if (BuildConfig.MEDIA_SPACE_INTEGRATION) {
    ProvidePreferenceTheme(theme=preferenceTheme(
      padding=PaddingValues(horizontal=MprDesign.s16,vertical=MprDesign.s12),
      horizontalSpacing=MprDesign.s12,verticalSpacing=MprDesign.s4,
      iconContainerMinWidth=MprDesign.s24,titleTextStyle=MaterialTheme.typography.titleMedium,
      summaryTextStyle=MaterialTheme.typography.bodySmall,
    )) {
      Column(modifier.fillMaxWidth().padding(horizontal=MprDesign.s8)) {
        HorizontalDivider(Modifier.padding(horizontal=MprDesign.s16),
          thickness=MprDesign.ruleWidth,color=MaterialTheme.colorScheme.outlineVariant)
        content()
        HorizontalDivider(Modifier.padding(horizontal=MprDesign.s16),
          thickness=MprDesign.ruleWidth,color=MaterialTheme.colorScheme.outlineVariant)
      }
    }
    return
  }
  Card(
    modifier =
      modifier
        .fillMaxWidth()
        .padding(horizontal = 8.dp, vertical = 0.dp),
    shape = if (BuildConfig.MEDIA_SPACE_INTEGRATION) RoundedCornerShape(12.dp) else MaterialTheme.shapes.extraLargeIncreased,
    colors =
      CardDefaults.cardColors(
        containerColor = MaterialTheme.colorScheme.surfaceContainerLow,
      ),
    elevation =
      CardDefaults.cardElevation(
        defaultElevation = 0.dp,
      ),
  ) {
    Column(
      modifier = Modifier.padding(vertical = 0.dp),
      verticalArrangement = Arrangement.spacedBy(0.dp),
    ) {
      content()
    }
  }
}

/**
 * A divider to separate preferences within a card.
 */
@Composable
fun PreferenceDivider(modifier: Modifier = Modifier) {
  if (BuildConfig.MEDIA_SPACE_INTEGRATION) {
    HorizontalDivider(modifier=modifier.padding(horizontal=MprDesign.s16),
      thickness=MprDesign.ruleWidth,color=MaterialTheme.colorScheme.outlineVariant)
  } else HorizontalDivider(
    modifier = modifier.padding(horizontal = 16.dp),
    color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.7f),
  )
}

/**
 * A section header for preferences, displayed outside cards.
 */
@Composable
fun PreferenceSectionHeader(
  title: String,
  modifier: Modifier = Modifier,
  index: Int = 1,
  englishTitle: String? = null,
) {
  val emphasizedTypography = LocalEmphasizedTypography.current
  if (BuildConfig.MEDIA_SPACE_INTEGRATION) {
    // Older pages supplied 2 for the first header. Keep their existing business code untouched.
    val actualIndex = if (englishTitle == null && index > 1) index - 1 else index
    MprSectionLabel("%02d / %s".format(actualIndex,englishTitle ?: mprSectionName(title)),
      modifier.fillMaxWidth().padding(start=MprDesign.s24,end=MprDesign.s24,top=MprDesign.s24,bottom=MprDesign.s8)
        .semantics{heading()})
    return
  }

  Column(
    modifier =
      modifier
        .fillMaxWidth()
        .padding(start = 24.dp, end = 24.dp, top = 24.dp, bottom = 8.dp),
  ) {
    Text(
      text = if (BuildConfig.MEDIA_SPACE_INTEGRATION) "%02d / %s".format(index,mprSectionName(title)) else title,
      style = if (BuildConfig.MEDIA_SPACE_INTEGRATION) MaterialTheme.typography.labelMedium else emphasizedTypography.titleLarge,
      color = MaterialTheme.colorScheme.onSurface,
    )
    if (!BuildConfig.MEDIA_SPACE_INTEGRATION) Row(
      modifier =
        Modifier
          .padding(top = 10.dp)
          .fillMaxWidth(),
      verticalAlignment = Alignment.CenterVertically,
    ) {
      Surface(
        modifier =
          Modifier
            .width(42.dp)
            .height(4.dp),
        color = MaterialTheme.colorScheme.primary,
        shape = MaterialTheme.shapes.extraSmall,
        content = {},
      )
      Spacer(modifier = Modifier.width(8.dp))
      HorizontalDivider(
        modifier = Modifier.weight(1f),
        color = MaterialTheme.colorScheme.primary.copy(alpha = 0.18f),
      )
    }
  }
}
