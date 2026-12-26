package app.infinity.mpvz.preferences

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test

class SettingsBackupSchemaTest {
  @Test
  fun protectedAndUnknownFieldsAreNeverExportedOrImported() {
    val keys = listOf(
      "ai_opencode_api_key", "ai_groq_api_key", "ai_openai_api_key",
      "ai_anthropic_api_key", "ai_openrouter_api_key", "ai_together_api_key",
      "ai_embedded_subtitle_translation_api_key", "ai_embedded_subtitle_translation_endpoint",
      "subdl_api_key", "betaseries_api_key", "jimaku_api_key",
      "subsource_api_key", "subs_ro_api_key", "subx_api_key", "wyzie_api_key",
      "seerr_api_key", "seerr_is_logged_in", "seerr_user_permissions",
      "secure_folder_pin_hash", "secure_folder_pin_salt", "secure_folder_security_question",
      "secure_folder_security_answer_hash", "secure_folder_security_answer_salt",
      "private_library_protection_enabled", "private_library_screenshot_protection",
      "secure_folder_biometric_enabled", "secure_folder_entry_hidden",
      "secure_folder_dont_ask_delete", "secure_folder_dont_ask_restore",
      "secure_folder_dont_ask_move", "secure_folder_dont_ask_hide_entry_point",
      "mediaspace_capture_default_off_v1", "onboarding_completed",
      "ytdl_proxy", "ytdl_cookies_file", "mpv.conf", "input.conf",
      "custom_buttons_json", "custom_themes", "download_location_path",
      "delete_folder_all_contents", "future_unknown_account_state",
    )
    keys.forEach { key ->
      assertFalse(key, SettingsBackupSchema.isPortable(key))
      assertFalse(key, SettingsBackupSchema.canExport(key, "fixture"))
      assertFalse(key, SettingsBackupSchema.canExport(key, false))
      assertNull(key, SettingsBackupSchema.decode(key, "string", "fixture"))
      assertNull(key, SettingsBackupSchema.decode(key, "boolean", "false"))
      assertNull(key, SettingsBackupSchema.decode(key, null, null))
    }
  }

  @Test
  fun legacyProtectedFieldsAreIgnoredWithoutBlockingPortableRestore() {
    val pending = SettingsBackupSchema.PendingPreferences()
    assertTrue(pending.add("amoled_mode", "boolean", "true"))
    assertFalse(pending.add("private_library_protection_enabled", "boolean", "false"))
    assertFalse(pending.add("secure_folder_pin_hash", "string", "fixture"))
    assertFalse(pending.add("ai_openai_api_key", null, null))
    assertTrue(pending.add("subdl_languages", "stringSet", "zh|||en"))
    assertEquals(
      mapOf("amoled_mode" to true, "subdl_languages" to setOf("zh", "en")),
      pending.values(),
    )
  }

  @Test
  fun legitimateValuesRoundTripWithoutTypeCoercion() {
    assertTrue(SettingsBackupSchema.canExport("amoled_mode", false))
    assertTrue(SettingsBackupSchema.canExport("audio_volume_boost_cap", 32))
    assertTrue(SettingsBackupSchema.canExport("animation_speed", 1.25f))
    assertTrue(SettingsBackupSchema.canExport("dark_mode", "System"))
    assertTrue(SettingsBackupSchema.canExport("subdl_languages", setOf("zh", "en")))
    assertTrue(SettingsBackupSchema.canExport("subdl_languages", emptySet<String>()))
    assertEquals(false, SettingsBackupSchema.decode("amoled_mode", "boolean", "false"))
    assertEquals(32, SettingsBackupSchema.decode("audio_volume_boost_cap", "int", "32"))
    assertEquals(1.25f, SettingsBackupSchema.decode("animation_speed", "float", "1.25"))
    assertEquals("System", SettingsBackupSchema.decode("dark_mode", "string", "System"))
    assertEquals(emptySet<String>(), SettingsBackupSchema.decode("subdl_languages", "stringSet", ""))
    assertEquals(
      "HYBRID_SEQUENTIAL",
      SettingsBackupSchema.decode("online_subtitle_search_mode", "string", "HYBRID_SEQUENTIAL"),
    )
  }

  @Test
  fun corruptedPortableTypesAndValuesCannotSilentlyBecomeDefaults() {
    listOf(
      Triple("amoled_mode", "boolean", "yes"),
      Triple("amoled_mode", "string", "true"),
      Triple("amoled_mode", "boolean", ""),
      Triple("audio_volume_boost_cap", "int", "999999999999"),
      Triple("audio_volume_boost_cap", "int", "not-an-int"),
      Triple("audio_volume_boost_cap", "int", "201"),
      Triple("animation_speed", "float", "NaN"),
      Triple("animation_speed", "float", "Infinity"),
      Triple("animation_speed", "float", "0"),
      Triple("dark_mode", "string", "not-a-mode"),
      Triple("subdl_languages", "stringSet", "zh||||||en"),
      Triple("folder_grid_columns_portrait", "int", "0"),
    ).forEach { (key, type, raw) ->
      rejects<IllegalArgumentException> { SettingsBackupSchema.decode(key, type, raw) }
    }
    rejects<IllegalArgumentException> { SettingsBackupSchema.decode("amoled_mode", "boolean", null) }
    rejects<IllegalArgumentException> { SettingsBackupSchema.decode("amoled_mode", null, "true") }
    assertFalse(SettingsBackupSchema.canExport("amoled_mode", "false"))
    assertFalse(SettingsBackupSchema.canExport("animation_speed", Float.NaN))
    assertFalse(SettingsBackupSchema.canExport("dark_mode", "not-a-mode"))
    assertFalse(SettingsBackupSchema.canExport("subdl_languages", setOf("zh|||en")))
    assertFalse(SettingsBackupSchema.canExport("subdl_languages", setOf(123)))
  }

  @Test
  fun invalidLaterRecordOrDuplicateInvalidatesWholePendingBatch() {
    val invalid = SettingsBackupSchema.PendingPreferences()
    invalid.add("amoled_mode", "boolean", "true")
    rejects<IllegalArgumentException> { invalid.add("animation_speed", "float", "bad") }
    rejects<IllegalStateException> { invalid.values() }

    val duplicate = SettingsBackupSchema.PendingPreferences()
    duplicate.add("amoled_mode", "boolean", "true")
    rejects<IllegalArgumentException> { duplicate.add("amoled_mode", "boolean", "false") }
    rejects<IllegalStateException> { duplicate.values() }
  }

  private inline fun <reified T : Throwable> rejects(block: () -> Unit) {
    try {
      block()
      fail("Expected ${T::class.java.simpleName}")
    } catch (e: Throwable) {
      if (e !is T) throw e
    }
  }
}
