/* SPDX-License-Identifier: AGPL-3.0-or-later */
package app.infinity.mpvz.music

/** Short-lived ordering hints only: no credentials, URLs, persistent bans or quality changes. */
internal class MusicResolutionHealth(private val now: () -> Long = System::currentTimeMillis) {
  private val failedUntil = mutableMapOf<String, Long>()
  private val preferred = mutableMapOf<String, String>()
  @Synchronized fun clear() { failedUntil.clear();preferred.clear() }
  @Synchronized fun available(key: String) = (failedUntil[key] ?: 0) <= now()
  @Synchronized fun failed(key: String) { if (failedUntil.size > 128) failedUntil.clear(); failedUntil[key] = now() + 60_000 }
  @Synchronized fun recovered(key: String) { failedUntil.remove(key) }
  @Synchronized fun succeeded(platform: String, source: String) { failedUntil.remove("$platform:$source"); preferred[platform] = source }
  @Synchronized fun ordered(platform: String, ids: List<String>): List<String> = ids.sortedWith(
    compareBy<String> { !available("$platform:$it") }.thenBy { it != preferred[platform] })
}
