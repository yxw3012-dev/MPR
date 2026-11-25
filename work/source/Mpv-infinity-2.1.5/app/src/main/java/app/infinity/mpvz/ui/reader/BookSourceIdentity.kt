/* SPDX-License-Identifier: AGPL-3.0-or-later */
package app.infinity.mpvz.ui.reader

import java.io.File
import java.security.MessageDigest

internal object BookSourceIdentity {
  fun digest(file:File,check:()->Unit = {}):String {
    val digest=MessageDigest.getInstance("SHA-256")
    file.inputStream().use{input->val buffer=ByteArray(32*1024);while(true){check();val size=input.read(buffer);if(size<0)break;digest.update(buffer,0,size)}}
    return digest.digest().joinToString(""){"%02x".format(it)}
  }
}
