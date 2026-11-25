package com.mediaspace.prototype

import androidx.activity.compose.BackHandler
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.expandVertically
import androidx.compose.animation.shrinkVertically
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.tween
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import androidx.compose.material3.AlertDialog
import androidx.compose.ui.graphics.Color

/** Fully interactive demonstration state; does not access device files or a network. */
@Composable internal fun ImportPage(onBack:()->Unit,likes:Set<Int>,onLike:(Int)->Unit,batchSession:BatchSession,onPlay:(Int)->Unit) {
  val transfers=LocalTransfers.current
  var batch by batchSession.enabled
  var selected by batchSession.selected
  val pending=batchSession.collapsing["import"]?:emptySet()
  SideEffect{
    batchSession.visible=transfers.tasks.map{it.songId}.filter{it !in pending}
    selected=selected.intersect(batchSession.visible.toSet())
  }
  var adding by remember{mutableStateOf(false)}
  var picker by remember{mutableStateOf<String?>(null)}
  var picked by remember{mutableStateOf(setOf<Int>())}
  var message by remember{mutableStateOf<String?>(null)}
  var action by remember{mutableStateOf<DownloadTask?>(null)}
  val rotation by animateFloatAsState(if(adding)45f else 0f,tween(240),label="import plus to close")
  BackHandler(adding){adding=false}
  Column(Modifier.fillMaxSize()) {
    Row(Modifier.fillMaxWidth().padding(start=16.dp,end=16.dp,top=8.dp).height(40.dp),verticalAlignment=Alignment.CenterVertically) {
      MusicAction(R.drawable.ms_back,"返回",Modifier.height(40.dp),visual=20.dp,onClick=onBack)
      Spacer(Modifier.weight(1f))
      Box(Modifier.width(48.dp).height(40.dp).semantics{contentDescription=if(adding)"关闭本地添加" else "本地添加"}.quietClick{adding=!adding},contentAlignment=Alignment.Center) {
        Canvas(Modifier.size(20.dp).graphicsLayer{rotationZ=rotation}) {
          val half=8.dp.toPx();val stroke=1.2.dp.toPx()
          drawLine(MusicVisual.ink,Offset(center.x-half,center.y),Offset(center.x+half,center.y),stroke)
          drawLine(MusicVisual.ink,Offset(center.x,center.y-half),Offset(center.x,center.y+half),stroke)
        }
      }
    }
    LazyColumn(Modifier.weight(1f).fillMaxWidth(),contentPadding=PaddingValues(start=24.dp,end=24.dp,bottom=24.dp)) {
      item {
        Box(Modifier.offset(x=(-24).dp).fillParentMaxWidth()){MusicPageHeading("IMPORT","BRING YOUR SOUND.",homeEyebrow=true)}
        AnimatedVisibility(adding,enter=fadeIn(tween(180))+expandVertically(tween(220)),exit=fadeOut(tween(140))+shrinkVertically(tween(220))) {
          Column(Modifier.fillMaxWidth().padding(bottom=16.dp)) {
            MusicRule()
            listOf("选择音乐文件","选择音乐文件夹").forEach { option ->
              Row(Modifier.fillMaxWidth().height(48.dp).quietClick{if(transfers.connected){if(option=="选择音乐文件")transfers.pickFiles?.invoke() else transfers.pickFolder?.invoke();adding=false}else{picker=option;picked=emptySet()}},verticalAlignment=Alignment.CenterVertically) {
                MusicLabel(option,Modifier.weight(1f));MusicAsset(R.drawable.ms_chevron_black,Modifier.size(16.dp))
              };MusicRule()
            }
          }
        }
        message?.let{MusicLabel(it,Modifier.padding(vertical=8.dp),size=12,line=20,color=MusicVisual.secondary)}
        Spacer(Modifier.height(16.dp));MusicEyebrow("02 / RECENT")
        Spacer(Modifier.height(12.dp));Row(Modifier.fillMaxWidth().height(48.dp),verticalAlignment=Alignment.CenterVertically){MusicLabel(if(batch)"已选 ${selected.size} 首" else "最近导入",Modifier.weight(1f),size=18,line=28);BatchAction(batch,visual=20.dp){batch=!batch;selected=emptySet()}}
        Spacer(Modifier.height(2.dp));MusicRule()
      }
      itemsIndexed(transfers.tasks,key={_,task->task.songId}) { index,task ->
        FavoriteCollapsingRow(task.songId in pending,showDivider=false) {
          ImportRecordRow(task,index,task.songId in likes,batch,task.songId in selected,
            onLike={onLike(task.songId)},onCheck={selected=if(task.songId in selected)selected-task.songId else selected+task.songId},
            onOpen={if(batch)selected=if(task.songId in selected)selected-task.songId else selected+task.songId else action=task},
            onStartSelection=if(!batch&&task.songId !in pending){{batch=true;selected=setOf(task.songId)}} else null)
        }
      }
    }
  }
  picker?.let{mode->
    MediaDialog(mode,"选择需要导入的文件",{picker=null},"添加",{if(picked.isNotEmpty()){val count=picked.count{it !in transfers.localIds};transfers.addLocal(picked);message=if(count>0)"已添加 $count 首到本地音乐"else"所选音乐已在本地";picker=null;adding=false}},picked.isNotEmpty()){
      Column(Modifier.heightIn(max=360.dp).verticalScroll(rememberScrollState())){
        if(mode=="选择音乐文件夹")QuietTextButton({picked=onlineTrackIds.toSet()}){MusicLabel("周杰伦精选 · 10 首")}
        else onlineTrackIds.forEach{id->QuietTextButton({picked=if(id in picked)picked-id else picked+id}){MusicLabel((if(id in picked)"✓ "else"")+demo[id].name)}}
      }
    }
  }
  action?.let{task->
    MediaDialog(demo[task.songId].name,"",{action=null},"关闭",{action=null},showCancel=false){Column{
        task.failureReason?.let{MusicLabel(it,maxLines=4,line=20,color=MusicVisual.secondary)}
        fun closeAfter(block:()->Unit){block();action=null}
        when(task.status) {
          TransferStatus.RUNNING->QuietTextButton(onClick={closeAfter{task.status=TransferStatus.PAUSED}}){MusicLabel("暂停下载")}
          TransferStatus.PAUSED->QuietTextButton(onClick={closeAfter{task.status=TransferStatus.WAITING}}){MusicLabel("继续下载")}
          TransferStatus.FAILED->QuietTextButton(onClick={closeAfter{task.status=TransferStatus.WAITING}}){MusicLabel("重试")}
          TransferStatus.DONE->QuietTextButton(onClick={closeAfter{onPlay(task.songId)}}){MusicLabel("播放")}
          else->Unit
        }
        QuietTextButton(onClick={closeAfter{transfers.removeRecords(setOf(task.songId))}}){MusicLabel(if(task.status==TransferStatus.DONE)"移除记录" else "取消下载")}
        if(task.status==TransferStatus.RUNNING&&!transfers.connected)QuietTextButton(onClick={closeAfter{task.status=TransferStatus.FAILED}}){MusicLabel("预览失败状态",size=12,color=MusicVisual.secondary)}
      }}
  }
}

