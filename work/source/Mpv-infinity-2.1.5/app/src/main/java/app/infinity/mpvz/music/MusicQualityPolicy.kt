package app.infinity.mpvz.music

internal fun musicAudioFormatLabel(codec:String?,bitrate:Int):String? {
  val format=codec?.trim()?.takeIf{it.isNotEmpty()&&it!="--"&&it!="unknown"}?:return null
  val lower=format.lowercase(java.util.Locale.ROOT)
  if(lower=="flac")return "FLAC"
  if(lower=="alac")return "ALAC"
  if(lower.startsWith("pcm_"))return "PCM"
  return format.uppercase(java.util.Locale.ROOT)+if(bitrate>0)" ${kotlin.math.round(bitrate/1000.0).toInt()} kbps"else ""
}

internal fun resolvedMusicQualityLabel(source:String,quality:String):String=when {
  source.startsWith("mv.")->"MV音轨"
  source=="bilibili"->"B站音轨"
  quality=="128k"->"128 kbps"
  quality=="320k"->"320 kbps"
  quality=="flac"->"FLAC"
  quality in listOf("flac24bit","hires")->"Hi-Res"
  else->"平台音质"
}
