package com.mediaspace.prototype

import androidx.compose.runtime.*
import org.json.JSONArray
import org.json.JSONObject

internal class PlaybackState(saved:JSONObject=JSONObject()) {
  val queue=mutableStateOf(if(saved.has("queue"))saved.ints("queue").filter{it in demo.indices} else localTrackIds)
  val source=mutableIntStateOf(saved.optInt("source",-1).coerceIn(-1,5))
  val current=mutableIntStateOf(saved.optInt("current",11).coerceIn(demo.indices))
  val playing=mutableStateOf(saved.optBoolean("playing",true))
  val progress=mutableFloatStateOf(saved.optDouble("progress",58.0/222).toFloat().coerceIn(0f,1f))
  val likes=mutableStateOf(saved.ints("likes").filter{it in demo.indices}.toSet())
  val mode=mutableStateOf(runCatching{QueuePlayMode.valueOf(saved.optString("mode","SEQUENCE"))}.getOrDefault(QueuePlayMode.SEQUENCE))
  val queueSources=mutableStateMapOf<Int,Int>().apply{saved.optJSONObject("queueSources")?.let{j->j.keys().forEach{k->k.toIntOrNull()?.let{id->put(id,j.optInt(k,-1).coerceIn(-1,5))}}}}
  val historySources=mutableStateMapOf<Int,Int>().apply{saved.optJSONObject("historySources")?.let{j->j.keys().forEach{k->k.toIntOrNull()?.let{id->put(id,j.optInt(k,-1).coerceIn(-1,5))}}}}
  val searches=mutableStateOf(if(saved.has("searches"))saved.optJSONArray("searches")!!.let{a->List(a.length()){a.optString(it)}} else listOf("周杰伦","晴天","七里香","稻香"))
  val history=mutableStateListOf<Int>().apply{addAll(saved.ints("history").filter{it in demo.indices}.distinct())}
  private val plan=mutableStateListOf<Int>().apply{addAll(saved.ints("plan").filter{it in queue.value})}
  private var cursor by mutableIntStateOf(saved.optInt("cursor",0))
  init { if(queue.value.isNotEmpty()&&current.intValue !in queue.value)queue.value=listOf(current.intValue)+queue.value;prepare() }
  fun select(id:Int){current.intValue=id;source.intValue=queueSources[id]?:source.intValue}
  fun historySource(id:Int)=historySources[id]?:-1
  fun heard(id:Int){historySources[id]=source.intValue;history.remove(id);history.add(0,id);while(history.size>100)history.removeAt(history.lastIndex)}
  @JvmOverloads fun start(id:Int,ids:List<Int>,origin:Int=-1,origins:Map<Int,Int> = emptyMap()){if(id !in demo.indices)return;queueSources.clear();(ids+id).distinct().forEach{queueSources[it]=(origins[it]?:origin).coerceIn(-1,5)};source.intValue=queueSources[id]?:-1;queue.value=ids.distinct().filter{it in demo.indices}.let{if(id in it)it else listOf(id)+it};current.intValue=id;progress.floatValue=0f;playing.value=true;plan.clear();prepare();heard(id)}
  fun prepare() {
    if(mode.value!=QueuePlayMode.SHUFFLE)return
    if(plan.getOrNull(cursor)!=current.intValue||plan.any{it !in queue.value}){plan.clear();plan.add(current.intValue);cursor=0}
    if(cursor==plan.lastIndex)plan.addAll(queue.value.filter{it!=current.intValue}.shuffled())
  }
  fun next(delta:Int,automatic:Boolean=false):Int? {
    if(queue.value.isEmpty())return null
    val id=current.intValue
    if(automatic&&mode.value==QueuePlayMode.SINGLE)return id
    if(mode.value==QueuePlayMode.SHUFFLE){prepare();if(delta<0){if(cursor==0)return id;cursor--}else if(cursor<plan.lastIndex)cursor++;val result=plan.getOrNull(cursor)?:id;select(result);prepare();heard(result);return result}
    val index=queue.value.indexOf(id).coerceAtLeast(0)
    if(automatic&&index==queue.value.lastIndex)return null
    val result=queue.value[(index+delta+queue.value.size)%queue.value.size];select(result);heard(result);return result
  }
  fun preview():List<Int> = if(mode.value==QueuePlayMode.SHUFFLE&&queue.value.size>1&&plan.getOrNull(cursor)==current.intValue)
    listOf(plan.getOrNull(cursor-1)?:current.intValue,current.intValue,plan.getOrNull(cursor+1)?:current.intValue) else queue.value
  fun json()=JSONObject().put("queueSources",JSONObject().apply{queueSources.forEach{(id,p)->put(id.toString(),p)}}).put("historySources",JSONObject().apply{historySources.forEach{(id,p)->put(id.toString(),p)}}).put("source",source.intValue).put("searches",JSONArray(searches.value)).put("queue",JSONArray(queue.value)).put("current",current.intValue).put("playing",playing.value).put("progress",progress.floatValue).put("likes",JSONArray(likes.value.toList())).put("mode",mode.value.name).put("history",JSONArray(history)).put("plan",JSONArray(plan)).put("cursor",cursor)
}
internal fun JSONObject.ints(key:String):List<Int> = optJSONArray(key)?.let{a->List(a.length()){a.optInt(it,-1)}}?:emptyList()
internal val LocalPlayback=staticCompositionLocalOf<PlaybackState>{error("PlaybackState missing")}


