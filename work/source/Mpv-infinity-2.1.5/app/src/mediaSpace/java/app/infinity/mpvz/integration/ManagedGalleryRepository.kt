package app.infinity.mpvz.integration

import android.content.*
import android.graphics.*
import android.media.MediaMetadataRetriever
import android.net.Uri
import android.os.Build
import android.provider.DocumentsContract
import android.provider.MediaStore
import android.provider.OpenableColumns
import android.util.AtomicFile
import android.util.LruCache
import android.util.Size
import androidx.documentfile.provider.DocumentFile
import app.infinity.mpvz.database.MpvInfinityDatabase
import app.infinity.mpvz.database.entities.*
import app.infinity.mpvz.ui.library.albumCategories
import com.mediaspace.prototype.*
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.*
import kotlinx.coroutines.sync.*
import org.json.*
import org.koin.java.KoinJavaComponent.inject
import java.io.File
import java.io.IOException
import java.security.MessageDigest
import java.util.UUID

/** One exclusive album owner per file. Copies are verified and journaled before any source deletion. */
class ManagedGalleryRepository private constructor(private val app:Context,override val privateMode:Boolean):GalleryBackend {
  companion object {
    private val instances=mutableMapOf<Boolean,ManagedGalleryRepository>()
    fun get(context:Context,privateMode:Boolean=false)=synchronized(instances){instances.getOrPut(privateMode){ManagedGalleryRepository(context.applicationContext,privateMode)}}
    const val RECENT=-2
  }
  override val managesLibrary=true
  override val libraryKey get()=if(privateMode)"private_gallery_connected_v4"else"gallery_connected_v4"
  private val scope=CoroutineScope(SupervisorJob()+Dispatchers.IO)
  private val mutex=Mutex()
  private val database by inject<MpvInfinityDatabase>(MpvInfinityDatabase::class.java)
  private val root=File(app.filesDir,if(privateMode)"gallery_private_v4"else"gallery_public_v4").apply{mkdirs()}
  private val registry=AtomicFile(File(root,"library.json"))
  private val nodes=mutableListOf<Node>()
  private val albums=linkedMapOf<Int,Album>()
  private val ignored=mutableSetOf<String>()
  private val restoredNames=mutableMapOf<String,MutableSet<String>>()
  private var initialized=false
  private var initialSources=true
  private var readOnly=false
  private var operation:Job?=null
  private var pending:Pair<String,CompletableDeferred<Pair<Boolean,String?>>>?=null
  private val mutable=MutableStateFlow(GallerySnapshot())
  override val state=mutable.asStateFlow()
  private val requests=MutableStateFlow<GallerySystemRequest?>(null)
  override val systemRequests=requests.asStateFlow()
  private val images=object:LruCache<String,Bitmap>(32*1024*1024){override fun sizeOf(key:String,value:Bitmap)=value.allocationByteCount}
  private val permits=Semaphore(4)
  private val privateThumbDir by lazy { File(app.cacheDir,"private_gallery_thumbs_v1") }
  private val thumbnailLocks=Array(32){Mutex()}
  private fun thumbnailFile(item:GalleryMedia):File {
    val key=thumbnailKey(item,256)
    return File(privateThumbDir,"${item.id}-${UUID.nameUUIDFromBytes(key.toByteArray())}.jpg")
  }

  init {
    if(privateMode) scope.launch {
      state.filter{it.initialized && !it.loading}
        .map{snapshot->snapshot.media.filter{it.present}.map{it.id to thumbnailFile(it)}}
        .distinctUntilChanged().collectLatest { entries ->
          val live=entries.mapTo(hashSetOf()){it.second.name}
          privateThumbDir.listFiles()?.filter{it.extension=="jpg" && it.name !in live}?.forEach{it.delete()}
          for((id,file) in entries.asReversed()){
            ensureActive()
            if(!file.isFile) thumbnail(id,256)
          }
        }
    }
  }
  var videoLauncher:((GalleryMedia)->Unit)?=null
  var privateLauncher:(()->Unit)?=null
  var settingsLauncher:(()->Unit)?=null
  private data class Album(val id:Int,var name:String,val key:String,var videoFolder:Long?=null,var imageFolder:Long?=null,var parentId:Int?=null)
  private data class Node(val id:Int,val key:String,var uri:String,var name:String,var video:Boolean,var time:Long,var seconds:Int,
    var present:Boolean=true,var removed:Boolean=false,var album:Int?=null,var recent:Boolean=false,var owned:Boolean=false,
    var original:String="",var originalRelative:String="",var originalName:String="",var mime:String="",var digest:String="",
    var restoreHint:String="",var nextUri:String="",var sourcePending:Boolean=false,var deletePending:Boolean=false,var legacyKind:Int=0,var legacyId:Long=0,var capturedAt:Long?=null)
  private data class Source(val key:String,val media:GalleryMedia,val folderKey:String?,val folderName:String?,val owned:Boolean=false,val original:String="",val legacyKind:Int=0,val legacyId:Long=0,val videoFolder:Long?=null,val imageFolder:Long?=null)
  private class OperationCancelled:IOException()
  init {scope.launch{try{
    mutex.withLock{load();if(!readOnly){albums.values.forEach{it.parentId=null};if(!privateMode)restrictToImports();recoverMoves()}}
    if(privateMode)watchPrivate()else mutex.withLock{initialized=true;if(!readOnly)save();publish(false)}
  }catch(e:CancellationException){throw e}catch(_:Exception){readOnly=true;initialized=true;publish(false,"相册初始化未完成，原文件已保留，请重试或恢复备份")}}}

