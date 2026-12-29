package com.qymusic.player.s3

import android.content.Context
import android.net.Uri
import com.qymusic.player.data.CachedTrack
import com.qymusic.player.data.CloudTrackRecord
import com.qymusic.player.data.LocalAudioLink
import com.qymusic.player.data.QYMusicDatabase
import com.qymusic.player.data.S3DownloadProgress
import com.qymusic.player.data.S3DownloadState
import com.qymusic.player.data.Track
import com.qymusic.player.data.TrackAvailability
import com.qymusic.player.data.s3TrackId
import java.io.File
import java.text.Collator
import java.util.Locale

data class MergedLibrarySnapshot(
    val tracks: List<Track>,
    val cloudOnlyCount: Int,
    val downloadedS3Count: Int,
    val totalCloudCount: Int,
)

/**
 * 融合曲库视图（规格第 4.4 节）：
 * 组合 `track_cache`（SAF 本地文件）+ `local_audio_links`（含 `QYMusicS3` 已落盘文件）
 * + `cloud_tracks`（未删除云端条目）+ 实时下载进度，确保：
 * 1. 本机有 SAF 文件或 `QYMusicS3` 已落盘文件 → `TrackAvailability.LOCAL`，直接走本地 URI 零网络播放；
 * 2. 仅存在云端 → `TrackAvailability.CLOUD_ONLY`（或 `DOWNLOADING`），合成 `s3:<audio_hash>` 曲目，
 *    在曲库、歌单、历史、统计、评论、片段视图中全部可见且可点播边听边下；
 * 3. `MusicScanner.replaceTrackCache()` 永不清除云端曲目与已落盘的 `S3_MANAGED` 曲目。
 */
class MergedLibraryRepository(
    private val context: Context,
    private val database: QYMusicDatabase,
) {
    fun buildMergedLibrary(
        safTracks: List<CachedTrack>? = null,
        downloads: Map<String, S3DownloadProgress> = emptyMap(),
    ): MergedLibrarySnapshot {
        val localCache = safTracks ?: database.loadTrackCache().values.toList()
        val links = database.getAllLocalAudioLinks()
        val cloudTracks = database.getAllCloudTracks(includeDeleted = false)

        val uriToHash = linkedMapOf<String, String>()
        val hashToS3File = linkedMapOf<String, File>()
        links.forEach { link ->
            if (link.sourceType == LocalAudioLink.SOURCE_SAF) {
                uriToHash[link.localUri] = link.audioHash
            } else if (link.sourceType == LocalAudioLink.SOURCE_S3_MANAGED &&
                link.localState == LocalAudioLink.LOCAL_STATE_LOCAL
            ) {
                val file = uriToLocalFile(link.localUri)
                if (file != null && file.exists() && file.length() > 0L) {
                    hashToS3File[link.audioHash] = file
                }
            }
        }

        val cloudByHash = cloudTracks.associateBy { it.audioHash }
        val result = mutableListOf<Track>()
        val coveredHashes = hashSetOf<String>()

        // 1. 本地 SAF 曲目（始终为 LOCAL；若已有指纹且存在于云端，标记 cloudSynced = true）
        localCache.forEach { cached ->
            val track = cached.track
            val hash = uriToHash[track.id]
            val cloudMatch = hash?.let(cloudByHash::get)
            if (hash != null) coveredHashes += hash
            result += track.copy(
                audioHash = hash,
                availability = TrackAvailability.LOCAL,
                cloudSynced = cloudMatch != null && cloudMatch.deletedAt == null && cloudMatch.audioUploaded,
            )
        }

        var cloudOnlyCount = 0
        var downloadedS3Count = 0

        // 2. 云端曲目（未被本机 SAF 覆盖的条目）
        cloudTracks.forEach { cloud ->
            if (cloud.deletedAt != null || !cloud.audioUploaded) return@forEach
            if (cloud.audioHash in coveredHashes) return@forEach

            val localS3File = hashToS3File[cloud.audioHash]
                ?: findVerifiedManagedFile(cloud)

            val trackId = s3TrackId(cloud.audioHash)
            val cachedLyricFile = S3StoragePaths.lyricCacheFile(context, cloud.audioHash)
                .takeIf { it.exists() && it.length() > 0L }

            if (localS3File != null) {
                downloadedS3Count++
                result += Track(
                    id = trackId,
                    uri = Uri.fromFile(localS3File),
                    title = cloud.title,
                    artist = cloud.artist,
                    album = cloud.album,
                    durationMs = cloud.durationMs,
                    folderName = S3_FOLDER_NAME,
                    relativePath = localS3File.name,
                    lyricUri = cachedLyricFile?.let(Uri::fromFile),
                    quality = cloud.quality,
                    bitrateKbps = cloud.bitrateKbps,
                    bitDepth = cloud.bitDepth,
                    sampleRateHz = cloud.sampleRateHz,
                    channelCount = cloud.channelCount,
                    cacheKey = null, // 已本地落盘，走 DefaultDataSource 零网络播放
                    audioHash = cloud.audioHash,
                    availability = TrackAvailability.LOCAL,
                    cloudSynced = true,
                )
            } else {
                val activeDl = downloads[cloud.audioHash]
                val availability = if (activeDl != null &&
                    (activeDl.state == S3DownloadState.DOWNLOADING || activeDl.state == S3DownloadState.FINALIZING)
                ) {
                    TrackAvailability.DOWNLOADING
                } else {
                    TrackAvailability.CLOUD_ONLY
                }
                cloudOnlyCount++
                val ext = cloud.ext.ifBlank { "flac" }
                result += Track(
                    id = trackId,
                    uri = Uri.parse("s3://audio/${cloud.audioHash}.$ext"),
                    title = cloud.title,
                    artist = cloud.artist,
                    album = cloud.album,
                    durationMs = cloud.durationMs,
                    folderName = S3_FOLDER_NAME,
                    relativePath = "${cloud.audioHash}.$ext",
                    lyricUri = cachedLyricFile?.let(Uri::fromFile),
                    quality = cloud.quality,
                    bitrateKbps = cloud.bitrateKbps,
                    bitDepth = cloud.bitDepth,
                    sampleRateHz = cloud.sampleRateHz,
                    channelCount = cloud.channelCount,
                    cacheKey = trackId,
                    audioHash = cloud.audioHash,
                    availability = availability,
                    cloudSynced = true,
                )
            }
        }

        val collator = Collator.getInstance(Locale.getDefault())
        val sorted = result.sortedWith { first, second ->
            collator.compare(first.title, second.title)
                .takeIf { it != 0 }
                ?: collator.compare(first.id, second.id)
        }

        return MergedLibrarySnapshot(
            tracks = sorted,
            cloudOnlyCount = cloudOnlyCount,
            downloadedS3Count = downloadedS3Count,
            totalCloudCount = cloudTracks.count { it.deletedAt == null && it.audioUploaded },
        )
    }

    private fun findVerifiedManagedFile(cloud: CloudTrackRecord): File? {
        val candidate = S3StoragePaths.audioTargetFile(context, cloud.audioHash, cloud.ext)
        if (!candidate.exists() || candidate.length() <= 0L) return null
        if (cloud.fileSize > 0L && candidate.length() != cloud.fileSize) return null
        return candidate
    }

    private fun uriToLocalFile(uriString: String): File? = runCatching {
        val uri = Uri.parse(uriString)
        if (uri.scheme == "file") uri.path?.let(::File) else null
    }.getOrNull()

    companion object {
        const val S3_FOLDER_NAME = "S3 云曲库"
    }
}
