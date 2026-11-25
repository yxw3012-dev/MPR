/* SPDX-License-Identifier: AGPL-3.0-or-later */
package app.infinity.mpvz.validation

import android.app.Activity
import android.app.Instrumentation
import android.os.Bundle
import android.database.sqlite.SQLiteDatabase
import androidx.room.Room
import app.infinity.mpvz.database.MpvInfinityDatabase
import app.infinity.mpvz.database.entities.PrivateFolderEntity
import app.infinity.mpvz.database.entities.SecureMediaEntity
import app.infinity.mpvz.di.MIGRATION_22_23
import app.infinity.mpvz.di.MIGRATION_23_24
import app.infinity.mpvz.preferences.SecureFolderPreferences
import app.infinity.mpvz.preferences.preference.AndroidPreferenceStore
import app.infinity.mpvz.utils.storage.PrivateDocumentCopy
import kotlinx.coroutines.runBlocking
import org.json.JSONObject
import java.io.ByteArrayInputStream
import java.io.File

/** Uses isolated databases/preferences. It never changes the user's PIN or video library. */
class LibraryValidationRunner : Instrumentation() {
  private var expectedRecordsSha: String? = null
  override fun onCreate(arguments: Bundle?) {
    expectedRecordsSha = arguments?.getString("expectedRecordsSha")
    super.onCreate(arguments)
    start()
  }
  override fun onStart() {
    Thread {
      val result = Bundle()
      try {
        runBlocking { validate() }
        result.putString("stream", "PASS: migration, folder transactions, PIN lifecycle, copy and installed-library checks\n")
        finish(Activity.RESULT_OK, result)
      } catch (e: Throwable) {
        val trace = java.io.StringWriter()
        e.printStackTrace(java.io.PrintWriter(trace))
        result.putString("stream", "FAIL: $trace\n")
        finish(Activity.RESULT_CANCELED, result)
      }
    }.start()
  }

  private suspend fun validate() {
    val dbName = "library_v2_validation.db"
    val prefName = "library_v2_validation"
    targetContext.deleteDatabase(dbName)
    val prefs = targetContext.getSharedPreferences(prefName, 0)
    prefs.edit().clear().commit()
    var database: MpvInfinityDatabase? = null
    try {
      // Reconstruct the exported v22 schema and force Room to validate our real migration.
      val schema = JSONObject(context.assets.open("schema22.json").bufferedReader().readText()).getJSONObject("database")
      targetContext.openOrCreateDatabase(dbName, 0, null).use { old ->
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
        old.execSQL("INSERT INTO secure_media (id,originalPath,secureFilePath,fileName,fileSize,mimeType,dateHidden) VALUES (7,'content://sample','/private/keep.mp4','keep.mp4',42,'video/mp4',100)")
        old.version = 22
      }
      val db = Room.databaseBuilder(targetContext, MpvInfinityDatabase::class.java, dbName)
        .addMigrations(MIGRATION_22_23, MIGRATION_23_24).build()
      database = db
      val dao = db.secureMediaDao()
      val old = requireNotNull(dao.getById(7))
      check(old.folderId == null && old.secureFilePath == "/private/keep.mp4" && old.fileSize == 42L)
      val folder = dao.createFolder(PrivateFolderEntity(name = "分类验证"))
      dao.moveToFolder(listOf(7), folder)
      check(dao.getById(7)?.folderId == folder)
      dao.renameFolder(folder, "重新命名")
      val another = dao.createFolder(PrivateFolderEntity(name = "另一个分类"))
      try { dao.renameFolder(another, "重新命名"); error("Duplicate accepted") } catch (_: android.database.sqlite.SQLiteConstraintException) { }
      dao.deleteFolder(folder)
      check(dao.getById(7)?.folderId == null && dao.getById(7)?.fileSize == 42L)
      val inserted = dao.insertInFolder(SecureMediaEntity(originalPath = "content://new", secureFilePath = "/private/new.mp4",
        fileName = "new.mp4", fileSize = 2, mimeType = "video/mp4", dateHidden = 101), folder)
      check(dao.getById(inserted)?.folderId == null)
      try { dao.moveToFolder(listOf(7), folder); error("Missing folder accepted") } catch (_: IllegalArgumentException) { }
      check(dao.getById(7)?.folderId == null)

      fun settings() = SecureFolderPreferences(AndroidPreferenceStore(targetContext, prefs))
      val fresh = settings()
      check(!fresh.protectionEnabled.get() && !fresh.isPinSet())
      fresh.setPin("1357")
      fresh.isBiometricEnabled.set(true)
      check(fresh.protectionEnabled.get() && fresh.verifyPin("1357"))
      // Existing v1 PIN without the new preference must remain protected after upgrade.
      prefs.edit().remove("private_library_protection_enabled").commit()
      val upgraded = settings()
      check(upgraded.protectionEnabled.get())
      check(!upgraded.disableProtection("0000"))
      check(upgraded.protectionEnabled.get() && upgraded.verifyPin("1357"))
      check(upgraded.disableProtection("1357"))
      val reopened = settings()
      check(!reopened.protectionEnabled.get() && !reopened.isPinSet() && !reopened.isBiometricEnabled.get())
      reopened.setPin("2468")
      check(settings().protectionEnabled.get() && settings().verifyPin("2468"))

      val temporary = File(targetContext.cacheDir, "library_v2_copy.part")
      try {
        val bytes = ByteArray(900000) { (it % 251).toByte() }
        var updates = 0
        PrivateDocumentCopy.copy(ByteArrayInputStream(bytes), temporary, bytes.size.toLong(), {}, { updates++ })
        check(temporary.readBytes().contentEquals(bytes) && updates in 1..4)
        var checks = 0
        try {
          PrivateDocumentCopy.copy(ByteArrayInputStream(bytes), temporary, bytes.size.toLong(),
            { if (++checks == 3) throw java.io.IOException("Cancelled") }, {})
          error("Cancellation ignored")
        } catch (_: java.io.IOException) { check(!temporary.exists()) }
      } finally { temporary.delete() }

      // Read-only verification of actual installed data, including file existence and size.
      SQLiteDatabase.openDatabase(targetContext.getDatabasePath("Mpv∞.db").absolutePath, null, SQLiteDatabase.OPEN_READONLY).use { actual ->
        check(actual.version == 24)
        val recordsDigest = java.security.MessageDigest.getInstance("SHA-256")
        actual.rawQuery("SELECT id,secureFilePath,fileName,fileSize,mimeType,dateHidden,originalPath FROM secure_media ORDER BY id", null).use { rows ->
          while (rows.moveToNext()) for (column in 0 until rows.columnCount) {
            recordsDigest.update(rows.getString(column).toByteArray(Charsets.UTF_8))
            recordsDigest.update(0.toByte())
          }
        }
        val digest = recordsDigest.digest().joinToString("") { "%02x".format(it.toInt() and 255) }
        expectedRecordsSha?.let { check(digest == it) { "Installed video records changed" } }
        actual.rawQuery("SELECT secureFilePath,fileSize FROM secure_media", null).use { cursor ->
          var count = 0
          while (cursor.moveToNext()) {
            val file = File(cursor.getString(0))
            check(file.isFile && file.length() == cursor.getLong(1))
            count++
          }
          sendStatus(0, Bundle().apply { putString("stream", "Installed library: $count file(s) preserved with matching sizes\n") })
        }
      }
    } finally {
      database?.close()
      targetContext.deleteDatabase(dbName)
      prefs.edit().clear().commit()
    }
  }
}
