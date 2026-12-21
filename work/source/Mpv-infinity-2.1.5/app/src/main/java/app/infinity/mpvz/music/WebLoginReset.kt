/* SPDX-License-Identifier: AGPL-3.0-or-later */
package app.infinity.mpvz.music

import android.webkit.CookieManager
import androidx.compose.material3.*
import androidx.compose.runtime.*
import java.net.URI
import kotlin.coroutines.resume
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.launch
import kotlinx.coroutines.suspendCancellableCoroutine

internal fun loginCookieTargets(platform: String): List<String> = when (platform) {
  "tx" -> listOf("https://y.qq.com/", "https://c.y.qq.com/", webLoginEndpoint(platform))
  "wy" -> listOf("https://music.163.com/", webLoginEndpoint(platform))
  "kg" -> listOf(webLoginEndpoint(platform))
  else -> throw WebLoginFailure("不支持该平台")
}

// WebView omits cookie scope. Expire only known login names visible at these
// allowlisted URLs, for each possible matching domain and path.
internal fun loginExpirations(platform: String, url: String, header: String): Set<String> {
  require(url in loginCookieTargets(platform))
  val uri = URI(url)
  val paths = mutableSetOf(uri.path)
  for (i in uri.path.indices) if (uri.path[i] == '/') {
    if (i > 0) paths.add(uri.path.take(i))
    paths.add(uri.path.take(i+1))
  }
  val domains = mutableSetOf("")
  var host = uri.host
  while ('.' in host) {
    domains.add("; Domain=$host")
    host = host.substringAfter('.')
  }
  val names = header.split(';').map { it.substringBefore('=').trim() }
    .filter { loginCookieName(platform, it) }.toSet()
  return buildSet {
    for (name in names) for (domain in domains) for (path in paths)
      add("$name=; Max-Age=0; Path=$path$domain; Secure; HttpOnly")
  }
}

private suspend fun resetWebLogin(platform: String) {
  val manager = CookieManager.getInstance()
  val urls = loginCookieTargets(platform)
  for (url in urls) {
    for (expired in loginExpirations(platform,url,manager.getCookie(url).orEmpty())) {
      suspendCancellableCoroutine<Unit> { continuation ->
        manager.setCookie(url,expired) { continuation.resume(Unit) }
      }
    }
  }
  manager.flush()
  check(urls.all { loginExpirations(platform,it,manager.getCookie(it).orEmpty()).isEmpty() })
}

@Composable
internal fun WebLoginReset(platform: String, enabled: Boolean, before: () -> Unit, finished: (Boolean) -> Unit) {
  var confirm by remember { mutableStateOf(false) }
  val scope = rememberCoroutineScope()
  TextButton(enabled=enabled,onClick={confirm=true}) { Text("重置网页登录") }
  if (confirm) AlertDialog(
    onDismissRequest={confirm=false},
    title={Text("重置${musicPlatforms[platform]}网页登录？")},
    text={Text("将清除应用内该平台的网页登录凭据，同域网页可能需要重新登录。保留 MPR 中已保存的账号、歌单和下载。")},
    dismissButton={TextButton(onClick={confirm=false}){Text("取消")}},
    confirmButton={TextButton(enabled=enabled,onClick={
      confirm=false
      scope.launch {
        before()
        val success = try {
          resetWebLogin(platform)
          true
        } catch (e: CancellationException) { throw e }
        catch (_: Exception) { false }
        finished(success)
      }
    }){Text("重置并重新登录")}},
  )
}
