/* SPDX-License-Identifier: AGPL-3.0-or-later */
package app.infinity.mpvz.ui.player

/** Parse only a real filename, never the dots in a host/port or an internal transport token. */
internal fun audioContainerFromPath(path: String): String {
  val value = path.substringBefore('?').substringBefore('#')
  val filename = value.substringAfterLast('/').substringAfterLast('\\')
  val ext = filename.substringAfterLast('.', "").lowercase(java.util.Locale.ROOT)
  return ext.takeIf { it in setOf("mp3","mp2","m4a","aac","ogg","oga","opus","flac","alac","wav","wave","aif","aiff","ape","wma","wv","tak","tta","dsf","dff","mka","mp4","webm","caf","amr") }
    ?.uppercase(java.util.Locale.ROOT).orEmpty()
}

internal fun audioLocationLabel(path: String): String {
  val host = runCatching { java.net.URI(path).host }.getOrNull()
  return if (path.startsWith("lxmusic://") || host in setOf("127.0.0.1", "localhost", "::1")) "在线音乐（本地转发）" else path
}
