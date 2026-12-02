package com.mediaspace.prototype

import androidx.compose.runtime.*
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.padding
import androidx.compose.ui.unit.dp
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.semantics.clearAndSetSemantics
import kotlinx.coroutines.flow.StateFlow

data class ReadingItem(
  val id: Int,
  val key: String,
  val title: String,
  val author: String = "",
  val cover: String? = null,
  val progress: Float = 0f,
  val location: String = "未读",
  val present: Boolean = true,
  val lastReadAt: Long = 0,
  val format: String = "",
)
data class ReadingImportResult(val added:Int,val existing:Int,val failures:List<Pair<String,String>>,
  val keys:Set<String>,val category:Int?,val cancelled:Boolean)
data class ReadingSnapshot(val books:List<ReadingItem> = emptyList(),val busy:Boolean=false,val error:String?=null,val initialized:Boolean=false,val progress:Float=0f,val categoryImports:Set<String> = emptySet(),val importResult:ReadingImportResult?=null)
interface ReadingBackend {
  val state:StateFlow<ReadingSnapshot>
  fun importBooks(uris:List<String>, categoryId:Int? = null)
  fun acknowledgeCategoryImports(applied:Set<String>)
  fun cancelImport()
  fun open(id:Int)
  fun refresh()
  fun settings()
  fun clearError()
}
internal val LocalReadingBackend=staticCompositionLocalOf<ReadingBackend?>{null}
@Composable internal fun ReadingCover(book:ReadingBook,modifier:androidx.compose.ui.Modifier,label:String?=book.title){
  if(book.key.isEmpty())MediaImage(book.cover,modifier,label,fit=true)
  else {val bitmap=localArtwork(book.coverPath)
    if(bitmap!=null)androidx.compose.foundation.Image(bitmap.asImageBitmap(),label,modifier,contentScale=androidx.compose.ui.layout.ContentScale.Fit)
    else androidx.compose.foundation.layout.Box(modifier.background(androidx.compose.ui.graphics.Color(0xFFF2F0EB)).padding(12.dp),contentAlignment=androidx.compose.ui.Alignment.Center){
      val titleModifier=if(label==null)androidx.compose.ui.Modifier.clearAndSetSemantics{} else androidx.compose.ui.Modifier
      MusicLabel(book.title,titleModifier,size=15,line=24,maxLines=5)
    }
  }
}



@Composable internal fun readingCoverRatio(book:ReadingBook):Float {
  val bitmap=localArtwork(book.coverPath)
  return bitmap?.let{(it.width.toFloat()/it.height.coerceAtLeast(1)).coerceIn(.2f,2f)}?:.71f
}
