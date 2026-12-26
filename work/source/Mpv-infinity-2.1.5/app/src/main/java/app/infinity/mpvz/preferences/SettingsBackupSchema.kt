/*
 * SPDX-License-Identifier: AGPL-3.0-or-later
 */

package app.infinity.mpvz.preferences

import app.infinity.mpvz.domain.anime4k.Anime4KManager
import app.infinity.mpvz.ui.browser.music.MusicSortField
import app.infinity.mpvz.ui.browser.music.MusicSortOrder
import app.infinity.mpvz.ui.browser.music.MusicViewMode
import app.infinity.mpvz.ui.player.AmbientStyle
import app.infinity.mpvz.ui.player.ControlsAnimationStyle
import app.infinity.mpvz.ui.player.Debanding
import app.infinity.mpvz.ui.player.HdrScreenMode
import app.infinity.mpvz.ui.player.NavigationAnimStyle
import app.infinity.mpvz.ui.player.NotificationStyle
import app.infinity.mpvz.ui.player.PlaybackEngineMode
import app.infinity.mpvz.ui.player.PlayerOrientation
import app.infinity.mpvz.ui.player.RepeatMode
import app.infinity.mpvz.ui.player.SingleActionGesture
import app.infinity.mpvz.ui.player.VideoAspect
import app.infinity.mpvz.ui.player.VideoOpenAnimation
import app.infinity.mpvz.ui.player.controls.components.panels.SubtitlesBorderStyle
import app.infinity.mpvz.ui.player.screenshot.ScreenshotFormat
import app.infinity.mpvz.ui.player.ytdlp.YtdlAudioPreference
import app.infinity.mpvz.ui.player.ytdlp.YtdlAudioQuality
import app.infinity.mpvz.ui.player.ytdlp.YtdlCodecPreference
import app.infinity.mpvz.ui.player.ytdlp.YtdlContainerPreference
import app.infinity.mpvz.ui.player.ytdlp.YtdlHdrPreference
import app.infinity.mpvz.ui.player.ytdlp.YtdlPlaylistMode
import app.infinity.mpvz.ui.theme.AppTheme
import app.infinity.mpvz.ui.theme.DarkMode

/**
 * Portable settings only, not a dump of the application's private state.
 *
 * There must be an explicit entry for every new preference before it is backed up.
 * API keys, account/session fields, private-library PIN/recovery and protection state,
 * confirmation bypasses, migration flags, device-bound paths, custom media/config/script
 * data and diagnostics state are intentionally excluded. Existing values of excluded keys
 * are never touched by restore, including when reading older exports that leaked them.
 */
internal object SettingsBackupSchema {
  const val STRING_SET_SEPARATOR = "|||"
  private const val MAX_VALUE_LENGTH = 1_000_000

