package app.infinity.mpvz.integration

import android.Manifest
import android.content.ContentUris
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.database.ContentObserver
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.ImageDecoder
import android.media.MediaMetadataRetriever
import android.net.Uri
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.provider.MediaStore
import android.provider.OpenableColumns
import android.util.LruCache
import android.util.Size
import androidx.core.content.ContextCompat
import com.mediaspace.prototype.*
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.*
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.sync.withPermit
import org.json.JSONArray
import org.json.JSONObject

/** Stable handles are never reused; saved album members cannot silently become another file. */
class GalleryRepository private constructor(private val app:Context):GalleryBackend {
  companion object {
    @Volatile private var instance:GalleryRepository?=null
    fun get(context:Context)=instance?:synchronized(this){instance?:GalleryRepository(context.applicationContext).also{instance=it}}
  }
  private val scope=CoroutineScope(SupervisorJob()+Dispatchers.IO)
  private val prefs=app.getSharedPreferences("mediaspace_gallery_v1",0)
  private val mutex=Mutex()
  private val mutable=MutableStateFlow(GallerySnapshot())
  override val state=mutable.asStateFlow()
  private val slots=mutableListOf<GalleryMedia>()
  private var scan:Job?=null
  private val permits=Semaphore(4)
  private val images=object:LruCache<String,Bitmap>(32*1024*1024){override fun sizeOf(key:String,value:Bitmap)=value.allocationByteCount}
  var videoLauncher:((GalleryMedia)->Unit)?=null
  var privateLauncher:(()->Unit)?=null
  var settingsLauncher:(()->Unit)?=null
  private val observer=object:ContentObserver(Handler(Looper.getMainLooper())){override fun onChange(selfChange:Boolean){refresh()}}
  init {
    scope.launch{mutex.withLock{
      runCatching{val rows=JSONArray(prefs.getString("catalog","[]"));repeat(rows.length()){val r=rows.getJSONObject(it)
        slots.add(GalleryMedia(slots.size,r.getString("uri"),r.getString("name"),r.optBoolean("video"),r.optLong("time"),r.optInt("seconds"),r.optString("folder"),false))}}
      mutable.value=GallerySnapshot(slots.toList(),initialized=false)
    };refresh()}
    app.contentResolver.registerContentObserver(MediaStore.Images.Media.EXTERNAL_CONTENT_URI,true,observer)
    app.contentResolver.registerContentObserver(MediaStore.Video.Media.EXTERNAL_CONTENT_URI,true,observer)
  }
  private fun allowed(video:Boolean):Boolean {
    fun granted(name:String)=ContextCompat.checkSelfPermission(app,name)==PackageManager.PERMISSION_GRANTED
    return if(Build.VERSION.SDK_INT>=33)granted(if(video)Manifest.permission.READ_MEDIA_VIDEO else Manifest.permission.READ_MEDIA_IMAGES)||
      Build.VERSION.SDK_INT>=34&&granted(Manifest.permission.READ_MEDIA_VISUAL_USER_SELECTED)
    else granted(Manifest.permission.READ_EXTERNAL_STORAGE)
  }
  @Synchronized override fun refresh(){
    scan?.cancel()
    scan=scope.launch{delay(300);mutex.withLock{
      mutable.update{it.copy(loading=true)}
      try{
        val found=linkedMapOf<String,GalleryMedia>()
        for(video in listOf(false,true))if(allowed(video)){
          val collection=if(video)MediaStore.Video.Media.EXTERNAL_CONTENT_URI else MediaStore.Images.Media.EXTERNAL_CONTENT_URI
          val columns=listOf("_id","_display_name","datetaken","date_added","bucket_display_name")+if(video)listOf("duration")else emptyList()
          app.contentResolver.query(collection,columns.toTypedArray(),null,null,"date_added DESC")?.use{cursor->
            while(cursor.moveToNext()){
              currentCoroutineContext().ensureActive()
              val uri=ContentUris.withAppendedId(collection,cursor.getLong(0)).toString()
              found[uri]=GalleryMedia(0,uri,cursor.getString(1).orEmpty(),video,cursor.getLong(2).takeIf{it>0}?:cursor.getLong(3)*1000,
                if(video)(cursor.getLong(5)/1000).toInt()else 0,cursor.getString(4).orEmpty())
            }
          }
        }
        // Persisted document grants work without broad photo-library permission.
        slots.filter{Uri.parse(it.uri).authority!="media"}.forEach{old->
          document(Uri.parse(old.uri))?.let{found[it.uri]=it}
        }
        merge(found.values.toList(),replace=true)
        mutable.value=GallerySnapshot(slots.toList(),initialized=true)
      }catch(e:CancellationException){mutable.update{it.copy(loading=false)};throw e}
      catch(_:Exception){mutable.update{it.copy(loading=false,error="相册读取失败，请检查照片和视频权限后重试")}}
    }}
  }
  private fun document(uri:Uri):GalleryMedia?=try{
    val mime=app.contentResolver.getType(uri).orEmpty()
    if(!mime.startsWith("image/")&&!mime.startsWith("video/"))null else {
      var name=uri.lastPathSegment.orEmpty();var modified=0L
      app.contentResolver.query(uri,null,null,null,null)?.use{c->if(c.moveToFirst()){
        c.getColumnIndex(OpenableColumns.DISPLAY_NAME).takeIf{it>=0}?.let{name=c.getString(it)}
        c.getColumnIndex("last_modified").takeIf{it>=0}?.let{modified=c.getLong(it)}
      }}
      app.contentResolver.openAssetFileDescriptor(uri,"r")?.use{}
      val video=mime.startsWith("video/")
      var seconds=0
      if(video)runCatching{MediaMetadataRetriever().use{r->r.setDataSource(app,uri);seconds=((r.extractMetadata(MediaMetadataRetriever.METADATA_KEY_DURATION)?.toLongOrNull()?:0)/1000).toInt()}}
      val old=slots.firstOrNull{it.uri==uri.toString()}
      GalleryMedia(0,uri.toString(),name,video,modified.takeIf{it>0}?:old?.timestamp?:System.currentTimeMillis(),seconds,"导入的照片与视频")
    }
  }catch(_:Exception){null}
  private fun merge(found:List<GalleryMedia>,replace:Boolean){
    val merged=GalleryIndexPolicy.merge(slots,found,replace,{it.uri},{it.copy(present=false)},{item,id->item.copy(id=id)})
    slots.clear();slots.addAll(merged)
    val json=JSONArray(slots.map{m->JSONObject().put("uri",m.uri).put("name",m.name).put("video",m.video).put("time",m.timestamp).put("seconds",m.seconds).put("folder",m.folder)})
    check(prefs.edit().putString("catalog",json.toString()).commit())
  }
  override fun importDocuments(uris:List<String>){scope.launch{mutex.withLock{
    val imported=uris.distinct().mapNotNull{raw->val uri=Uri.parse(raw)
      try{app.contentResolver.takePersistableUriPermission(uri,Intent.FLAG_GRANT_READ_URI_PERMISSION);document(uri)}catch(_:Exception){null}
    }
    try{merge(imported,replace=false);mutable.value=GallerySnapshot(slots.toList(),error=if(imported.size<uris.distinct().size)"部分文件无法读取，请重新选择"else null,initialized=true)}
    catch(_:Exception){mutable.update{it.copy(error="相册保存失败，请重试")}}
  }}}
  override suspend fun thumbnail(id:Int,size:Int):Bitmap?=withContext(Dispatchers.IO){permits.withPermit{
    val media=state.value.media.getOrNull(id)?.takeIf{it.present}?:return@withPermit null
    val side=size.coerceIn(64,2048);val key="${media.uri}:${media.timestamp}:$side"
    images.get(key)?.let{return@withPermit it}
    try{
      val uri=Uri.parse(media.uri)
      val bitmap=if(Build.VERSION.SDK_INT>=29&&side<=512)runCatching{app.contentResolver.loadThumbnail(uri,Size(side,side),null)}.getOrNull()else null
      val result=bitmap?:if(media.video)MediaMetadataRetriever().use{r->r.setDataSource(app,uri)
        if(Build.VERSION.SDK_INT>=27)r.getScaledFrameAtTime(0,MediaMetadataRetriever.OPTION_CLOSEST_SYNC,side,side)else r.frameAtTime
      }else if(Build.VERSION.SDK_INT>=28)ImageDecoder.decodeBitmap(ImageDecoder.createSource(app.contentResolver,uri)){decoder,info,_->
        val scale=(side.toFloat()/maxOf(info.size.width,info.size.height)).coerceAtMost(1f)
        decoder.setTargetSize((info.size.width*scale).toInt().coerceAtLeast(1),(info.size.height*scale).toInt().coerceAtLeast(1));decoder.allocator=ImageDecoder.ALLOCATOR_SOFTWARE
      }else{
        val options=BitmapFactory.Options().apply{inJustDecodeBounds=true}
        app.contentResolver.openInputStream(uri)?.use{BitmapFactory.decodeStream(it,null,options)}
        options.inJustDecodeBounds=false;options.inSampleSize=1
        while(maxOf(options.outWidth,options.outHeight)/options.inSampleSize>side)options.inSampleSize*=2
        app.contentResolver.openInputStream(uri)?.use{BitmapFactory.decodeStream(it,null,options)}
      }
      result?.also{images.put(key,it)}
    }catch(e:CancellationException){throw e}catch(_:Exception){null}
  }}
  override fun openVideo(id:Int){state.value.media.getOrNull(id)?.takeIf{it.present&&it.video}?.let{videoLauncher?.invoke(it)}}
  override fun openPrivate(){privateLauncher?.invoke()}
  override fun openSettings(){settingsLauncher?.invoke()}
  override fun clearError(){mutable.update{it.copy(error=null)}}
}

