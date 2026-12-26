package app.infinity.mpvz.ui.preferences

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.material3.*
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import app.infinity.mpvz.BuildConfig
import com.mediaspace.prototype.mprVisibleAccent
import com.mediaspace.prototype.MprDesign

/** Editorial settings header that preserves the caller's back button, actions and content insets. */
@OptIn(ExperimentalMaterial3Api::class)
@Composable internal fun MprSettingsTopBar(
  title: @Composable () -> Unit,
  modifier: Modifier = Modifier,
  navigationIcon: @Composable () -> Unit = {},
  actions: @Composable RowScope.() -> Unit = {},
  colors: TopAppBarColors = TopAppBarDefaults.topAppBarColors(),
) {
  if (!BuildConfig.MEDIA_SPACE_INTEGRATION) {
    TopAppBar(title=title, modifier=modifier, navigationIcon=navigationIcon, actions=actions, colors=colors)
    return
  }
  Column(modifier.fillMaxWidth().background(MaterialTheme.colorScheme.surface).windowInsetsPadding(TopAppBarDefaults.windowInsets)) {
    Row(Modifier.fillMaxWidth().padding(horizontal=MprDesign.s8), verticalAlignment=Alignment.CenterVertically) {
      navigationIcon()
      Spacer(Modifier.weight(1f))
      actions()
    }
    Box(Modifier.fillMaxWidth().padding(horizontal=MprDesign.s24,vertical=MprDesign.s8).semantics{heading()}) {
      // Keep editorial titles ink; accent is used by the underline and interactive controls.
      MaterialTheme(colorScheme=MaterialTheme.colorScheme.copy(primary=MprDesign.ink)) {
        ProvideTextStyle(MaterialTheme.typography.titleLarge) { title() }
      }
    }
    Row(Modifier.fillMaxWidth().padding(horizontal=MprDesign.s24), verticalAlignment=Alignment.CenterVertically) {
      Box(Modifier.width(MprDesign.s32).height(MprDesign.ruleWidth).background(mprVisibleAccent()))
      HorizontalDivider(Modifier.weight(1f), thickness=MprDesign.ruleWidth, color=MaterialTheme.colorScheme.outlineVariant)
    }
  }
}
