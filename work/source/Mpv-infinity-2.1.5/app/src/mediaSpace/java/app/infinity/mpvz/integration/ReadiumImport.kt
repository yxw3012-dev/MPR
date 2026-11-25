package app.infinity.mpvz.integration

import android.content.Context
import app.infinity.mpvz.ui.reader.EbookParser
import org.readium.r2.shared.util.asset.AssetRetriever
import org.readium.r2.shared.util.http.DefaultHttpClient
import org.readium.r2.shared.util.getOrElse
import org.readium.r2.shared.publication.services.isRestricted
import org.readium.r2.streamer.PublicationOpener
import org.readium.r2.streamer.parser.DefaultPublicationParser
import java.io.File

internal fun validateEpubArchive(source:File){
  java.util.zip.ZipFile(source).use{zip->var count=0;var total=0L;val entries=zip.entries()
    while(entries.hasMoreElements()){val entry=entries.nextElement();if(entry.isDirectory)continue
      require(++count<=20_000){"EPUB 文件内容数量过多"}
      require(entry.size in 0..32L*1024*1024){"EPUB 内部单个文件过大"}
      total+=entry.size;require(total<=512L*1024*1024){"EPUB 展开后的内容过大"}
    }
  }
}
internal suspend fun inspectEpub(context:Context,source:File):EbookParser.Publication {
  validateEpubArchive(source)
  val http=DefaultHttpClient();val assets=AssetRetriever(context.contentResolver,http)
  val asset=assets.retrieve(source).getOrElse{error("无法读取 EPUB 文件")}
  val publication=PublicationOpener(DefaultPublicationParser(context,assetRetriever=assets,httpClient=http,pdfFactory=null))
    .open(asset,allowUserInteraction=false).getOrElse{error("EPUB 文件无法解析")}
  try{
    require(!publication.isRestricted){"这本书受保护，无法直接打开"}
    require(publication.readingOrder.isNotEmpty()){"这本书没有可读取的章节"}
    return EbookParser.Publication(publication.metadata.title?:source.nameWithoutExtension,
      publication.readingOrder.mapIndexed{index,link->EbookParser.Chapter(link.title?:"第${index+1}章",link.href.toString())})
  }finally{publication.close()}
}

