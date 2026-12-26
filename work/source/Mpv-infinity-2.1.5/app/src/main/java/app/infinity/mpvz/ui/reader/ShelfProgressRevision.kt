/* SPDX-License-Identifier: AGPL-3.0-or-later */
package app.infinity.mpvz.ui.reader

/** Only the preferences used to display a shelf row need to invalidate its progress. */
private val shelfProgressFields = setOf(
  "chapter", "chapterTitle", "locator", "fraction", "epubFraction", "pdfPage", "readAt"
)

internal fun shelfProgressBookId(key: String): String? {
  val split = key.lastIndexOf('.')
  if (split <= 0 || key.substring(split + 1) !in shelfProgressFields) return null
  val id = key.substring(0, split)
  return id.takeIf { runCatching { java.util.UUID.fromString(it).toString() == it }.getOrDefault(false) }
}
