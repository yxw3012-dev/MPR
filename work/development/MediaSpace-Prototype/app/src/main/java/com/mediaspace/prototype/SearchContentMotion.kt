package com.mediaspace.prototype

import androidx.compose.animation.*
import androidx.compose.animation.core.snap
import androidx.compose.animation.core.tween
import androidx.compose.foundation.layout.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.input.pointer.PointerEventPass
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.unit.dp

private data class SearchContentView(val query:String,val type:Int,val online:Boolean,val platform:String,val localIds:List<Int>) {
  val key:String=if(query.isBlank())"recent" else {
    val matches=searchRecords(query,type,online,platform,localIds).map{it.title+it.origin}
    if(matches.isEmpty())"empty" else "results:$type:$online:$platform:${matches.joinToString(",")}"
  }
}

/** Animate changes in visible content, not every keystroke with the same result set. */
@Composable internal fun SearchResults(query:String,type:Int,online:Boolean,platform:String,modifier:Modifier,likedTitles:Set<String>,onLike:(String)->Unit,onQuery:(String)->Unit,
  recentSearches:List<String>,onClearRecent:()->Unit,onChoose:(String,String)->Unit) {
  val localIds=LocalTransfers.current.localIds.toList()
  val target=remember(query,type,online,platform,localIds){SearchContentView(query,type,online,platform,localIds)}
  val distance=with(LocalDensity.current){8.dp.roundToPx()}
  AnimatedContent(targetState=target,modifier=modifier.fillMaxWidth(),contentKey={it.key},
    transitionSpec={
      (fadeIn(tween(180))+slideInVertically(tween(200)){distance} togetherWith
        fadeOut(tween(140))+slideOutVertically(tween(180)){-distance/2})
        .using(SizeTransform(clip=true){_,_->snap()})
    },label="search content") { shown ->
    val interactive=shown.key==target.key
    Box(Modifier.fillMaxSize().then(if(interactive)Modifier else Modifier.clearAndSetSemantics{})
      .pointerInput(interactive){if(!interactive)awaitPointerEventScope{while(true)awaitPointerEvent(PointerEventPass.Initial).changes.forEach{it.consume()}}}) {
      SearchResultsBody(shown.query,shown.type,shown.online,shown.platform,Modifier.fillMaxSize(),likedTitles,
        {if(interactive)onLike(it)},{if(interactive)onQuery(it)},recentSearches,{if(interactive)onClearRecent()}) { title,origin ->
        if(interactive)onChoose(title,origin)
      }
    }
  }
}
