package com.mediaspace.prototype

/** Keep navigation labels readable rather than forcing a fixed grid into narrow panes. */
object MprLayoutPolicy {
  fun useColumns(availableWidthDp: Float, count: Int, minColumnDp: Float, gapDp: Float, fontScale: Float): Boolean {
    if (!availableWidthDp.isFinite() || !fontScale.isFinite() || count < 1 || fontScale <= 0f) return false
    val needed = count * minColumnDp * fontScale.coerceAtLeast(1f) + (count - 1) * gapDp
    return availableWidthDp >= needed
  }

  /** The compact transport needs three non-overlapping 48dp targets and a readable metadata column. */
  fun useHomePlayerColumns(availableWidthDp: Float, fontScale: Float): Boolean {
    if (!availableWidthDp.isFinite() || !fontScale.isFinite() || fontScale <= 0f) return false
    val metadataWidth = maxOf(144f, 128f * fontScale.coerceAtLeast(1f))
    return availableWidthDp >= metadataWidth + 120f + 24f + 12f
  }

  /** Measure real glyph widths at each candidate size (including Android font scaling). */
  fun fittedHeadingSize(maxSize: Int, availablePx: Int, measurePx: (Int) -> Int): Int {
    val ceiling = maxSize.coerceAtLeast(1)
    var low = 1
    var high = ceiling
    var best = 1
    while (low <= high) {
      val middle = low + (high - low) / 2
      if (measurePx(middle) <= availablePx) {
        best = middle
        low = middle + 1
      } else high = middle - 1
    }
    return best
  }
}
