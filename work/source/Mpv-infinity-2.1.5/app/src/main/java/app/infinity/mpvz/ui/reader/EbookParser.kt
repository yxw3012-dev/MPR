/* SPDX-License-Identifier: AGPL-3.0-or-later */
package app.infinity.mpvz.ui.reader

import org.jsoup.Jsoup
import org.jsoup.nodes.Element
import org.jsoup.parser.Parser
import java.io.File
import java.io.IOException
import java.net.URI
import java.nio.ByteBuffer
import java.nio.charset.CodingErrorAction
import java.util.zip.ZipFile

/** Text-only publication parsing. No extraction, script evaluation or network access. */
object EbookParser {
  data class Chapter(val title: String, val path: String)
  data class Publication(val title: String, val chapters: List<Chapter>)
  private const val MAX_ENTRY = 8 * 1024 * 1024
  private const val MAX_TEXT = 64 * 1024 * 1024
  private val heading = Regex("^(第[零〇一二三四五六七八九十百千万两0-9]+[章节回卷部篇].{0,55}|Chapter\\s+\\d+.{0,55})$", RegexOption.IGNORE_CASE)

  fun decodeText(bytes: ByteArray): String {
    if (bytes.size >= 2 && bytes[0] == 0xff.toByte() && bytes[1] == 0xfe.toByte())
      return String(bytes, 2, bytes.size - 2, Charsets.UTF_16LE)
    if (bytes.size >= 2 && bytes[0] == 0xfe.toByte() && bytes[1] == 0xff.toByte())
      return String(bytes, 2, bytes.size - 2, Charsets.UTF_16BE)
    val decoded = try {
      Charsets.UTF_8.newDecoder().onMalformedInput(CodingErrorAction.REPORT)
        .onUnmappableCharacter(CodingErrorAction.REPORT).decode(ByteBuffer.wrap(bytes)).toString()
    } catch (_: java.nio.charset.CharacterCodingException) {
      String(bytes, charset("GB18030"))
    }
    if (decoded.count { it == '\u0000' } > decoded.length / 50)
      throw IOException("无法识别文字编码，请转换为 UTF-8 后导入")
    return decoded.removePrefix("\uFEFF").replace("\r\n", "\n").replace('\r', '\n')
  }

  fun importText(source: File, destination: File, name: String, check: () -> Unit): Publication {
    require(source.length() <= MAX_TEXT) { "TXT 文件过大，第一版最多支持 64 MB" }
    val text = decodeText(source.readBytes())
    if (text.isBlank()) throw IOException("这本书没有可读取的文字")
    val chapters = mutableListOf<Chapter>()
    val buffer = StringBuilder()
    var title = "正文"
    fun flush() {
      if (buffer.isBlank()) return
      check()
      val path = "text-${chapters.size}.txt"
      File(destination, path).writeText(buffer.toString())
      chapters += Chapter(title, path)
      buffer.clear()
    }
    for (line in text.lineSequence()) {
      check()
      if (heading.matches(line.trim())) { flush(); title = line.trim() }
      if (buffer.length >= 24_000) { flush(); title = "$title · 续" }
      buffer.append(line).append('\n')
    }
    flush()
    return Publication(name.substringBeforeLast('.'), chapters)
  }

  private fun Element.named(name: String): List<Element> =
    allElements.filter { it.tagName().substringAfter(':') == name }

  /** Resolves a manifest reference inside the archive, allowing parents only within its root. */
  fun resolvePath(base: String, reference: String): String {
    val raw = reference.substringBefore('#').substringBefore('?')
    if (raw.contains('\\') || raw.startsWith("//") || raw.contains('\u0000')) throw IOException("无效的书籍路径")
    val uri = try { URI(raw.replace(" ", "%20")) } catch (_: Exception) { throw IOException("无效的书籍路径") }
    if (uri.isAbsolute || uri.authority != null) throw IOException("不支持书内外部资源")
    val decoded = uri.path ?: throw IOException("无效的书籍路径")
    if (decoded.contains('\\') || decoded.contains('\u0000')) throw IOException("无效的书籍路径")
    val parts = if (decoded.startsWith('/')) mutableListOf() else base.substringBeforeLast('/', "").split('/').filter { it.isNotEmpty() }.toMutableList()
    for (part in decoded.split('/')) when (part) {
      "", "." -> Unit
      ".." -> if (parts.isEmpty()) throw IOException("书籍路径越界") else parts.removeAt(parts.lastIndex)
      else -> parts += part
    }
    return parts.joinToString("/").takeIf { it.isNotBlank() } ?: throw IOException("书籍路径为空")
  }