  private val types = mapOf(
    "ai_auto_translate_languages" to "string",
    "ai_embedded_subtitle_target_language" to "string",
    "ai_embedded_subtitle_translation_provider" to "string",
    "ai_provider" to "string",
    "ai_selected_model" to "string",
    "ai_selected_model_anthropic" to "string",
    "ai_selected_model_groq" to "string",
    "ai_selected_model_openai" to "string",
    "ai_selected_model_opencode" to "string",
    "ai_selected_model_openrouter" to "string",
    "ai_selected_model_together" to "string",
    "ai_stt_language" to "string",
    "ai_stt_model" to "string",
    "ai_stt_provider" to "string",
    "ai_subtitle_generation_output_format" to "string",
    "ambient_style" to "string",
    "anime4k_mode" to "string",
    "anime4k_quality" to "string",
    "app_nav_style" to "string",
    "app_theme" to "string",
    "audio_channels" to "string",
    "audio_player_orientation" to "string",
    "audio_preferred_languages" to "string",
    "audio_visualizer_style" to "string",
    "audiobook_layout_mode" to "string",
    "audiobook_sort_order" to "string",
    "audiobook_sort_type" to "string",
    "bottom_left_controls" to "string",
    "bottom_right_controls" to "string",
    "center_drag_gesture" to "string",
    "controls_anim_style" to "string",
    "custom_intro_keywords" to "string",
    "custom_outro_keywords" to "string",
    "dark_mode" to "string",
    "debanding" to "string",
    "folder_sort_order" to "string",
    "folder_sort_type" to "string",
    "folder_view_folder_layout_mode" to "string",
    "folder_view_mode" to "string",
    "folder_view_video_layout_mode" to "string",
    "hdr_last_selected_mode" to "string",
    "hdr_screen_mode" to "string",
    "intro_segment_provider" to "string",
    "iptv_layout_mode" to "string",
    "jellyfin_layout_mode" to "string",
    "last_video_aspect" to "string",
    "left_double_tap_gesture" to "string",
    "lyrics_target_language" to "string",
    "lyrics_translation_display_mode" to "string",
    "media_layout_mode" to "string",
    "media_library_type" to "string",
    "media_next_gesture" to "string",
    "media_play_gesture" to "string",
    "media_previous_gesture" to "string",
    "media_server_audiobook_source_provider" to "string",
    "media_server_music_source_provider" to "string",
    "mpv_profile" to "string",
    "music_sort_field" to "string",
    "music_sort_order" to "string",
    "music_view_mode" to "string",
    "network_layout_mode" to "string",
    "network_sort_order" to "string",
    "network_sort_type" to "string",
    "notification_style" to "string",
    "online_subtitle_search_mode" to "string",
    "playback_engine" to "string",
    "player_clock_format" to "string",
    "player_controls_theme" to "string",
    "player_orientation" to "string",
    "portrait_bottom_controls" to "string",
    "portrait_playback_controls_position" to "string",
    "repeat_mode" to "string",
    "right_drag_gesture" to "string",
    "screenshot_format" to "string",
    "screenshot_template" to "string",
    "seekbar_style" to "string",
    "sub_border_style" to "string",
    "sub_font" to "string",
    "sub_justify" to "string",
    "sub_preferred_languages" to "string",
    "thumbnail_mode" to "string",
    "thumbnail_quality" to "string",
    "top_left_controls" to "string",
    "top_right_controls" to "string",
    "tree_flatten_depth" to "string",
    "video_open_animation" to "string",
    "video_sort_order" to "string",
    "video_sort_type" to "string",
    "wyzie_ai_subtitles" to "string",
    "wyzie_file" to "string",
    "wyzie_origin" to "string",
    "wyzie_release" to "string",
    "ytdl_audio_preference" to "string",
    "ytdl_audio_quality" to "string",
    "ytdl_codec_preference" to "string",
    "ytdl_container_preference" to "string",
    "ytdl_format_sort" to "string",
    "ytdl_hdr_preference" to "string",
    "ytdl_merge_output_format" to "string",
    "ytdl_playlist_mode" to "string",
    "ytdl_sponsorblock_mark" to "string",
    "ytdl_sponsorblock_remove" to "string",
    "ytdl_subtitle_languages" to "string",
    "ai_automatic_subtitle_font_fallback" to "boolean",
    "ai_enabled" to "boolean",
    "ai_player_subtitle_translation_enabled" to "boolean",
    "ai_realtime_subs_enabled" to "boolean",
    "ai_rename_enabled" to "boolean",
    "ai_subtitle_format_enabled" to "boolean",
    "ai_subtitle_translation_enabled_v2" to "boolean",
    "allow_gestures_in_panels" to "boolean",
    "ambient_battery_saver" to "boolean",
    "ambient_enabled" to "boolean",
    "amoled_mode" to "boolean",
    "anime4k_darken" to "boolean",
    "anime4k_deblur" to "boolean",
    "anime4k_in_4k" to "boolean",
    "anime4k_thin" to "boolean",
    "audio_ambient_mode" to "boolean",
    "audio_drc_enabled" to "boolean",
    "audio_palette_background" to "boolean",
    "audio_pitch_correction" to "boolean",
    "audio_player_background_playback" to "boolean",
    "audio_standby_mode" to "boolean",
    "audio_volume_normalization" to "boolean",
    "audio_wavy_seekbar" to "boolean",
    "auto_crop_black_bars" to "boolean",
    "auto_pip_home_gesture_only" to "boolean",
    "auto_pip_on_navigation" to "boolean",
    "auto_scroll_to_last_played" to "boolean",
    "auto_show_jellyfin_tab" to "boolean",
    "auto_skip_intro" to "boolean",
    "auto_skip_outro" to "boolean",
    "automatic_background_playback" to "boolean",
    "autoplay_after_screen_unlock" to "boolean",
    "autoplay_next_audio" to "boolean",
    "autoplay_next_video" to "boolean",
    "boost_sdr_to_hdr" to "boolean",
    "center_grid_titles" to "boolean",
    "center_vertical_subtitle_position_gesture" to "boolean",
    "close_after_eof" to "boolean",
    "custom_intro_keywords_enabled" to "boolean",
    "custom_outro_keywords_enabled" to "boolean",
    "detect_intro_outro_from_chapters" to "boolean",
    "display_volume_as_percentage" to "boolean",
    "display_volume_on_right" to "boolean",
    "dual_pane_for_tablet" to "boolean",
    "enable_anime4k" to "boolean",
    "enable_center_swipe_up_gesture" to "boolean",
    "enable_hls_proxy" to "boolean",
    "enable_introdb" to "boolean",
    "enable_library_health_report" to "boolean",
    "enable_media_quality_filters" to "boolean",
    "enable_mediainfo_intent" to "boolean",
    "enable_p2p_streaming" to "boolean",
    "enable_recently_played" to "boolean",
    "enable_smart_collections" to "boolean",
    "enable_video_mini_player" to "boolean",
    "enable_watch_statistics" to "boolean",
    "enable_web_stream_link_intents" to "boolean",
    "force_dark_player_buttons_background" to "boolean",
    "gestures_brightness" to "boolean",
    "gpu_next" to "boolean",
    "hdr_screen_output" to "boolean",
    "hide_player_buttons_background" to "boolean",
    "horizontal_swipe_to_seek" to "boolean",
    "include_audio_browser" to "boolean",
    "include_nomedia_folders" to "boolean",
    "include_subtitles_in_snapshot" to "boolean",
    "invert_duration" to "boolean",
    "iptv_manual_grid_columns_enabled" to "boolean",
    "keep_screen_on_when_paused" to "boolean",
    "liquid_glass_surfaces" to "boolean",
    "lyrics_auto_translate" to "boolean",
    "manual_grid_columns_enabled" to "boolean",
    "pan_and_zoom_enabled" to "boolean",
    "pinch_to_zoom_gesture" to "boolean",
    "pinch_to_zoom_subtitles" to "boolean",
    "playlist_mode" to "boolean",
    "playlist_view_mode_list" to "boolean",
    "quick_play_fab_direct" to "boolean",
    "reduce_motion" to "boolean",
    "remember_brightness" to "boolean",
    "remember_video_aspect_per_video" to "boolean",
    "safe_area_window" to "boolean",
    "save_position" to "boolean",
    "screenshot_webp_lossless" to "boolean",
    "separate_folder_video_layout" to "boolean",
    "show_action_feedback_overlay" to "boolean",
    "show_aspect_ratio_overlay" to "boolean",
    "show_audio_visualizer" to "boolean",
    "show_audiobooks_tab" to "boolean",
    "show_brightness_gesture_overlay" to "boolean",
    "show_buffered_range" to "boolean",
    "show_chapter_indicators" to "boolean",
    "show_codec_support_indicator" to "boolean",
    "show_controls_drawer" to "boolean",
    "show_date_chip" to "boolean",
    "show_double_tap_ovals" to "boolean",
    "show_duration_field" to "boolean",
    "show_extension_field" to "boolean",
    "show_folder_path" to "boolean",
    "show_folder_thumbnails" to "boolean",
    "show_framerate_in_resolution" to "boolean",
    "show_hold_speed_overlay" to "boolean",
    "show_home_tab" to "boolean",
    "show_jellyfin_tab" to "boolean",
    "show_loading_circle" to "boolean",
    "show_music_tab" to "boolean",
    "show_navidrome_tab" to "boolean",
    "show_network_tab" to "boolean",
    "show_network_thumbnails" to "boolean",
    "show_playlists_tab" to "boolean",
    "show_progress_bar" to "boolean",
    "show_provider_status_overlay" to "boolean",
    "show_quick_play_fab" to "boolean",
    "show_recents_tab" to "boolean",
    "show_repeat_shuffle_overlay" to "boolean",
    "show_resolution_chip" to "boolean",
    "show_seek_time_while_seeking" to "boolean",
    "show_seekbar_outer_container" to "boolean",
    "show_size_chip" to "boolean",
    "show_streams_tab" to "boolean",
    "show_subtitle_indicator" to "boolean",
    "show_system_navigation_bar" to "boolean",
    "show_system_status_bar" to "boolean",
    "show_total_duration_chip" to "boolean",
    "show_total_size_chip" to "boolean",
    "show_total_videos_chip" to "boolean",
    "show_unplayed_old_video_label" to "boolean",
    "show_video_thumbnails" to "boolean",
    "show_volume_gesture_overlay" to "boolean",
    "show_zoom_level_overlay" to "boolean",
    "shuffle_enabled" to "boolean",
    "sub_auto_enable" to "boolean",
    "sub_autoload_enabled" to "boolean",
    "sub_blend_with_video" to "boolean",
    "sub_bold" to "boolean",
    "sub_italic" to "boolean",
    "sub_override_ass" to "boolean",
    "sub_scale_by_window" to "boolean",
    "swipe_subtitles_invert_direction" to "boolean",
    "swipe_subtitles_to_seek_dialog" to "boolean",
    "tap_thumbnail_to_select" to "boolean",
    "try_hw_dec" to "boolean",
    "unlimited_name_lines" to "boolean",
    "use_precise_seeking" to "boolean",
    "use_single_tap_for_center" to "boolean",
    "use_system_font" to "boolean",
    "use_vulkan" to "boolean",
    "use_wavy_seekbar" to "boolean",
    "use_yuv420p" to "boolean",
    "volume_brightness" to "boolean",
    "wyzie_hi" to "boolean",
    "wyzie_refresh" to "boolean",
    "ytdl_geo_bypass" to "boolean",
    "ytdl_live_from_start" to "boolean",
    "ytdl_prefer_h264" to "boolean",
    "ytdl_show_download_quality_chooser" to "boolean",
    "ytdl_write_auto_subs" to "boolean",
    "ytdl_write_subs" to "boolean",
    "ambient_blur_samples" to "int",
    "audio_delay_default" to "int",
    "audio_standby_delay_seconds" to "int",
    "audio_volume_boost_cap" to "int",
    "custom_skip_duration" to "int",
    "deband_grain" to "int",
    "deband_iterations" to "int",
    "deband_range" to "int",
    "deband_threshold" to "int",
    "double_tap_seek_area_width" to "int",
    "double_tap_to_seek_duration" to "int",
    "enabled_stats_page" to "int",
    "filter_brightness" to "int",
    "filter_contrast" to "int",
    "filter_gamma" to "int",
    "filter_hue" to "int",
    "filter_saturation" to "int",
    "filter_sharpness" to "int",
    "folder_grid_columns_landscape" to "int",
    "folder_grid_columns_portrait" to "int",
    "iptv_grid_columns_landscape" to "int",
    "iptv_grid_columns_portrait" to "int",
    "minimum_audio_duration_seconds" to "int",
    "music_cover_art_size" to "int",
    "player_time_to_disappear" to "int",
    "screenshot_png_compression" to "int",
    "screenshot_quality" to "int",
    "sub_border_size" to "int",
    "sub_color_bg" to "int",
    "sub_color_border" to "int",
    "sub_color_shadow" to "int",
    "sub_color_text" to "int",
    "sub_default_delay" to "int",
    "sub_font_size" to "int",
    "sub_pos" to "int",
    "sub_shadow_offset" to "int",
    "unplayed_old_video_days" to "int",
    "video_grid_columns_landscape" to "int",
    "video_grid_columns_portrait" to "int",
    "watched_threshold" to "int",
    "ytdl_max_fps" to "int",
    "ytdl_quality" to "int",
    "ambient_fade_curve" to "float",
    "ambient_glow_intensity" to "float",
    "ambient_max_radius" to "float",
    "ambient_opacity" to "float",
    "ambient_sat_boost" to "float",
    "ambient_vignette_strength" to "float",
    "ambient_warmth" to "float",
    "animation_speed" to "float",
    "default_brightness" to "float",
    "default_speed" to "float",
    "default_video_zoom" to "float",
    "hold_for_multiple_speed" to "float",
    "horizontal_swipe_sensitivity" to "float",
    "last_custom_aspect_ratio" to "float",
    "sub_default_speed" to "float",
    "sub_scale" to "float",
    "thumbnail_frame_position" to "float",
    "custom_aspect_ratios" to "stringSet",
    "default_speed_presets" to "stringSet",
    "hidden_folder_marker_names" to "stringSet",
    "subdl_languages" to "stringSet",
    "subtitle_hub_sources" to "stringSet",
    "wyzie_encodings" to "stringSet",
    "wyzie_formats" to "stringSet",
    "wyzie_sources" to "stringSet",
  )

