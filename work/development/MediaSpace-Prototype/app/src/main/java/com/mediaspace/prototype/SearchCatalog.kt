package com.mediaspace.prototype

internal data class SearchRecord(val title:String,val origin:String)
internal fun searchRecords(query:String,type:Int,online:Boolean,platform:String,localIds:List<Int>):List<SearchRecord> {
  val origins=if(!online)listOf("本地") else platformNames.filter { visibleSearchPlatform(it) == it }
  return origins.flatMap{origin->
    val titles=if(type==0)(if(online)onlineTrackIds else localIds).map{demo[it].name}
      else if(!online&&localIds.isEmpty())emptyList() else if(type==1)listOf("周杰伦") else listOf("周杰伦精选")
    titles.map{SearchRecord(it,origin)}
  }.filter{(!online||visibleSearchPlatform(platform)=="全部平台"||it.origin==visibleSearchPlatform(platform))&&("周杰伦".contains(query,true)||it.title.contains(query,true))}
}
