# Add project specific ProGuard rules here.
# You can control the set of applied configuration files using the
# proguardFiles setting in build.gradle.
#
# For more details, see
#   http://developer.android.com/guide/developing/tools/proguard.html

# If your project uses WebView with JS, uncomment the following
# and specify the fully qualified class name to the JavaScript interface
# class:
#-keepclassmembers class fqcn.of.javascript.interface.for.webview {
#   public *;
#}

# Uncomment this to preserve the line number information for
# debugging stack traces.
#-keepattributes SourceFile,LineNumberTable

# If you keep the line number information, uncomment this to
# hide the original source file name.
#-renamesourcefileattribute SourceFile
-dontobfuscate
# Keep the small private-library API stable for signed, on-device upgrade checks.
-keep,allowoptimization class app.infinity.mpvz.preferences.SecureFolderPreferences { public *; }
-keep,allowoptimization class app.infinity.mpvz.preferences.preference.AndroidPreferenceStore { public *; }
-keep interface app.infinity.mpvz.preferences.preference.Preference { *; }
-keep interface app.infinity.mpvz.preferences.preference.PreferenceStore { *; }
-keep,allowoptimization class app.infinity.mpvz.database.MpvInfinityDatabase { public *; }
-keep,allowoptimization interface app.infinity.mpvz.database.dao.SecureMediaDao { *; }
-keep,allowoptimization class app.infinity.mpvz.database.entities.SecureMediaEntity { public *; }
-keep,allowoptimization class app.infinity.mpvz.database.entities.PrivateFolderEntity { public *; }
-keep,allowoptimization class app.infinity.mpvz.utils.storage.PrivateDocumentCopy { public *; }
-keepclassmembers class app.infinity.mpvz.di.DatabaseModuleKt {
    public static androidx.room.migration.Migration getMIGRATION_22_23();
}
# Signed instrumentation runs outside R8's application call graph. Preserve the
# runtime APIs it uses so release upgrade checks exercise the real installed code.
-keep class kotlin.** { *; }
-keep class kotlinx.coroutines.** { *; }
-keep class androidx.room.** { *; }
-keep class androidx.sqlite.** { *; }
-keep,allowoptimization class is.xyz.mpv.** { public protected *; }
-keep,allowoptimization class net.mediaarea.mediainfo.lib.** { public protected *; }
-keep class org.libtorrent4j.swig.libtorrent_jni { *; }
-dontwarn org.xmlpull.v1.**
-dontnote org.xmlpull.v1.**
-dontwarn org.slf4j.impl.StaticLoggerBinder

# SMBJ ProGuard Rules
# Keep SMBJ classes
-keep class com.hierynomus.smbj.** { *; }
-keep class com.hierynomus.mssmb2.** { *; }
-keep class com.hierynomus.msdtyp.** { *; }
-keep class com.hierynomus.msfscc.** { *; }
-keep class com.hierynomus.protocol.** { *; }
-keep class com.hierynomus.spnego.** { *; }
-keep class com.hierynomus.ntlm.** { *; }
-keep class com.hierynomus.security.** { *; }

# JGSS (Kerberos/SPNEGO) - Optional, not needed for basic NTLM auth
# These are used for domain authentication, which we don't use
-dontwarn org.ietf.jgss.**
-dontnote org.ietf.jgss.**

# MBassador (event bus used by SMBJ) - EL (Expression Language) is optional
-dontwarn net.engio.mbassy.dispatch.el.**
-dontnote net.engio.mbassy.dispatch.el.**
-dontwarn javax.el.**
-dontnote javax.el.**

# Keep MBassador core classes
-keep class net.engio.mbassy.** { *; }

# BouncyCastle (crypto provider used by SMBJ)
-keep class org.bouncycastle.** { *; }
-dontwarn org.bouncycastle.**

# JSch (SFTP) resolves cipher/KEX/signature implementations reflectively from config strings
-keep class com.jcraft.jsch.** { *; }
-dontwarn com.jcraft.jsch.**
-dontwarn org.apache.logging.log4j.**
-dontwarn org.slf4j.**
-dontwarn com.sun.jna.**
-dontwarn org.newsclub.net.unix.**

# ASN.1 classes
-keep class com.hierynomus.asn1.** { *; }

# Keep all classes that use reflection or are loaded dynamically
-keepattributes Signature
-keepattributes *Annotation*
-keepattributes InnerClasses
-keepattributes EnclosingMethod

# Keep serializable classes
-keepclassmembers class * implements java.io.Serializable {
    static final long serialVersionUID;
    private static final java.io.ObjectStreamField[] serialPersistentFields;
    private void writeObject(java.io.ObjectOutputStream);
    private void readObject(java.io.ObjectInputStream);
    java.lang.Object writeReplace();
    java.lang.Object readResolve();
}
-keep class app.infinity.mpvz.database.entities.PrivateImageEntity { *; }
-keep class app.infinity.mpvz.database.entities.ImageFolderEntity { *; }
-keep interface app.infinity.mpvz.database.dao.PrivateImageDao { *; }
-keep class app.infinity.mpvz.ui.images.PrivateImageViewModel { public *; }
-keepclassmembers class app.infinity.mpvz.di.DatabaseModuleKt { public static *** getMIGRATION_23_24(); }

# Narrow entry points exercised by native release instrumentation.
-keep class app.infinity.mpvz.music.LxRuntime { public *; }
-keep class app.infinity.mpvz.ui.reader.PdfHandle { public *; }
-keep class fi.iki.elonen.NanoHTTPD { public <init>(java.lang.String, int); public *; protected *; }

# Exercise the real intent routing and MPV loading path in the optimized APK.
-keepclassmembers class app.infinity.mpvz.ui.player.PlayerActivity {
    private java.lang.String getPlayableUri(android.content.Intent);
    private long playbackLoadTimeoutMs(app.infinity.mpvz.ui.player.PlaybackItem);
}
-keep class app.infinity.mpvz.ui.player.PlaybackSession { public *; }
-keep class app.infinity.mpvz.ui.player.PlaybackItem { public *; }
-keep class app.infinity.mpvz.ui.player.PlaybackItem$Companion { public *; }
-keep class app.infinity.mpvz.music.OnlineMusic { public *; }
-keep class app.infinity.mpvz.music.OnlineMusicRepository { public *; }
