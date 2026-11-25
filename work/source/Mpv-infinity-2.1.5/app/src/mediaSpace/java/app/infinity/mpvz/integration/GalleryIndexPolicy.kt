package app.infinity.mpvz.integration

/** Keep tombstones so permission changes and file removal never recycle saved album handles. */
internal object GalleryIndexPolicy {
  fun <T> merge(old:List<T>,incoming:List<T>,replace:Boolean,key:(T)->String,hidden:(T)->T,identified:(T,Int)->T):List<T>{
    val positions=old.mapIndexed{index,item->key(item) to index}.toMap().toMutableMap()
    val result=old.map{if(replace)hidden(it)else it}.toMutableList()
    incoming.forEach{item->val id=positions.getOrPut(key(item)){result.size}
      if(id==result.size)result.add(identified(item,id))else result[id]=identified(item,id)
    }
    return result
  }
}
