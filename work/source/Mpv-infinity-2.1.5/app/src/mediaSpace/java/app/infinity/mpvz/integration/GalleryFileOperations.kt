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
  fun move(source:File,target:File,allowedRoots:List<File>){
    fun allowed(file:File)=allowedRoots.any{file.canonicalPath.startsWith(it.canonicalPath+File.separator)}
    require(allowed(source)&&allowed(target)&&source.isFile){"无法确认文件归属，未移动"}
    require(!target.exists()){"目标文件已存在，未覆盖"}
    check(source.renameTo(target)){"文件移动失败，原文件仍保留"}
  }
  /** The permission prompt alone must never authorize deletion of stale bytes. */
  suspend fun deleteVerifiedAfterPermission(granted:Boolean,verify:suspend ()->Boolean,delete:()->Boolean):Boolean =
    granted && verify() && delete()

  /**
   * Restoration is not complete merely because bytes were written to a pending MediaStore row.
   * Publish must affect exactly the inserted row and readback must confirm the published bytes.
   * On failure, clean up only our still-pending destination; never remove the managed source
   * or a destination that may already be visible. Unknown state keeps both copies.
   */
  suspend fun publishRestoredCopy(
    copy:suspend ()->Unit,
    publish:()->Int,
    pending:()->Boolean?,
    verifyPublished:suspend ()->Boolean,
    cleanupPending:()->Unit
  ){
    try{
      copy()
      require(publish()==1){"恢复文件尚未发布，相册内原文件仍保留"}
      require(pending()==false){"恢复文件发布未确认，相册内原文件仍保留"}
      require(verifyPublished()){"恢复校验未通过，相册内原文件仍保留"}
    }catch(e:Exception){
      if(runCatching{pending()}.getOrNull()==true)runCatching{cleanupPending()}
      throw e
    }
  }
  private fun ByteArray.hex()=joinToString(""){"%02x".format(it)}
}
