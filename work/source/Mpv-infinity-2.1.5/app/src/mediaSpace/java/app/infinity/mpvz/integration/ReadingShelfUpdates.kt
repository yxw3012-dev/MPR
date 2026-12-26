/* SPDX-License-Identifier: AGPL-3.0-or-later */
package app.infinity.mpvz.integration

/** Retain the established stable row IDs, including placeholders for missing books. */
internal fun appendReadingShelfKeys(keys: MutableList<String>, ids: List<String>): Boolean {
  val known = keys.toHashSet()
  var changed = false
  for (id in ids) if (known.add(id)) {
    keys.add(id)
    changed = true
  }
  return changed
}

internal fun changedReadingShelfIds(previous: Map<String, Long>, current: Map<String, Long>): Set<String> =
  current.entries.filter { (id, revision) -> previous[id] != revision }.mapTo(mutableSetOf()) { it.key }

/** Copy the list once for publication; do not rebuild or redecorate unaffected rows. */
internal fun <T> replaceReadingShelfRows(rows: List<T>, replacements: Map<Int,T>): List<T> {
  if (replacements.isEmpty()) return rows
  return rows.toMutableList().apply { replacements.forEach { (index, row) -> this[index] = row } }
}
