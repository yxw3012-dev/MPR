package app.infinity.mpvz.integration

import app.infinity.mpvz.music.staticMusicSourceMetadata
import org.junit.Assert.*
import org.junit.Test

class MusicFreeMetadataTest {
  @Test fun commonJsLabelsAreReadWithoutEvaluatingTopLevelCode(){
    val code="""throw Error('must never run'); module.exports={platform:'My MusicFree',version:'1.2.3',getMediaSource(){throw Error('not a preview action')}};"""
    assertEquals("My MusicFree" to "1.2.3",staticMusicSourceMetadata(code))
  }
  @Test fun lxLeadingCommentLabelsStillTakePrecedence(){
    val code="""/**
     * @name LX name
     * @version 2.0
     */
     var objectValue={platform:'other',version:'9'};lx.send('inited',{});
    """.trimIndent()
    assertEquals("LX name" to "2.0",staticMusicSourceMetadata(code))
  }
  @Test fun plainSubscriptionJsonAndHtmlAreNeverExecutedAsScripts(){
    for(code in listOf("""{"plugins":[{"url":"https://example.invalid/plugin.js"}]}""","<html>error</html>"))assertThrows(IllegalArgumentException::class.java){staticMusicSourceMetadata(code)}
  }
}