  init {
    scope.launch {
      val unreadableUris = mutableSetOf<String>()
      state.collect { snapshot ->
        if (!snapshot.initialized || snapshot.loading) return@collect
        val missing = snapshot.media.filter {
          it.present && it.video && it.seconds <= 0 && it.uri !in unreadableUris
        }
        for (batch in missing.chunked(32)) {
          val durations = batch.mapNotNull { item ->
            val path = Uri.parse(item.uri).path
            val seconds = path?.let { readVideoSeconds(File(it)) }
            if (seconds == null) unreadableUris.add(item.uri)
            seconds?.let { item to it }
          }
          if (durations.isEmpty()) continue
          mutex.withLock {
            var changed = false
            for ((item, seconds) in durations) {
              val node = nodes.getOrNull(item.id) ?: continue
              if (node.uri != item.uri || node.removed || !node.owned || node.seconds > 0) continue
              node.seconds = seconds
              changed = true
            }
            if (changed) {
              if (!readOnly) runCatching { save() }
              publish(busy = mutable.value.loading)
            }
          }
        }
      }
    }
  }

  init {
    scope.launch {
      state.first { it.initialized }
      val candidates = mutex.withLock {
        if (readOnly) return@launch
        nodes.filter { it.owned && !it.removed && it.capturedAt == null }.map { it.copy() }
      }
      val dates = candidates.map { node ->
        ensureActive()
        val file = File(Uri.parse(node.uri).path.orEmpty())
        node to (if (owns(file) && file.isFile) captureDate(file, node.video) else null)
      }
      mutex.withLock {
        var changed = false
        for ((old, date) in dates) {
          val node = nodes.getOrNull(old.id) ?: continue
          if (node.removed || node.capturedAt != null || node.uri != old.uri) continue
          node.capturedAt = date ?: 0L
          changed = true
        }
        if (changed && !readOnly) {
          save()
          publish()
        }
      }
    }
  }

  private fun captureDate(file: File, video: Boolean): Long? = try {
    if (video) {
      val retriever = MediaMetadataRetriever()
      try {
        retriever.setDataSource(file.path)
        GalleryCaptureDate.video(retriever.extractMetadata(MediaMetadataRetriever.METADATA_KEY_DATE))
      } finally {
        retriever.release()
      }
    } else {
      val exif = android.media.ExifInterface(file.path)
      GalleryCaptureDate.photo(exif.getAttribute("DateTimeOriginal"))
        ?: GalleryCaptureDate.photo(exif.getAttribute("DateTimeDigitized"))
    }
  } catch (_: Exception) {
    null
  }

  private fun mediaStoreCaptureDate(uri: Uri?): Long? =
    uri?.takeIf { Build.VERSION.SDK_INT >= 29 }?.let {
      runCatching {
        app.contentResolver.query(it, arrayOf(MediaStore.MediaColumns.DATE_TAKEN), null, null, null)
          ?.use { cursor -> if (cursor.moveToFirst()) cursor.getLong(0).takeIf { date -> date > 0 } else null }
      }.getOrNull()
    }

