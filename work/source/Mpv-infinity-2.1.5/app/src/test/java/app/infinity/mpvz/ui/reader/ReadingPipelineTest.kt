package app.infinity.mpvz.ui.reader

import java.io.File
import java.nio.file.Files
import java.util.concurrent.CancellationException
import org.junit.*
import org.junit.Assert.*

class ReadingPipelineTest {
  private lateinit var root:File
  @Before fun setup(){root=Files.createTempDirectory("reading-pipeline-").toFile()}
  @After fun cleanup(){root.deleteRecursively()}
  @Test fun renamedCopiesKeepTheSameIdentity(){val a=File(root,"old.epub").apply{writeText("same content")};val b=File(root,"new.epub").apply{writeBytes(a.readBytes())};assertEquals(BookSourceIdentity.digest(a),BookSourceIdentity.digest(b))}
  @Test fun sameNameCannotMergeDifferentBooks(){val a=File(root,"a").apply{mkdir()};val b=File(root,"b").apply{mkdir()};val one=File(a,"book.txt").apply{writeText("first")};val two=File(b,"book.txt").apply{writeText("second")};assertNotEquals(BookSourceIdentity.digest(one),BookSourceIdentity.digest(two))}
  @Test fun cancellationStopsIdentityScan(){val file=File(root,"large").apply{writeBytes(ByteArray(100000))};var calls=0;assertThrows(CancellationException::class.java){BookSourceIdentity.digest(file){if(++calls>1)throw CancellationException()}}}
  @Test fun utf16BookKeepsChineseText(){val text="第一章 开始\n你好，世界";assertEquals(text,EbookParser.decodeText(byteArrayOf(-1,-2)+text.toByteArray(Charsets.UTF_16LE)))}
  @Test fun gb18030ImportSplitsChineseChapters(){val file=File(root,"book.txt").apply{writeBytes("第一章 春天\n春天到了。\n第二章 夏天\n夏天到了。".toByteArray(charset("GB18030")))};val out=File(root,"out").apply{mkdir()};val book=EbookParser.importText(file,out,file.name){};assertEquals(2,book.chapters.size);assertTrue(File(out,book.chapters[1].path).readText().contains("夏天到了"))}
  @Test fun percentEncodedTraversalCannotEscapeBook(){assertThrows(java.io.IOException::class.java){EbookParser.resolvePath("OPS/book.opf","%2e%2e/%2e%2e/secret")}}
  @Test fun legitimateRelativeReferencesStayInsideBook(){assertEquals("Images/封面.png",EbookParser.resolvePath("OPS/book.opf","../Images/%E5%B0%81%E9%9D%A2.png#cover"))}
}
