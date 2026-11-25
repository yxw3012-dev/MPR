/* SPDX-License-Identifier: AGPL-3.0-or-later */
package app.infinity.mpvz.music

import kotlinx.serialization.json.*
import org.jsoup.Jsoup
import java.util.Locale

/** Keep platform field aliases and placeholder IDs out of UI identity. */
object PlatformContentCodec {
  fun text(row:JsonObject,vararg keys:String):String {
    fun key(value:String)=value.replace("_","").lowercase(Locale.ROOT)
    for(name in keys){
      val values=listOfNotNull(row[name])+row.filterKeys{key(it)==key(name)&&it!=name}.values
      for(value in values){val text=(value as? JsonPrimitive)?.contentOrNull?.trim();if(!text.isNullOrBlank()&&text!="null")return text}
    }
    return ""
  }
  fun id(row:JsonObject,vararg keys:String):String=keys.firstNotNullOfOrNull{key->text(row,key).takeIf{it.isNotBlank()&&it!="0"&&it!="-1"}}.orEmpty()
  fun qqCollection(row:JsonObject,album:Boolean=false,own:Boolean=false):PlatformCollection? {
    val nested=(row[if(album)"album" else "diss"] as? JsonObject)?:row
    val data=JsonObject(row+nested)
    val realId=if(album)id(data,"album_mid","albummid","mid","albumid","id") else id(data,"dissid","tid","id")
    val dir=id(data,"dirid")
    val target=realId.ifBlank{if(!album&&own&&dir.isNotBlank())"dir:$dir" else ""}
    if(target.isBlank())return null
    val name=text(data,*(if(album)arrayOf("album_name","albumname","name","title") else arrayOf("diss_name","dissname","name","title")))
    var cover=text(data,"diss_cover","logo","picurl","pic_url","album_pic","album_cover","cover","cover_url","pic")
    if(cover.startsWith("//"))cover="https:$cover"
    if(cover.isBlank()&&album&&realId.isNotBlank())cover="https://y.gtimg.cn/music/photo_new/T002R500x500M000$realId.jpg"
    return PlatformCollection(target,Jsoup.parse(name).text().ifBlank{if(album)"未命名专辑"else if(dir=="201")"我喜欢"else "未命名歌单"},cover,
      text(data,"song_cnt","songnum","song_count").takeIf{it.isNotBlank()}?.let{"$it 首"}.orEmpty(),if(album)"album"else "playlist")
  }
  /** Playlist creation/subscription protocol: type 0 is created, type 1 is subscribed. */
  fun kugouOwned(row:JsonObject,owner:String):Boolean? {
    if(text(row,"is_def") in setOf("1","2")) return true
    val creator=id(row,"list_create_userid","create_userid","creator_userid")
    if(creator.isNotBlank()&&owner.isNotBlank()) return creator==owner
    return when(text(row,"type")) { "0" -> true; "1" -> false; else -> null }
  }
  fun distinctCollections(items:List<PlatformCollection>)=items.filter{it.id.isNotBlank()&&it.id!="0"}.distinctBy{it.kind+":"+it.id}
  fun shouldLoadNext(more:Boolean,loading:Boolean,error:String?,paused:Boolean):Boolean =
    more&&!loading&&error==null&&!paused
}
