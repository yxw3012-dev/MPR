package com.mediaspace.prototype

import androidx.compose.runtime.*
import androidx.compose.ui.platform.LocalContext
import org.json.JSONArray
import org.json.JSONObject
import kotlin.math.roundToInt
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

internal data class GalleryItem(val id:Int,val name:String,val image:Int,val video:Boolean,val date:String,val seconds:Int,val tags:String,val present:Boolean=true)
internal data class MediaCollection(val id:Int,val name:String,val members:List<Int>,val parentId:Int?=null)
private val galleryImages=listOf(R.drawable.ms_photo_0,R.drawable.ms_photo_1,R.drawable.ms_photo_2,R.drawable.ms_photo_3,R.drawable.ms_photo_4,R.drawable.ms_photo_5)
private val galleryNames=listOf("海边","山间","街角","午后咖啡","建筑光影","林间")
private val demoGalleryCatalog=(0..17).map{id->val i=id%6;val video=id in 6..11||id>=15;GalleryItem(id,(if(id<12)listOf("旅行","旅行","街角","日常","光影","林间")[i] else "夏夜")+"_"+galleryNames[i]+if(video)".mp4" else ".jpg",galleryImages[i],video,if(i<3)"2026年10月27日" else "2026年10月24日",if(video)listOf(18,32,24,12,45,28)[i] else 0,galleryNames[i]+" "+if(i<2)"旅行 海边 山间" else if(i<4)"日常 城市" else "自然 光影")} + (18..125).map{id->
  val n=id-18;val year=2026-n/36;val month=10-(n%36)/4;val day=24-(n%4)*3
  GalleryItem(id,"演示照片_"+year+"_"+month+"_"+day+"_"+(n+1)+".jpg",galleryImages[n%galleryImages.size],false,year.toString()+"年"+month+"月"+day+"日",0,"演示占位 "+galleryNames[n%galleryNames.size])
}
internal val galleryCatalog=mutableStateListOf<GalleryItem>().apply{addAll(demoGalleryCatalog)}
internal class GalleryState(saved:JSONObject=JSONObject(),val connected:Boolean=false,val backend:GalleryBackend?=null) {
  var homePhotos by mutableStateOf<List<Int>>(emptyList())
  val catalog=mutableStateListOf<GalleryItem>().apply{if(!connected)addAll(demoGalleryCatalog)}
  private val albumOverrides=saved.optJSONObject("albumOverrides")?:JSONObject()
  private val folderIds=mutableMapOf<String,Int>().apply{saved.optJSONObject("folderIds")?.let{o->o.keys().forEach{put(it,o.getInt(it))}}}
  fun sync(media:List<GalleryMedia>,remoteAlbums:List<GalleryAlbumInfo> = emptyList(),
           visible:List<Int> = media.filter{it.present}.map{it.id}){
    if(items.toList()!=visible){items.clear();items.addAll(visible)}
    if(backend?.managesLibrary==true){val next=remoteAlbums.map{MediaCollection(it.id,it.name,it.members,it.parentId)}
      if(albums.toList()!=next){albums.clear();albums.addAll(next)}
      return}
    val folders=media.filter{it.present&&it.folder.isNotBlank()}.groupBy{it.folder}
    val system=folders.map{(folder,rows)->val id=folderIds.getOrPut(folder){1_000_000+(folderIds.values.maxOrNull()?.minus(1_000_000)?:-1)+1};MediaCollection(id,albumOverrides.optString("name:$id",folder),rows.map{it.id}.filter{it !in albumOverrides.ints("excluded:$id")})}.filter{!albumOverrides.optBoolean("hidden:${it.id}")}
    val updated=albums.filter{it.id<1_000_000}.map{it.copy(members=it.members.filter{member->member in media.indices})}+system
    if(albums.toList()!=updated){albums.clear();albums.addAll(updated)}
  }
  val items=mutableStateListOf<Int>().apply{addAll(if(saved.has("items"))saved.ints("items").filter{connected||it in catalog.indices}.distinct() else if(connected)emptyList() else (0..11).toList())}
  val albums=mutableStateListOf<MediaCollection>()
  var searches by mutableStateOf(if(saved.has("searches"))saved.strings("searches") else if(connected)emptyList() else listOf("旅行","夏夜"))
  init {if(saved.has("albums"))saved.optJSONArray("albums")?.let{a->repeat(a.length()){val j=a.getJSONObject(it);albums.add(MediaCollection(j.optInt("id"),j.optString("name"),j.ints("members").filter{connected||it in items}.distinct()))}} else if(!connected){albums.addAll(listOf(MediaCollection(0,"旅行",listOf(0,1,6,7)),MediaCollection(1,"日常",listOf(2,3,8,9)),MediaCollection(2,"光影",listOf(4,5,10,11))))}}
  private var timelineSamples=saved.optBoolean("timelineSamples",false)
  fun ensureTimelineSamples(){if(!timelineSamples){importItems((18..125).toList());timelineSamples=true}}
  fun createAlbum(name:String,parentId:Int?=null):Int? {if(backend?.managesLibrary==true)return backend.createAlbum(name,parentId);val clean=name.trim().take(40);if(clean.isEmpty()||albums.any{it.name.equals(clean,true)})return null;val id=(albums.filter{it.id<1_000_000}.maxOfOrNull{it.id}?:-1)+1;albums.add(MediaCollection(id,clean,emptyList(),parentId));return id}
  fun renameAlbum(id:Int,name:String):Boolean {if(backend?.managesLibrary==true)return backend.renameAlbum(id,name);if(connected&&id>=1_000_000){val n=name.trim();val i=albums.indexOfFirst{it.id==id};if(i<0||n.isBlank())return false;albumOverrides.put("name:$id",n);albums[i]=albums[i].copy(name=n);return true};val n=name.trim().take(40);val i=albums.indexOfFirst{it.id==id};if(i<0||n.isBlank()||albums.any{it.id!=id&&it.name.equals(n,true)})return false;albums[i]=albums[i].copy(name=n);return true}
  fun removeAlbumMembers(id:Int,ids:Collection<Int>){if(backend?.managesLibrary==true){backend.moveItems(ids.toSet(),null);return};if(connected&&id>=1_000_000)albumOverrides.put("excluded:$id",JSONArray((albumOverrides.ints("excluded:$id")+ids).distinct()));val i=albums.indexOfFirst{it.id==id};if(i>=0)albums[i]=albums[i].copy(members=albums[i].members.filterNot{it in ids})}
  fun deleteAlbum(id:Int){if(backend?.managesLibrary==true){backend.deleteAlbum(id);return};if(connected&&id>=1_000_000)albumOverrides.put("hidden:$id",true);albums.removeAll{it.id==id}}
  fun findAlbums(query:String)=albums.filter{it.name.contains(query.trim(),true)}.map{album->if(connected)album.copy(members=album.members.filter{catalog.getOrNull(it)?.present==true})else album}
  fun importItems(ids:Collection<Int>):Int {val added=ids.filter{it in catalog.indices&&it !in items}.distinct();items.addAll(added);return added.size}
  fun addToAlbum(album:Int,ids:Collection<Int>):Int {if(backend?.managesLibrary==true){backend.moveItems(ids.toSet(),album);return ids.size};val index=albums.indexOfFirst{it.id==album};if(index<0||connected&&album>=1_000_000)return 0;val old=albums[index];val added=ids.filter{it in items&&it !in old.members}.distinct();albums[index]=old.copy(members=old.members+added);return added.size}
  fun moveAlbumGroups(ids:Set<Int>,target:Int?){if(backend?.managesLibrary==true){backend.moveAlbums(ids,target);return};val parents=albums.associate{it.id to it.parentId};if(!GalleryAlbumRules.canMove(ids,target,parents))return;val roots=GalleryAlbumRules.roots(ids,parents);for(i in albums.indices)if(albums[i].id in roots)albums[i]=albums[i].copy(parentId=target)}
  fun deleteAlbumGroups(ids:Set<Int>){if(backend?.managesLibrary==true){backend.deleteAlbums(ids);return};val clean=ids.filter{GalleryAlbumRules.selectable(it)}.toSet();val parents=albums.associate{it.id to it.parentId};for(i in albums.indices){albums[i]=albums[i].copy(parentId=GalleryAlbumRules.survivingParent(albums[i].parentId,clean,parents))};albums.removeAll{it.id in clean}}
  fun find(query:String,kind:Int=0,scope:List<Int> = items.toList()):List<Int> {val available=items.toHashSet();return scope.filter{id->id in available&&id in catalog.indices}.filter{id->val item=catalog[id];(kind==0||kind==1&&!item.video||kind==2&&item.video)&&(query.isBlank()||("${item.name} ${item.tags} ${item.date} "+item.date.replace("年","/").replace("月","/").replace("日","")).contains(query.trim(),true))}}
  fun rememberSearch(term:String){searches=recordMediaSearch(searches,term)}
  fun savedState() = GallerySave(albumOverrides.toString(),folderIds.toMap(),timelineSamples,
      items.toList(),searches,albums.toList())
  fun json()=JSONObject(savedState().encode())
}
internal data class GallerySave(val overrides:String,val folderIds:Map<String,Int>,val timelineSamples:Boolean,
    val items:List<Int>,val searches:List<String>,val albums:List<MediaCollection>){
  fun encode()=JSONObject().put("albumOverrides",JSONObject(overrides)).put("folderIds",JSONObject(folderIds)).put("timelineSamples",timelineSamples).put("items",JSONArray(items)).put("searches",JSONArray(searches)).put("albums",JSONArray(albums.map{JSONObject().put("id",it.id).put("name",it.name).put("members",JSONArray(it.members))})).toString()
}
internal data class ReadingBook(val id:Int,val title:String,val author:String,val cover:Int,val total:Int,val initialPage:Int,val english:String,val key:String="",val coverPath:String?=null)
private val bookCovers=listOf(R.drawable.ms_book_0,R.drawable.ms_book_1,R.drawable.ms_book_2,R.drawable.ms_book_3,R.drawable.ms_book_4,R.drawable.ms_book_5,R.drawable.ms_book_6,R.drawable.ms_book_7,R.drawable.ms_book_8)
private val demoBookCatalog=listOf("留白之间","山海来信","慢读","看见日常","光与影","设计的温度","时间之书","风的手记","生活片段","远方来信","纸上时光","新的故事").mapIndexed{id,name->val percent=listOf(42,18,65,78,12,35,100,100,100,0,0,0)[id];val total=if(id==0)162 else 200;ReadingBook(id,name,listOf("林木","许诺","沈清和")[id%3],bookCovers[id%9],total,(percent*total/100f).roundToInt(),listOf("The\nSpace\nBetween","Letters\nfrom\nthe Sea","Read\nSlowly","Everyday\nStories","Light\nand\nShadow","The\nWarmth\nof Design","A Book\nof\nTime","Notes\nof the\nWind","Life\nin\nFragments")[id%9])}
internal class ReadingState(saved:JSONObject=JSONObject(),val connected:Boolean=false) {
  // Each host owns its catalog. A recreated activity must not mutate a pager still exiting.
  var bookCatalog by mutableStateOf(if (connected) emptyList() else demoBookCatalog)
    private set
  private var actual by mutableStateOf<Map<Int, ReadingItem>>(emptyMap())
  fun sync(catalog: List<ReadingBook>, visible: Map<Int, ReadingItem>, ids: List<Int>) {
    bookCatalog = catalog
    actual = visible
    if (ids != books.toList()) {
      books.clear()
      books.addAll(ids)
    }
  }
  val books=mutableStateListOf<Int>().apply{addAll(if(saved.has("books"))saved.ints("books").filter{connected||it in bookCatalog.indices}.distinct() else if(connected)emptyList() else (0..8).toList())}
  val pages=mutableStateMapOf<Int,Int>().apply {
    val stored=saved.optJSONObject("pages")
    if(connected) {
      if (stored != null) stored.keys().forEach { key -> key.toIntOrNull()?.let { id -> put(id,stored.optInt(key,0)) } }
    } else bookCatalog.forEach { book ->
      put(book.id,stored?.optInt(book.id.toString(),book.initialPage)?.coerceIn(0,book.total)?:book.initialPage)
    }
  }
  var current by mutableIntStateOf(saved.optInt("current",0).takeIf{it in books}?:books.firstOrNull()?:0)
  var searches by mutableStateOf(if(saved.has("searches"))saved.strings("searches") else listOf("留白","山海"))
  val categories=mutableStateListOf<MediaCollection>().apply{saved.optJSONArray("categories")?.let{a->repeat(a.length()){val j=a.getJSONObject(it);add(MediaCollection(j.optInt("id"),j.optString("name"),j.ints("members").filter{connected||it in books}.distinct()))}}}
  fun open(id:Int):Boolean {if(id !in books)return false;current=id;if(page(id)==0)seek(id,1);return true}
  fun page(id:Int)=pages[id]?:0
  fun progress(id:Int)=if(connected)actual[id]?.progress?:0f else if(id in bookCatalog.indices)page(id).toFloat()/bookCatalog[id].total else 0f
  fun seek(id:Int,page:Int){if(id in books)pages[id]=page.coerceIn(0,bookCatalog[id].total)}
  fun position(id: Int): String = if (connected) actual[id]?.location.orEmpty() else {
    if (page(id) == 0) "未读" else "第 ${page(id)} / ${bookCatalog[id].total} 页"
  }
  fun started(id: Int) = if (connected) {
    val book = actual[id]
    book != null && (book.lastReadAt > 0 || book.progress > 0f || (book.location.isNotBlank() && book.location != "未读"))
  } else page(id) > 0