  private fun read(zip: ZipFile, path: String): ByteArray {
    val entry = zip.getEntry(path) ?: throw IOException("书籍缺少必要内容")
    if (entry.isDirectory || entry.size > MAX_ENTRY) throw IOException("书籍章节过大")
    return zip.getInputStream(entry).use { input ->
      val output = java.io.ByteArrayOutputStream()
      val buffer = ByteArray(32 * 1024)
      while (true) {
        val n = input.read(buffer)
        if (n < 0) break
        if (output.size() + n > MAX_ENTRY) throw IOException("书籍章节过大")
        output.write(buffer, 0, n)
      }
      val result = output.toByteArray()
      if (result.size > MAX_ENTRY) throw IOException("书籍章节过大")
      result
    }
  }

  fun importEpub(source: File, check: () -> Unit): Publication = ZipFile(source).use { zip ->
    var count = 0
    var total = 0L
    val entries = zip.entries()
    while (entries.hasMoreElements()) {
      check()
      val item = entries.nextElement()
      count++; total += item.size.coerceAtLeast(0)
      if (count > 20_000 || total > 512L * 1024 * 1024) throw IOException("书籍内容过大")
    }
    if (zip.getEntry("META-INF/encryption.xml") != null) {
      val encrypted = Jsoup.parse(String(read(zip, "META-INF/encryption.xml"), Charsets.UTF_8), "", Parser.xmlParser())
      if (encrypted.named("CipherReference").any { !it.attr("URI").substringBefore('?').endsWith(".otf", true) && !it.attr("URI").endsWith(".ttf", true) })
        throw IOException("暂不支持加密 EPUB，请导入未加密版本")
    }
    val container = Jsoup.parse(String(read(zip, "META-INF/container.xml"), Charsets.UTF_8), "", Parser.xmlParser())
    val opfPath = container.named("rootfile").firstOrNull()?.attr("full-path")?.let { resolvePath("", it) }
      ?: throw IOException("不是有效的 EPUB 文件")
    val opf = Jsoup.parse(String(read(zip, opfPath), Charsets.UTF_8), "", Parser.xmlParser())
    val items = opf.named("item").associateBy { it.attr("id") }
    val labels = mutableMapOf<String, String>()
    val nav = items.values.firstOrNull { "nav" in it.attr("properties").split(' ') }
    val ncx = items.values.firstOrNull { it.attr("media-type") == "application/x-dtbncx+xml" }
    for (toc in listOfNotNull(nav, ncx)) {
      check()
      val tocPath = resolvePath(opfPath, toc.attr("href"))
      val document = Jsoup.parse(String(read(zip, tocPath), Charsets.UTF_8), "", Parser.xmlParser())
      if (toc == nav) document.named("a").forEach { link ->
        runCatching { labels.putIfAbsent(resolvePath(tocPath, link.attr("href")), link.text()) }
      } else document.named("navPoint").forEach { point ->
        val target = point.named("content").firstOrNull()?.attr("src")
        val label = point.named("text").firstOrNull()?.text()
        if (target != null && !label.isNullOrBlank()) runCatching { labels.putIfAbsent(resolvePath(tocPath, target), label) }
      }
    }
    val chapters = opf.named("itemref").filter { it.attr("linear") != "no" }.mapNotNull { itemref ->
      check()
      val item = items[itemref.attr("idref")] ?: throw IOException("书籍章节索引不完整")
      if (item.attr("media-type") !in listOf("application/xhtml+xml", "text/html")) return@mapNotNull null
      val path = resolvePath(opfPath, item.attr("href"))
      val html = Jsoup.parse(String(read(zip, path), Charsets.UTF_8))
      val title = labels[path]?.takeIf { it.isNotBlank() } ?: html.selectFirst("h1,h2,title")?.text()?.takeIf { it.isNotBlank() }
        ?: "第 ${itemref.elementSiblingIndex() + 1} 章"
      Chapter(title.take(200), path)
    }
    if (chapters.isEmpty()) throw IOException("未找到文字章节，暂不支持纯图片书籍")
    Publication(opf.named("title").firstOrNull()?.text()?.takeIf { it.isNotBlank() } ?: "未命名书籍", chapters)
  }

  fun paragraphs(directory: File, format: String, chapter: Chapter): List<String> {
    val text = if (format == "TXT") File(directory, chapter.path).readText() else ZipFile(File(directory, "source.epub")).use { zip ->
      val doc = Jsoup.parse(String(read(zip, chapter.path), Charsets.UTF_8))
      doc.select("script,style,nav,iframe,object,embed,svg,form").remove()
      doc.select("p,div,section,h1,h2,h3,h4,li,br,blockquote,tr").forEach { it.appendText("\n") }
      doc.body().wholeText()
    }
    return text.split('\n').map { it.trim() }.filter { it.isNotBlank() }.flatMap { line -> line.chunked(1500) }
      .ifEmpty { listOf("本章节没有可显示的文字") }
  }
}
