package app.infinity.mpvz.integration

import android.os.ParcelFileDescriptor
import android.util.Log
import io.legere.pdfiumandroid.PdfiumCore
import java.io.File

internal data class PdfOutlineEntry(val title: String, val page: Int, val depth: Int)

internal fun readPdfOutline(file: File, pageCount: Int): List<PdfOutlineEntry> {
  try {
    val core = PdfiumCore()
    val descriptor = ParcelFileDescriptor.open(file, ParcelFileDescriptor.MODE_READ_ONLY)
    val document = try {
      core.newDocument(descriptor)
    } catch (failure: Throwable) {
      descriptor.close()
      throw failure
    }
    document.use {
      val pending = ArrayDeque(document.getTableOfContents().map { it to 0 })
      return buildList {
        while (pending.isNotEmpty()) {
          val (entry, depth) = pending.removeFirst()
          val title = entry.title?.takeIf(String::isNotBlank)
          val hasDestination = entry.pageIdx >= 0 && entry.pageIdx < pageCount
          if (title != null && hasDestination) {
            add(PdfOutlineEntry(title, entry.pageIdx.toInt(), depth))
          }
          val childDepth = if (title != null && hasDestination) depth + 1 else depth
          entry.children.asReversed().forEach { pending.addFirst(it to childDepth) }
        }
      }
    }
  } catch (failure: Exception) {
    Log.w("ReadingActivity", "Unable to read PDF outline", failure)
  } catch (failure: LinkageError) {
    Log.w("ReadingActivity", "PDF outline engine unavailable", failure)
  }
  return emptyList()
}
