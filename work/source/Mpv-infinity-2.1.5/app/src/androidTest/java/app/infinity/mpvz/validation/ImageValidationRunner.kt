/* SPDX-License-Identifier: AGPL-3.0-or-later */
package app.infinity.mpvz.validation

import android.app.Activity
import android.app.Application
import android.app.Instrumentation
import android.database.sqlite.SQLiteDatabase
import android.net.Uri
import android.os.Bundle
import androidx.room.Room
import app.infinity.mpvz.database.MpvInfinityDatabase
import app.infinity.mpvz.database.entities.ImageFolderEntity
import app.infinity.mpvz.di.MIGRATION_23_24
import app.infinity.mpvz.preferences.SecureFolderPreferences
import app.infinity.mpvz.preferences.preference.AndroidPreferenceStore
import app.infinity.mpvz.ui.images.PrivateImageViewModel
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.first
import org.json.JSONObject
import java.io.File
import java.security.MessageDigest

/** Targeted integration checks use an isolated DB, synthetic documents and isolated preferences. */
class ImageValidationRunner : Instrumentation() {
  private var mode = "validate"
  override fun onCreate(arguments: Bundle?) { mode = arguments?.getString("mode") ?: mode; super.onCreate(arguments); start() }
  override fun onStart() {
    Thread {
      val result = Bundle()
      try {
        if (mode != "baseline") runBlocking { validateImages() }
        val actual = fingerprint()
        result.putString("stream", "PASS $mode\nLIBRARY_BASELINE=$actual\n")
        finish(Activity.RESULT_OK, result)
      } catch (e: Throwable) {
        result.putString("stream", "FAIL: ${android.util.Log.getStackTraceString(e)}\n")
        finish(Activity.RESULT_CANCELED, result)
      }
    }.start()
  }
  private fun fingerprint(): String {
    val digest = MessageDigest.getInstance("SHA-256")
    var count = 0
    SQLiteDatabase.openDatabase(targetContext.getDatabasePath("Mpv∞.db").path, null, SQLiteDatabase.OPEN_READONLY).use { db ->
      db.rawQuery("SELECT id,secureFilePath,fileName,fileSize,mimeType,dateHidden,originalPath,folderId FROM secure_media ORDER BY id", null).use { rows ->
        while (rows.moveToNext()) {
          val file = File(rows.getString(1))
          check(file.isFile && file.length() == rows.getLong(3))
          count++
          for (column in 0 until rows.columnCount) { digest.update((rows.getString(column) ?: "NULL").toByteArray()); digest.update(0.toByte()) }
        }
      }
      db.rawQuery("SELECT id,name FROM private_folders ORDER BY id", null).use { rows ->
        while (rows.moveToNext()) for (column in 0 until rows.columnCount) { digest.update(rows.getString(column).toByteArray()); digest.update(0.toByte()) }
      }
    }
    val prefs = targetContext.getSharedPreferences(targetContext.packageName + "_preferences", 0)
    // Compare stored protection state without exposing hashes or asking for the user's PIN.
    for (key in listOf("secure_folder_pin_hash", "secure_folder_pin_salt", "private_library_protection_enabled", "secure_folder_biometric_enabled")) {
      digest.update((prefs.all[key]?.toString() ?: "UNSET").toByteArray()); digest.update(0.toByte())
    }
    return "$count:" + digest.digest().joinToString("") { "%02x".format(it.toInt() and 255) }
  }
  private suspend fun validateImages() {
    val name = "images_v3_validation.db"
    targetContext.deleteDatabase(name)
    val schema = JSONObject(context.assets.open("schema23.json").bufferedReader().readText()).getJSONObject("database")
    targetContext.openOrCreateDatabase(name, 0, null).use { old ->
      val entities = schema.getJSONArray("entities")
      for (i in 0 until entities.length()) {
        val entity = entities.getJSONObject(i)
        val table = entity.getString("tableName")
        old.execSQL(entity.getString("createSql").replace("\${TABLE_NAME}", table))
        val indices = entity.optJSONArray("indices") ?: org.json.JSONArray()
        for (j in 0 until indices.length()) old.execSQL(indices.getJSONObject(j).getString("createSql").replace("\${TABLE_NAME}", table))
      }
      val setup = schema.getJSONArray("setupQueries")
      for (i in 0 until setup.length()) old.execSQL(setup.getString(i))
      old.execSQL("INSERT INTO private_folders(id,name) VALUES (5,'video-category')")
      old.execSQL("INSERT INTO secure_media(id,originalPath,secureFilePath,fileName,fileSize,mimeType,dateHidden,folderId) VALUES (7,'content://sample','/private/keep.mp4','keep.mp4',42,'video/mp4',100,5)")
      old.version = 23
    }
    val database = Room.databaseBuilder(targetContext, MpvInfinityDatabase::class.java, name).addMigrations(MIGRATION_23_24).build()
    val dao = database.privateImageDao()
    var vm: PrivateImageViewModel? = null
    try {
      check(database.secureMediaDao().getById(7)?.folderId == 5L)
      val folder = dao.createFolder(ImageFolderEntity(name = "video-category"))
      runOnMainSync { vm = PrivateImageViewModel(targetContext.applicationContext as Application, dao) }
      val model = requireNotNull(vm)
      model.folderId.value = folder
      model.prepareImport()
      val uris = listOf("sample.jpg", "sample.png", "sample.webp", "long.png", "broken.png").map { Uri.parse("content://app.infinity.mpvz.debug.test.image-fixtures/$it") }
      // Fail with the underlying provider error before exercising the importer's per-file recovery.
      for (uri in uris) {
        targetContext.contentResolver.query(uri, arrayOf(android.provider.OpenableColumns.DISPLAY_NAME, android.provider.OpenableColumns.SIZE), null, null, null)!!.use { check(it.moveToFirst()); check(it.getLong(1) > 0) }
        targetContext.contentResolver.openInputStream(uri)!!.use { check(it.read() >= 0) }
      }
      runOnMainSync { model.importDocuments(uris) }
      withTimeout(30000) { while (model.busy.value) delay(50) }
      val imported = dao.observeImages().first()
      check(imported.size == 4) { "Expected 4 valid images, got ${imported.size}; ${model.message.value}" }
      check(imported.all { it.folderId == folder })
      for (item in imported) {
        val source = uris.first { it.lastPathSegment == item.name }
        val original = targetContext.contentResolver.openInputStream(source)!!.use { it.readBytes() }
        check(File(item.path).readBytes().contentEquals(original))
      }
      check(database.secureMediaDao().getAll().size == 1)
      val png = imported.first { it.name == "sample.png" }
      val exportedUri = Uri.parse("content://app.infinity.mpvz.debug.test.image-fixtures/export.png")
      runOnMainSync { model.prepareExport(listOf(png)); model.exportDocument(exportedUri) }
      withTimeout(30000) { while (model.busy.value) delay(50) }
      check(targetContext.contentResolver.openInputStream(exportedUri)!!.use { it.readBytes() }.contentEquals(File(png.path).readBytes()))
      dao.deleteFolder(folder)
      check(dao.observeImages().first().all { it.folderId == null })
      check(database.secureMediaDao().getById(7)?.folderId == 5L)
      val prefs = targetContext.getSharedPreferences("images_v3_isolated", 0)
      try {
        val settings = SecureFolderPreferences(AndroidPreferenceStore(targetContext, prefs))
        check(settings.screenshotProtection.get())
        settings.screenshotProtection.set(false)
        check(!SecureFolderPreferences(AndroidPreferenceStore(targetContext, prefs)).screenshotProtection.get())
        check(!settings.protectionEnabled.get())
      } finally { prefs.edit().clear().commit() }
      sendStatus(0, Bundle().apply { putString("stream", "PASS: real Room 23→24 migration, existing video category retained, JPG/PNG/WebP/long-image SAF import byte equality, original-image export byte equality, corrupt image rejected, image/video category isolation, independent screenshot preference\n") })
    } finally {
      dao.observeImages().first().forEach { File(it.path).delete() }
      database.close()
      targetContext.deleteDatabase(name)
    }
  }
}
