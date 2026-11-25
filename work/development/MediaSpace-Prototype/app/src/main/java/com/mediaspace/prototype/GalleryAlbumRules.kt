package com.mediaspace.prototype

/** Album hierarchy rules shared by the destination page and persistence layer. */
object GalleryAlbumRules {
  const val RECENT=-2
  const val PRIVATE=-3
  fun selectable(id:Int)=id>=0
  fun descendants(ids:Set<Int>,parents:Map<Int,Int?>):Set<Int>{
    val result=ids.toMutableSet();var changed=true
    while(changed){changed=false;parents.forEach{(id,parent)->if(parent in result&&result.add(id))changed=true}}
    return result
  }
  fun roots(ids:Set<Int>,parents:Map<Int,Int?>)=ids.filterTo(linkedSetOf()){id->var p=parents[id];val seen=mutableSetOf<Int>();var nested=false;while(p!=null&&seen.add(p)){if(p in ids){nested=true;break};p=parents[p]};!nested}
  fun coverMember(id:Int,members:Map<Int,List<Int>>,parents:Map<Int,Int?>,visible:Set<Int>):Int?{
    val queue=java.util.ArrayDeque<Int>();val seen=mutableSetOf<Int>();queue.add(id)
    while(queue.isNotEmpty()){val album=queue.removeFirst();if(!seen.add(album))continue;members[album]?.firstOrNull{it in visible}?.let{return it};parents.forEach{(child,parent)->if(parent==album)queue.add(child)}}
    return null
  }
  fun survivingParent(parent:Int?,deleted:Set<Int>,parents:Map<Int,Int?>):Int?{var p=parent;val seen=mutableSetOf<Int>();while(p!=null&&p in deleted&&seen.add(p))p=parents[p];return p.takeIf{it !in deleted}}
  fun canMove(ids:Set<Int>,target:Int?,parents:Map<Int,Int?>):Boolean=ids.isNotEmpty()&&ids.all{selectable(it)&&it in parents}&&(target==null||target in parents&&selectable(target)&&target !in descendants(ids,parents))
}
