package app.infinity.mpvz.music

import kotlinx.serialization.json.*

internal fun musicSourcePlaybackHeaders(value:JsonElement?):Map<String,String> {
  if(value==null||value is JsonNull)return emptyMap()
  val objectValue=value as? JsonObject?:error("音源播放请求头格式无效")
  require(objectValue.size<=32){"音源播放请求头过多"}
  var bytes=0
  return objectValue.entries.associate{(name,raw)->
    val content=(raw as? JsonPrimitive)?.takeIf{it.isString}?.content?:error("音源播放请求头必须为文本")
    require(name.matches(Regex("[A-Za-z0-9!#$%&'*+.^_`|~-]+"))&&content.none{it=='\r'||it=='\n'||it=='\u0000'}){"音源播放请求头无效"}
    require(name.lowercase() !in setOf("host","proxy-authorization","connection","content-length","transfer-encoding","range")){"音源播放请求头不允许覆盖连接信息"}
    bytes+=name.toByteArray().size+content.toByteArray().size
    require(bytes<=16*1024){"音源播放请求头过大"}
    name to content
  }
}
