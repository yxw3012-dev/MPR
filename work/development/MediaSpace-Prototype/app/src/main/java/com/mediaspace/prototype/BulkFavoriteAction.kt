package com.mediaspace.prototype

import android.widget.Toast
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.layout.size
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.launch

/** Share-up outline is intentionally a single, one-shot upward movement. */
@Composable internal fun BulkFavoriteAction(route:OnlineRoute,sort:Int,hidden:Set<Int> = emptySet()) {
  val binding=LocalConnectedOnline.current ?: return
  val context=LocalContext.current
  val scope=rememberCoroutineScope()
  val page=binding.page(route)
  val entity=binding.entity(route)?.id.orEmpty()
  val revision=binding.snapshot.accountRevision
  val section=if(route.key=="userlist")"playlist" else route.key
  var busy by remember(route,revision){mutableStateOf(false)}
  var confirm by remember(route,revision){mutableStateOf(false)}
  val offset=remember{Animatable(0f)}
  IconButton(enabled=!busy&&(page.tracks.isNotEmpty()||page.more),onClick={
    confirm=true
    scope.launch{offset.snapTo(0f);offset.animateTo(-2f,tween(100));offset.animateTo(0f,tween(140))}
  }){
    val ink=MusicVisual.ink
    Canvas(Modifier.size(20.dp).semantics { contentDescription="全部收藏" }){
      val u=size.width/24f
      val w=1.6f*u
      fun line(x:Float,y:Float,X:Float,Y:Float)=drawLine(ink,Offset(x*u,y*u),Offset(X*u,Y*u),w,StrokeCap.Round)
      val y=offset.value
      line(12f,3.5f+y,12f,14.5f+y);line(8f,7f+y,12f,3.5f+y);line(12f,3.5f+y,16f,7f+y)
      line(5.5f,12f,5.5f,18f);line(5.5f,18f,7.5f,20f);line(7.5f,20f,16.5f,20f)
      line(16.5f,20f,18.5f,18f);line(18.5f,18f,18.5f,12f)
    }
  }
  if(confirm)AlertDialog(onDismissRequest={confirm=false},title={Text("收藏全部歌曲")},
    text={Text((if(page.more||page.loading)"将此列表中的全部歌曲" else "将此列表中的 ${(page.tracks.size-hidden.size).coerceAtLeast(0)} 首歌曲")+"加入我的收藏？\n已收藏的歌曲会自动跳过。")},
    dismissButton={TextButton(onClick={confirm=false}){Text("取消")}},
    confirmButton={TextButton(enabled=!busy,onClick={
      confirm=false;busy=true
      val excluded=hidden.mapNotNull(binding::songId).toSet()
      scope.launch{
        try{
          val result=binding.backend.addAllFavorites(route.platform,section,entity,sort,excluded)
          Toast.makeText(context,if(result.added==0)"这些歌曲已全部收藏" else "已收藏 ${result.added} 首，跳过 ${result.skipped} 首",Toast.LENGTH_SHORT).show()
        }catch(e:CancellationException){throw e}catch(_:Exception){
          Toast.makeText(context,"未能完整收藏，请重试",Toast.LENGTH_SHORT).show()
        }finally{busy=false}
      }
    }){Text("全部收藏")}})
}
