/* SPDX-License-Identifier: AGPL-3.0-or-later */
package app.infinity.mpvz.music

import android.content.Context
import android.util.Base64
import app.infinity.mpvz.catalog.nuvio.runtime.crypto.CryptoBridge
import app.infinity.mpvz.catalog.nuvio.runtime.js.JsBindings
import app.infinity.mpvz.catalog.nuvio.runtime.network.UrlBridge
import com.dokar.quickjs.quickJs
import com.dokar.quickjs.binding.function
import com.dokar.quickjs.binding.asyncFunction
import app.infinity.mpvz.network.awaitResponse
import kotlinx.coroutines.*
import kotlinx.serialization.json.*
import okhttp3.*
import okhttp3.RequestBody.Companion.toRequestBody
import java.security.KeyFactory
import java.security.spec.X509EncodedKeySpec
import javax.crypto.Cipher
import javax.crypto.spec.SecretKeySpec
import javax.crypto.spec.IvParameterSpec
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit

/** Isolated QuickJS contexts: scripts receive protocol + HTTP, never app files or account cookies. */
class LxRuntime internal constructor(
  private val context: Context,
  private val health: MusicResolutionHealth? = null,
  private val sources: (String) -> MusicSource? = { null },
) {
  private val json = Json { ignoreUnknownKeys = true }
  private val assets by lazy { context.assets.open("music/host.js").bufferedReader().use { it.readText() } }
  private val sdk by lazy { context.assets.open("music/sdk.js").bufferedReader().use { it.readText() } }
  private val platformAdapter by lazy { context.assets.open("music/platform.js").bufferedReader().use { it.readText() } }
  private val musicFreeDependencies by lazy { context.assets.open("music/musicfree-dependencies.js").bufferedReader().use { it.readText() } }
  private val musicFreeHost by lazy { context.assets.open("music/musicfree-host.js").bufferedReader().use { it.readText() } }
  private val executionGate by lazy { MusicScriptExecutionGate(sources) { call ->
    execute(call.code,call.expression,call.timeoutSeconds,call.sdkMode,call.cookie,call.accountPlatform,call.playback,call.trace,call.permissions,call.validateAuthorization,call.song)
  } }
  /** Legacy API is now builtin-only; management operations cannot reach evaluate through it. */
  suspend fun run(code: String, expression: String, timeoutSeconds: Int = 15, sdkMode: Boolean = false, cookie: String = "", accountPlatform: String = "wy", playback: Boolean = false, trace: MusicPlaybackTrace? = null): JsonElement =
    executionGate.builtin(MusicScriptInvocation(code,expression,timeoutSeconds,sdkMode,cookie,accountPlatform,playback,trace))

  /** Called only after the repository has read and checked an existing installed source file. */
  internal suspend fun runInstalledSource(id:String,code:String,song:OnlineSong,quality:String,timeoutSeconds:Int,
    playback:Boolean=false,trace:MusicPlaybackTrace?=null):JsonElement = executionGate.installed(id,code,song,quality,timeoutSeconds,playback,trace)

  internal suspend fun initializeSource(id:String,code:String):JsonElement = executionGate.initialize(id,code)
  internal suspend fun initializeUpdate(lease:MusicSourceUpdateLease):JsonElement = executionGate.initializeUpdate(lease)

  private suspend fun execute(code: String, expression: String, timeoutSeconds: Int, sdkMode: Boolean, cookie: String,
    accountPlatform: String, playback: Boolean, trace: MusicPlaybackTrace?,
    permissions:MusicSourcePermissions?,validateAuthorization:()->Unit,song:OnlineSong?): JsonElement {
    val hostBudget=permissions?.let { MusicSourceHostBudget() }
    val networkBudget=permissions?.let { MusicSourceNetworkBudget() }
    val network=permissions?.let { MusicSourceNetworkPolicy(it) }
    val extensionClient=network?.client(client){validateAuthorization();networkBudget?.request("","")}
    validateAuthorization()
    val queued = System.nanoTime()
    val evidence = MusicHttpFailureEvidence()
    val diagnostics = MusicScriptDiagnostics(trace, song, health)
    val account = accountPlatform.takeIf { sdkMode && cookie.isNotBlank() }
    return try { gate.withSlot(playback) {
      trace?.record(MusicPlaybackStage.JS_QUEUE,MusicPlaybackOutcome.OK,System.nanoTime()-queued)
      withContext(dispatcher) { trace.measure(MusicPlaybackStage.JS_RUN, MusicLayer.SCRIPT, MusicFailureKind.SCRIPT) { withTimeout(timeoutSeconds.coerceIn(5, 30) * 1000L) {
      validateAuthorization()
      quickJs(dispatcher) {
        evaluationTimeoutMillis = timeoutSeconds.coerceIn(5,30)*1000L
        memoryLimit = 64L * 1024 * 1024
        val result = CompletableDeferred<String>()
        val requests=java.util.concurrent.ConcurrentHashMap<String,okhttp3.Call>()
        if (sdkMode) {
          function("__music_status") { args ->
            diagnostics.status(args[0].toString(), args[1].toString())
            null
          }
        } else if (song != null) {
          function("__music_diagnostic") { args ->
            validateAuthorization()
            hostBudget?.check("__music_diagnostic", args.toList())
            diagnostics.stage((args.getOrNull(0) as? Number)?.toInt() ?: -1, (args.getOrNull(1) as? Number)?.toInt() ?: 0)
            null
          }
          function("__music_match") { args ->
            validateAuthorization()
            hostBudget?.check("__music_match", args.toList())
            diagnostics.rank(args[0].toString(), args[1].toString(), args[2].toString(),
              (args[3] as? Number)?.toInt() ?: 0, args[4] == true)
          }
        }
        function("__music_abort") { args -> validateAuthorization();hostBudget?.check("__music_abort",args.toList());requests[args.firstOrNull()?.toString().orEmpty()]?.cancel(); null }
        asyncFunction("__music_http") { args ->
          validateAuthorization()
          val id=args[0].toString();if(permissions!=null)require(id.length<=128){"请求标识过长"}
          val requested=(args.getOrNull(6) as? Number)?.toInt()?.takeIf{it>0}?.div(1000)?.coerceAtLeast(1) ?: timeoutSeconds
          fetch(args[1].toString(),args[2].toString(),args[3].toString(),args[4].toString(),args[5].toString(),requested.coerceAtMost(timeoutSeconds),id,requests,trace,evidence,network,extensionClient,networkBudget,validateAuthorization,diagnostics,account)
        }
        function("__music_result") { args -> val raw=args.firstOrNull()?.toString() ?: "null";if(permissions!=null)require(raw.length<=128*1024){"音源结果过大"};result.complete(raw);null }
        function("__get_scraper_id") { "music" }
        function("__get_scraper_settings") { "{}" }
        function("__get_tmdb_api_key") { "" }
        function("__music_rsa") { args ->
          validateAuthorization();hostBudget?.check("__music_rsa",args.toList())
          val input = Base64.decode(args[0].toString(), Base64.DEFAULT)
          val key = args[1].toString().replace(Regex("-----[^-]+-----|\\s"), "")
          val cipher = Cipher.getInstance("RSA/ECB/NoPadding")
          cipher.init(Cipher.ENCRYPT_MODE, KeyFactory.getInstance("RSA").generatePublic(X509EncodedKeySpec(Base64.decode(key, Base64.DEFAULT))))
          Base64.encodeToString(cipher.doFinal(input), Base64.NO_WRAP)
        }
        function("__music_aes") { args ->
          validateAuthorization();hostBudget?.check("__music_aes",args.toList())
          val data = Base64.decode(args[0].toString(), Base64.DEFAULT)
          val key = Base64.decode(args[1].toString(), Base64.DEFAULT)
          val iv = Base64.decode(args[2].toString(), Base64.DEFAULT)
          val ecb = args[3].toString().contains("ECB", true) || args[3].toString() == "AES"
          val cipher = Cipher.getInstance(if(ecb) "AES/ECB/PKCS5Padding" else "AES/CBC/PKCS5Padding")
          val mode = if(args.getOrNull(4) == true) Cipher.DECRYPT_MODE else Cipher.ENCRYPT_MODE
          if(ecb) cipher.init(mode, SecretKeySpec(key,"AES")) else cipher.init(mode,SecretKeySpec(key,"AES"),IvParameterSpec(iv))
          Base64.encodeToString(cipher.doFinal(data),Base64.NO_WRAP)
        }
        asyncFunction("__music_delay") { args -> validateAuthorization();hostBudget?.check("__music_delay",args.toList());delay((args.firstOrNull() as? Number)?.toLong()?.coerceIn(0,30_000) ?: 0); null }
        asyncFunction("__native_fetch") { args ->
          fetch(args.getOrNull(0)?.toString().orEmpty(), args.getOrNull(1)?.toString() ?: "GET", args.getOrNull(2)?.toString() ?: "{}",
            args.getOrNull(3)?.toString() ?: "none", args.getOrNull(4)?.toString().orEmpty(), timeoutSeconds,trace=trace,evidence=evidence,network=network,extensionClient=extensionClient,networkBudget=networkBudget,validateAuthorization=validateAuthorization,account=account)
        }
        trace.measure(MusicPlaybackStage.JS_PREPARE, MusicLayer.SCRIPT, MusicFailureKind.SCRIPT) {
        CryptoBridge { name,args -> validateAuthorization();hostBudget?.check(name,args) }.register(this); UrlBridge { value -> validateAuthorization();hostBudget?.check("__parse_url",listOf(value));if(permissions!=null)require(value.length<=16_384){"URL 参数过长"} }.register(this)
        evaluate<Any?>(JsBindings.staticPolyfillCode)
        // No script console payloads are forwarded to Logcat (URLs/cookies may contain secrets).
        evaluate<Any?>("globalThis.console={log(){},warn(){},error(){},info(){},debug(){}};")
        evaluate<Any?>(assets)
        if(!sdkMode){
          evaluate<Any?>("lx.currentScriptInfo={rawScript:"+JsonPrimitive(code)+"};")
          evaluate<Any?>(musicFreeDependencies)
          evaluate<Any?>(musicFreeHost)
        }
        if(sdkMode) {
          evaluate<Any?>("__accountCookie="+JsonPrimitive(cookie).toString()+";__accountPlatform="+JsonPrimitive(accountPlatform)+";")
          evaluate<Any?>(sdk)
          evaluate<Any?>(platformAdapter)
        }
        }
        // Capture the requested result without waiting forever for script update timers/intervals.
        // QuickJS evaluate drains native async jobs, so script + call run in the same child job.
        val program=(if(sdkMode) "" else "__loadMusicSource(function(module,exports,require){\n$code\n});\n")+
          "(async()=>{try{__music_result(JSON.stringify({ok:true,value:await ($expression)}));}catch(e){__music_result(JSON.stringify({ok:false,error:String(e&&e.message||e).slice(0,1024),kind:String(e&&e.musicKind||'').slice(0,24),code:String(e&&e.musicCode||'').slice(0,13)}));}})();"
        val scriptStarted=System.nanoTime()
        val raw=coroutineScope {
          val evaluation=launch {try{evaluate<Any?>(program)}catch(e:Throwable){if(!result.isCompleted)result.completeExceptionally(e)}}
          try{result.await()}finally{evaluation.cancelAndJoin()}
        }
        if(permissions!=null)checkMusicSourceJsonDepth(raw)
        val value=json.parseToJsonElement(raw).jsonObject
        if(value["ok"]?.jsonPrimitive?.booleanOrNull != true) {
          trace?.record(MusicPlaybackStage.JS_RESULT,MusicPlaybackOutcome.ERROR,System.nanoTime()-scriptStarted)
          val reported = MusicScriptDiagnostics.error(value["error"]?.jsonPrimitive?.content ?: "音源执行失败",
            value["kind"]?.jsonPrimitive?.contentOrNull, value["code"]?.jsonPrimitive?.contentOrNull, sdkMode)
          val problem = evidence.scriptFailure(reported)
          diagnostics.failure(problem)
          throw problem
        }
        trace?.record(MusicPlaybackStage.JS_RESULT,MusicPlaybackOutcome.OK,System.nanoTime()-scriptStarted)
        value["value"] ?: JsonNull
      }
    } } } } } catch(e:TimeoutCancellationException){currentCoroutineContext().ensureActive();throw MusicResolutionException(MusicFailureKind.TIMEOUT,"音源请求超时",cause=e)}
      catch(e:CancellationException){throw e}
      catch(e:Exception){throw evidence.failure(e)}
  }
  private suspend fun fetch(url: String, method: String, headersText: String, kind: String, data: String, timeout: Int,requestId:String?=null,requests:java.util.concurrent.ConcurrentHashMap<String,okhttp3.Call>?=null,trace:MusicPlaybackTrace?=null,evidence:MusicHttpFailureEvidence?=null,network:MusicSourceNetworkPolicy?=null,extensionClient:OkHttpClient?=null,networkBudget:MusicSourceNetworkBudget?=null,validateAuthorization:()->Unit={},diagnostics:MusicScriptDiagnostics?=null,account:String?=null): String {
    validateAuthorization();network?.validate(url);networkBudget?.request(data,headersText)
    require(url.length <= 16_384)
    if(network!=null)checkMusicSourceJsonDepth(headersText)
    val headers = runCatching { json.parseToJsonElement(headersText).jsonObject }.getOrDefault(JsonObject(emptyMap()))
    val payload=if(kind=="base64") Base64.decode(data,Base64.DEFAULT) else data.toByteArray()
    val builder=Request.Builder().url(url)
    require(builder.build().url.scheme in listOf("http","https"))
    val phoneLogin = network == null && url == WY_PHONE_URL
    val origin=builder.build().url.let{"${it.scheme}://${it.host}:${it.port}"}
    rateLimits.remaining(origin).takeIf{it>0}?.let{remaining->
      val failure=MusicResolutionException(MusicFailureKind.RATE_LIMIT,"音源服务器限流（HTTP 429），请约 ${(remaining+999)/1000} 秒后重试",remaining)
      evidence?.completed(failure);throw failure
    }
    if (account != null && headers.keys.any { it.equals("cookie", true) || it.equals("authorization", true) } &&
        !MusicGrantPolicy.accountDestination(account, builder.build().url)) {
      throw MusicResolutionException(MusicFailureKind.PERMISSION, "账号请求不能向当前目标发送凭据")
    }
    headers.forEach { (k,v)->
      if(network!=null)require(k.lowercase(java.util.Locale.ROOT) !in listOf("host","proxy-authorization","connection","content-length","transfer-encoding")){"音源请求头不允许覆盖连接信息"}
      builder.header(k,v.jsonPrimitive.content)
    }
    if(headers.keys.none { it.equals("user-agent",true) }) builder.header("User-Agent","Mozilla/5.0 (Linux; Android 13) AppleWebKit/537.36 Chrome/123.0 Mobile Safari/537.36")
    val verb=method.uppercase()
    builder.method(verb,if(verb in listOf("GET","HEAD")) null else payload.toRequestBody())
    val httpTrace=trace?.httpRequest(builder.build().url.host)
    diagnostics?.http(requestId, httpTrace)
    val http=(extensionClient ?: client).newBuilder().eventListener(MusicHttpTrace(httpTrace)).apply {
      if (phoneLogin || account != null || headers.keys.any { it.equals("cookie", true) || it.equals("authorization", true) }) {
        followRedirects(false).followSslRedirects(false)
      }
    }.build()
    val call=http.newCall(builder.build()).also { it.timeout().timeout(timeout.toLong(),TimeUnit.SECONDS) }
    if(requestId!=null)requests?.put(requestId,call)
    try { return withMusicRequestCancellation(call::cancel) {
      call.awaitResponse().use { response ->
      val httpFailure=if(response.isSuccessful)null else musicHttpError(response.code,response.header("Retry-After"))
      if(httpFailure?.kind==MusicFailureKind.RATE_LIMIT || httpFailure?.retryAfterMillis != null){
        rateLimits.limited(origin,httpFailure.retryAfterMillis)
      }
      evidence?.completed(httpFailure)
      val body=response.body
      val responseLimit=if(network!=null)2*1024*1024 else 8*1024*1024
      require(body.contentLength() <= responseLimit.toLong()) { "响应过大" }
      val bytes=httpTrace.measure(MusicPlaybackStage.HTTP_BODY, kind=MusicFailureKind.NETWORK) { withContext(Dispatchers.IO) { body.byteStream().use { input ->
        val out=java.io.ByteArrayOutputStream(); val buffer=ByteArray(16*1024)
        while(true) { ensureActive();val n=input.read(buffer);if(n<0)break;validateAuthorization();networkBudget?.received(n);require(out.size().toLong()+n<=responseLimit){"响应过大"};out.write(buffer,0,n) };out.toByteArray()
      } } }
      // The bundled adapter extracts numeric business codes while parsing this JSON once.
      val text = bytes.toString(Charsets.UTF_8)
      buildJsonObject {
        put("ok",response.isSuccessful);put("status",response.code);put("statusText",response.message)
        put("url",response.request.url.toString());put("body",text)
        if (network != null) put("bodyBase64",Base64.encodeToString(bytes,Base64.NO_WRAP))
        if (phoneLogin) {
          putJsonObject("headers") { put("set-cookie", wyPhoneCookies(response.request.url, response.headers)) }
        } else put("headers",JsonObject(response.headers.toMultimap().mapKeys{it.key.lowercase(java.util.Locale.ROOT)}.mapValues { JsonPrimitive(it.value.joinToString(", ")) }))
      }.toString()
    }
    } } catch(e:CancellationException){throw e}
      catch(e:java.io.IOException){
        currentCoroutineContext().ensureActive()
        val reason=when(e){
          is java.net.UnknownHostException->"音源域名无法解析，请检查网络或更换音源"
          is javax.net.ssl.SSLException->"音源安全连接失败，请检查网络或更换音源"
          is java.net.ConnectException->"无法连接音源服务器，请稍后重试或更换音源"
          else->"音源网络请求失败"
        }
        val failure=MusicResolutionException(if(musicResolutionTimedOut(e))MusicFailureKind.TIMEOUT else MusicFailureKind.NETWORK,reason,cause=e)
        evidence?.completed(failure);throw failure
      } finally { if(requestId!=null)requests?.remove(requestId);call.cancel() }
  }
  companion object {
    private val rateLimits=musicSharedHttpRateLimits
    private val gate=MusicRuntimeGate()
    private val dispatcher=Executors.newFixedThreadPool(3) { r->Thread(r,"music-js").apply { isDaemon=true } }.asCoroutineDispatcher()
    private val client=OkHttpClient.Builder().retryOnConnectionFailure(false).connectTimeout(10,TimeUnit.SECONDS).readTimeout(20,TimeUnit.SECONDS).build()
  }
}
