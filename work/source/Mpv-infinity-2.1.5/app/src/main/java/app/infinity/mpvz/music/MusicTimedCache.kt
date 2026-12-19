/* SPDX-License-Identifier: AGPL-3.0-or-later */
package app.infinity.mpvz.music

/** Successful metadata only. TTL uses a monotonic clock, and access never extends the TTL. */
internal class MusicTimedCache<K, V>(
  private val capacity: Int,
  private val ttlMillis: Long,
  private val now: () -> Long = { System.nanoTime() / 1_000_000 },
) {
  private var generation = 0L
  @Synchronized fun revision() = generation
  private val entries = LinkedHashMap<K, Pair<Long, V>>(16, .75f, true)
  @Synchronized fun get(key: K, onExpired: () -> Unit = {}): V? {
    val entry = entries[key] ?: return null
    if (now() - entry.first < ttlMillis) return entry.second
    entries.remove(key)
    onExpired()
    return null
  }
  @Synchronized fun put(key: K, value: V, revision: Long? = null) {
    if (revision != null && revision != generation) return
    entries[key] = now() to value
    while (entries.size > capacity) entries.remove(entries.keys.first())
  }
  @Synchronized fun remove(key: K, expected: V) {
    if (entries[key]?.second === expected) entries.remove(key)
  }
  @Synchronized fun clear() { generation++; entries.clear() }
}
