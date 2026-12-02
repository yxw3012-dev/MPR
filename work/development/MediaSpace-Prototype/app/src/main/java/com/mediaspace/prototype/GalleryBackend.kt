package com.mediaspace.prototype

import android.graphics.Bitmap
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.runtime.*
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asImageBitmap
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.distinctUntilChanged

data class GalleryMedia(val id:Int,val uri:String,val name:String,val video:Boolean,val timestamp:Long,val seconds:Int=0,val folder:String="",val present:Boolean=true,val importedAt:Long=timestamp)
data class GalleryAlbumInfo(val id:Int,val name:String,val members:List<Int>,val parentId:Int?=null)
data class GallerySystemRequest(val token:String,val sender:android.content.IntentSender?=null,val restoreFolder:Boolean=false,val initialFolder:String?=null)
private val noGalleryRequests=kotlinx.coroutines.flow.MutableStateFlow<GallerySystemRequest?>(null)
data class GalleryImportProgress(val current:Int,val total:Int)
data class GallerySnapshot(val media:List<GalleryMedia> = emptyList(),val loading:Boolean=false,val error:String?=null,val initialized:Boolean=false,val albums:List<GalleryAlbumInfo> = emptyList())
private val noGalleryImportProgress=kotlinx.coroutines.flow.MutableStateFlow<GalleryImportProgress?>(null)
data class GalleryImportReport(
  val imported: Int,
  val duplicates: Int,
  val failed: Map<String, String>,
  val changed: List<String>,
  val originalsKept: Boolean,
  val missingCopies: Map<String, String> = emptyMap(),
  val recovered: Int = 0,
  val recoveryConflicts: List<String> = emptyList(),
) {
  fun afterRetry(result: GalleryImportReport) = copy(
    imported = imported + result.imported,
    duplicates = duplicates + result.duplicates,
    failed = result.failed,
    changed = changed + result.changed,
    originalsKept = originalsKept || result.originalsKept,
    missingCopies = missingCopies + result.missingCopies,
  )
}
private val noImportReport = kotlinx.coroutines.flow.MutableStateFlow<GalleryImportReport?>(null)
interface GalleryBackend {
  val importReport: StateFlow<GalleryImportReport?> get() = noImportReport
  fun dismissImportReport() {}
  fun recoverMissingCopies() {}
  fun retryFailedImports(removeOriginal: Boolean) {}
  val state:StateFlow<GallerySnapshot>
  val importProgress:StateFlow<GalleryImportProgress?> get()=noGalleryImportProgress
  val managesLibrary:Boolean get()=false
  val privateMode:Boolean get()=false
  val libraryKey:String get()="gallery_connected_v1"
  val systemRequests:StateFlow<GallerySystemRequest?> get()=noGalleryRequests
  fun resolveSystemRequest(token:String,allowed:Boolean,folder:String?=null){}
  fun importDocuments(uris:List<String>,removeOriginal:Boolean){importDocuments(uris)}
  fun createAlbum(name:String,parentId:Int?=null):Int?=null
  fun moveAlbums(ids:Set<Int>,target:Int?){}
  fun deleteAlbums(ids:Set<Int>){}
  fun renameAlbum(id:Int,name:String):Boolean=false
  fun deleteAlbum(id:Int){}
  fun moveItems(ids:Set<Int>,album:Int?){}
  fun deleteItems(ids:Set<Int>,restore:Boolean){}
  fun refresh()
  fun importDocuments(uris:List<String>)
  fun cachedThumbnail(id:Int,size:Int):Bitmap?=null
  suspend fun thumbnail(id:Int,size:Int):Bitmap?
  fun openVideo(id:Int)
  fun openPrivate()
  fun openSettings()
  fun clearError()
}
internal class GalleryConnection(val backend:GalleryBackend,val pick:()->Unit,val scan:()->Unit)
internal val LocalGalleryConnection=staticCompositionLocalOf<GalleryConnection?>{null}