  private fun byRecentReading(ids: List<Int>): List<Int> = if (connected) {
    ids.sortedByDescending { actual[it]?.lastReadAt ?: 0L }
  } else ids.sortedByDescending { it == current }

  fun recentBook() = mostRecentStarted(books, ::started) {
    if(connected) actual[it]?.lastReadAt ?: 0L else if(it==current) 1L else 0L
  }
  fun inProgress() = byRecentReading(books.filter { started(it) && progress(it) < 1f })
  fun completed() = byRecentReading(books.filter { progress(it) >= 1f })
  fun importBooks(ids:Collection<Int>):Int {val added=ids.filter{it in bookCatalog.indices&&it !in books}.distinct();books.addAll(added);return added.size}
  fun createCategory(name:String):Int? {val clean=name.trim().take(40);if(clean.isBlank()||categories.any{it.name.equals(clean,true)})return null;val id=(categories.maxOfOrNull{it.id}?:-1)+1;categories.add(MediaCollection(id,clean,emptyList()));return id}
  fun addToCategory(id:Int,ids:Collection<Int>):Int {val i=categories.indexOfFirst{it.id==id};if(i<0)return 0;val old=categories[i];val added=ids.filter{it in books&&it !in old.members}.distinct();categories[i]=old.copy(members=old.members+added);return added.size}
  fun renameCategory(id:Int,name:String):Boolean {val n=name.trim().take(40);val i=categories.indexOfFirst{it.id==id};if(i<0||n.isBlank()||categories.any{it.id!=id&&it.name.equals(n,true)})return false;categories[i]=categories[i].copy(name=n);return true}
  fun removeCategoryMembers(id:Int,ids:Collection<Int>){val i=categories.indexOfFirst{it.id==id};if(i>=0)categories[i]=categories[i].copy(members=categories[i].members.filterNot{it in ids})}
  fun deleteCategory(id:Int){categories.removeAll{it.id==id}}
  fun find(query:String,scope:List<Int> = books.toList())=scope.filter{it in books&&("${bookCatalog[it].title} ${bookCatalog[it].author}").contains(query.trim(),true)}
  fun rememberSearch(term:String){searches=recordMediaSearch(searches,term)}
  fun savedState() = ShelfSave(books.toList(),current,pages.toMap(),searches,categories.toList())
  fun json()=JSONObject(savedState().encode())
}
internal data class ShelfSave(val books:List<Int>,val current:Int,val pages:Map<Int,Int>,
    val searches:List<String>,val categories:List<MediaCollection>){
  fun encode()=JSONObject().put("books",JSONArray(books)).put("current",current).put("pages",JSONObject().apply{pages.forEach{(id,p)->put(id.toString(),p)}}).put("searches",JSONArray(searches)).put("categories",JSONArray(categories.map{JSONObject().put("id",it.id).put("name",it.name).put("members",JSONArray(it.members))})).toString()
}
private fun JSONObject.strings(key:String)=optJSONArray(key)?.let{a->List(a.length()){a.optString(it)}.filter{it.isNotBlank()}}?:emptyList()
private fun recordMediaSearch(old:List<String>,term:String):List<String> {val t=term.trim();return if(t.isBlank())old else (listOf(t)+old.filterNot{it.equals(t,true)}).take(20)}
internal val LocalGallery=staticCompositionLocalOf<GalleryState>{error("GalleryState missing")}
internal val LocalPrivateGallery=staticCompositionLocalOf<GalleryState>{error("PrivateGallery missing")}
internal val LocalReading=staticCompositionLocalOf<ReadingState>{error("ReadingState missing")}
@Composable internal fun MediaStateHost(includeReading:Boolean=true,content:@Composable ()->Unit) {
  val context=LocalContext.current;val store=remember{PrototypeStore(context)}
  val connection=LocalGalleryConnection.current
  val backendState=connection?.backend?.state?.collectAsState()?.value
  val galleryKey=connection?.backend?.libraryKey?:"gallery"
  var galleryReady by remember(connection){mutableStateOf(connection==null)}
  val gallery=remember(connection){GalleryState(store.read(galleryKey),connection!=null,connection?.backend).apply{if(connection==null)ensureTimelineSamples()}}
  val readingBackend=LocalReadingBackend.current
  val readingSnapshot=readingBackend?.state?.collectAsState()?.value
  var readingReady by remember(readingBackend){mutableStateOf(readingBackend==null)}
  val readingKey=if(readingBackend!=null)"reading_connected_v1"else "reading"
  val reading=remember(readingBackend){ReadingState(store.read(readingKey),readingBackend!=null)}
  // Progress/loading flags must not restart a catalog projection.
  LaunchedEffect(reading,readingSnapshot?.initialized,readingSnapshot?.books){
    val rows=readingSnapshot?.takeIf{it.initialized}?.books ?: return@LaunchedEffect
    val (catalog, visible, ids) = withContext(Dispatchers.Default) {
      val mapped = rows.map { row -> ReadingBook(row.id,row.title,row.author,R.drawable.ms_cover_empty,100,0,"",row.key,row.cover) }
      val present = rows.filter { it.present }.associateBy { it.id }
      Triple(mapped, present, present.keys.toList())
    }
    reading.sync(catalog, visible, ids)
    readingReady=true
  }
  LaunchedEffect(gallery,backendState?.initialized,backendState?.media,backendState?.albums){
    val snapshot=backendState?.takeIf{it.initialized} ?: return@LaunchedEffect
    val previous=gallery.catalog.toList()
    val previousOrder=gallery.homePhotos
    val (catalog,visible,photos)=withContext(Dispatchers.Default){
      val format=java.text.SimpleDateFormat("yyyy年M月d日",java.util.Locale.CHINA)
      val mapped=snapshot.media.map{m->GalleryItem(m.id,m.name,-m.id-1,m.video,format.format(java.util.Date(m.timestamp)),m.seconds,m.folder,m.present)}
      val ids=mapped.filter{it.present}.map{it.id}
      val sameDates=previous.size==mapped.size && mapped.indices.all { i ->
        val a=previous[i];val b=mapped[i]
        a.id==b.id && a.present==b.present && a.video==b.video && a.date==b.date
      }
      val order=if(sameDates) previousOrder else orderedPhotoIds(ids){id->mapped.getOrNull(id)?.takeUnless{it.video}?.date}
      Triple(mapped,ids,order)
    }
    if(gallery.catalog.toList()!=catalog){gallery.catalog.clear();gallery.catalog.addAll(catalog)}
    gallery.homePhotos=photos
    gallery.sync(snapshot.media,snapshot.albums,visible)
    galleryReady=true
  }
  val privateGallery=remember{GalleryState(store.read("privateGallery").let{if(it.has("items"))it else JSONObject().put("items",JSONArray()).put("albums",JSONArray()).put("searches",JSONArray())})}
  if(includeReading) PersistProjection(store,"privateGallery",privateGallery::savedState,GallerySave::encode)
  if(galleryReady) PersistProjection(store,galleryKey,gallery::savedState,GallerySave::encode)
  if(includeReading && readingReady) PersistProjection(store,readingKey,reading::savedState,ShelfSave::encode)
  CompositionLocalProvider(LocalGalleryReady provides galleryReady, LocalShelfReady provides readingReady,
      LocalGallery provides gallery,LocalPrivateGallery provides privateGallery,LocalReading provides reading,content=content)
}

internal val LocalGalleryReady = compositionLocalOf { true }
internal val LocalShelfReady = compositionLocalOf { true }
