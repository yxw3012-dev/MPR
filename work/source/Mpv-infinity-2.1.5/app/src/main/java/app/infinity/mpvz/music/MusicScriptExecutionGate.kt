/* SPDX-License-Identifier: AGPL-3.0-or-later */
package app.infinity.mpvz.music

import kotlin.coroutines.AbstractCoroutineContextElement
import kotlin.coroutines.CoroutineContext
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put

/** A management operation is never allowed to evaluate JS, including through a builtin call. */
internal object MusicSourceStaticOperation : AbstractCoroutineContextElement(Key) {
  object Key : CoroutineContext.Key<MusicSourceStaticOperation>
}

internal suspend fun <T> musicSourceStaticOperation(block: suspend () -> T): T =
  withContext(MusicSourceStaticOperation) { block() }

internal data class MusicScriptInvocation(
  val code: String, val expression: String, val timeoutSeconds: Int,
  val sdkMode: Boolean, val cookie: String = "", val accountPlatform: String = "wy",
  val playback: Boolean = false, val trace: MusicPlaybackTrace? = null,
  val permissions: MusicSourcePermissions? = null, val validateAuthorization: () -> Unit = {},
  val song: OnlineSong? = null,
)

/** Enforces registered content and consent for external scripts; static management remains execution-free. */
internal class MusicScriptExecutionGate(
  private val source: (String) -> MusicSource? = { null },
  private val execute: suspend (MusicScriptInvocation) -> JsonElement,
) {
  private suspend fun allowed() {
    check(currentCoroutineContext()[MusicSourceStaticOperation.Key] == null) { "静态音源管理流程禁止执行脚本" }
  }
  suspend fun builtin(request: MusicScriptInvocation): JsonElement {
    allowed()
    require(request.sdkMode && request.code.isEmpty()) { "候选脚本不能通过旧执行入口运行；请使用安装授权流程" }
    return execute(request)
  }
  private suspend fun authorized(id: String, code: String, initialize: Boolean): Pair<MusicSourceAuthorization, () -> Unit> {
    allowed()
    val installed=source(id) ?: error("音源尚未安装或已经移除")
    require(installed.id==id) { "音源身份不一致" }
    val grant=installed.requireAuthorization(code)
    if(!initialize)require(installed.enabled) { "音源未启用" }
    val validate = {
      val current=source(id) ?: error("音源已移除")
      require(current.requireAuthorization() == grant && (if(initialize)current==installed else current.enabled)) { "音源授权已变化" }
    }
    return grant to validate
  }
  suspend fun initialize(id: String, code: String): JsonElement {
    val (grant,validate)=authorized(id,code,true)
    return execute(MusicScriptInvocation(code,"__sourceInfo()",10,false,permissions=grant.permissions,validateAuthorization=validate))
      .also { validate() }
  }
  suspend fun initializeUpdate(lease:MusicSourceUpdateLease):JsonElement {
    allowed()
    val candidate=lease.candidate
    require(candidate.id==lease.base.id){"更新音源身份不一致"}
    val grant=candidate.requireAuthorization(lease.code)
    val validate={lease.validate();check(source(candidate.id)==lease.base){"更新目标已变化或执行已阻止"}}
    validate()
    return execute(MusicScriptInvocation(lease.code,"__sourceInfo()",10,false,
      permissions=grant.permissions,validateAuthorization=validate)).also{validate()}
  }
  suspend fun installed(id: String, code: String, song: OnlineSong, quality: String, timeoutSeconds: Int,
    playback: Boolean = false, trace: MusicPlaybackTrace? = null): JsonElement {
    val (grant,validate)=authorized(id,code,false)
    val input=buildJsonObject {
      song.raw.forEach{(key,value)->put(key,value)}
      put("__msMusicItem",buildJsonObject{
        put("id",song.id);put("title",song.title);put("artist",song.artist);put("album",song.album)
        put("artwork",song.cover);put("duration",song.duration)
      })
    }
    return execute(MusicScriptInvocation(code,
      "__resolveMusic(${JsonPrimitive(song.platform)},$input,${JsonPrimitive(quality)})",
      timeoutSeconds, false, playback = playback, trace = trace, permissions=grant.permissions,validateAuthorization=validate, song=song))
      .also { validate() }
  }
}
