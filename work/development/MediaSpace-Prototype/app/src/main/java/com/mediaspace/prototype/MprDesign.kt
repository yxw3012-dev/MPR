package com.mediaspace.prototype

import android.content.Context
import android.content.SharedPreferences
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.layout.size
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.scale
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import kotlin.math.pow

/** Shared by the embedded MediaSpace frontend and host settings, not the playback engine theme. */
object MprDesign {
  val s4 = 4.dp
  val s8 = 8.dp
  val s12 = 12.dp
  val s16 = 16.dp
  val s24 = 24.dp
  val s32 = 32.dp
  val s48 = 48.dp
  val ruleWidth = 1.dp
  val ink = Color(0xFF121212)
  val secondary = Color(0xFF666666)
  val auxiliary = Color(0xFF6B6B6B)
  val divider = Color(0xFFE7E7E7)
  const val headingSize = 80
  const val headingLine = 80
  const val headingWeight = 850
  const val subtitleSize = 11
  const val subtitleLine = 16
  val defaultAccent = 0xFFC8432B.toInt()
  val presets = listOf("朱红" to defaultAccent, "墨蓝" to 0xFF2B4C7E.toInt(),
    "橄榄绿" to 0xFF6B7F4E.toInt(), "姜黄" to 0xFFD9A441.toInt(), "纯黑" to 0xFF000000.toInt())

  fun parseAccent(value: String): Int? {
    val hex = value.trim().removePrefix("#")
    if (!hex.matches(Regex("[0-9a-fA-F]{6}"))) return null
    return (0xFF000000L or hex.toLong(16)).toInt()
  }
  fun formatAccent(value: Int): String = "#%06X".format(value and 0xFFFFFF)

  private fun luminance(argb: Int): Double {
    fun component(v: Int): Double {
      val s = v / 255.0
      return if (s <= 0.04045) s / 12.92 else ((s + 0.055) / 1.055).pow(2.4)
    }
    return 0.2126 * component((argb ushr 16) and 255) +
      0.7152 * component((argb ushr 8) and 255) + 0.0722 * component(argb and 255)
  }
  fun contrast(first: Int, second: Int): Double {
    val a = luminance(first); val b = luminance(second)
    return (maxOf(a,b)+0.05)/(minOf(a,b)+0.05)
  }
  /** Use the exact chosen hue for marks; darken only small text on white when required. */
  fun readableAccent(argb: Int): Int = accentForContrast(argb, 4.5)
  fun visibleAccent(argb: Int): Int = accentForContrast(argb, 3.0)
  private fun accentForContrast(argb: Int, minimum: Double): Int {
    if (contrast(argb, -1) >= minimum) return argb
    for (factor in 99 downTo 0) {
      val r = ((argb ushr 16) and 255) * factor / 100
      val g = ((argb ushr 8) and 255) * factor / 100
      val b = (argb and 255) * factor / 100
      val candidate = 0xFF000000.toInt() or (r shl 16) or (g shl 8) or b
      if (contrast(candidate, -1) >= minimum) return candidate
    }
    return 0xFF000000.toInt()
  }
  fun foreground(argb: Int): Int = if (contrast(argb, -1) >= contrast(argb, 0xFF000000.toInt())) -1 else 0xFF000000.toInt()
}

enum class MprModule {
  MUSIC, PHOTOS, READING;
  companion object {
    fun fromSource(value: String?): MprModule? = entries.firstOrNull { it.name == value }
  }
}
const val MPR_SETTINGS_ORIGIN_EXTRA = "mpr_settings_origin"
val LocalMprSettingsOrigin = compositionLocalOf<MprModule?> { null }
val LocalMprAccent = compositionLocalOf { Color(MprDesign.defaultAccent) }

object MprAccentStore {
  private const val PREFS = "mpr_design"
  private const val KEY = "accent_argb"
  private fun prefs(context: Context) = context.applicationContext.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
  fun read(context: Context): Int = prefs(context).getInt(KEY, MprDesign.defaultAccent) or 0xFF000000.toInt()
  fun write(context: Context, color: Int) = prefs(context).edit().putInt(KEY, color or 0xFF000000.toInt()).apply()

  @Composable fun observe(): Color {
    val context = LocalContext.current.applicationContext
    val preferences = remember(context) { prefs(context) }
    var value by remember(preferences) { mutableIntStateOf(read(context)) }
    DisposableEffect(preferences) {
      val listener = SharedPreferences.OnSharedPreferenceChangeListener { _, key ->
        if (key == KEY || key == null) value = read(context)
      }
      preferences.registerOnSharedPreferenceChangeListener(listener)
      value = read(context)
      onDispose { preferences.unregisterOnSharedPreferenceChangeListener(listener) }
    }
    return Color(value)
  }
}

@Composable fun ProvideMprDesign(content: @Composable () -> Unit) {
  CompositionLocalProvider(LocalMprAccent provides MprAccentStore.observe(), content = content)
}

@Composable fun mprReadableAccent(): Color = Color(MprDesign.readableAccent(LocalMprAccent.current.toArgb()))
@Composable fun mprVisibleAccent(): Color = Color(MprDesign.visibleAccent(LocalMprAccent.current.toArgb()))
@Composable fun mprAccentForeground(): Color = Color(MprDesign.foreground(LocalMprAccent.current.toArgb()))

