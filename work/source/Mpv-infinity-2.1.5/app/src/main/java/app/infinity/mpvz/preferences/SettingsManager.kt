/*
 * SPDX-License-Identifier: AGPL-3.0-or-later
 *
 * This program is free software: you can redistribute it and/or modify
 * it under the terms of the GNU Affero General Public License as published
 * by the Free Software Foundation, either version 3 of the License, or
 * (at your option) any later version.
 */

package app.infinity.mpvz.preferences

import android.content.Context
import android.content.SharedPreferences
import android.net.Uri
import android.util.Xml
import app.infinity.mpvz.BuildConfig
import app.infinity.mpvz.database.MpvInfinityDatabase
import app.infinity.mpvz.domain.network.NetworkConnection
import app.infinity.mpvz.domain.network.NetworkProtocol
import app.infinity.mpvz.preferences.preference.PreferenceStore
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.xmlpull.v1.XmlPullParser
import org.xmlpull.v1.XmlPullParserException
import org.xmlpull.v1.XmlSerializer
import java.io.InputStream
import java.io.OutputStream
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

class SettingsManager(
  private val context: Context,
  private val preferenceStore: PreferenceStore,
  private val database: MpvInfinityDatabase,
) {
  companion object {
    private const val TAG_ROOT = "Mpv∞Settings"
    private const val TAG_PREFERENCES = "preferences"
    private const val TAG_PREFERENCE = "preference"
    private const val TAG_DATABASE = "database"
    private const val TAG_NETWORK_CONNECTIONS = "networkConnections"
    private const val TAG_NETWORK_CONNECTION = "networkConnection"

    private const val ATTR_KEY = "key"
    private const val ATTR_TYPE = "type"
    private const val ATTR_VALUE = "value"
    private const val ATTR_EXPORT_DATE = "exportDate"
    private const val ATTR_VERSION = "version"

    private const val TYPE_STRING = "string"
    private const val TYPE_INT = "int"
    private const val TYPE_LONG = "long"
    private const val TYPE_FLOAT = "float"
    private const val TYPE_BOOLEAN = "boolean"
    private const val TYPE_STRING_SET = "stringSet"
    private const val MAX_RECORDS = 10_000
  }

  suspend fun exportSettings(outputUri: Uri): Result<ExportStats> =
    withContext(Dispatchers.IO) {
      try {
        context.contentResolver.openOutputStream(outputUri)?.use { outputStream ->
          val stats = writeSettingsToXml(outputStream)
          Result.success(stats)
        } ?: Result.failure(Exception("Failed to open output stream"))
      } catch (e: Exception) {
        Result.failure(e)
      }
    }

  suspend fun importSettings(inputUri: Uri): Result<ImportStats> =
    withContext(Dispatchers.IO) {
      try {
        context.contentResolver.openInputStream(inputUri)?.use { inputStream ->
          val stats = readSettingsFromXml(inputStream)
          Result.success(stats)
        } ?: Result.failure(Exception("Failed to open input stream"))
      } catch (e: Exception) {
        Result.failure(e)
      }
    }

  private suspend fun writeSettingsToXml(outputStream: OutputStream): ExportStats {
    val serializer: XmlSerializer = Xml.newSerializer()
    serializer.setOutput(outputStream, "UTF-8")
    serializer.startDocument("UTF-8", true)
    serializer.setFeature("http://xmlpull.org/v1/doc/features.html#indent-output", true)

    serializer.startTag(null, TAG_ROOT)
    serializer.attribute(
      null,
      ATTR_VERSION,
      BuildConfig.VERSION_NAME,
    )
    serializer.attribute(
      null,
      ATTR_EXPORT_DATE,
      SimpleDateFormat("yyyy-MM-dd HH:mm:ss", Locale.getDefault()).format(Date()),
    )

    var exportedCount = 0
    val exportedKeys = mutableListOf<String>()

    serializer.startTag(null, TAG_PREFERENCES)
    val allPreferences = preferenceStore.getAll()
    for ((key, value) in allPreferences) {
      if (value != null && SettingsBackupSchema.canExport(key, value) && xmlSafeValue(value)) {
        writePreference(serializer, key, value)
        exportedCount++
        exportedKeys.add("pref:$key")
      }
    }
    serializer.endTag(null, TAG_PREFERENCES)

    serializer.startTag(null, TAG_DATABASE)

    val networkConnections = database.networkConnectionDao().getAllConnectionsList()
    serializer.startTag(null, TAG_NETWORK_CONNECTIONS)
    networkConnections.forEach { connection ->
      writeNetworkConnection(serializer, connection)
      exportedCount++
      exportedKeys.add("network:${connection.name}")
    }
    serializer.endTag(null, TAG_NETWORK_CONNECTIONS)

    serializer.endTag(null, TAG_DATABASE)

    serializer.endTag(null, TAG_ROOT)
    serializer.endDocument()
    serializer.flush()

    return ExportStats(
      totalExported = exportedCount,
      exportedKeys = exportedKeys,
    )
  }

  private fun sanitizeXmlValue(value: String): String = buildString {
    // Preserve supplementary characters (emoji etc.) rather than dropping both UTF-16
    // surrogates. XML 1.0 only permits valid scalar values and selected whitespace.
    var i = 0
    while (i < value.length) {
      val code = Character.codePointAt(value, i)
      if (code == 0x9 || code == 0xA || code == 0xD ||
        code in 0x20..0xD7FF || code in 0xE000..0xFFFD || code in 0x10000..0x10FFFF
      ) appendCodePoint(code)
      i += Character.charCount(code)
    }
  }

  private fun xmlSafeValue(value: Any): Boolean =
    when (value) {
      is String -> sanitizeXmlValue(value) == value
      is Set<*> -> value.all { it is String && sanitizeXmlValue(it) == it }
      else -> true
    }

  private fun writePreference(
    serializer: XmlSerializer,
    key: String,
    value: Any,
  ) {
    serializer.startTag(null, TAG_PREFERENCE)
    serializer.attribute(null, ATTR_KEY, key)

    when (value) {
      is String -> {
        serializer.attribute(null, ATTR_TYPE, TYPE_STRING)
        serializer.attribute(null, ATTR_VALUE, sanitizeXmlValue(value))
      }
      is Int -> {
        serializer.attribute(null, ATTR_TYPE, TYPE_INT)
        serializer.attribute(null, ATTR_VALUE, value.toString())
      }
      is Long -> {
        serializer.attribute(null, ATTR_TYPE, TYPE_LONG)
        serializer.attribute(null, ATTR_VALUE, value.toString())
      }
      is Float -> {
        serializer.attribute(null, ATTR_TYPE, TYPE_FLOAT)
        serializer.attribute(null, ATTR_VALUE, value.toString())
      }
      is Boolean -> {
        serializer.attribute(null, ATTR_TYPE, TYPE_BOOLEAN)
        serializer.attribute(null, ATTR_VALUE, value.toString())
      }
      is Set<*> -> {
        @Suppress("UNCHECKED_CAST")
        val stringSet = value as? Set<String>
        if (stringSet != null) {
          serializer.attribute(null, ATTR_TYPE, TYPE_STRING_SET)
          val sanitizedSet = stringSet.map { sanitizeXmlValue(it) }
          serializer.attribute(null, ATTR_VALUE, sanitizedSet.joinToString(SettingsBackupSchema.STRING_SET_SEPARATOR))
        }
      }
    }

    serializer.endTag(null, TAG_PREFERENCE)
  }

  private fun writeNetworkConnection(
    serializer: XmlSerializer,
    connection: NetworkConnection,
  ) {
    serializer.startTag(null, TAG_NETWORK_CONNECTION)
    serializer.attribute(null, "id", connection.id.toString())
    serializer.attribute(null, "name", sanitizeXmlValue(connection.name))
    serializer.attribute(null, "protocol", connection.protocol.name)
    serializer.attribute(null, "host", sanitizeXmlValue(connection.host))
    serializer.attribute(null, "port", connection.port.toString())
    serializer.attribute(null, "username", sanitizeXmlValue(connection.username))
    // Passwords are Android Keystore-bound ciphertext at rest. Exporting that envelope would both
    // expose credential material and create an unusable backup on another installation. Deliberately
    // omit it; non-anonymous imports stay disconnected until the user enters a password again.
    serializer.attribute(null, "path", sanitizeXmlValue(connection.path))
    serializer.attribute(null, "isAnonymous", connection.isAnonymous.toString())
    serializer.attribute(null, "lastConnected", connection.lastConnected.toString())
    serializer.attribute(null, "autoConnect", connection.autoConnect.toString())
    serializer.attribute(null, "useHttps", connection.useHttps.toString())
    serializer.attribute(null, "sftpHostKeyFingerprint", sanitizeXmlValue(connection.sftpHostKeyFingerprint))
    serializer.endTag(null, TAG_NETWORK_CONNECTION)
  }

  private suspend fun readSettingsFromXml(inputStream: InputStream): ImportStats {
    val stats = ImportStats()
    val pending = SettingsBackupSchema.PendingPreferences()
    val networkConnections = mutableListOf<NetworkConnection>()
    try {
      val parser: XmlPullParser = Xml.newPullParser()
      parser.setFeature(XmlPullParser.FEATURE_PROCESS_NAMESPACES, false)
      parser.setInput(inputStream, "UTF-8")

      var eventType = parser.eventType
      val path = mutableListOf<String>()
      val seenContainers = mutableSetOf<String>()
      var records = 0

      // Validate the complete XML structure, record values and duplicate keys first.
      // Merely reaching one valid preference must never mutate live settings.
      while (eventType != XmlPullParser.END_DOCUMENT) {
        when (eventType) {
          XmlPullParser.START_TAG -> {
            val name = parser.name
            when (name) {
              TAG_ROOT -> {
                require(path.isEmpty() && seenContainers.add(TAG_ROOT)) { "Invalid settings backup root" }
                stats.version = parser.getAttributeValue(null, ATTR_VERSION) ?: "unknown"
              }
              TAG_PREFERENCES, TAG_DATABASE -> {
                require(path == listOf(TAG_ROOT) && seenContainers.add(name)) { "Invalid settings backup section" }
              }
              TAG_NETWORK_CONNECTIONS -> {
                require(path == listOf(TAG_ROOT, TAG_DATABASE) && seenContainers.add(name)) {
                  "Invalid network settings section"
                }
              }
              TAG_PREFERENCE -> {
                require(path == listOf(TAG_ROOT, TAG_PREFERENCES)) { "Unexpected preference record" }
                require(++records <= MAX_RECORDS) { "Too many settings records" }
                val key = requireNotNull(parser.getAttributeValue(null, ATTR_KEY)) { "Missing preference key" }
                if (!pending.add(
                    key,
                    parser.getAttributeValue(null, ATTR_TYPE),
                    parser.getAttributeValue(null, ATTR_VALUE),
                  )
                ) stats.skipped++
              }
              TAG_NETWORK_CONNECTION -> {
                require(path == listOf(TAG_ROOT, TAG_DATABASE, TAG_NETWORK_CONNECTIONS)) {
                  "Unexpected network settings record"
                }
                require(++records <= MAX_RECORDS) { "Too many settings records" }
                networkConnections.add(readNetworkConnection(parser))
              }
              else -> throw IllegalArgumentException("Unexpected settings backup tag")
            }
            path.add(name)
          }
          XmlPullParser.END_TAG -> {
            require(path.lastOrNull() == parser.name) { "Invalid settings backup nesting" }
            path.removeAt(path.lastIndex)
          }
          XmlPullParser.DOCDECL -> throw IllegalArgumentException("DTD declarations are not allowed in settings backups")
          XmlPullParser.ENTITY_REF -> throw IllegalArgumentException("Unexpected entity in settings backup")
          XmlPullParser.TEXT, XmlPullParser.CDSECT -> {
            require(parser.text.isNullOrBlank()) { "Unexpected settings backup text" }
          }
        }
        eventType = parser.nextToken()
      }
      require(TAG_ROOT in seenContainers && TAG_PREFERENCES in seenContainers && path.isEmpty()) {
        "Incomplete settings backup"
      }
    } catch (_: XmlPullParserException) {
      // The parser's diagnostic can contain an excerpt of the source XML, including legacy
      // credential material. Report the structural failure without embedding that excerpt.
      throw IllegalArgumentException("Invalid settings backup XML")
    }

    // The entire document is known good. Network records remain an independent Room batch;
    // passwords/auto-connect are deliberately not restored and IDs will be generated anew.
    if (networkConnections.isNotEmpty()) {
      database.networkConnectionDao().insertAll(networkConnections)
    }

    val values = pending.values()
    if (values.isNotEmpty()) {
      val sharedPrefs = androidx.preference.PreferenceManager.getDefaultSharedPreferences(context)
      val editor = sharedPrefs.edit()
      values.forEach { (key, value) -> editor.putValidated(key, value) }
      check(editor.commit()) { "Failed to save imported preferences" }
    }
    stats.imported = values.size + networkConnections.size
    return stats
  }

  private fun SharedPreferences.Editor.putValidated(key: String, value: Any) {
    when (value) {
      is String -> putString(key, value)
      is Int -> putInt(key, value)
      is Long -> putLong(key, value)
      is Float -> putFloat(key, value)
      is Boolean -> putBoolean(key, value)
      is Set<*> -> putStringSet(key, value.filterIsInstance<String>().toSet())
      else -> error("Unexpected validated preference type")
    }
  }

  private fun readNetworkConnection(parser: XmlPullParser): NetworkConnection {
    fun field(name: String): String? = parser.getAttributeValue(null, name)
    fun boolean(name: String, default: Boolean): Boolean = when (field(name)) {
      null -> default
      "true" -> true
      "false" -> false
      else -> throw IllegalArgumentException("Invalid boolean in network settings")
    }

    val protocolName = field("protocol") ?: "SMB"
    val protocol = NetworkProtocol.entries.firstOrNull { it.name == protocolName }
    requireNotNull(protocol) { "Invalid network protocol" }
    val host = field("host").orEmpty()
    require(host.isNotBlank()) { "Missing network host" }
    val portText = field("port")
    val port = if (portText == null) protocol.defaultPort else {
      requireNotNull(portText.toIntOrNull()) { "Invalid network port" }
    }
    require(port in 1..65535) { "Invalid network port" }
    val connectedText = field("lastConnected")
    val lastConnected = if (connectedText == null) 0L else {
      requireNotNull(connectedText.toLongOrNull()) { "Invalid network timestamp" }
    }
    require(lastConnected >= 0L) { "Invalid network timestamp" }

    return NetworkConnection(
      id = 0,
      name = field("name").orEmpty(),
      protocol = protocol,
      host = host,
      port = port,
      username = field("username").orEmpty(),
      // Never restore a password or auto-connect state from XML, even from older backups.
      password = "",
      path = field("path") ?: "/",
      isAnonymous = boolean("isAnonymous", false),
      lastConnected = lastConnected,
      autoConnect = false,
      useHttps = boolean("useHttps", false),
      sftpHostKeyFingerprint = field("sftpHostKeyFingerprint").orEmpty(),
    )
  }

  fun getDefaultExportFilename(): String {
    val dateFormat = SimpleDateFormat("yyyyMMdd_HHmmss", Locale.getDefault())
    return "Mpv∞_settings_${dateFormat.format(Date())}.xml"
  }

  data class ImportStats(
    var imported: Int = 0,
    var failed: Int = 0,
    var skipped: Int = 0,
    var version: String = "unknown",
    val errors: MutableList<String> = mutableListOf(),
  )

  data class ExportStats(
    val totalExported: Int,
    val exportedKeys: List<String>,
  )
}
