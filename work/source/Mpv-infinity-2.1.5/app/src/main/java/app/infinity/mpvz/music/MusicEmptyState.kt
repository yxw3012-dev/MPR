/* SPDX-License-Identifier: AGPL-3.0-or-later */
package app.infinity.mpvz.music

import androidx.compose.foundation.layout.*
import androidx.compose.material3.*
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import app.infinity.mpvz.ui.icons.Icon
import app.infinity.mpvz.ui.icons.Icons

/** Real empty data only; loading, authentication and network failures keep their own states. */
@Composable fun MusicEmptyState(section: String, title: String, modifier: Modifier = Modifier) {
  val icon = when (section) {
    ":recent" -> Icons.RoundedFilled.History
    ":favorite", "liked", "heartbeat" -> Icons.RoundedFilled.Favorite
    ":local", "daily" -> if (section == "daily") Icons.RoundedFilled.CalendarToday else Icons.RoundedFilled.Audiotrack
    "albums", "album", "new" -> Icons.RoundedFilled.NewReleases
    "artists", "artist" -> Icons.RoundedFilled.Person
    "fm" -> Icons.RoundedFilled.PlayCircle
    "cloud", "downloads" -> Icons.RoundedFilled.CloudDownload
    else -> Icons.RoundedFilled.QueueMusic
  }
  val label = when (section) {
    ":recent" -> "暂无播放记录"
    ":favorite", "liked" -> "暂无喜欢的歌曲"
    ":local" -> "暂无本地音乐"
    "my" -> "暂无歌单"
    "sub" -> "暂无收藏歌单"
    "albums" -> "暂无收藏专辑"
    "artists" -> "暂无收藏歌手"
    "new" -> "暂无最新专辑"
    "cloud" -> "暂无云盘歌曲"
    "daily" -> "暂无每日推荐"
    "fm" -> "暂无私人 FM 推荐"
    "heartbeat" -> "暂无心动模式推荐"
    "downloads" -> "暂无已下载歌曲"
    "recommend" -> "暂无推荐歌单"
    "playlist", "album", "artist" -> "暂无歌曲"
    else -> "暂无${title.ifBlank { "歌曲" }}"
  }
  Column(modifier.fillMaxWidth().heightIn(min = 180.dp).padding(24.dp),
    horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.Center) {
    Icon(icon, null, Modifier.size(60.dp), tint = MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = .45f))
    Text(label, Modifier.padding(top = 16.dp), style = MaterialTheme.typography.bodySmall,
      color = MaterialTheme.colorScheme.onSurfaceVariant)
  }
}
