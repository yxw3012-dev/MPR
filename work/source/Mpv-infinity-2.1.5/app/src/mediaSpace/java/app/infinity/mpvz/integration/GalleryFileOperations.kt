package app.infinity.mpvz.integration

import java.io.File
import java.io.InputStream
import java.security.MessageDigest

/** These primitives never delete source media and never overwrite an existing destination. */
internal object GalleryFileOperations {
  fun copyVerified(input:InputStream,target:File,check:()->Unit={}):String {
    require(!target.exists()){"目标文件已存在，未覆盖"}
    val hash=MessageDigest.getInstance("SHA-256")
    try {
      target.outputStream().use{output->val buffer=ByteArray(64*1024);while(true){check();val size=input.read(buffer);if(size<0)break;output.write(buffer,0,size);hash.update(buffer,0,size)};output.fd.sync()}
      val expected=hash.digest().hex()
      val actual=MessageDigest.getInstance("SHA-256")
      target.inputStream().use{stream->val buffer=ByteArray(64*1024);while(true){check();val size=stream.read(buffer);if(size<0)break;actual.update(buffer,0,size)}}
      require(actual.digest().hex()==expected){"导入校验失败，原文件未删除"}
      return expected
    }catch(e:Exception){target.delete();throw e}
  }
  /** Returns null when the source no longer matches the recorded copy. */
  fun recoverCopy(input: InputStream, destination: File, expectedHash: String, length: Long?, check: () -> Unit = {}): String? {
    require(!destination.exists()) { "库内文件已存在" }
    val parent = requireNotNull(destination.parentFile)
    require(parent.isDirectory || parent.mkdirs())
    val staging = File(parent, ".restore-${java.util.UUID.randomUUID()}")
    try {
      val hash = copyVerified(input, staging, check)
      require(length == null || length < 0 || length == staging.length()) { "原图读取不完整" }
      if (expectedHash.isNotBlank() && expectedHash != hash) return null
      check()
      java.nio.file.Files.move(staging.toPath(), destination.toPath())
      return hash
    } finally { staging.delete() }
  }

  fun move(source:File,target:File,allowedRoots:List<File>){
    fun allowed(file:File)=allowedRoots.any{file.canonicalPath.startsWith(it.canonicalPath+File.separator)}
    require(allowed(source)&&allowed(target)&&source.isFile){"无法确认文件归属，未移动"}
    require(!target.exists()){"目标文件已存在，未覆盖"}
    check(source.renameTo(target)){"文件移动失败，原文件仍保留"}
  }
  private fun ByteArray.hex()=joinToString(""){"%02x".format(it)}
}
