package app.infinity.mpvz.integration

import androidx.compose.ui.graphics.Color
import app.infinity.mpvz.ui.preferences.*
import com.mediaspace.prototype.MprDesign
import com.mediaspace.prototype.MprModule
import org.junit.Assert.*
import org.junit.Test

class MprDesignPolicyTest {
  @Test fun presetsAndCustomColorsArePersistableOpaqueArgb() {
    assertEquals("#C8432B", MprDesign.formatAccent(MprDesign.defaultAccent))
    assertEquals(listOf("#C8432B","#2B4C7E","#6B7F4E","#D9A441","#000000"), MprDesign.presets.map{MprDesign.formatAccent(it.second)})
    for ((_,color) in MprDesign.presets) assertEquals(color, MprDesign.parseAccent(MprDesign.formatAccent(color)) ?: error("Invalid preset"))
    assertEquals(0xFF12AB34.toInt(),MprDesign.parseAccent(" #12ab34 ") ?: error("Invalid custom color"))
    assertNull(MprDesign.parseAccent("#123"))
    assertNull(MprDesign.parseAccent("12345678"))
    assertNull(MprDesign.parseAccent("not a color"))
  }
  @Test fun selectedColorsRemainReadableEvenForVeryLightCustomColor() {
    val colors=MprDesign.presets.map{it.second}+listOf(0xFFFFFFFF.toInt(),0xFFF0F0F0.toInt(),0xFF123456.toInt())
    for(color in colors) {
      assertTrue(MprDesign.contrast(MprDesign.readableAccent(color),-1)>=4.5)
      assertTrue(MprDesign.contrast(MprDesign.visibleAccent(color),-1)>=3.0)
      assertTrue(MprDesign.contrast(color,MprDesign.foreground(color))>=4.5)
    }
    assertTrue(MprDesign.contrast(0xFF666666.toInt(),-1)>=4.5)
    assertTrue(MprDesign.contrast(0xFF6B6B6B.toInt(),-1)>=4.5)
  }
  @Test fun sourceModuleIsExplicitAndUnknownOriginsAreNotFaked() {
    assertEquals(MprModule.MUSIC,MprModule.fromSource("MUSIC"))
    assertEquals(MprModule.PHOTOS,MprModule.fromSource("PHOTOS"))
    assertEquals(MprModule.READING,MprModule.fromSource("READING"))
    assertNull(MprModule.fromSource(null))
    assertNull(MprModule.fromSource("unknown"))
    val moduleRoutes=moduleSettingsDestinations().map{it.screen}
    assertEquals(listOf(SettingsCategoryScreen(SettingsCategory.MUSIC),SettingsCategoryScreen(SettingsCategory.ALBUM),
      SettingsCategoryScreen(SettingsCategory.READING)),moduleRoutes)
  }
  @Test fun advancedGroupingRetainsAllPreviouslyAvailableDestinations() {
    val sections=advancedMprSettingsSections(Color.Black)
    assertEquals(listOf("PLAYBACK","DIAGNOSTICS","EXPERIMENTAL","SYSTEM"),sections.map{it.title})
    val routes=sections.flatMap{it.items}.map{it.screen}
    assertEquals(9,routes.size)
    assertEquals(9,routes.distinct().size)
    assertTrue(routes.contains(DecoderPreferencesScreen))
    assertTrue(routes.contains(AdvancedSettingsScreen(AdvancedSettingsSection.MPV)))
    assertTrue(routes.contains(ExtraFeaturesScreen))
    assertTrue(routes.contains(CodecCapabilitiesScreen))
    assertTrue(routes.contains(AdvancedSettingsScreen(AdvancedSettingsSection.LOGGING)))
    assertTrue(routes.contains(AiIntegrationScreen))
    assertTrue(routes.contains(AdvancedSettingsScreen(AdvancedSettingsSection.LANGUAGE)))
    assertTrue(routes.contains(AdvancedSettingsScreen(AdvancedSettingsSection.BACKUP)))
    assertTrue(routes.contains(AdvancedSettingsScreen(AdvancedSettingsSection.STORAGE)))
  }
}
