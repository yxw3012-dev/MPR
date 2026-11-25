/* SPDX-License-Identifier: AGPL-3.0-or-later */
package app.infinity.mpvz.music

import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit

/** Preserve the three-context cap, reserving capacity for foreground playback. */
internal class MusicRuntimeGate {
  private val all = Semaphore(3)
  private val background = Semaphore(2)
  suspend fun <T> withSlot(playback: Boolean, block: suspend () -> T): T =
    if (playback) all.withPermit { block() }
    else background.withPermit { all.withPermit { block() } }
}