  fun isPortable(key: String): Boolean = key in types

  // A legacy backup may contain unknown/protected keys; skip those even if malformed.
  // Invalid portable records fail closed before any write is attempted.
  fun decode(key: String, type: String?, value: String?): Any? {
    val expected = types[key] ?: return null
    require(type == expected && value != null && value.length <= MAX_VALUE_LENGTH) {
      "Invalid preference type or missing value: $key"
    }
    val raw = requireNotNull(value)
    val decoded: Any? = when (expected) {
      "string" -> raw.takeIf { validString(key, it) }
      "int" -> raw.toIntOrNull()?.takeIf { validInt(key, it) }
      "long" -> raw.toLongOrNull()
      "float" -> raw.toFloatOrNull()?.takeIf { it.isFinite() && validFloat(key, it) }
      "boolean" -> when (raw) {
        "true" -> true
        "false" -> false
        else -> null
      }
      "stringSet" -> if (raw.isEmpty()) emptySet<String>()
        else raw.split(STRING_SET_SEPARATOR)
          .takeIf { items -> items.none { it.isEmpty() } }?.toSet()
      else -> null
    }
    return requireNotNull(decoded) { "Invalid preference value: $key" }
  }

  /** Keep the same XML type names as older exports. Do not serialize invalid local values. */
  fun canExport(key: String, value: Any): Boolean {
    val type = types[key] ?: return false
    val raw = when (value) {
      is String -> if (type == "string") value else return false
      is Int -> if (type == "int") value.toString() else return false
      is Long -> if (type == "long") value.toString() else return false
      is Float -> if (type == "float") value.toString() else return false
      is Boolean -> if (type == "boolean") value.toString() else return false
      is Set<*> -> {
        if (type != "stringSet" || value.any { it !is String || it.isEmpty() || STRING_SET_SEPARATOR in it }) {
          return false
        }
        value.joinToString(STRING_SET_SEPARATOR)
      }
      else -> return false
    }
    return runCatching { decode(key, type, raw) == value }.getOrDefault(false)
  }

