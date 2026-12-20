/* SPDX-License-Identifier: AGPL-3.0-or-later */
package app.infinity.mpvz.music

import org.junit.Assert.assertEquals
import org.junit.Test

/** Labeled, deliberately difficult pairs. This is a regression corpus, not a sample of listener traffic. */
class MusicMatchCorpusTest {
  @Test fun unsafeSubstitutionsRemainBlocked() {
    val source = OnlineSong("wy", "1", "晨光", "甲、乙", duration = 180)
    val row = source.copy(platform = "tx")
    assertEquals(false, MusicRecordingMatch.plugin(source, row.copy(artist = "甲"), true).accepted)
    assertEquals(false, MusicRecordingMatch.recording(source.copy(duration = 0), row).accepted)
    assertEquals(null, MusicRecordingMatch.best(source, listOf(row, row.copy(id = "2")), null))
    for ((a, b) in listOf("加速" to "慢速", "DJ" to "Remix", "伴奏" to "纯音乐", "日语版" to "国语版")) {
      val label = "甲、乙《晨光》 $b"
      assertEquals(false, MusicRecordingMatch.video(source.copy(title = "晨光 $a"), label, label, 180.0).accepted)
    }
    assertEquals(false, MusicRecordingMatch.video(source.copy(duration = 0), "晨光", "甲、乙 晨光", 600.0).accepted)
    assertEquals(emptyList<Any>(), MusicAlternativeMatch.descriptionSegments("00:75 歌曲\n03:30 片尾", 300.0))
  }

  @Test fun compareIdentitiesAndVersions() {
    val errors = mutableListOf<String>()
    classify { type, name, expected, actual ->
      if (expected != actual) errors += "$type $name"
    }
    assertEquals(emptyList<String>(), errors)
  }

  internal fun classify(record: (String, String, Boolean, Boolean) -> Unit) {
    fun track(id: String, accept: Boolean, leftTitle: String, leftArtist: String, rightTitle: String,
              rightArtist: String, seconds: Double = 185.0) {
      record("catalog", id, accept, MusicRecordingMatch.matches(
        leftTitle, leftArtist, 185.0, rightTitle, rightArtist, seconds, 8.0))
    }
    fun video(id: String, accept: Boolean, title: String, artist: String, label: String,
              seconds: Double = 185.0, context: String = label) {
      val song = OnlineSong("tx", "sample", title, artist, duration = 185)
      record("video", id, accept, MusicAlternativeMatch.matches(song, label, context, seconds))
    }
    track("exact", true, "海边灯塔", "洛宁", "海边灯塔", "洛宁")
    track("nfkc", true, "Ｄａｗｎ", "Lay", "DAWN", "lay")
    track("spacing", true, "Sea-bird", "Bay", "Sea bird", "Bay", 180.0)
    track("artists_order", true, "Dawn", "Arlo、Li", "Dawn", "Li & Arlo")
    track("feature", true, "Dawn", "Arlo feat. Li", "Dawn", "Li / Arlo")
    track("official", true, "Dawn", "Arlo", "Dawn (Official Audio)", "Arlo")
    track("same_live", true, "Dawn (Live)", "Arlo", "Dawn - Live", "Arlo")
    track("missing_artist", false, "海边灯塔", "洛宁", "海边灯塔", "")
    track("unknown_time", false, "海边灯塔", "洛宁", "海边灯塔", "洛宁", 0.0)
    track("duration", false, "Dawn", "Lay", "Dawn", "Lay", 212.0)
    track("wrong_artist", false, "Dawn", "Lay", "Dawn", "Clay")
    track("missing_guest", false, "Dawn", "Arlo、Li", "Dawn", "Arlo")
    track("fused_artist", false, "Dawn", "A & B", "Dawn", "AB")
    track("remix", false, "Dawn", "Arlo", "Dawn (Remix)", "Arlo")
    track("instrumental", false, "Dawn", "Arlo", "Dawn - 伴奏", "Arlo")
    track("missing_live", false, "Dawn (Live)", "Arlo", "Dawn", "Arlo")

    video("publisher", true, "海边灯塔", "洛宁", "洛宁《海边灯塔》官方MV")
    video("literal_live", true, "Live Again", "Rian", "Rian - Live Again")
    video("substring_live", true, "Alive", "Rian", "Rian - Alive")
    video("substring_demo", true, "Demons", "Imagine Dragons", "Imagine Dragons - Demons")
    video("substring_cover", true, "Discover", "Rian", "Rian - Discover")
    video("punctuated", true, "Sea Bird", "Andy Li", "Andy Li - Sea-Bird (Lyrics)")
    video("single_token", true, "海", "洛宁", "洛宁《海》")
    video("chapter", true, "海边灯塔", "洛宁、云森", "P03 海边灯塔", context = "云森洛宁合作曲集 P03 海边灯塔")
    video("native_script", true, "夜航", "洛宁", "洛宁 - 夜航")
    video("guest", true, "Dawn", "Arlo ft. Li", "Li & Arlo - Dawn")
    video("mixed_script", true, "夜航", "Arlo", "【歌词】Arlo《夜航》")
    video("live", true, "海边灯塔 Live", "洛宁", "洛宁《海边灯塔 Live》")
    video("different_title", false, "海边灯塔", "洛宁", "洛宁《雨夜小巷》")
    video("extended_title", false, "海边灯塔", "洛宁", "洛宁《海边灯塔旁》")
    video("short_title", false, "海", "洛宁", "洛宁《海边灯塔》")
    video("part_of_word", false, "One", "Arlo", "Arlo - Someone")
    video("extended_english", false, "Sun", "Arlo", "Arlo - Sun Moon")
    video("other_artist", false, "夜航", "洛宁", "岳川《夜航》")
    video("artist_in_word", false, "Dawn", "Ann", "Hannah - Dawn")
    video("artist_in_title", false, "Dear Sam", "Sam", "Rita - Dear Sam")
    video("missing_guest", false, "Dawn", "Arlo、Li", "Arlo - Dawn")
    video("cover", false, "海边灯塔", "洛宁", "洛宁《海边灯塔》翻唱")
    video("cover_en", false, "Dawn", "Arlo", "Arlo - Dawn (Piano Cover)")
    video("acoustic", false, "Dawn", "Arlo", "Arlo - Dawn Acoustic")
    video("live_add", false, "海边灯塔", "洛宁", "洛宁《海边灯塔》演唱会")
    video("mix", false, "海边灯塔", "洛宁", "洛宁《海边灯塔》混剪")
    video("sped_up", false, "Dawn", "Arlo", "Arlo - Dawn (Sped Up)")
    video("analysis", false, "海边灯塔", "洛宁", "教你弹奏洛宁的《海边灯塔》")
    video("clip", false, "海边灯塔", "洛宁", "洛宁《海边灯塔》片段")
    video("short_time", false, "夜航", "洛宁", "洛宁《夜航》", 30.0)
    video("full_collection", false, "夜航", "洛宁", "洛宁《夜航》合集", 2400.0)
    video("unknown_time", false, "夜航", "洛宁", "洛宁《夜航》", 0.0)
  }
}