  private fun readVideoSeconds(file: File): Int? {
    if (!owns(file) || !file.isFile) return null
    return try {
      val retriever = MediaMetadataRetriever()
      try {
        retriever.setDataSource(file.absolutePath)
        val millis = retriever.extractMetadata(MediaMetadataRetriever.METADATA_KEY_DURATION)
          ?.toLongOrNull()?.takeIf { it > 0 } ?: return null
        (millis / 1000).coerceIn(1L, Int.MAX_VALUE.toLong()).toInt()
      } finally {
        retriever.release()
      }
    } catch (_: Exception) {
      null
    }
  }
  private suspend fun restrictToImports(){
    val backup=File(root,"library.before-import-only.json")
    if(registry.baseFile.exists()&&!backup.exists())registry.openRead().use{input->backup.outputStream().use{output->input.copyTo(output);output.fd.sync()}}
    val legacy=runCatching{JSONArray(app.getSharedPreferences("mediaspace_gallery_v1",0).getString("catalog","[]"))}.getOrDefault(JSONArray())
    val documents=(0 until legacy.length()).map{legacy.getJSONObject(it).optString("uri")}.filter{it.startsWith("content://")&&!it.startsWith("content://media/")}.toSet()
    if(nodes.isEmpty())repeat(legacy.length()){i->val row=legacy.getJSONObject(i);val uri=row.optString("uri");if(uri in documents)nodes+=Node(nodes.size,"external:$i",uri,row.optString("name"),row.optBoolean("video"),row.optLong("time"),row.optInt("seconds"))}
    var failures=0
    for(node in nodes){node.sourcePending=false
      if(node.removed)continue
      when(GalleryImportPolicy.migration(node.owned,node.key,node.uri,documents)){
        GalleryImportPolicy.Migration.KEEP->Unit
        GalleryImportPolicy.Migration.COPY->try{adopt(node)}catch(e:CancellationException){throw e}catch(_:Exception){node.present=false;failures++}
        GalleryImportPolicy.Migration.HIDE->{node.present=false;node.album=null;node.recent=false}
      }
    }
    val obsolete=albums.values.filter{it.key.startsWith("device:")&&nodes.none{n->n.owned&&!n.removed&&n.album==it.id}}.map{it.id}.toSet()
    val parents=albums.mapValues{it.value.parentId}
    albums.values.filter{it.id !in obsolete}.forEach{it.parentId=GalleryAlbumRules.survivingParent(it.parentId,obsolete,parents)}
    obsolete.forEach{albums.remove(it)}
    if(initialSources)migratePublicGroups();initialSources=false
    if(failures>0)mutable.update{it.copy(error="部分已导入文件无法读取，请重新选择导入")}
  }
  private fun load(){
    if(!registry.baseFile.exists())return
    try{val json=registry.openRead().bufferedReader().use{JSONObject(it.readText())}
      json.optJSONArray("albums")?.let{a->repeat(a.length()){val r=a.getJSONObject(it);val id=r.getInt("id");albums[id]=Album(id,r.getString("name"),r.getString("key"),r.optLong("vf").takeIf{it>0},r.optLong("if").takeIf{it>0},r.optInt("parent",Int.MIN_VALUE).takeIf{it!=Int.MIN_VALUE})}}
      json.optJSONArray("nodes")?.let { rows ->
        repeat(rows.length()) { index ->
          val row = rows.getJSONObject(index)
          nodes += Node(
            index, row.getString("key"), row.getString("uri"), row.getString("name"),
            row.getBoolean("video"), row.getLong("time"), row.optInt("seconds"),
            present = false, removed = row.optBoolean("removed"),
            album = row.optInt("album", Int.MIN_VALUE).takeIf { it != Int.MIN_VALUE },
            recent = row.optBoolean("recent"), owned = row.optBoolean("owned"),
            original = row.optString("original"), originalRelative = row.optString("relative"),
            originalName = row.optString("originalName"), mime = row.optString("mime"),
            digest = row.optString("digest"), restoreHint = row.optString("hint"),
            nextUri = row.optString("next"), sourcePending = row.optBoolean("sourcePending"),
            deletePending = row.optBoolean("deletePending"), legacyKind = row.optInt("legacyKind"),
            legacyId = row.optLong("legacyId"),
            capturedAt = if (row.has("capturedAt")) row.getLong("capturedAt") else null,
          )
        }
      }
      json.optJSONArray("ignored")?.let{a->repeat(a.length()){ignored+=a.getString(it)}}
      json.optJSONObject("restoredNames")?.let{o->o.keys().forEach{k->val a=o.getJSONArray(k);restoredNames[k]=MutableList(a.length()){a.getString(it)}.toMutableSet()}}
      initialSources=false
    }catch(_:Exception){readOnly=true;mutable.update{it.copy(error="相册记录读取失败，原文件已保留，请先恢复备份",initialized=true)}}
  }
  private fun save(){
    check(!readOnly){"相册记录只读，未修改原文件"}
    val rows=nodes.map{n->JSONObject().put("key",n.key).put("uri",n.uri).put("name",n.name).put("video",n.video).put("time",n.time).put("seconds",n.seconds).put("removed",n.removed).put("album",n.album?:Int.MIN_VALUE).put("recent",n.recent).put("owned",n.owned).put("original",n.original).put("relative",n.originalRelative).put("originalName",n.originalName).put("mime",n.mime).put("digest",n.digest).put("hint",n.restoreHint).put("next",n.nextUri).put("sourcePending",n.sourcePending).put("deletePending",n.deletePending).put("legacyKind",n.legacyKind).put("legacyId",n.legacyId).put("capturedAt",n.capturedAt)}
    val json=JSONObject().put("nodes",JSONArray(rows)).put("albums",JSONArray(albums.values.map{a->JSONObject().put("id",a.id).put("name",a.name).put("key",a.key).put("vf",a.videoFolder?:0).put("if",a.imageFolder?:0).put("parent",a.parentId?:Int.MIN_VALUE)})).put("ignored",JSONArray(ignored.toList())).put("restoredNames",JSONObject().apply{restoredNames.forEach{(k,v)->put(k,JSONArray(v.toList()))}})
    val stream=registry.startWrite();try{stream.write(json.toString().toByteArray());registry.finishWrite(stream)}catch(e:Exception){registry.failWrite(stream);throw e}
  }
  private suspend fun recoverMoves(){for(node in nodes){if(node.nextUri.isNotBlank()){
    val next=File(Uri.parse(node.nextUri).path!!);val old=File(Uri.parse(node.uri).path!!)
    if(next.isFile&&!old.exists()){node.uri=node.nextUri;node.album=next.parentFile?.name?.toIntOrNull();node.recent=false;updateLegacyPath(node,next.path);updateLegacyFolder(node,albums[node.album])}
    node.nextUri=""
  }
    if(node.deletePending){val file=File(Uri.parse(node.uri).path!!);if(node.owned&&owns(file)&&(!file.exists()||file.delete())){deleteLegacy(node);node.removed=true;node.deletePending=false}else{node.removed=false;node.deletePending=false}}
  }}
  private fun publish(busy:Boolean=operation?.isActive==true,error:String?=mutable.value.error){
    val media=nodes.map{n->val present=!n.removed&&n.owned&&runCatching{File(Uri.parse(n.uri).path!!).let{owns(it)&&it.isFile}}.getOrDefault(false);GalleryMedia(n.id,n.uri,n.name,n.video,n.capturedAt?.takeIf{it>0}?:n.time,n.seconds,if(n.recent)"最近"else albums[n.album]?.name.orEmpty(),present,importedAt=n.time)}
    val visible=media.filter{it.present}.map{it.id}.toSet()
    val groups=albums.values.map{a->GalleryAlbumInfo(a.id,a.name,nodes.filter{it.id in visible&&it.album==a.id}.sortedByDescending{it.time}.map{it.id},a.parentId)}.toMutableList()
    val recent=nodes.filter{it.id in visible&&it.recent}.asReversed().map{it.id}
    if(recent.isNotEmpty())groups.add(0,GalleryAlbumInfo(RECENT,"最近导入",recent))
    mutable.value=GallerySnapshot(media,busy,error,initialized,groups)
  }
  private suspend fun watchPrivate(){
    val video=database.secureMediaDao();val image=database.privateImageDao()
    combine(video.observeAll(),image.observeImages(),video.observeFolders(),image.observeFolders()){videos,photos,vFolders,iFolders->
      val links=app.getSharedPreferences("album_category_links_v9",0)
      val pairs=albumCategories(vFolders,iFolders){key->links.getLong(key,-1).takeIf{it>0}}
      videos.map{v->val group=pairs.firstOrNull{it.videoId==v.folderId&&v.folderId!=null};Source("legacy:v:${v.id}",GalleryMedia(0,Uri.fromFile(File(v.secureFilePath)).toString(),v.fileName,true,v.dateHidden,present=File(v.secureFilePath).isFile),group?.key?.let{"private:$it"},group?.name,true,v.originalPath.takeIf{it.isNotBlank()}?.let{raw->if(Uri.parse(raw).scheme==null)Uri.fromFile(File(raw)).toString()else raw}.orEmpty(),1,v.id,group?.videoId,group?.imageId)}+
        photos.map{i->val group=pairs.firstOrNull{it.imageId==i.folderId&&i.folderId!=null};Source("legacy:i:${i.id}",GalleryMedia(0,Uri.fromFile(File(i.path)).toString(),i.name,false,i.importedAt,present=File(i.path).isFile),group?.key?.let{"private:$it"},group?.name,true,"",2,i.id,group?.videoId,group?.imageId)}
    }.collect{sources->mutex.withLock{registerSources(sources)}}
  }
  private suspend fun registerSources(sources:List<Source>){
    if(readOnly){initialized=true;publish(false);return}
    val known=nodes.associateBy{it.key}
    val live=sources.map{it.key}.toSet()
    nodes.filter{!it.owned&&it.key.startsWith("external:")&&it.key !in live}.forEach{it.present=false}
    for(source in sources){val existing=known[source.key];if(existing!=null){if(!existing.owned){existing.present=source.media.present;existing.name=source.media.name;existing.time=source.media.timestamp;existing.seconds=source.media.seconds};continue}
      if(!source.media.present||canonical(source.media.uri) in ignored)continue
      if(nodes.any{it.owned&&!it.removed&&(canonical(it.original)==canonical(source.media.uri)||it.uri==source.media.uri)})continue
      val restored=restoredNames[source.media.name]
      if(restored!=null&&runCatching{digest(Uri.parse(source.media.uri)) in restored}.getOrDefault(false))continue
      val group=if(initialSources&&source.folderKey!=null){albums.values.firstOrNull{it.key==source.folderKey}?:Album(nextAlbum(),source.folderName?:"相册",source.folderKey,source.videoFolder,source.imageFolder).also{albums[it.id]=it}}else null
      nodes+=Node(nodes.size,source.key,source.media.uri,source.media.name,source.media.video,source.media.timestamp,source.media.seconds,true,false,group?.id,group==null,source.owned,source.original,legacyKind=source.legacyKind,legacyId=source.legacyId)
    }
    if(initialSources&&!privateMode)migratePublicGroups()
    initialSources=false;initialized=true;save();publish()
  }
  private fun migratePublicGroups(){runCatching{
    val prefs=app.getSharedPreferences("prototype_ui_v1",0);val saved=JSONObject(prefs.getString("gallery_connected_v1","{}")?:"{}")
    val a=saved.optJSONArray("albums")?:return@runCatching
    repeat(a.length()){val entry=a.getJSONObject(it);if(entry.optInt("id")>=1_000_000)return@repeat
      val group=Album(nextAlbum(),entry.getString("name"),"migrated:${entry.getInt("id")}");albums[group.id]=group
      entry.optJSONArray("members")?.let{members->repeat(members.length()){nodes.firstOrNull{n->n.key=="external:${members.getInt(it)}"}?.let{n->n.album=group.id;n.recent=false}}}
    }
  }}
  private fun nextAlbum()=(albums.keys.maxOrNull()?:999)+1
  @Synchronized private fun operate(block:suspend()->Unit){if(operation?.isActive==true)return
    operation=scope.launch{mutex.withLock{
      if(readOnly){publish(false,"相册记录只读，未修改文件");return@withLock}
      publish(true,null)
      try{block();save();publish(false,null)}catch(_:OperationCancelled){save();publish(false,"已取消，文件仍保留在相册内")}
      catch(e:CancellationException){throw e}catch(e:Exception){runCatching{save()};publish(false,e.message?.takeIf{it.any{c->c.code>127}&&!it.contains("://")}?:"操作未完成，已保留可恢复的文件，请重试")}
    }}
  }
  override fun refresh(){scope.launch{mutex.withLock{if(initialized)publish()}}}
  override fun createAlbum(name:String,parentId:Int?):Int?{if(operation?.isActive==true)return null;val clean=name.trim().take(60);if(clean.isBlank()||state.value.albums.any{it.name.equals(clean,true)})return null
    val id=synchronized(this){(state.value.albums.maxOfOrNull{it.id}?:999).coerceAtLeast(999)+1}
    operate{require(albums.values.none{it.name.equals(clean,true)}){"相册名称已存在"};require(parentId==null||parentId in albums){"目标相册不存在"};val group=Album(id,clean,UUID.randomUUID().toString(),parentId=null);if(privateMode){group.videoFolder=database.secureMediaDao().createFolder(PrivateFolderEntity(name=clean));group.imageFolder=database.privateImageDao().createFolder(ImageFolderEntity(name=clean))};albums[id]=group};return id
  }
  override fun renameAlbum(id:Int,name:String):Boolean{val clean=name.trim().take(60);if(!GalleryAlbumRules.selectable(id)||clean.isBlank()||state.value.albums.any{it.id!=id&&it.name.equals(clean,true)})return false
    operate{val a=requireNotNull(albums[id]);a.name=clean;if(privateMode){a.videoFolder?.let{database.secureMediaDao().renameFolder(it,clean)};a.imageFolder?.let{database.privateImageDao().renameFolder(it,clean)}}};return true
  }
  override fun deleteAlbum(id:Int){deleteAlbums(setOf(id))}
  override fun moveAlbums(ids:Set<Int>,target:Int?){operate{
    require(target!=null&&target in albums&&target !in ids&&ids.isNotEmpty()&&ids.all{it>=0&&it in albums}){"请选择其他相册"}
    val source=GalleryAlbumRules.descendants(ids,albums.mapValues{it.value.parentId})
    require(target !in source){"不能合并到源相册"}
    val media=nodes.filter{!it.removed&&it.album in source}.map{it.id}.toSet()
    moveManagedItems(media,target)
    require(nodes.none{!it.removed&&it.album in source}){"部分项目未移动，原相册保留"}
    source.forEach{albums.remove(it)}
  }}
  override fun deleteAlbums(ids:Set<Int>){operate{
    require(ids.isNotEmpty()&&ids.all{GalleryAlbumRules.selectable(it)&&it in albums}){"此相册不可删除"}
    nodes.filter{it.album in ids}.forEach{it.album=null;it.recent=false;updateLegacyFolder(it,null)}
    val parents=albums.mapValues{it.value.parentId}
    for(group in albums.values.filter{it.id !in ids})group.parentId=GalleryAlbumRules.survivingParent(group.parentId,ids,parents)
    ids.forEach{albums.remove(it)}
  }}
  override fun moveItems(ids:Set<Int>,album:Int?){operate{moveManagedItems(ids,album)}}
  private suspend fun moveManagedItems(ids:Set<Int>,album:Int?){
    require(album==null||album in albums){"目标相册不存在"}
    val selected=ids.mapNotNull{nodes.getOrNull(it)}.filter{!it.removed}
    require(selected.all{it.owned}){"请先导入文件"}
    selected.forEach{it.sourcePending=false}
    for(node in selected){val old=File(Uri.parse(node.uri).path!!);require(owns(old)&&old.isFile){"无法读取相册内文件"}
      val directory=File(root,"albums/${album?:"unclassified"}").apply{mkdirs()};val destination=File(directory,"${node.id}-${UUID.randomUUID()}.${old.extension.ifBlank{"media"}}")
      node.nextUri=Uri.fromFile(destination).toString();save()
      GalleryFileOperations.move(old,destination,listOfNotNull(root,app.filesDir,app.getExternalFilesDir(null)))
      node.uri=node.nextUri;updateLegacyPath(node,destination.path);node.nextUri="";node.album=album;node.recent=false;updateLegacyFolder(node,albums[album]);save()
    }
  }
  override fun importDocuments(uris:List<String>){importDocuments(uris,false)}
  private val mutableImportProgress=MutableStateFlow<com.mediaspace.prototype.GalleryImportProgress?>(null)
  override val importProgress:StateFlow<com.mediaspace.prototype.GalleryImportProgress?> = mutableImportProgress
  private val mutableImportReport = MutableStateFlow<GalleryImportReport?>(null)
  override val importReport: StateFlow<GalleryImportReport?> = mutableImportReport
  override fun dismissImportReport() { mutableImportReport.value = null }
  override fun recoverMissingCopies() { operate {
    val previous = mutableImportReport.value ?: return@operate
    val pending = previous.missingCopies.toMutableMap()
    val conflicts = previous.recoveryConflicts.toMutableList()
    var recovered = previous.recovered
    try {
      for ((index, entry) in previous.missingCopies.entries.withIndex()) {
        val (raw, label) = entry
        mutableImportProgress.value = GalleryImportProgress(index + 1, previous.missingCopies.size)
        try {
          val node = nodes.firstOrNull { it.owned && !it.removed && it.original.isNotBlank() &&
            canonical(it.original) == canonical(raw) } ?: continue
          val managed = Uri.parse(node.uri)
          require(managed.scheme == "file")
          val destination = File(requireNotNull(managed.path))
          require(owns(destination) && !destination.exists())
          val source = Uri.parse(raw)
          val coroutine = currentCoroutineContext()
          val length = app.contentResolver.openAssetFileDescriptor(source, "r")?.use { it.length }
          val input = requireNotNull(app.contentResolver.openInputStream(source))
          val hash = input.use {
            GalleryFileOperations.recoverCopy(it, destination, node.digest, length) { coroutine.ensureActive() }
          }
          if (hash == null) {
            conflicts += label
          } else {
            node.digest = hash
            node.sourcePending = false
            recovered++
          }
          pending.remove(raw)
        } catch (e: CancellationException) { throw e }
        catch (_: Exception) { /* Keep this item available for another recovery attempt. */ }
      }
    } finally { mutableImportProgress.value = null }
    mutableImportReport.value = previous.copy(missingCopies = pending, recoveryConflicts = conflicts, recovered = recovered)
    if (pending.isNotEmpty()) throw IOException("部分副本未恢复，请确认原图仍可读取并检查剩余空间。")
  }}
  override fun importDocuments(uris:List<String>,removeOriginal:Boolean) = operate {
    importBatch(uris, removeOriginal, null)
  }
  override fun retryFailedImports(removeOriginal: Boolean) = operate {
    val previous = mutableImportReport.value ?: return@operate
    if (previous.failed.isNotEmpty()) importBatch(previous.failed.keys.toList(), removeOriginal, previous)
  }
  private suspend fun importBatch(uris: List<String>, removeOriginal: Boolean, previous: GalleryImportReport?) {
    val documents=uris.distinct()
    if (previous == null) mutableImportReport.value = null
    val imported = mutableListOf<Node>()
    val failed = linkedMapOf<String, String>()
    val missing = linkedMapOf<String, String>()
    val changed = mutableListOf<String>()
    var duplicates = 0
    try {
    for((index,raw) in documents.withIndex())try{
      mutableImportProgress.value=com.mediaspace.prototype.GalleryImportProgress(index+1,documents.size)
      val uri=Uri.parse(raw);try{app.contentResolver.takePersistableUriPermission(uri,Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_GRANT_WRITE_URI_PERMISSION)}catch(_:Exception){runCatching{app.contentResolver.takePersistableUriPermission(uri,Intent.FLAG_GRANT_READ_URI_PERMISSION)}}
      val name=name(uri);val mime=app.contentResolver.getType(uri).orEmpty();require(mime.startsWith("image/")||mime.startsWith("video/")){"请选择照片或视频"}
      val same=nodes.firstOrNull{!it.removed&&(it.original==raw||it.uri==raw||canonical(it.uri)==canonical(raw)||it.original.isNotBlank()&&canonical(it.original)==canonical(raw))}
      if (same?.owned == true) {
        val managed = Uri.parse(same.uri)
        val managedFile = File(managed.path.orEmpty())
        if (managed.scheme == "file" && owns(managedFile) && !managedFile.exists() && same.original.isNotBlank()) {
          missing[raw] = name
        } else if (!owns(managedFile) || !managedFile.isFile) {
          failed[raw] = name
        } else if (digest(managed) != digest(uri)) {
          changed += name
        } else duplicates++
        // Reusing an existing import does not make its source eligible for deletion.
        continue
      }
      val node=same?:Node(nodes.size,"import:${UUID.randomUUID()}",raw,name,mime.startsWith("video/"),System.currentTimeMillis(),0,true,recent=true)
      if(same==null)nodes+=node
      imported+=adopt(node);ignored.remove(canonical(raw));node.removed=false;node.recent=true;node.album=null;save()
    }catch(e:CancellationException){throw e}catch(_:Exception){failed[raw] = name(Uri.parse(raw))}
    } finally {
      mutableImportProgress.value=null
    }
    if(removeOriginal){imported.forEach{it.sourcePending=true};save()}
    val deleted=if(removeOriginal&&imported.isNotEmpty())deleteOriginalsAfterConfirmedImport(imported,removeOriginal)else true
    if (previous != null || documents.size > 1 || missing.isNotEmpty() || failed.isNotEmpty() || changed.isNotEmpty() || duplicates > 0 || !deleted) {
      val result = GalleryImportReport(imported.size, duplicates, failed, changed, !deleted, missing)
      mutableImportReport.value = previous?.afterRetry(result) ?: result
    }
  }
  private suspend fun adopt(node:Node):Node{
    if(node.owned)return node
    val uri=Uri.parse(node.uri);val extension=node.name.substringAfterLast('.',"media").lowercase().takeIf{it.matches(Regex("[a-z0-9]{1,8}"))}?:"media"
    val staging=File(root,"incoming").apply{mkdirs()};val file=File(staging,"${UUID.randomUUID()}.$extension")
    try{val expected=copyVerified(uri,file);val declared=runCatching{app.contentResolver.query(uri,arrayOf(OpenableColumns.SIZE),null,null,null)?.use{if(it.moveToFirst()&&!it.isNull(0))it.getLong(0)else null}}.getOrNull();require(declared==null||declared<0||file.length()==declared){"原文件读取不完整，未删除原文件"};val original=uri.toString()
      val media=mediaUri(uri)
      var relative="";if(media!=null&&Build.VERSION.SDK_INT>=29)runCatching{app.contentResolver.query(media,arrayOf(MediaStore.MediaColumns.RELATIVE_PATH),null,null,null)?.use{if(it.moveToFirst())relative=it.getString(0).orEmpty()}}
      var hint="";if(DocumentsContract.isDocumentUri(app,uri))runCatching{val path=DocumentsContract.findDocumentPath(app.contentResolver,uri);val parent=path?.path?.dropLast(1)?.lastOrNull();if(parent!=null)hint=DocumentsContract.buildDocumentUri(uri.authority,parent).toString()}
      node.original=original;node.originalRelative=relative;node.originalName=node.name;node.mime=app.contentResolver.getType(uri).orEmpty().ifBlank{if(node.video)"video/mp4"else"image/jpeg"};node.digest=expected;node.restoreHint=hint
      node.capturedAt = captureDate(file, node.video) ?: mediaStoreCaptureDate(media) ?: 0L
      if (node.video && node.seconds <= 0) node.seconds = readVideoSeconds(file) ?: 0
      node.uri=Uri.fromFile(file).toString();node.owned=true;node.present=true;save();return node
    }catch(e:Exception){if(!node.owned)file.delete();throw e}
  }
  private suspend fun deleteOriginalsAfterConfirmedImport(selected:List<Node>,confirmed:Boolean):Boolean{
    require(GalleryImportPolicy.mayDeleteOriginal(GalleryImportPolicy.Operation.IMPORT,confirmed)){"未确认删除原文件"}
    val remaining=selected.filter{node->if(node.original.isBlank())false else try{app.contentResolver.openAssetFileDescriptor(Uri.parse(node.original),"r")?.close();true}catch(_:java.io.FileNotFoundException){node.sourcePending=false;false}catch(_:Exception){true}}
    save()
    var all=true
    suspend fun canDelete(node: Node): Boolean {
      val managed = Uri.parse(node.uri)
      val file = File(managed.path.orEmpty())
      val verified = try {
        node.owned && owns(file) && file.isFile && node.digest.isNotBlank() &&
          digest(managed) == node.digest && digest(Uri.parse(node.original)) == node.digest
      } catch (e: CancellationException) {
        throw e
      } catch (_: Exception) {
        false
      }
      if (!verified) {
        node.sourcePending = false
        all = false
      }
      return verified
    }
    val media=remaining.mapNotNull{node->node.original.takeIf{it.isNotBlank()}?.let{raw->mediaUri(Uri.parse(raw))?.let{node to it}}}
    val mediaNodes=media.map{it.first.id}.toSet()
    if(media.isNotEmpty()&&Build.VERSION.SDK_INT>=30){
      for (batch in media.chunked(500)) {
        val verified = batch.filter { canDelete(it.first) }
        if (verified.isEmpty()) continue
        try {
          val intent = MediaStore.createDeleteRequest(app.contentResolver, verified.map { it.second }).intentSender
          if (!ask(GallerySystemRequest(UUID.randomUUID().toString(), intent)).first) all = false
          else verified.forEach { it.first.sourcePending = false }
          save()
        } catch (e: CancellationException) {
          throw e
        } catch (_: Exception) {
          all = false
        }
      }
    } else for ((node, uri) in media) {
      if (!canDelete(node)) continue
      try {
        if (app.contentResolver.delete(uri, null, null) > 0) node.sourcePending = false else all = false
        save()
      } catch (_: Exception) {
        all = false
      }
    }
    for(node in remaining.filter{it.id !in mediaNodes}){
      val raw=node.original;if(raw.isBlank() || !canDelete(node))continue
      try{val uri=Uri.parse(raw);if(DocumentsContract.isDocumentUri(app,uri)){if(!DocumentsContract.deleteDocument(app.contentResolver,uri))all=false else node.sourcePending=false;save()}else all=false}catch(_:Exception){all=false}
    }
    return all
  }
  override fun deleteItems(ids:Set<Int>,restore:Boolean){operate{
    var failed=0;var chosenTree:Uri?=null
    for(node in ids.mapNotNull{nodes.getOrNull(it)}.filter{!it.removed})try{
      require(node.owned){"请先导入文件"}
      if(restore){if(node.owned){if(node.digest.isBlank()){node.digest=digest(Uri.parse(node.uri));save()};val existing=node.original.takeIf{it.isNotBlank()}?.let{runCatching{digest(Uri.parse(it))==node.digest.takeIf{hash->hash.isNotBlank()}}.getOrDefault(false)}==true
          if(!existing){val destination=if(Build.VERSION.SDK_INT>=29&&node.originalRelative.isNotBlank())restoreMedia(node)else{
            val tree=chosenTree?:ask(GallerySystemRequest(UUID.randomUUID().toString(),restoreFolder=true,initialFolder=node.restoreHint.takeIf{it.isNotBlank()})).let{(ok,folder)->if(!ok||folder==null)throw OperationCancelled();Uri.parse(folder).also{chosenTree=it;runCatching{app.contentResolver.takePersistableUriPermission(it,Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_GRANT_WRITE_URI_PERMISSION)}}}
            restoreTree(node,tree)
          };ignored+=canonical(destination.toString());restoredNames.getOrPut(name(destination)){mutableSetOf()}.add(node.digest.ifBlank{digest(Uri.parse(node.uri))})}
        }
      }
      if(node.owned){val file=File(Uri.parse(node.uri).path!!);require(owns(file)){"无法确认文件归属，未删除"};node.deletePending=true;node.removed=true;save();if(file.exists()&&!file.delete()){node.deletePending=false;node.removed=false;save();throw IOException("删除未完成，文件仍保留")}}
      ignored+=canonical(node.original.ifBlank{node.uri});node.removed=true;node.recent=false;node.album=null
      deleteLegacy(node);node.deletePending=false
      save()
    }catch(e:OperationCancelled){throw e}catch(e:CancellationException){throw e}catch(_:Exception){failed++}
    if(failed>0)throw IOException("$failed 项未处理，相关文件仍保留，请检查权限后重试")
  }}
  private suspend fun restoreMedia(node:Node):Uri{
    val values=ContentValues().apply{put(MediaStore.MediaColumns.DISPLAY_NAME,node.originalName.ifBlank{node.name});put(MediaStore.MediaColumns.MIME_TYPE,node.mime.ifBlank{if(node.video)"video/mp4"else"image/jpeg"});put(MediaStore.MediaColumns.RELATIVE_PATH,node.originalRelative);put(MediaStore.MediaColumns.IS_PENDING,1)}
    val collection=if(node.originalRelative.startsWith("Download"))MediaStore.Downloads.EXTERNAL_CONTENT_URI else if(node.video)MediaStore.Video.Media.EXTERNAL_CONTENT_URI else MediaStore.Images.Media.EXTERNAL_CONTENT_URI
    val uri=app.contentResolver.insert(collection,values)?:throw IOException("无法恢复到原位置")
    try{copyTo(node,uri);app.contentResolver.update(uri,ContentValues().apply{put(MediaStore.MediaColumns.IS_PENDING,0)},null,null);return uri}catch(e:Exception){runCatching{app.contentResolver.delete(uri,null,null)};throw e}
  }
  private suspend fun restoreTree(node:Node,tree:Uri):Uri{
    val directory=DocumentFile.fromTreeUri(app,tree)?:throw IOException("无法访问恢复文件夹")
    val target=directory.createFile(node.mime.ifBlank{if(node.video)"video/mp4"else"image/jpeg"},node.originalName.ifBlank{node.name})?:throw IOException("文件夹无法写入")
    try{copyTo(node,target.uri);return target.uri}catch(e:Exception){target.delete();throw e}
  }
  private suspend fun copyTo(node:Node,target:Uri){
    app.contentResolver.openOutputStream(target,"w")?.use{output->File(Uri.parse(node.uri).path!!).inputStream().use{input->val buffer=ByteArray(64*1024);while(true){currentCoroutineContext().ensureActive();val n=input.read(buffer);if(n<0)break;output.write(buffer,0,n)}}}?:throw IOException("恢复位置不可写")
    require(digest(target)==node.digest.ifBlank{digest(Uri.parse(node.uri))}){"恢复校验未通过，相册内原文件仍保留"}
  }
  private suspend fun copyVerified(uri:Uri,file:File):String{
    val coroutine=currentCoroutineContext()
    return app.contentResolver.openInputStream(uri)?.use{input->GalleryFileOperations.copyVerified(input,file){coroutine.ensureActive()}}?:throw IOException("无法读取原文件")
  }
  private suspend fun digest(uri:Uri):String{
    val digest=MessageDigest.getInstance("SHA-256");app.contentResolver.openInputStream(uri)?.use{input->val b=ByteArray(64*1024);while(true){currentCoroutineContext().ensureActive();val n=input.read(b);if(n<0)break;digest.update(b,0,n)}}?:throw IOException("文件无法读取")
    return digest.digest().joinToString(""){"%02x".format(it)}
  }
  private fun owns(file:File):Boolean=runCatching{val path=file.canonicalPath;listOfNotNull(app.filesDir,app.noBackupFilesDir,app.cacheDir,app.getExternalFilesDir(null)).any{path.startsWith(it.canonicalPath+File.separator)}}.getOrDefault(false)
  private fun name(uri:Uri):String{var name=uri.lastPathSegment.orEmpty();runCatching{app.contentResolver.query(uri,arrayOf(OpenableColumns.DISPLAY_NAME),null,null,null)?.use{if(it.moveToFirst())name=it.getString(0)}};return name.substringAfterLast('/').take(200).ifBlank{"media"}}
  private fun mediaUri(uri:Uri):Uri?=if(uri.authority=="media")uri else if(Build.VERSION.SDK_INT>=29)runCatching{MediaStore.getMediaUri(app,uri)}.getOrNull()else null
  private fun canonical(raw:String):String{val uri=Uri.parse(raw);val media=mediaUri(uri)?:return raw;return "media:${media.lastPathSegment}"}
  private suspend fun ask(request:GallerySystemRequest):Pair<Boolean,String?>{
    val result=CompletableDeferred<Pair<Boolean,String?>>()
    pending=request.token to result;requests.value=request
    return try{result.await()}finally{requests.value=null;pending=null}
  }
  override fun resolveSystemRequest(token:String,allowed:Boolean,folder:String?){pending?.takeIf{it.first==token}?.second?.complete(allowed to folder)}
  private suspend fun deleteLegacy(node:Node){if(privateMode){if(node.legacyKind==1)database.secureMediaDao().deleteById(node.legacyId);if(node.legacyKind==2)database.privateImageDao().delete(node.legacyId)}}
  private suspend fun updateLegacyPath(node:Node,path:String){if(!privateMode)return;if(node.legacyKind==1)database.secureMediaDao().updateManagedPath(node.legacyId,path);if(node.legacyKind==2)database.privateImageDao().updateManagedPath(node.legacyId,path)}
  private suspend fun updateLegacyFolder(node:Node,album:Album?){if(!privateMode)return;if(node.legacyKind==1)database.secureMediaDao().moveToFolder(listOf(node.legacyId),album?.videoFolder);if(node.legacyKind==2)database.privateImageDao().move(listOf(node.legacyId),album?.imageFolder)}
  private fun thumbnailKey(item:GalleryMedia,side:Int) = "${item.uri}:${item.timestamp}:$side"

