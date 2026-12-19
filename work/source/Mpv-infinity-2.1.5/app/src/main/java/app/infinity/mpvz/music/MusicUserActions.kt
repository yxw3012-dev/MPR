/* SPDX-License-Identifier: AGPL-3.0-or-later */
package app.infinity.mpvz.music

import android.content.Context
import android.net.Uri
import app.infinity.mpvz.BuildConfig
import app.infinity.mpvz.database.repository.PlaylistRepository
import app.infinity.mpvz.domain.download.AppDownloadManager
import app.infinity.mpvz.domain.download.AppDownloadStatus
import app.infinity.mpvz.domain.download.DownloadMetadata
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.emitAll
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.flowOn
import kotlinx.coroutines.withContext
import org.koin.core.context.GlobalContext
import java.io.File
import java.util.concurrent.ConcurrentHashMap

object MusicUserActions {
  /** Decode only the supported loopback routes. Never infer song identity from a display title. */
  fun stableIdentity(value:String):String?=MusicIdentity.stable(value)

  internal fun isOnlineFavoriteTrack(stableId: String?, originalUri: String?): Boolean =
    stableId?.startsWith("online:") == true || originalUri?.let(::stableIdentity) != null

  /** Resolve a playback track without changing any previous favorite or assigning a stale scope. */
  internal fun favoritePath(context: Context, stableId: String?, originalUri: String?): String? {
    val source = originalUri?.takeIf(String::isNotBlank)
    if (!BuildConfig.MEDIA_SPACE_INTEGRATION || !isOnlineFavoriteTrack(stableId, source)) return source
    val repo = runCatching { OnlineMusic.get(context) }.getOrNull() ?: return null
    val scoped = stableId?.takeIf { it.startsWith("online:") }?.split(':', limit = 5)
    val song = source?.let(::stableIdentity)?.let(repo::find)
    if (scoped != null) {
      if (scoped.size != 5 || scoped[1] !in musicPlatforms || scoped[1] == "all" ||
        scoped[3] !in setOf("song", "mv") || scoped[4].isBlank()) return null
      if (song != null && (song.platform != scoped[1] || song.kind != scoped[3] || song.id != scoped[4])) return null
      val expected = MusicTrackScope.trackId(scoped[1], repo.accounts.value[scoped[1]]?.uid, scoped[3], scoped[4])
      return stableId.takeIf { it == expected }
    }

    // A new explicit tap on a legacy queue can use its known catalog track, but no old
    // unowned Room row is read as a current account favorite or migrated to an account.
    song ?: return null
    if (song.platform == "all" || song.platform !in musicPlatforms || song.kind !in setOf("song", "mv")) return null
    val account = repo.accounts.value[song.platform]
    if (!repo.accountLabels.value[song.platform].isNullOrBlank() &&
      (account?.verified != true || account.uid.isBlank() || account.uid == "0")) return null
    return MusicTrackScope.trackId(song.platform, account?.uid, song.kind, song.id)
  }

  internal fun observeFavoritePath(context: Context, stableId: String?, originalUri: String?): Flow<String?> = flow {
    if (!BuildConfig.MEDIA_SPACE_INTEGRATION || !isOnlineFavoriteTrack(stableId, originalUri)) {
      emit(originalUri?.takeIf(String::isNotBlank))
      return@flow
    }
    val repo = runCatching { OnlineMusic.get(context) }.getOrNull()
    if (repo == null) {
      emit(null)
    } else {
      emitAll(combine(repo.accounts, repo.accountLabels, repo.songs) { _, _, _ ->
        favoritePath(context, stableId, originalUri)
      }.distinctUntilChanged())
    }
  }.flowOn(Dispatchers.IO)

  suspend fun repairOldFavorites(context:Context)=withContext(Dispatchers.IO){
    val repository=GlobalContext.get().get<PlaylistRepository>();val music=OnlineMusic.get(context)
    for(old in repository.observeAudioFavoritePaths().first()){
      val stable=stableIdentity(old)?.takeIf{it!=old}?:continue
      val song=music.find(stable)?:continue
      if(!repository.isFavorite(stable,true))repository.toggleFavorite(stable,song.title,true)
      if(repository.isFavorite(old,true))repository.toggleFavorite(old,song.title,true)
    }
  }
  private val preparing = ConcurrentHashMap.newKeySet<String>()
  private val audioExtensions = setOf("mp3", "m4a", "aac", "flac", "ogg", "opus", "wav")