@Composable internal fun ConnectedGalleryRoot(backend:GalleryBackend?,systemHost:Boolean=true,interactiveEnabled:Boolean=true,content:@Composable ()->Unit){
  if(backend==null){content();return}
  var choosingRetry by remember { mutableStateOf(false) }
  var importUris by remember{mutableStateOf(emptyList<String>())}
  val picker=rememberLauncherForActivityResult(ActivityResultContracts.OpenMultipleDocuments()){val uris=it.map{uri->uri.toString()};if(backend.managesLibrary)importUris=uris else backend.importDocuments(uris)}
  if(systemHost)GallerySystemPermissions(backend)
  val progress by backend.importProgress.collectAsStateWithLifecycle()
  progress?.takeIf { interactiveEnabled }?.let { current ->
    androidx.compose.material3.AlertDialog(
      onDismissRequest = {},
      properties = androidx.compose.ui.window.DialogProperties(dismissOnBackPress = false, dismissOnClickOutside = false),
      title = { androidx.compose.material3.Text("正在导入文件") },
      text = {
        androidx.compose.foundation.layout.Column {
          androidx.compose.material3.Text("正在处理第 ${current.current} 项，共 ${current.total} 项")
          androidx.compose.material3.LinearProgressIndicator(progress = { (current.current - 1).toFloat() / current.total })
        }
      },
      confirmButton = {},
    )
  }
  val report by backend.importReport.collectAsStateWithLifecycle()
  val busy by remember(backend) { backend.state.map { it.loading }.distinctUntilChanged() }.collectAsStateWithLifecycle(backend.state.value.loading)
  report?.takeIf { interactiveEnabled && !choosingRetry && !busy && progress == null }?.let { result ->
    val retry = result.failed.isNotEmpty()
    MediaDialog(
      "导入结果", "已导入 ${result.imported} 项，已在库中 ${result.duplicates} 项。" + if (result.recovered > 0) "已从原图恢复 ${result.recovered} 项。" else "",
      backend::dismissImportReport, if (retry) "重试失败项" else "完成",
      {
        if (retry) choosingRetry = true else backend.dismissImportReport()
      }, secondary = if (result.missingCopies.isNotEmpty()) "从原图恢复" else null,
      onSecondary = backend::recoverMissingCopies, showCancel = retry,
    ) {
      if (result.missingCopies.isNotEmpty()) MusicLabel("以下库内副本丢失。可从原图恢复到原相册，设备原件会保留。")
      result.missingCopies.values.forEach { MusicLabel(it, maxLines = 2) }
      if (retry) MusicLabel("以下 ${result.failed.size} 项未导入，可检查文件和读取权限后重试。")
      result.failed.values.forEach { MusicLabel(it, maxLines = 2) }
      if (result.recoveryConflicts.isNotEmpty()) MusicLabel("以下原图与旧副本的校验记录不同。请选回原图，或把新版另存后导入。")
      result.recoveryConflicts.forEach { MusicLabel(it, maxLines = 2) }
      if (result.changed.isNotEmpty()) MusicLabel("以下文件已有库内版本，原件内容已更改。要保留两个版本，请将新版另存后导入。")
      result.changed.forEach { MusicLabel(it, maxLines = 2) }
      if (result.originalsKept) MusicLabel("部分原件未删除，请检查授权或文件是否已更改。")
    }
  }
  if ((choosingRetry || importUris.isNotEmpty()) && interactiveEnabled) {
    fun importSelection(removeOriginal: Boolean) {
      if (choosingRetry) {
        choosingRetry = false
        backend.retryFailedImports(removeOriginal)
        return
      }
      val uris = importUris
      importUris = emptyList()
      backend.importDocuments(uris, removeOriginal)
    }
    MediaDialog(
      "导入文件", "MPR 会在库内创建副本。可以保留设备原件，也可以在副本校验成功后删除原件。",
      { importUris = emptyList(); choosingRetry = false }, "保留原件", { importSelection(false) },
      secondary = "删除原件", onSecondary = { importSelection(true) },
    ) {}
  }
  val connection=remember(backend){GalleryConnection(backend,{picker.launch(arrayOf("image/*","video/*"))},{picker.launch(arrayOf("image/*","video/*"))})}
  CompositionLocalProvider(LocalGalleryConnection provides connection,content=content)
}

