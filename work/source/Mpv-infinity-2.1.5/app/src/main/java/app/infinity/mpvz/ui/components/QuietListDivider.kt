/* SPDX-License-Identifier: AGPL-3.0-or-later */
package app.infinity.mpvz.ui.components

import androidx.compose.foundation.layout.*
import androidx.compose.material3.*
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp

@Composable fun QuietListDivider() {
  HorizontalDivider(Modifier.fillMaxWidth().padding(horizontal = 24.dp), thickness = .5.dp,
    color = MaterialTheme.colorScheme.onSurface.copy(alpha = .055f))
}