  suspend fun downloadCurrent(
    context: Context,
    originalUri: String?,
    stableId: String?,
  ): String {
    val scopedId = stableId?.takeIf { it.startsWith("online:") }
    val identity = originalUri?.let(::stableIdentity)
    if (identity == null) return when {
      scopedId != null -> "当前在线歌曲信息已失效，请从在线列表重新打开"
      originalUri.isNullOrBlank() -> "当前没有可下载的歌曲"
      originalUri.startsWith("file:") || originalUri.startsWith("content:") || originalUri.startsWith("/") ->
        "这是本地歌曲，无需下载"
      else -> "当前播放来源不支持歌曲下载"
    }
    val song = withContext(Dispatchers.IO) { OnlineMusic.get(context).find(identity) }
      ?: return "当前在线歌曲信息已失效，请从在线列表重新打开"
    return download(context, song, expectedTrackId = scopedId)
  }

  suspend fun download(context: Context, song: OnlineSong, expectedTrackId: String? = null): String =
    withContext(Dispatchers.IO) {
      require(song.kind == "song") { "MV 暂不支持添加到音乐下载" }
      val repo = OnlineMusic.get(context)
      val account = repo.accounts.value[song.platform]
      require(repo.accountLabels.value[song.platform].isNullOrBlank() ||
        (account?.verified == true && account.uid.isNotBlank() && account.uid != "0")) {
        "音乐平台登录状态尚未验证，请先确认当前账号"
      }
      val revision = repo.platformAccountRevision.value
      val trackId = MusicTrackScope.trackId(song.platform, account?.uid, song.kind, song.id)
      require(expectedTrackId == null || expectedTrackId == trackId) {
        "音乐账号已切换，请重新打开当前列表"
      }
      val source = MusicDownloadOwnership.source(trackId)
      val checkAccount = {
        check(repo.platformAccountRevision.value == revision &&
          MusicDownloadOwnership.matchesCurrentAccount(repo, source, song.identity)) {
          "音乐账号已切换，请重新打开当前列表"
        }
      }
      checkAccount()
      if (!preparing.add(trackId)) return@withContext "这首歌曲正在准备下载"
      try {
        val manager = GlobalContext.get().get<AppDownloadManager>()
        val legacy = MusicDownloadOwnership.legacyTrackId(context, song.identity)
        val existing = manager.audioDownloads(song.identity).filter {
          MusicDownloadOwnership.trackId(it.entity.source, legacy) == trackId
        }
        checkAccount()
        if (existing.any { it.isPlayable && it.file.length() > 0 }) return@withContext "这首歌曲已经下载"
        if (existing.any { it.isActive }) return@withContext "这首歌曲正在下载"
        if (existing.any { it.status == AppDownloadStatus.PAUSED }) {
          return@withContext "这首歌曲下载已暂停，可到最近导入继续"
        }
        repo.rememberSong(song)
        val failed = existing.firstOrNull { it.status == AppDownloadStatus.FAILED && MusicDownloadOwnership.isScoped(it.entity.source) }
        if (failed != null && manager.retryAudioConfirmed(failed.id, checkAccount)) {
          return@withContext "已重新加入下载"
        }
        val local = repo.localAudio(song.identity)
        val resolved = if (local == null) repo.resolve(song) else null
        val ext = (local?.extension ?: resolved?.url?.let {
          Uri.parse(it).lastPathSegment?.substringAfterLast('.', "")
        })?.lowercase()?.takeIf { it in audioExtensions }
          ?: if (song.platform == "bili") "m4a" else if (resolved?.quality in listOf("flac", "flac24bit", "hires")) "flac" else "mp3"
        val name=(song.title+" - "+song.artist).replace(Regex("[\\\\/:*?\"<>|\\p{Cntrl}]"),"_").take(100)+"-${song.platform}-${MusicDownloadOwnership.fileKey(trackId)}.$ext"
        manager.enqueueVideoConfirmed(
          song.identity,
          File(manager.locations.root(), "Music"),
          name,
          DownloadMetadata(source = source, title = song.title, posterUrl = song.cover, sourceUrl = song.identity, isAudio = true),
          validate = checkAccount,
        )
        "已加入下载"
      } finally {
        preparing.remove(trackId)
      }
    }
}