@Composable internal fun galleryImages(assets:List<Int>,size:Int=256,firstScreen:List<Int> = emptyList(),onFirstScreenReady:(()->Unit)?=null):Map<Int,ImageBitmap>{
  val backend=LocalGalleryConnection.current?.backend
  val resources=androidx.compose.ui.platform.LocalContext.current.resources
  val snapshot=backend?.state?.collectAsState()?.value
  val available=assets.filter{it>=0||snapshot?.media?.getOrNull(-it-1)?.present==true}
  val cached=remember(available,backend,size,snapshot?.media){
    available.distinct().mapNotNull { asset ->
      if(asset>=0) null else backend?.cachedThumbnail(-asset-1,size)?.let { asset to it.asImageBitmap() }
    }.toMap()
  }
  val notifyReady by rememberUpdatedState(onFirstScreenReady)
  val images by produceState<Map<Int,ImageBitmap>>(cached,available,backend,size,cached,firstScreen){
    value=value.filterKeys{it in available}+cached
    val missing=available.distinct().filterNot(value::containsKey)
    suspend fun loadGroup(group:List<Int>){
      val result=withContext(Dispatchers.IO){
      val loaded=mutableMapOf<Int,ImageBitmap>()
      group.chunked(4).forEach{batch->loaded+=coroutineScope{batch.map{asset->async{
        val bitmap=if(asset<0)backend?.thumbnail(-asset-1,size)else android.graphics.BitmapFactory.decodeResource(resources,asset)
        asset to bitmap?.asImageBitmap()
      }}.awaitAll().mapNotNull{(id,image)->image?.let{id to it}}.toMap()}}
        loaded
      }
      value=value+result
    }
    val priority=firstScreen.toSet()
    if(onFirstScreenReady!=null){
      loadGroup(missing.filter{it in priority})
      notifyReady?.invoke()
    }
    missing.filterNot{it in priority}.chunked(if(backend?.privateMode==true)24 else 4).forEach{loadGroup(it)}
  }
  return images+cached
}



@Composable fun GallerySystemPermissions(backend:GalleryBackend,enabled:Boolean=true){
  val request by backend.systemRequests.collectAsState()
  var launched by androidx.compose.runtime.saveable.rememberSaveable{mutableStateOf<String?>(null)}
  val sender=rememberLauncherForActivityResult(ActivityResultContracts.StartIntentSenderForResult()){result->launched?.let{backend.resolveSystemRequest(it,result.resultCode==android.app.Activity.RESULT_OK)}}
  val folder=rememberLauncherForActivityResult(ActivityResultContracts.OpenDocumentTree()){uri->launched?.let{backend.resolveSystemRequest(it,uri!=null,uri?.toString())}}
  LaunchedEffect(request?.token,enabled){val current=request?:return@LaunchedEffect;if(!enabled||launched==current.token)return@LaunchedEffect;launched=current.token
    if(current.restoreFolder)folder.launch(current.initialFolder?.let(android.net.Uri::parse))else current.sender?.let{sender.launch(androidx.activity.result.IntentSenderRequest.Builder(it).build())}
  }
}
@Composable fun PrivateGalleryHost(backend:GalleryBackend,unlocked:Boolean,locked:@Composable ()->Unit,onBack:()->Unit){
  val galleryState = androidx.compose.runtime.saveable.rememberSaveableStateHolder()
  val entrance = Modifier.fillMaxSize().moduleReveal(unlocked,animate=true)
  GallerySystemPermissions(backend,unlocked)
  ConnectedGalleryRoot(backend,systemHost=false,interactiveEnabled=unlocked){
    if(!unlocked)locked()else androidx.compose.material3.MaterialTheme(colorScheme=androidx.compose.material3.lightColorScheme(primary=androidx.compose.ui.graphics.Color.Black,surface=androidx.compose.ui.graphics.Color.White)){
      galleryState.SaveableStateProvider(backend.libraryKey) {
        Box(entrance) {
          MediaStateHost(includeReading=false){CompositionLocalProvider(LocalModuleNavigation provides remember{ModuleNavigation()},LocalModuleActive provides true,LocalMusicEntranceReady provides true){GalleryModule(privateMode=true,onRootBack=onBack)}}
        }
      }
    }
  }
}
