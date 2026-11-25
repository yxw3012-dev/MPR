/* SPDX-License-Identifier: AGPL-3.0-or-later */
package app.infinity.mpvz.ui.reader

import android.graphics.Bitmap
import android.graphics.Color
import android.graphics.Matrix
import android.graphics.pdf.PdfRenderer
import android.os.ParcelFileDescriptor
import androidx.compose.foundation.Image
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.calculateZoom
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.unit.dp
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.foundation.text.KeyboardOptions
import app.infinity.mpvz.presentation.Screen
import app.infinity.mpvz.ui.icons.Icon
import app.infinity.mpvz.ui.icons.Icons
import app.infinity.mpvz.ui.utils.LocalBackStack
import app.infinity.mpvz.ui.utils.popSafely
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.debounce
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.serialization.Serializable
import java.io.File
import java.util.UUID

internal class PdfHandle(file: File) : java.io.Closeable {
  private val descriptor = ParcelFileDescriptor.open(file, ParcelFileDescriptor.MODE_READ_ONLY)
  private val renderer = try {
    PdfRenderer(descriptor)
  } catch (error: Exception) {
    descriptor.close()
    throw error
  }
  private val mutex = Mutex()
  val count = renderer.pageCount

  suspend fun pageAspectRatio(index: Int): Float = withContext(Dispatchers.IO) {
    mutex.withLock {
      renderer.openPage(index).use { page -> page.width.toFloat() / page.height.coerceAtLeast(1) }
    }
  }

  suspend fun renderRegion(
    index: Int,
    pageWidth: Int,
    pageHeight: Int,
    left: Int,
    top: Int,
    width: Int,
    height: Int,
  ): Bitmap = withContext(Dispatchers.IO) {
    mutex.withLock {
      renderer.openPage(index).use { page ->
        val transform = Matrix().apply {
          setScale(pageWidth.toFloat() / page.width, pageHeight.toFloat() / page.height)
          postTranslate(-left.toFloat(), -top.toFloat())
        }
        val bitmap = Bitmap.createBitmap(width, height, Bitmap.Config.ARGB_8888)
        bitmap.eraseColor(Color.WHITE)
        try {
          page.render(bitmap, null, transform, PdfRenderer.Page.RENDER_MODE_FOR_DISPLAY)
          ensureActive()
          bitmap
        } catch (error: Exception) {
          bitmap.recycle()
          throw error
        }
      }
    }
  }

  suspend fun render(index:Int,width:Int):Bitmap=withContext(Dispatchers.IO){mutex.withLock{
    renderer.openPage(index).use{page->
      val w=width.coerceIn(200,1800);val h=(w.toLong()*page.height/page.width).coerceIn(1,6000).toInt()
      val bitmap=Bitmap.createBitmap(w,h,Bitmap.Config.ARGB_8888);bitmap.eraseColor(Color.WHITE)
      try{page.render(bitmap,null,null,PdfRenderer.Page.RENDER_MODE_FOR_DISPLAY);ensureActive();bitmap}
      catch(e:Exception){bitmap.recycle();throw e}
    }
  }}
  suspend fun release(){mutex.withLock{renderer.close();descriptor.close()}}
  override fun close(){renderer.close();descriptor.close()}
}

