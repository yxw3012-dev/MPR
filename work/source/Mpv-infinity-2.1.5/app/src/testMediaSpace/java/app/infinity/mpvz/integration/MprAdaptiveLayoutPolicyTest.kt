package app.infinity.mpvz.integration

import com.mediaspace.prototype.MprLayoutPolicy
import com.mediaspace.prototype.MprGlyph
import app.infinity.mpvz.ui.preferences.*
import app.infinity.mpvz.music.MusicSettingsDetailScreen
import org.junit.Assert.*
import org.junit.Test

class MprAdaptiveLayoutPolicyTest {
  @Test fun homeNavigationStacksAtNarrowWidthOrLargeText() {
    assertTrue(MprLayoutPolicy.useColumns(312f,2,128f,24f,1f))
    assertFalse(MprLayoutPolicy.useColumns(252f,2,128f,24f,1f))
    assertFalse(MprLayoutPolicy.useColumns(312f,2,128f,24f,1.4f))
    assertTrue(MprLayoutPolicy.useColumns(392f,2,128f,24f,1.4f))
    assertFalse(MprLayoutPolicy.useColumns(Float.NaN,2,128f,24f,1f))
  }
  @Test fun moduleStripStacksInsteadOfClippingLabels() {
    assertTrue(MprLayoutPolicy.useColumns(312f,3,86f,12f,1f))
    assertFalse(MprLayoutPolicy.useColumns(260f,3,86f,12f,1f))
    assertFalse(MprLayoutPolicy.useColumns(312f,3,86f,12f,1.3f))
    assertTrue(MprLayoutPolicy.useColumns(360f,3,86f,12f,1.3f))
  }
  @Test fun homePlayerStacksOnlyWhenMetadataAndControlsNeedRoom() {
    assertTrue(MprLayoutPolicy.useHomePlayerColumns(312f,1f))
    assertTrue(MprLayoutPolicy.useHomePlayerColumns(300f,1f))
    assertFalse(MprLayoutPolicy.useHomePlayerColumns(299f,1f))
    assertFalse(MprLayoutPolicy.useHomePlayerColumns(312f,1.5f))
    assertTrue(MprLayoutPolicy.useHomePlayerColumns(392f,1.5f))
    assertFalse(MprLayoutPolicy.useHomePlayerColumns(Float.NaN,1f))
  }
  @Test fun distinctSettingsDestinationsUseDistinctGlyphs() {
    val screens = listOf(
      AccentPreferencesScreen, AppearancePreferencesScreen, AudioPreferencesScreen,
      SettingsCategoryScreen(SettingsCategory.LIBRARY), AdvancedSettingsScreen(AdvancedSettingsSection.NETWORK),
      SettingsCategoryScreen(SettingsCategory.DATA), AboutScreen, SettingsCategoryScreen(SettingsCategory.ADVANCED),
      MusicSettingsDetailScreen(3), MusicSettingsDetailScreen(0), MusicSettingsDetailScreen(1),
      MusicSettingsDetailScreen(2), MusicSettingsDetailScreen(4), PlayerPreferencesScreen,
      SubtitlesPreferencesScreen, GesturePreferencesScreen, PlayerControlsPreferencesScreen,
      DecoderPreferencesScreen, CodecCapabilitiesScreen, ExtraFeaturesScreen, AiIntegrationScreen,
      AdvancedSettingsScreen(AdvancedSettingsSection.LOGGING), AdvancedSettingsScreen(AdvancedSettingsSection.LANGUAGE),
      AdvancedSettingsScreen(AdvancedSettingsSection.BACKUP), AdvancedSettingsScreen(AdvancedSettingsSection.MPV),
      AdvancedSettingsScreen(AdvancedSettingsSection.DATA), AdvancedSettingsScreen(AdvancedSettingsSection.STORAGE)
    )
    val glyphs = screens.map(::mprSettingsGlyph)
    assertEquals(glyphs.size, glyphs.toSet().size)
    assertEquals(MprGlyph.ACCOUNT,mprSettingsGlyph(MusicSettingsDetailScreen(3)))
    assertEquals(MprGlyph.NETWORK,mprSettingsGlyph(AdvancedSettingsScreen(AdvancedSettingsSection.NETWORK)))
  }
  @Test fun editorialAccentTextAndMarksMeetContrastOnPaper() {
    com.mediaspace.prototype.MprDesign.presets.forEach { (_, accent) ->
      assertTrue(com.mediaspace.prototype.MprDesign.contrast(com.mediaspace.prototype.MprDesign.readableAccent(accent), -1) >= 4.5)
      assertTrue(com.mediaspace.prototype.MprDesign.contrast(com.mediaspace.prototype.MprDesign.visibleAccent(accent), -1) >= 3.0)
    }
    assertTrue(com.mediaspace.prototype.MprDesign.contrast(0xFF666666.toInt(), -1) >= 4.5)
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
