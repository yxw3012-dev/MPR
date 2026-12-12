/* SPDX-License-Identifier: AGPL-3.0-or-later */
package app.infinity.mpvz.music

import okhttp3.Response

/** Inspect HTTP range evidence independently of the resolver or transport. */
internal data class MusicByteRange(val first:Long?,val last:Long?) {
  fun unsatisfiable(size:Long):Boolean = if(first==null)last==0L||size==0L else first>=size
  fun bounds(size:Long):Pair<Long,Long>? {
    if(size<=0||unsatisfiable(size))return null
    return if(first==null)(size-(last?:0L)).coerceAtLeast(0) to size-1
      else first to (last?:size-1).coerceAtMost(size-1)
  }
}
internal fun musicByteRanges(header:String?):List<MusicByteRange>? {
  if(header==null||!header.trim().startsWith("bytes=",ignoreCase=true))return null
  val parts=header.trim().substringAfter('=').split(',')
  if(parts.isEmpty()||parts.size>16)return null
  return parts.map{part->
    val match=Regex("(\\d*)-(\\d*)").matchEntire(part.trim())?:return null
    val a=match.groupValues[1];val b=match.groupValues[2]
    if(a.isEmpty()&&b.isEmpty())return null
    val first=if(a.isEmpty())null else a.toLongOrNull()?:return null
    val last=if(b.isEmpty())null else b.toLongOrNull()?:return null
    if(first!=null&&last!=null&&first>last)return null
    MusicByteRange(first,last)
  }
}

private val unsatisfiedRange=Regex("bytes \\*/(\\d+)",RegexOption.IGNORE_CASE)
private val satisfiedRange=Regex("bytes (\\d+)-(\\d+)/(\\d+|\\*)",RegexOption.IGNORE_CASE)
internal fun musicTrusted416(requested:String?,contentRange:String?):Boolean {
  val total=unsatisfiedRange.matchEntire(contentRange.orEmpty().trim())?.groupValues?.get(1)?.toLongOrNull()?:return false
  // A zero-length representation is not an audio candidate even when its range is unsatisfiable.
  return total>0&&musicByteRanges(requested)?.all{it.unsatisfiable(total)}==true
}
private data class SatisfiedRange(val start:Long,val end:Long,val total:Long?) {
  val count get()=end-start+1
  val whole get()=start==0L&&total!=null&&count==total
}
private fun musicSatisfiedRange(requested:String?,reported:String?):SatisfiedRange? {
  val range=musicByteRanges(requested)?.singleOrNull()?:return null
  val match=satisfiedRange.matchEntire(reported.orEmpty().trim())?:return null
  val start=match.groupValues[1].toLongOrNull()?:return null
  val end=match.groupValues[2].toLongOrNull()?:return null
  val total=if(match.groupValues[3]=="*")null else match.groupValues[3].toLongOrNull()?:return null
  if(end<start||end-start==Long.MAX_VALUE||total!=null&&end>=total)return null
  val expectedStart=range.first ?: total?.let{range.bounds(it)?.first} ?: return null
  if(start!=expectedStart)return null
  if(range.first!=null&&range.last!=null&&end>range.last)return null
  return SatisfiedRange(start,end,total)
}

internal enum class MusicMediaOutcome { AUDIO, HEAD, RANGE_UNSATISFIABLE, REJECTED }
internal enum class MusicMediaRejection { HTTP, INVALID_RANGE, NO_AUDIO, ERROR_DOCUMENT, SHORT_AUDIO }
internal data class MusicMediaDecision(
  val outcome:MusicMediaOutcome,val rejection:MusicMediaRejection?=null,
  val retryStatus:Int?=null,val startOfAudio:Boolean=false,val whole:Boolean=false,val declaredLength:Long?=null,
) {
  val verifiedAudio get()=outcome==MusicMediaOutcome.AUDIO
  val canBuildEdl get()=verifiedAudio
  val traceOutcome get()=when(outcome){
    MusicMediaOutcome.AUDIO->MusicPlaybackOutcome.OK
    MusicMediaOutcome.HEAD->MusicPlaybackOutcome.HEAD_RESPONSE
    MusicMediaOutcome.RANGE_UNSATISFIABLE->MusicPlaybackOutcome.RANGE_UNSATISFIABLE
    MusicMediaOutcome.REJECTED->MusicPlaybackOutcome.ERROR
  }
  val prefixLimit get()=if(!verifiedAudio)0 else if(startOfAudio)MusicAudioContentCheck.PREFIX_BYTES else 1
}
private fun rejected(reason:MusicMediaRejection,status:Int?=null)=MusicMediaDecision(MusicMediaOutcome.REJECTED,reason,status)

/** HEAD is a metadata response, never a completed playback. Only 200 and a coherent 206
 * can carry audio. A 416 is relayed only when its Content-Range proves the request unsatisfiable. */
internal fun musicMediaHeaders(response:Response,requestedRange:String?,head:Boolean):MusicMediaDecision {
  if(response.code==416)return if(musicTrusted416(requestedRange,response.header("Content-Range")))
    MusicMediaDecision(MusicMediaOutcome.RANGE_UNSATISFIABLE) else rejected(MusicMediaRejection.INVALID_RANGE,
      if(requestedRange!=null&&musicByteRanges(requestedRange)==null)416 else null)
  if(response.code !in 200..299)return rejected(MusicMediaRejection.HTTP,response.code)
  if(response.code!=200&&response.code!=206)return rejected(MusicMediaRejection.NO_AUDIO)
  if(musicAudioResponseIsError(response.header("Content-Type")?:response.body.contentType()?.toString()))return rejected(MusicMediaRejection.ERROR_DOCUMENT)
  if(response.code==200&&response.header("Content-Range")!=null)return rejected(MusicMediaRejection.INVALID_RANGE)
  val range=if(response.code==206)musicSatisfiedRange(requestedRange,response.header("Content-Range"))
    ?:return rejected(MusicMediaRejection.INVALID_RANGE) else null
  // OkHttp may expose an empty HEAD body even with a positive Content-Length header.
  val length=if(head)response.header("Content-Length")?.toLongOrNull()?:-1L else response.body.contentLength()
  if(length==0L||response.header("Content-Length")?.toLongOrNull()==0L)return rejected(MusicMediaRejection.NO_AUDIO)
  if(range!=null&&length>=0&&length!=range.count)return rejected(MusicMediaRejection.INVALID_RANGE)
  return MusicMediaDecision(if(head)MusicMediaOutcome.HEAD else MusicMediaOutcome.AUDIO,
    startOfAudio=range==null||range.start==0L,whole=range==null||range.whole,declaredLength=range?.count)
}
internal fun musicMediaPrefix(decision:MusicMediaDecision,prefix:ByteArray,expectedSeconds:Int):MusicMediaDecision {
  if(!decision.verifiedAudio)return decision
  if(prefix.isEmpty())return rejected(MusicMediaRejection.NO_AUDIO)
  if(decision.startOfAudio){
    val text=prefix.take(96).toByteArray().toString(Charsets.UTF_8).trimStart('\uFEFF',' ','\r','\n','\t').lowercase(java.util.Locale.ROOT)
    // Only explicit document signatures, not a guessed codec/bitrate, are rejected here.
    if(text.startsWith("<!doctype html")||text.startsWith("<html")||text.startsWith("<?xml")||
      text.startsWith("{\"")||text.startsWith("[{\""))return rejected(MusicMediaRejection.ERROR_DOCUMENT)
    if(MusicAudioContentCheck.reject(prefix,expectedSeconds))return rejected(MusicMediaRejection.SHORT_AUDIO)
  }
  return decision
}
