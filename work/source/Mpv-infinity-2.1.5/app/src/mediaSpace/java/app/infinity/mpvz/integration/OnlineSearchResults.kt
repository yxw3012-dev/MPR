package app.infinity.mpvz.integration

import com.mediaspace.prototype.OnlinePageData

internal fun OnlinePageData.appendSearchResults(
  newTracks: List<String>,
  newEntities: List<String>,
  hasMore: Boolean,
): OnlinePageData = OnlinePageData(
  tracks = (tracks + newTracks).distinct(),
  entities = (entities + newEntities).distinct(),
  more = hasMore,
)
