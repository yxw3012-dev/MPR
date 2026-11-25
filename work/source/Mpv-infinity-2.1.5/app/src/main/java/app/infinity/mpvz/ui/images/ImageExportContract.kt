/* SPDX-License-Identifier: AGPL-3.0-or-later */
package app.infinity.mpvz.ui.images

import android.app.Activity
import android.content.Context
import android.content.Intent
import android.net.Uri
import androidx.activity.result.contract.ActivityResultContract
import app.infinity.mpvz.database.entities.PrivateImageEntity

class ImageExportContract : ActivityResultContract<PrivateImageEntity, Uri?>() {
  override fun createIntent(context: Context, input: PrivateImageEntity) =
    Intent(Intent.ACTION_CREATE_DOCUMENT).addCategory(Intent.CATEGORY_OPENABLE)
      .setType(input.mime).putExtra(Intent.EXTRA_TITLE, input.name)
  override fun parseResult(resultCode: Int, intent: Intent?): Uri? =
    if (resultCode == Activity.RESULT_OK) intent?.data else null
}