  override fun cachedThumbnail(id:Int,size:Int):Bitmap? {
    val item=state.value.media.getOrNull(id)?.takeIf{it.present}?:return null
    return images.get(thumbnailKey(item,size.coerceIn(64,2048)))
  }

  override suspend fun thumbnail(id:Int,size:Int):Bitmap?=withContext(Dispatchers.IO){
    if(privateMode && size==256 && id>=0) thumbnailLocks[id%thumbnailLocks.size].withLock{loadThumbnail(id,size)}
    else loadThumbnail(id,size)
  }
  private suspend fun loadThumbnail(id:Int,size:Int):Bitmap?=permits.withPermit{
    val item=state.value.media.getOrNull(id)?.takeIf{it.present}?:return@withPermit null
    val side=size.coerceIn(64,2048);val key=thumbnailKey(item,side);images.get(key)?.let{return@withPermit it}
    val disk=if(privateMode && side==256)thumbnailFile(item) else null
    if(disk!=null && disk.isFile)BitmapFactory.decodeFile(disk.path)?.let{images.put(key,it);return@withPermit it}
    try{val uri=Uri.parse(item.uri);val fast=if(Build.VERSION.SDK_INT>=29&&side<=512)runCatching{app.contentResolver.loadThumbnail(uri,Size(side,side),null)}.getOrNull()else null
      val bitmap=fast?:if(item.video){val r=MediaMetadataRetriever();try{r.setDataSource(app,uri);if(Build.VERSION.SDK_INT>=27)r.getScaledFrameAtTime(0,MediaMetadataRetriever.OPTION_CLOSEST_SYNC,side,side)else r.frameAtTime}finally{r.release()}}
      else if(Build.VERSION.SDK_INT>=28)ImageDecoder.decodeBitmap(ImageDecoder.createSource(app.contentResolver,uri)){decoder,info,_->val scale=(side.toFloat()/maxOf(info.size.width,info.size.height)).coerceAtMost(1f);decoder.setTargetSize((info.size.width*scale).toInt().coerceAtLeast(1),(info.size.height*scale).toInt().coerceAtLeast(1));decoder.allocator=ImageDecoder.ALLOCATOR_SOFTWARE}
      else{val bounds=BitmapFactory.Options().apply{inJustDecodeBounds=true};app.contentResolver.openInputStream(uri)?.use{BitmapFactory.decodeStream(it,null,bounds)};var sample=1;while(maxOf(bounds.outWidth,bounds.outHeight)/sample>side)sample*=2;app.contentResolver.openInputStream(uri)?.use{BitmapFactory.decodeStream(it,null,BitmapFactory.Options().apply{inSampleSize=sample})}}
      bitmap?.also{result->
        if(disk!=null && state.value.media.getOrNull(id)?.let{it.present && thumbnailKey(it,side)==key}==true){
          runCatching {
            privateThumbDir.mkdirs()
            val tmp=File.createTempFile("thumb-", ".tmp", privateThumbDir)
            try {
              val written=tmp.outputStream().use{result.compress(Bitmap.CompressFormat.JPEG,88,it)}
              if(written)tmp.renameTo(disk)
            }finally{tmp.delete()}
          }
        }
        images.put(key,result)
      }
    }catch(e:CancellationException){throw e}catch(_:Exception){null}
  }
  override fun openVideo(id:Int){state.value.media.getOrNull(id)?.takeIf{it.present&&it.video}?.let{videoLauncher?.invoke(it)}}
  override fun openPrivate(){privateLauncher?.invoke()}
  override fun openSettings(){settingsLauncher?.invoke()}
  override fun clearError(){mutable.update{it.copy(error=null)}}
}
