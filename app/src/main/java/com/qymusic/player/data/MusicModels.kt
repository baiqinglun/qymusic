package com.qymusic.player.data

import android.net.Uri

const val QUALITY_HI_RES = "Hi-Res"
const val QUALITY_SQ = "SQ"
const val QUALITY_HQ = "HQ"
const val QUALITY_STANDARD = "标准"

const val S3_TRACK_ID_PREFIX = "s3:"

fun s3TrackId(audioHash: String): String = "$S3_TRACK_ID_PREFIX$audioHash"

fun extractS3AudioHash(trackId: String): String? =
    if (trackId.startsWith(S3_TRACK_ID_PREFIX)) {
        trackId.removePrefix(S3_TRACK_ID_PREFIX).takeIf { it.isNotBlank() }
    } else {
        null
    }

enum class TrackAvailability {
    LOCAL,
    CLOUD_ONLY,
    DOWNLOADING,
}

enum class S3DownloadState {
    IDLE,
    DOWNLOADING,
    FINALIZING,
    COMPLETED,
    FAILED,
    CANCELLED,
}

data class S3DownloadProgress(
    val audioHash: String,
    val downloadedBytes: Long = 0L,
    val totalBytes: Long = -1L,
    val state: S3DownloadState = S3DownloadState.IDLE,
    val errorMessage: String? = null,
) {
    val percent: Int?
        get() = if (totalBytes > 0L) {
            ((downloadedBytes * 100L) / totalBytes).toInt().coerceIn(0, 100)
        } else {
            null
        }
}

data class MusicFolder(
    val uri: Uri,
    val name: String,
)

data class Track(
    val id: String,
    val uri: Uri,
    val title: String,
    val artist: String,
    val album: String,
    val durationMs: Long,
    val folderName: String,
    val relativePath: String,
    val lyricUri: Uri?,
    /** 品质等级：Hi-Res / SQ / HQ / 标准 */
    val quality: String,
    val bitrateKbps: Int = 0,
    val bitDepth: Int = 0,
    val sampleRateHz: Int = 0,
    val channelCount: Int = 0,
    /**
     * 在线试听曲目的缓存 key（songId|音质）；本地曲目为 null。
     * MediaItem 用它设置 customCacheKey，避免平台换直链后缓存失效。
     */
    val cacheKey: String? = null,
    /** 内容指纹（音频全量 SHA-256 小写十六进制），用于跨设备去重与 S3 同步。 */
    val audioHash: String? = null,
    /** 曲目本地/云端可用状态：LOCAL 可离线播放，CLOUD_ONLY 点播边听边下，DOWNLOADING 下载中。 */
    val availability: TrackAvailability = TrackAvailability.LOCAL,
    /** 是否在云端曲库存在映射（含本地已有但已同步至 S3 的歌曲），用于删除二选一弹窗判断。 */
    val cloudSynced: Boolean = false,
) {
    val isS3ManagedOrCloud: Boolean
        get() = id.startsWith(S3_TRACK_ID_PREFIX) || cloudSynced

    val isCloudOnly: Boolean
        get() = availability == TrackAvailability.CLOUD_ONLY

    /** 扩展名从 uri 取：片段轨道的 id 是 clip:uuid（无扩展名），按 id 推导会得到空串，导致内嵌歌词等按扩展名分支的逻辑失效。 */
    val extension: String
        get() = (uri.lastPathSegment ?: id)
            .substringAfterLast('.', "")
            .substringBefore('?')
            .lowercase()
}

/** 扫描缓存：文件没变时直接复用，不用再读一遍媒体元数据。 */
data class CachedTrack(
    val track: Track,
    val fileSize: Long,
    val modifiedAt: Long,
)