  private fun validString(key: String, value: String): Boolean =
    when (key) {
      "notification_style" -> NotificationStyle.entries.any { it.name == value }
      "ai_provider", "ai_stt_provider" -> AiProvider.entries.any { it.name == value }
      "dark_mode" -> DarkMode.entries.any { it.name == value }
      "app_theme" -> AppTheme.entries.any { it.name == value }
      "seekbar_style" -> SeekbarStyle.entries.any { it.name == value }
      "player_controls_theme" -> PlayerControlsTheme.entries.any { it.name == value }
      "portrait_playback_controls_position" -> PortraitPlaybackControlsPosition.entries.any { it.name == value }
      "audio_channels" -> AudioChannels.entries.any { it.name == value }
      "audio_visualizer_style" -> AudioVisualizerStyle.entries.any { it.name == value }
      "audio_player_orientation" -> AudioPlayerOrientation.entries.any { it.name == value }
      "lyrics_translation_display_mode" -> LyricsTranslationDisplayMode.entries.any { it.name == value }
      "folder_sort_type" -> FolderSortType.entries.any { it.name == value }
      "folder_sort_order", "video_sort_order", "network_sort_order", "audiobook_sort_order" -> SortOrder.entries.any { it.name == value }
      "video_sort_type" -> VideoSortType.entries.any { it.name == value }
      "music_view_mode" -> MusicViewMode.entries.any { it.name == value }
      "music_sort_field" -> MusicSortField.entries.any { it.name == value }
      "music_sort_order" -> MusicSortOrder.entries.any { it.name == value }
      "network_sort_type" -> NetworkSortType.entries.any { it.name == value }
      "network_layout_mode", "jellyfin_layout_mode", "audiobook_layout_mode", "iptv_layout_mode", "media_layout_mode", "folder_view_folder_layout_mode", "folder_view_video_layout_mode" -> MediaLayoutMode.entries.any { it.name == value }
      "audiobook_sort_type" -> AudiobookSortType.entries.any { it.name == value }
      "folder_view_mode" -> FolderViewMode.entries.any { it.name == value }
      "thumbnail_mode" -> ThumbnailMode.entries.any { it.name == value }
      "thumbnail_quality" -> ThumbnailQuality.entries.any { it.name == value }
      "tree_flatten_depth" -> TreeFlattenDepth.entries.any { it.name == value }
      "media_library_type" -> MediaLibraryType.entries.any { it.name == value }
      "playback_engine" -> PlaybackEngineMode.entries.any { it.name == value }
      "hdr_screen_mode", "hdr_last_selected_mode" -> HdrScreenMode.entries.any { it.name == value }
      "debanding" -> Debanding.entries.any { it.name == value }
      "anime4k_quality" -> Anime4KManager.Quality.entries.any { it.name == value }
      "left_double_tap_gesture", "center_drag_gesture", "right_drag_gesture", "media_previous_gesture", "media_play_gesture", "media_next_gesture" -> SingleActionGesture.entries.any { it.name == value }
      "media_server_music_source_provider" -> MusicSourceProvider.entries.any { it.name == value }
      "media_server_audiobook_source_provider" -> AudiobookSourceProvider.entries.any { it.name == value }
      "player_orientation" -> PlayerOrientation.entries.any { it.name == value }
      "last_video_aspect" -> VideoAspect.entries.any { it.name == value }
      "player_clock_format" -> PlayerClockFormat.entries.any { it.name == value }
      "screenshot_format" -> ScreenshotFormat.entries.any { it.name == value }
      "intro_segment_provider" -> IntroSegmentProvider.entries.any { it.name == value }
      "repeat_mode" -> RepeatMode.entries.any { it.name == value }
      "ambient_style" -> AmbientStyle.entries.any { it.name == value }
      "controls_anim_style" -> ControlsAnimationStyle.entries.any { it.name == value }
      "video_open_animation" -> VideoOpenAnimation.entries.any { it.name == value }
      "app_nav_style" -> NavigationAnimStyle.entries.any { it.name == value }
      "sub_border_style" -> SubtitlesBorderStyle.entries.any { it.name == value }
      "sub_justify" -> SubtitleJustification.entries.any { it.name == value }
      "ytdl_codec_preference" -> YtdlCodecPreference.entries.any { it.name == value }
      "ytdl_hdr_preference" -> YtdlHdrPreference.entries.any { it.name == value }
      "ytdl_container_preference" -> YtdlContainerPreference.entries.any { it.name == value }
      "ytdl_audio_preference" -> YtdlAudioPreference.entries.any { it.name == value }
      "ytdl_audio_quality" -> YtdlAudioQuality.entries.any { it.name == value }
      "ytdl_playlist_mode" -> YtdlPlaylistMode.entries.any { it.name == value }
      // Legacy values are interpreted by getOnlineSubtitleSearchMode().
      "online_subtitle_search_mode" -> value in setOf(
        "HYBRID", "HYBRID_SEQUENTIAL", "HYBRID_PARALLEL", "WYZIE", "SUBHUB",
        "MPV_INFINITY_SUBTITLE_HUB",
      )
      else -> true
    }

