package com.mediaspace.prototype

import android.graphics.Bitmap
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.*
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.grid.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.Alignment
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

data class PrivateGalleryEntry(val id:String,val name:String,val path:String,val video:Boolean,val album:String?)
data class PrivateGalleryAlbum(val id:String,val name:String)
@OptIn(ExperimentalFoundationApi::class)
@Composable fun PrivateGalleryFrontend(items:List<PrivateGalleryEntry>,albums:List<PrivateGalleryAlbum>,onImport:()->Unit,onOpenVideo:(PrivateGalleryEntry)->Unit,onSave:(String?,String)->Unit,onDeleteAlbum:(String)->Unit,onMove:(Set<String>,String?)->Unit,thumbnail:suspend(PrivateGalleryEntry,Int)->Bitmap?,onBack:()->Unit){
  var album by remember{mutableStateOf<String?>(null)};var selected by remember{mutableStateOf(emptySet<String>())}
  var query by remember{mutableStateOf("")};var search by remember{mutableStateOf(false)};var menu by remember{mutableStateOf(false)}
  var dialog by remember{mutableStateOf("")};var target by remember{mutableStateOf<String?>(null)};var name by remember{mutableStateOf("")}
  var viewing by remember{mutableStateOf<PrivateGalleryEntry?>(null)}
  val rows=items.filter{(album==null||it.album==album)&&(query.isBlank()||it.name.contains(query,true))}
  fun back(){when{viewing!=null->viewing=null;selected.isNotEmpty()->selected=emptySet();search->search=false;album!=null->album=null;else->onBack()}}
  BackHandler{back()}
  Column(Modifier.fillMaxSize().background(Color.White).safeDrawingPadding()){
    Row(Modifier.height(48.dp)){MusicAction(R.drawable.ms_back,"返回",visual=20.dp){back()}}
    Box(Modifier.fillMaxWidth().weight(1f)){
      Column(Modifier.fillMaxSize()){
        MediaHeading("PRIVATE",albums.firstOrNull{it.id==album}?.name?:"私密相册",false)
        if(selected.isNotEmpty())Row(Modifier.padding(horizontal=24.dp),verticalAlignment=Alignment.CenterVertically){MusicLabel("已选 ${selected.size} 项",Modifier.weight(1f),size=12,line=20);QuietTextButton({selected=rows.map{it.id}.toSet()}){MusicLabel("全选")};QuietTextButton({dialog="move"}){MusicLabel("加入相册")};QuietTextButton({selected=emptySet()}){MusicLabel("取消")}}
        if(album==null&&selected.isEmpty())Row(Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()).padding(horizontal=24.dp),horizontalArrangement=Arrangement.spacedBy(16.dp)){albums.forEach{entry->QuietTextButton({album=entry.id}){MusicLabel(entry.name,size=12,line=20)}}}
        LazyVerticalGrid(GridCells.Fixed(4),Modifier.weight(1f).padding(horizontal=24.dp),horizontalArrangement=Arrangement.spacedBy(6.dp),verticalArrangement=Arrangement.spacedBy(6.dp)){
          items(rows,key={it.id}){entry->Box(Modifier.aspectRatio(1f).combinedClickable(onLongClick={selected=selected+entry.id},onClick={if(selected.isNotEmpty())selected=if(entry.id in selected)selected-entry.id else selected+entry.id else if(entry.video)onOpenVideo(entry)else viewing=entry})){
            PrivateGalleryPicture(entry,256,thumbnail,Modifier.fillMaxSize())
            if(entry.video)MusicLabel("▶",Modifier.align(Alignment.BottomStart).padding(4.dp),color=Color.White)
            if(entry.id in selected)Box(Modifier.fillMaxSize().background(Color.Black.copy(alpha=.3f)),contentAlignment=Alignment.TopEnd){MusicLabel("✓",Modifier.padding(6.dp),color=Color.White)}
          }}
        }
      }
      MusicSearchMotion(search,query,{query=it},{search=true},{search=false},{},menu,{menu=!menu},{menu=false},{choice->menu=false;when(choice){"新建相册"->{target=null;name="";dialog="name"};"管理相册"->dialog="manage";"添加"->onImport()}},placeholder="搜索私密照片、视频",menuItems=listOf("新建相册" to R.drawable.ms_ui_add,"管理相册" to R.drawable.ms_manage_album,"添加" to R.drawable.ms_import)){}
    }
  }
  when(dialog){
    "name"->MediaDialog(if(target==null)"新建相册"else"重命名相册","",{dialog=""},"保存",{onSave(target,name);dialog=""},name.isNotBlank()){MediaNameField(name,{name=it},"相册名称")}
    "manage"->MediaDialog("管理相册","删除相册只移除分组，文件仍保留",{dialog=""},"完成",{dialog=""}){Column(Modifier.heightIn(max=320.dp).verticalScroll(rememberScrollState())){albums.forEach{entry->MusicLabel(entry.name);Row{QuietTextButton({target=entry.id;name=entry.name;dialog="name"}){MusicLabel("重命名")};QuietTextButton({onDeleteAlbum(entry.id)}){MusicLabel("删除分组")}}}}}
    "move"->MediaDialog("加入相册","",{dialog=""},"完成",{dialog=""}){Column(Modifier.heightIn(max=320.dp).verticalScroll(rememberScrollState())){albums.forEach{entry->QuietTextButton({onMove(selected,entry.id);selected=emptySet();dialog=""}){MusicLabel(entry.name)}}}}
  }
  viewing?.let{entry->androidx.compose.ui.window.Dialog(onDismissRequest={viewing=null},properties=androidx.compose.ui.window.DialogProperties(usePlatformDefaultWidth=false)){Column(Modifier.fillMaxSize().background(Color.Black).safeDrawingPadding()){MusicAction(R.drawable.ms_back,"返回",tint=Color.White,visual=20.dp){viewing=null};PrivateGalleryPicture(entry,2048,thumbnail,Modifier.fillMaxWidth().weight(1f),true)}}}
}
@Composable private fun PrivateGalleryPicture(entry:PrivateGalleryEntry,size:Int,load:suspend(PrivateGalleryEntry,Int)->Bitmap?,modifier:Modifier,fit:Boolean=false){
  val bitmap by produceState<Bitmap?>(null,entry.path,size){value=withContext(Dispatchers.IO){load(entry,size)}}
  bitmap?.let{Image(it.asImageBitmap(),entry.name,modifier,contentScale=if(fit)ContentScale.Fit else ContentScale.Crop)}?:Box(modifier.background(MusicVisual.surface))
}

