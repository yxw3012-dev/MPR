package com.mediaspace.prototype

import androidx.compose.foundation.*
import androidx.compose.foundation.layout.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp

/** Collection operations change organization only, never delete media or books. */
@Composable internal fun CollectionManager(collections:List<MediaCollection>,kind:String,onClose:()->Unit,onRename:(Int,String)->Boolean,onRemove:(Int,Collection<Int>)->Unit,onDelete:(Int)->Unit,itemName:(Int)->String,itemImage:(Int)->Int) {
  var mode by remember{mutableStateOf("list")};var target by remember{mutableIntStateOf(-1)}
  var name by remember{mutableStateOf("")};var error by remember{mutableStateOf("")};var picked by remember{mutableStateOf(setOf<Int>())}
  val entry=collections.firstOrNull{it.id==target}
  fun choose(value:MediaCollection,action:String){target=value.id;name=value.name;error="";picked=emptySet();mode=action}
  fun dismiss(){if(mode=="list")onClose() else mode="list"}
  val action=when(mode){"rename"->"保存";"remove"->"移除";"delete"->"删除";else->"完成"}
  MediaDialog(when(mode){"rename"->"重命名"+kind;"remove"->"移除内容";"delete"->"删除"+kind;else->"管理"+kind},
    if(mode=="delete")"仅删除归类，书籍、照片和视频仍保留。" else entry?.name.takeIf{mode!="list"}?:"选择要管理的"+kind,
    {dismiss()},action,{
      when(mode){
        "rename"->if(entry!=null&&onRename(entry.id,name)){mode="list"}else error="请输入不同且非空的名称"
        "remove"->{entry?.let{onRemove(it.id,picked)};mode="list"}
        "delete"->{entry?.let{onDelete(it.id)};mode="list"}
        else->onClose()
      }
    },when(mode){"rename"->entry!=null&&name.isNotBlank();"remove"->entry!=null&&picked.isNotEmpty();"delete"->entry!=null;else->true}) {
      when(mode){
        "rename"->{MediaNameField(name,{name=it;error=""},"输入名称");if(error.isNotEmpty())MusicLabel(error,size=11,line=16)}
        "remove"->Column(Modifier.heightIn(max=300.dp).verticalScroll(rememberScrollState())){entry?.members?.forEach{id->MediaPickerRow(itemName(id),"",itemImage(id),id in picked){picked=if(id in picked)picked-id else picked+id}}}
        "delete"->MusicLabel("确认删除“"+(entry?.name?:"")+"”？",size=13,line=20)
        else->Column(Modifier.heightIn(max=320.dp).verticalScroll(rememberScrollState())){
          collections.forEach{value->
            MusicLabel(value.name,size=14,line=20);Spacer(Modifier.height(6.dp))
            Row(horizontalArrangement=Arrangement.spacedBy(16.dp)){
              QuietTextButton({choose(value,"rename")}){MusicLabel("重命名",size=12,line=20)}
              QuietTextButton({choose(value,"remove")}){MusicLabel("移除内容",size=12,line=20)}
              QuietTextButton({choose(value,"delete")}){MusicLabel("删除",size=12,line=20)}
            };Spacer(Modifier.height(10.dp));MusicRule();Spacer(Modifier.height(10.dp))
          }
        }
      }
    }
}
