/* SPDX-License-Identifier: AGPL-3.0-or-later */
package app.infinity.mpvz.music

import android.content.Context
import androidx.preference.PreferenceManager
import androidx.room.withTransaction
import androidx.security.crypto.EncryptedSharedPreferences
import androidx.security.crypto.MasterKey
import app.infinity.mpvz.database.MpvInfinityDatabase
import org.koin.core.context.GlobalContext
import java.io.File

/** One-shot, user-authorized removal of obsolete server credentials and subscriptions only. */
object LegacyMediaCleanup {
  suspend fun run(context:Context){
    val marker=context.getSharedPreferences("private_upgrade_v6",0)
    if(marker.getBoolean("mediaServersRemoved",false))return
    try{
      val db=GlobalContext.get().get<MpvInfinityDatabase>()
      db.withTransaction {db.jellyfinServerDao().clearSavedServers();db.navidromeServerDao().clearSavedServers();db.audiobookshelfServerDao().clearSavedServers()}
      val master=MasterKey.Builder(context).setKeyScheme(MasterKey.KeyScheme.AES256_GCM).build()
      for(name in listOf("catalog_secure_settings","nuvio_plugin_repositories")){
        val prefs=EncryptedSharedPreferences.create(context,name,master,EncryptedSharedPreferences.PrefKeyEncryptionScheme.AES256_SIV,EncryptedSharedPreferences.PrefValueEncryptionScheme.AES256_GCM)
        check(prefs.edit().clear().putBoolean("builtin_cinemeta_removed",true).putString("catalog_sources_json","[]").commit())
      }
      val defaults=PreferenceManager.getDefaultSharedPreferences(context)
      val edit=defaults.edit();for(key in defaults.all.keys.filter{it.startsWith("seerr_")})edit.remove(key)
      edit.putString("media_server_music_source_provider","LOCAL").putString("media_server_audiobook_source_provider","LOCAL")
      check(edit.commit())
      val plugins=File(context.filesDir,"nuvio-plugin-code")
      check(plugins.canonicalPath.startsWith(context.filesDir.canonicalPath+File.separator))
      if(plugins.exists())check(plugins.deleteRecursively())
      check(marker.edit().putBoolean("mediaServersRemoved",true).commit())
    }catch(_:Exception){
      // Retry next launch. Never mark complete after a partial cleanup or expose credential errors.
      marker.edit().putBoolean("cleanupPending",true).apply()
    }
  }
}