@Serializable data class PdfReaderScreen(val bookId:String):Screen{
  @OptIn(ExperimentalMaterial3Api::class,FlowPreview::class)
  @Composable override fun Content(){
    require(UUID.fromString(bookId).toString()==bookId)
    val context=LocalContext.current;val stack=LocalBackStack.current;val scope=rememberCoroutineScope()
    val prefs=remember{context.getSharedPreferences("text_reader_v1",0)}
    var pdf by remember(bookId){mutableStateOf<PdfHandle?>(null)};var error by remember{mutableStateOf<String?>(null)}
    var zoom by remember{mutableFloatStateOf(1f)};var jump by remember{mutableStateOf(false)};var pageText by remember{mutableStateOf("")}
    val file=remember(bookId){File(context.filesDir,"text_books/$bookId/source.pdf")}
    val list=rememberLazyListState(initialFirstVisibleItemIndex=prefs.getInt("$bookId.pdfPage",0).coerceAtLeast(0),initialFirstVisibleItemScrollOffset=prefs.getInt("$bookId.pdfOffset",0).coerceAtLeast(0))
    var owned by remember{mutableStateOf<PdfHandle?>(null)}
    LaunchedEffect(bookId){try{val opened=withContext(Dispatchers.IO){PdfHandle(file)};owned=opened;pdf=opened}catch(e:CancellationException){throw e}catch(_:Exception){error="无法打开 PDF，文件可能已损坏或需要密码"}}
    fun save(){prefs.edit().putInt("$bookId.pdfPage",list.firstVisibleItemIndex).putInt("$bookId.pdfOffset",list.firstVisibleItemScrollOffset).putLong("$bookId.readAt",System.currentTimeMillis()).apply()}
    LaunchedEffect(list){snapshotFlow{list.firstVisibleItemIndex to list.firstVisibleItemScrollOffset}.distinctUntilChanged().debounce(400).collect{save()}}
    DisposableEffect(bookId){onDispose{save();val old=owned;owned=null;pdf=null;if(old!=null)CoroutineScope(Dispatchers.IO).launch{old.release()}}}
    val current=pdf
    Scaffold(topBar={TopAppBar(title={Text(app.infinity.mpvz.ui.library.LibraryMetadata.get(context).name("book",bookId,"PDF 阅读"),maxLines=1,overflow=TextOverflow.Ellipsis)},navigationIcon={IconButton(onClick={stack.popSafely()}){Icon(Icons.RoundedFilled.ArrowBack,"返回书架")}},actions={TextButton(enabled=current!=null,onClick={pageText=(list.firstVisibleItemIndex+1).toString();jump=true}){Text("跳页")}})},bottomBar={Surface{Row(Modifier.fillMaxWidth().navigationBarsPadding().padding(horizontal=8.dp),verticalAlignment=Alignment.CenterVertically,horizontalArrangement=Arrangement.SpaceBetween){
      TextButton(enabled=current!=null&&list.firstVisibleItemIndex>0,onClick={scope.launch{list.scrollToItem((list.firstVisibleItemIndex-1).coerceAtLeast(0))}}){Text("上一页")}
      TextButton(enabled=zoom>1f,onClick={zoom=(zoom-.25f).coerceAtLeast(1f)}){Text("−")}
      Text("${if(current==null)0 else list.firstVisibleItemIndex+1} / ${current?.count?:0}",style=MaterialTheme.typography.labelMedium)
      TextButton(enabled=zoom<3f,onClick={zoom=(zoom+.25f).coerceAtMost(3f)}){Text("＋")}
      TextButton(enabled=current!=null&&list.firstVisibleItemIndex<current.count-1,onClick={scope.launch{list.scrollToItem(list.firstVisibleItemIndex+1)}}){Text("下一页")}
    }}}){padding->
      BoxWithConstraints(Modifier.fillMaxSize().padding(padding)){
        val viewport=maxWidth;val pixels=with(LocalDensity.current){(viewport*zoom).roundToPx()}.coerceAtMost(1800)
        if(current!=null){
          Box(Modifier.fillMaxSize().horizontalScroll(rememberScrollState()).pointerInput(bookId){awaitEachGesture{
            do{val event=awaitPointerEvent();if(event.changes.count{it.pressed}>=2){val factor=event.calculateZoom();if(factor.isFinite()){zoom=(zoom*factor).coerceIn(1f,3f);event.changes.forEach{it.consume()}}}}while(event.changes.any{it.pressed})
          }}){
            LazyColumn(state=list,modifier=Modifier.width(viewport*zoom).fillMaxHeight(),contentPadding=PaddingValues(vertical=8.dp)){
              items(current.count,key={it}){index->PdfPage(current,index,pixels,Modifier.width(viewport*zoom))}
            }
          }
        }else if(error!=null)Text(error.orEmpty(),Modifier.align(Alignment.Center).padding(24.dp),color=MaterialTheme.colorScheme.error)
        else CircularProgressIndicator(Modifier.align(Alignment.Center))
      }
    }
    if(jump&&current!=null)AlertDialog(onDismissRequest={jump=false},title={Text("跳转到页码")},text={OutlinedTextField(value=pageText,onValueChange={pageText=it.filter(Char::isDigit).take(6)},label={Text("1–${current.count}")},keyboardOptions=KeyboardOptions(keyboardType=KeyboardType.Number),singleLine=true)},confirmButton={TextButton(enabled=pageText.toIntOrNull() in 1..current.count,onClick={val index=(pageText.toInt()-1).coerceIn(0,current.count-1);jump=false;scope.launch{list.scrollToItem(index)}}){Text("跳转")}},dismissButton={TextButton(onClick={jump=false}){Text("取消")}})
  }
}

@Composable private fun PdfPage(pdf:PdfHandle,index:Int,width:Int,modifier:Modifier){
  var bitmap by remember(pdf,index){mutableStateOf<Bitmap?>(null)};var failed by remember(pdf,index){mutableStateOf(false)}
  LaunchedEffect(pdf,index,width){try{if(bitmap!=null)delay(120);bitmap=pdf.render(index,width);failed=false}catch(e:CancellationException){throw e}catch(_:Exception){failed=true}}
  // Leave bitmap reclamation to GC; Compose may still draw the previous frame after disposal.
  Column(modifier.padding(bottom=12.dp),horizontalAlignment=Alignment.CenterHorizontally){
    val image=bitmap
    if(image!=null)Image(image.asImageBitmap(),contentDescription="第 ${index+1} 页",modifier=Modifier.fillMaxWidth().aspectRatio(image.width.toFloat()/image.height))
    else Box(Modifier.fillMaxWidth().height(360.dp),contentAlignment=Alignment.Center){if(failed)Text("此页无法显示")else CircularProgressIndicator()}
    Text("${index+1}",Modifier.padding(4.dp),style=MaterialTheme.typography.labelSmall,color=MaterialTheme.colorScheme.onSurfaceVariant)
  }
}
