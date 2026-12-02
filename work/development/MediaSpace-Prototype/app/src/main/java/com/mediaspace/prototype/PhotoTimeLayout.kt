package com.mediaspace.prototype

import kotlin.math.ceil
import kotlin.math.max
import kotlin.math.min
import kotlin.math.floor
internal data class DatedPhoto(val id:Int,val year:Int,val month:Int,val day:Int)
internal data class TimeRect(val left:Float,val top:Float,val width:Float,val height:Float,val alpha:Float=1f)
internal data class TimeLabel(val text:String,val x:Float,val y:Float,val first:Int,val alpha:Float=1f)
internal data class TimeMonth(val key:String,val rect:TimeRect,val first:Int)
internal data class TimeLayout(val photos:Map<Int,TimeRect>,val labels:List<TimeLabel>,val months:List<TimeMonth>,val height:Float)
private val dateNumbers = Regex("\\d+")
internal fun datedPhotos(ids:List<Int>,catalog:List<GalleryItem> = galleryCatalog,byImportDate:Boolean=false)=ids.map{id->val item=catalog[id];val numbers=dateNumbers.findAll(if(byImportDate)item.importDate else item.date).map{it.value.toInt()}.toList();DatedPhoto(id,numbers.getOrElse(0){0},numbers.getOrElse(1){0},numbers.getOrElse(2){0})}.sortedWith(compareByDescending<DatedPhoto>{it.year}.thenByDescending{it.month}.thenByDescending{it.day})
internal fun timePhotoLayout(data:List<DatedPhoto>,width:Float,mode:Int,unit:Float=1f,fontScale:Float=1f):TimeLayout {
  val photos=linkedMapOf<Int,TimeRect>();val labels=mutableListOf<TimeLabel>();val months=mutableListOf<TimeMonth>();var y=0f
  val line=max(16f,13f*fontScale)*unit;val groupGap=16f*unit;val gap=6f*unit
  if(mode<2){
    val columns=if(mode==0)4 else 6;val side=((width-gap*(columns-1))/columns).coerceAtLeast(1f)
    data.groupBy{if(mode==0)"${it.year}年${it.month}月${it.day}日" else "${it.year}年${it.month}月"}.forEach{(label,group)->
      if(y>0)y+=groupGap;labels.add(TimeLabel(label,0f,y,group.first().id));y+=line+gap
      group.forEachIndexed{i,photo->photos[photo.id]=TimeRect((i%columns)*(side+gap),y+(i/columns)*(side+gap),side,side)}
      val rows=ceil(group.size.toFloat()/columns).toInt();y+=rows*side+(rows-1).coerceAtLeast(0)*gap
    }
  } else {
    val columns=9;val tileGap=2f*unit;val side=((width-tileGap*(columns-1))/columns).coerceAtLeast(1f)
    data.groupBy{it.year}.forEach{(year,yearPhotos)->
      if(y>0)y+=24f*unit;labels.add(TimeLabel(year.toString()+"年",0f,y,yearPhotos.first().id));y+=line+gap
      yearPhotos.chunked(columns).forEach{row->
        val cell=((width-tileGap*(row.size-1))/row.size).coerceAtLeast(1f)
        row.forEachIndexed{i,photo->photos[photo.id]=TimeRect(i*(cell+tileGap),y,cell,side)}
        y+=side+tileGap
      };y-=tileGap
    }
  }
  return TimeLayout(photos,labels,months,y+24f*unit)
}
internal fun timePhotoRect(layouts:List<TimeLayout>,id:Int,level:Float):TimeRect? {
  val lo=floor(level.coerceIn(0f,2f)).toInt();val hi=(lo+1).coerceAtMost(2);val t=level-lo
  val a=layouts[lo].photos[id]?:return null;val b=layouts[hi].photos[id]?:a
  fun mix(x:Float,y:Float)=x+(y-x)*t
  return TimeRect(mix(a.left,b.left),mix(a.top,b.top),mix(a.width,b.width),mix(a.height,b.height),mix(a.alpha,b.alpha))
}
internal fun timePhotoHeight(layouts:List<TimeLayout>,level:Float):Float {val lo=floor(level.coerceIn(0f,2f)).toInt();val hi=(lo+1).coerceAtMost(2);return layouts[lo].height+(layouts[hi].height-layouts[lo].height)*(level-lo)}

internal fun photoEntryHit(r:TimeRect,entry:Float,x:Float,y:Float,unit:Float):Boolean {val alpha=r.alpha*(1f-entry).coerceIn(0f,1f);val top=r.top+28f*unit*entry;return alpha>.1f&&x>=r.left&&x<=r.left+r.width&&y>=top&&y<=top+r.height}