/** All editorial entry glyphs use the same 24-unit canvas and rounded 1.6-unit stroke. */
enum class MprGlyph { MUSIC, PHOTOS, BOOK, HEART, HISTORY, MUSIC_HISTORY, VIDEO, ALBUM, CLOUD, TUNE, PALETTE, VOLUME, FOLDER, LOCK, INFO, DOWNLOAD, PLUS }
@Composable fun MprLineIcon(glyph: MprGlyph, modifier: Modifier = Modifier.size(24.dp), tint: Color = MprDesign.ink) {
  Canvas(modifier) {
    scale(size.width / 24f, size.height / 24f, pivot = Offset.Zero) {
      val stroke = Stroke(1.6f, cap = StrokeCap.Round, join = StrokeJoin.Round)
      fun path(vararg pts: Pair<Float,Float>, close: Boolean = false) {
        val p = Path(); pts.forEachIndexed { i,(x,y) -> if(i==0)p.moveTo(x,y) else p.lineTo(x,y) }
        if(close)p.close()
        drawPath(p,tint,style=stroke)
      }
      fun line(x:Float,y:Float,xx:Float,yy:Float) = drawLine(tint,Offset(x,y),Offset(xx,yy),1.6f,StrokeCap.Round)
      fun circle(x:Float,y:Float,r:Float) = drawCircle(tint,r,Offset(x,y),style=stroke)
      fun box(x:Float,y:Float,w:Float,h:Float) = drawRoundRect(tint,Offset(x,y),Size(w,h),androidx.compose.ui.geometry.CornerRadius(2f),style=stroke)
      when(glyph) {
        MprGlyph.MUSIC -> { path(9f to 17f,9f to 5f,20f to 3f,20f to 15f); line(9f,9f,20f,7f);circle(6f,17f,3f);circle(17f,15f,3f) }
        MprGlyph.PHOTOS -> { box(3f,4f,18f,16f);circle(8f,9f,2f);path(4f to 18f,10f to 12f,14f to 15f,17f to 11f,21f to 15f) }
        MprGlyph.BOOK -> { path(12f to 6f,7f to 4f,3f to 5f,3f to 19f,7f to 18f,12f to 20f,17f to 18f,21f to 19f,21f to 5f,17f to 4f,12f to 6f);line(12f,6f,12f,20f) }
        MprGlyph.HEART -> { val p=Path().apply{moveTo(12f,20f);cubicTo(9f,17f,2f,12f,3f,7f);cubicTo(4f,2f,10f,3f,12f,7f);cubicTo(14f,3f,20f,2f,21f,7f);cubicTo(22f,12f,15f,17f,12f,20f)};drawPath(p,tint,style=stroke) }
        MprGlyph.HISTORY -> { circle(12f,12f,8f);path(12f to 7f,12f to 12f,16f to 14f);path(3f to 5f,3f to 11f,9f to 11f) }
        MprGlyph.MUSIC_HISTORY -> {
          drawArc(tint, startAngle=210f, sweepAngle=310f, useCenter=false, topLeft=Offset(3.5f,3.5f), size=Size(17f,17f), style=stroke)
          path(4.64f to 4.25f,4.64f to 7.75f,8.14f to 7.75f)
          path(12f to 7.2f,12f to 12f,15.8f to 12f)
        }
        MprGlyph.VIDEO -> { box(3f,5f,18f,14f);path(10f to 9f,15f to 12f,10f to 15f,close=true) }
        MprGlyph.ALBUM -> { box(5f,6f,16f,15f);path(3f to 17f,3f to 3f,18f to 3f);path(7f to 18f,12f to 12f,17f to 18f) }
        MprGlyph.CLOUD -> { val p=Path().apply{moveTo(6f,18f);cubicTo(0f,18f,1f,10f,6f,10f);cubicTo(7f,3f,17f,3f,18f,10f);cubicTo(24f,10f,24f,18f,18f,18f);close()};drawPath(p,tint,style=stroke) }
        MprGlyph.TUNE -> { listOf(5f,12f,19f).forEachIndexed{i,x->line(x,3f,x,21f);circle(x,listOf(8f,15f,10f)[i],2f)} }
        MprGlyph.PALETTE -> { circle(12f,12f,9f);circle(8f,8f,1.3f);circle(15f,7f,1.3f);circle(17f,13f,1.3f);circle(8f,16f,1.3f) }
        MprGlyph.VOLUME -> { path(3f to 9f,7f to 9f,12f to 5f,12f to 19f,7f to 15f,3f to 15f,close=true);path(15f to 8f,18f to 12f,15f to 16f);path(18f to 5f,22f to 12f,18f to 19f) }
        MprGlyph.FOLDER -> { path(3f to 6f,9f to 6f,11f to 8f,21f to 8f,21f to 19f,3f to 19f,close=true) }
        MprGlyph.LOCK -> { box(5f,10f,14f,11f);val p=Path().apply{moveTo(8f,10f);lineTo(8f,7f);cubicTo(8f,2f,16f,2f,16f,7f);lineTo(16f,10f)};drawPath(p,tint,style=stroke);circle(12f,15f,1f) }
        MprGlyph.INFO -> { circle(12f,12f,9f);line(12f,11f,12f,17f);drawCircle(tint,1f,Offset(12f,7f)) }
        MprGlyph.DOWNLOAD -> { line(12f,3f,12f,15f);path(7f to 10f,12f to 15f,17f to 10f);path(4f to 16f,4f to 21f,20f to 21f,20f to 16f) }
        MprGlyph.PLUS -> { line(12f,5f,12f,19f);line(5f,12f,19f,12f) }
      }
    }
  }
}