  private fun validInt(key: String, value: Int): Boolean =
    when (key) {
      "folder_grid_columns_portrait", "folder_grid_columns_landscape",
      "video_grid_columns_portrait", "video_grid_columns_landscape",
      "iptv_grid_columns_portrait", "iptv_grid_columns_landscape" -> value in 1..8
      "screenshot_quality" -> value in 1..100
      "screenshot_png_compression" -> value in 0..9
      "audio_volume_boost_cap" -> value in 0..200
      "ambient_blur_samples" -> value in 1..128
      "double_tap_to_seek_duration", "player_time_to_disappear", "custom_skip_duration" -> value > 0
      else -> true
    }

  private fun validFloat(key: String, value: Float): Boolean =
    when (key) {
      "animation_speed", "default_speed", "sub_default_speed", "sub_scale" -> value > 0f
      "thumbnail_frame_position" -> value in 0f..100f
      else -> true
    }

  /**
   * Stages each recognized record in memory. A duplicate portable key is corrupt/ambiguous;
   * callers must complete parsing and validation of the entire document before committing.
   */
  class PendingPreferences {
    private val pending = linkedMapOf<String, Any>()
    private var invalid = false

    fun add(key: String, type: String?, value: String?): Boolean {
      check(!invalid) { "Settings backup has already failed validation" }
      try {
        val decoded = decode(key, type, value) ?: return false
        require(key !in pending) { "Duplicate preference: $key" }
        pending[key] = decoded
        return true
      } catch (e: IllegalArgumentException) {
        invalid = true
        throw e
      }
    }

    fun values(): Map<String, Any> {
      check(!invalid) { "Settings backup has failed validation" }
      return pending.toMap()
    }
  }
}
