/* SPDX-License-Identifier: AGPL-3.0-or-later
 * Standard-client account protocol adapted from MakcRe/KuGouMusicApi (MIT).
 * See assets/music/PLATFORM-NOTICE.txt for attribution and permission notice.
 */
package app.infinity.mpvz.music

import app.infinity.mpvz.network.awaitResponse
import kotlinx.coroutines.*
import kotlinx.serialization.json.*
import okhttp3.*
import okhttp3.HttpUrl.Companion.toHttpUrl
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.RequestBody.Companion.toRequestBody
import java.net.URLDecoder
import java.security.*
import java.security.spec.X509EncodedKeySpec
import java.util.Base64
import java.util.concurrent.TimeUnit
import javax.crypto.Cipher
import javax.crypto.spec.IvParameterSpec
import javax.crypto.spec.SecretKeySpec

class KugouAccountApi(private val cookie:()->String,private val deviceId:()->String,
  private val client:OkHttpClient=OkHttpClient.Builder().callTimeout(25,TimeUnit.SECONDS).followRedirects(false).build(),
  private val keySupplier:()->String={randomKey()}) {
  private val json=Json{ignoreUnknownKeys=true}
  fun credentials()=parseCredentials(cookie())
  suspend fun request(path:String,extra:Map<String,String> = emptyMap(),body:JsonObject?=null,
    router:String?=null,postEmpty:Boolean=false,origin:String="https://gateway.kugou.com",anonymous:Boolean=false):JsonObject=withContext(Dispatchers.IO){
    require(origin in listOf("https://gateway.kugou.com","https://loginserviceretry.kugou.com"))
    val saved=credentials();val c=if(anonymous)saved.filterKeys{it in listOf("mid","KUGOU_API_MID","dfid")}else saved
    val lite=c["appid"]=="3116";val app=if(lite)"3116"else "1005";val version=if(lite)"11440"else "20489"
    val mid=c["KUGOU_API_MID"]?:c["mid"]?:deviceId();val now=(System.currentTimeMillis()/1000).toString()
    val params=mutableMapOf("dfid" to (c["dfid"]?:"-"),"mid" to mid,"uuid" to "-","appid" to app,"clientver" to version,"clienttime" to now)
    c["userid"]?.let{params["userid"]=it};c["token"]?.let{params["token"]=it};params.putAll(extra)
    val raw=body?.toString().orEmpty();val salt=if(lite)LITE_SALT else SALT
    params["signature"]=md5(salt+params.toSortedMap().entries.joinToString(""){(k,v)->"$k=$v"}+raw+salt)
    val target=(origin+path).toHttpUrl().newBuilder().apply{params.forEach{(k,v)->addQueryParameter(k,v)}}.build()
    val request=Request.Builder().url(target).header("User-Agent","Android16-1070-11440-130-0-LOGIN-wifi")
      .header("mid",mid).header("dfid",params.getValue("dfid")).header("clienttime",now).header("kg-rc","1")
      .header("kg-thash","5d816a0").header("kg-rec","1").header("kg-rf","B9EDA08A64250DEFFBCADDEE00F8F25F").header("support-calm","1")
    if(router!=null)request.header("x-router",router)
    if(body!=null||postEmpty)request.post(raw.toRequestBody("application/json; charset=utf-8".toMediaType()))
    client.newCall(request.build()).awaitResponse().use{r->
      check(r.isSuccessful){"酷狗请求失败（HTTP ${r.code}）"}
      val bytes=r.body.byteStream().use{input->val out=java.io.ByteArrayOutputStream();val b=ByteArray(8192);while(true){currentCoroutineContext().ensureActive();val n=input.read(b);if(n<0)break;check(out.size()+n<=4*1024*1024);out.write(b,0,n)};out.toByteArray()}
      val result=json.parseToJsonElement(bytes.toString(Charsets.UTF_8)).jsonObject
      val error=result["error_code"]?.jsonPrimitive?.intOrNull?:0
      check(result["status"]?.jsonPrimitive?.intOrNull==1&&error==0){
        if(error==20028||!r.header("ssa-code").isNullOrBlank())"酷狗要求安全验证（$error），请先在官方客户端完成验证，再重试"
        else "酷狗账号请求失败（$error），请检查登录状态后重试"
      }
      result
    }
  }
  suspend fun sendCode(phone:String){
    require(phone.matches(Regex("1[0-9]{10}"))){"酷狗短信登录目前支持中国大陆手机号"}
    request("/v7/send_mobile_code",body=buildJsonObject{put("businessid",5);put("mobile",phone);put("plat",3)},router="login.user.kugou.com",anonymous=true)
  }
  suspend fun login(phone:String,code:String):String {
    require(phone.matches(Regex("1[0-9]{10}"))&&code.matches(Regex("[0-9]{4,8}"))){"请检查手机号和验证码"}
    val temp=keySupplier();require(temp.matches(Regex("[a-z0-9]{16}")));val now=System.currentTimeMillis()
    val encrypted=encrypt(buildJsonObject{put("mobile",phone);put("code",code)}.toString(),temp)
    val body=buildJsonObject{
      put("plat",1);put("support_multi",1);put("t1",0);put("t2",0);put("clienttime_ms",now)
      put("mobile",phone.take(2)+"*****"+phone.takeLast(1));put("key",md5("1005${SALT}20489$now"))
      put("pk",rsa(buildJsonObject{put("clienttime_ms",now);put("key",temp)}.toString()))
      put("params",encrypted);put("t3","MCwwLDAsMCwwLDAsMCwwLDA=")
    }
    val result=request("/v7/login_by_verifycode",body=body,origin="https://loginserviceretry.kugou.com",anonymous=true)
    var data=result["data"] as? JsonObject?:error("酷狗没有返回登录结果")
    val secure=PlatformContentCodec.text(data,"secu_params")
    if(secure.isNotBlank()){
      val plain=decrypt(secure,temp)
      val decoded=runCatching{json.parseToJsonElement(plain) as? JsonObject}.getOrNull()
      data=if(decoded!=null)JsonObject(data+decoded)else JsonObject(data+mapOf("token" to JsonPrimitive(plain)))
    }
    val token=PlatformContentCodec.text(data,"token");val uid=PlatformContentCodec.id(data,"userid")
    check(token.isNotBlank()&&uid.toLongOrNull()!=null){"酷狗未返回有效登录凭据，请重新登录"}
    return "userid=$uid; token=$token; appid=1005; mid=${deviceId()}; KUGOU_API_MID=${deviceId()}"
  }
  suspend fun profile():MusicAccount {
    val c=credentials();val uid=c["userid"].orEmpty();val token=c["token"].orEmpty()
    require(uid.toLongOrNull()!=null&&uid!="0"&&token.isNotBlank()){"酷狗网页登录尚未取得客户端登录凭据，请改用手机号登录"}
    val now=System.currentTimeMillis()/1000
    val result=request("/v3/get_my_info",mapOf("plat" to "1"),buildJsonObject{
      put("visit_time",now);put("usertype",1);put("p",rsa(buildJsonObject{put("token",token);put("clienttime",now)}.toString()));put("userid",uid.toLong())
    },"usercenter.kugou.com")
    val p=result["data"] as? JsonObject?:error("酷狗没有返回账号资料")
    return MusicAccount(uid,PlatformContentCodec.text(p,"nickname","nick_name","username").ifBlank{"酷狗用户"},PlatformContentCodec.text(p,"pic","picurl","head_pic"),true)
  }
  companion object {
    private const val SALT="OIlwieks28dk2k092lksi2UIkp"
    private const val LITE_SALT="LnT6xpN3khm36zse0QzvmgTZ3waWdRSA"
    private const val PUBLIC_KEY="MIGfMA0GCSqGSIb3DQEBAQUAA4GNADCBiQKBgQDIAG7QOELSYoIJvTFJhMpe1s/gbjDJX51HBNnEl5HXqTW6lQ7LC8jr9fWZTwusknp+sVGzwd40MwP6U5yDE27M/X1+UR4tvOGOqp94TJtQ1EPnWGWXngpeIW5GxoQGao1rmYWAu6oi1z9XkChrsUdC6DJE5E221wf/4WLFxwAtRQIDAQAB"
    private fun hex(bytes:ByteArray)=bytes.joinToString(""){"%02x".format(it)}
    private fun bytes(hex:String)=hex.chunked(2).map{it.toInt(16).toByte()}.toByteArray()
    fun md5(value:String)=hex(MessageDigest.getInstance("MD5").digest(value.toByteArray()))
    private fun randomKey():String {val r=SecureRandom();val alphabet="abcdefghijklmnopqrstuvwxyz0123456789";return (1..16).map{alphabet[r.nextInt(alphabet.length)]}.joinToString("")}
    fun encrypt(value:String,key:String):String {val secret=md5(key);return hex(Cipher.getInstance("AES/CBC/PKCS5Padding").apply{init(Cipher.ENCRYPT_MODE,SecretKeySpec(secret.toByteArray(),"AES"),IvParameterSpec(secret.takeLast(16).toByteArray()))}.doFinal(value.toByteArray()))}
    fun decrypt(value:String,key:String):String {val secret=md5(key);return Cipher.getInstance("AES/CBC/PKCS5Padding").apply{init(Cipher.DECRYPT_MODE,SecretKeySpec(secret.toByteArray(),"AES"),IvParameterSpec(secret.takeLast(16).toByteArray()))}.doFinal(bytes(value)).toString(Charsets.UTF_8)}
    fun rsa(value:String):String {
      val raw=value.toByteArray();require(raw.size<=128);val padded=ByteArray(128);raw.copyInto(padded)
      val key=KeyFactory.getInstance("RSA").generatePublic(X509EncodedKeySpec(Base64.getDecoder().decode(PUBLIC_KEY)))
      return hex(Cipher.getInstance("RSA/ECB/NoPadding").apply{init(Cipher.ENCRYPT_MODE,key)}.doFinal(padded)).uppercase()
    }
    fun parseCredentials(raw:String):Map<String,String> {
      val values=raw.split(';').mapNotNull{val p=it.trim().split('=',limit=2);if(p.size==2&&p[1].isNotBlank())p[0] to p[1] else null}.toMap().toMutableMap()
      fun alias(target:String,vararg names:String){if(values[target].isNullOrBlank())names.firstNotNullOfOrNull{n->values.entries.firstOrNull{it.key.equals(n,true)}?.value}?.let{values[target]=it}}
      alias("userid","KUGOU_API_USERID","kugouid","user_id");alias("token","KUGOU_API_TOKEN");alias("mid","KUGOU_API_MID")
      values["KuGoo"]?.let{encoded->runCatching{
        val parsed=Json.parseToJsonElement(URLDecoder.decode(encoded,"UTF-8")).jsonObject
        for(k in listOf("userid","token","mid","appid"))if(values[k].isNullOrBlank())PlatformContentCodec.text(parsed,k).takeIf{it.isNotBlank()}?.let{values[k]=it}
      }}
      return values
    }
  }
}
