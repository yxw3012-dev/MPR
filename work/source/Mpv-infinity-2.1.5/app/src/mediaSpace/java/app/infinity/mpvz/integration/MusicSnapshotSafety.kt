package app.infinity.mpvz.integration

import org.json.JSONArray
import org.json.JSONObject
import org.json.JSONTokener

/**
 * Restore is all-or-nothing. An unreadable or partial snapshot is never interpreted as an
 * empty writable library. Leave the original preference bytes untouched until explicit repair.
 */
internal data class MusicSnapshotRestore<T>(val value:T,val canWrite:Boolean) {
  companion object {
    fun <T> read(readRaw:()->String?,empty:()->T,decode:(JSONObject)->T):MusicSnapshotRestore<T> =
      try {
        val raw=readRaw()
        val json=if(raw==null) JSONObject() else JSONTokener(raw).let { tokenizer ->
          // Android's recursive JSONTokener can exhaust the stack on corrupt nesting.
          val value = try {
            tokenizer.nextValue()
          } catch (_: StackOverflowError) {
            null // Rejected below just like a non-object root.
          }
          require(value is JSONObject && tokenizer.nextClean()=='\u0000') { "Incomplete snapshot" }
          value
        }
        MusicSnapshotRestore(decode(json),true)
      } catch (_:Exception) {
        MusicSnapshotRestore(empty(),false)
      }
  }
}

internal const val LOCAL_SNAPSHOT_UNREADABLE = "本地音乐记录读取异常，原记录已保留；本次播放记录不会写入"
internal const val ONLINE_SNAPSHOT_UNREADABLE = "在线音乐记录读取异常，原记录已保留；暂时不能修改本地歌单和收藏记录"

/** Missing keys are allowed for legacy snapshots; present keys must have the correct type. */
internal fun JSONObject.snapshotArray(key:String):JSONArray? =
  if(has(key)) get(key) as? JSONArray ?: error("Invalid array: $key") else null
internal fun JSONObject.snapshotObject(key:String):JSONObject? =
  if(has(key)) get(key) as? JSONObject ?: error("Invalid object: $key") else null
internal fun JSONArray.snapshotStrings():List<String> = List(length()) { get(it) as? String ?: error("Invalid string") }
internal fun JSONObject.snapshotStrings(key:String):List<String> = snapshotArray(key)?.snapshotStrings().orEmpty()
internal fun JSONObject.snapshotString(key:String,required:Boolean=false):String? {
  if(!has(key)&&!required)return null
  return get(key) as? String ?: error("Invalid string: $key")
}
internal fun JSONObject.snapshotNumber(key:String,required:Boolean=false):Long? {
  if(!has(key)&&!required)return null
  val value=get(key)
  require(value is Number && value.toDouble().isFinite() && value.toDouble()==value.toLong().toDouble()) { "Invalid integer: $key" }
  return value.toLong()
}
internal fun JSONObject.validateSnapshotSchema() {
  require(snapshotNumber("schema")==null || snapshotNumber("schema")==1L) { "Unsupported snapshot schema" }
}

internal fun validateOnlineMusicSnapshot(json:JSONObject):JSONObject {
  json.validateSnapshotSchema()
  listOf("saved","seededLikes","cloudEntities").forEach { json.snapshotStrings(it) }
  listOf("entities","remoteEntities").forEach { key ->
    val seen=mutableSetOf<String>()
    json.snapshotArray(key)?.let { rows -> repeat(rows.length()) { index ->
      val row=rows.getJSONObject(index)
      val id=row.snapshotString("id",true)!!
      require(id.isNotBlank()&&seen.add(id)) { "Invalid collection id" }
      val platform=row.snapshotNumber("platform",true)!!
      require(platform in 0L..5L) { "Invalid platform" }
      row.snapshotString("name",true)
      row.snapshotString("kind")
      if(key=="remoteEntities"){
        row.snapshotString("native",true)
        row.snapshotString("subtitle")
        row.snapshotString("cover")
        if(row.has("owned"))require(row.get("owned") is Boolean)
      }
    } }
  }
  listOf("members","searchHistory").forEach { key ->
    json.snapshotObject(key)?.let { entries -> entries.keys().forEach { id -> entries.getJSONArray(id).snapshotStrings() } }
  }
  json.snapshotObject("downloadOwners")?.let { entries -> entries.keys().forEach { id -> entries.snapshotString(id,true) } }
  json.snapshotArray("recordedDownloads")?.let { entries -> repeat(entries.length()) {
    val value=entries.get(it)
    require(value is Number && value.toDouble().isFinite() && value.toDouble()==value.toLong().toDouble())
  } }
  return json
}
