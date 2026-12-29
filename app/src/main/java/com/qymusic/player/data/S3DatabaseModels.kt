package com.qymusic.player.data

/** S3 云端曲库记录（独立于 track_cache，不受本地 SAF 重扫影响）。 */
data class CloudTrackRecord(
    val audioHash: String,
    val title: String,
    val artist: String,
    val album: String,
    val durationMs: Long,
    val quality: String,
    val bitrateKbps: Int = 0,
    val bitDepth: Int = 0,
    val sampleRateHz: Int = 0,
    val channelCount: Int = 0,
    val fileSize: Long = 0L,
    val ext: String = "",
    val mime: String = "",
    val audioObjectKey: String = "",
    val coverObjectKey: String? = null,
    val lyricObjectKey: String? = null,
    val audioUploaded: Boolean = false,
    val updatedAt: Long = 0L,
    val deletedAt: Long? = null,
)

/** 本地音频文件与内容指纹（audio_hash）映射。 */
data class LocalAudioLink(
    val localUri: String,
    val audioHash: String,
    /** "SAF" 或 "S3_MANAGED" */
    val sourceType: String,
    val fileSize: Long = 0L,
    val modifiedAt: Long = 0L,
    /** "LOCAL" 或 "DOWNLOADING" */
    val localState: String = LOCAL_STATE_LOCAL,
    val updatedAt: Long = 0L,
) {
    companion object {
        const val SOURCE_SAF = "SAF"
        const val SOURCE_S3_MANAGED = "S3_MANAGED"
        const val LOCAL_STATE_LOCAL = "LOCAL"
        const val LOCAL_STATE_DOWNLOADING = "DOWNLOADING"
    }
}

/** 来自其他设备的按设备分片播放统计（CRDT 汇总展示，不覆盖本机）。 */
data class RemoteTrackStatRecord(
    val deviceId: String,
    val audioHash: String,
    val title: String,
    val artist: String,
    val playCount: Long,
    val listenedMs: Long,
    val lastPlayedAt: Long,
    val updatedAt: Long,
)

/** 待执行的后台同步任务（如上传音频、删除远端对象）。 */
data class SyncOutboxTask(
    val id: Long = 0L,
    val taskType: String,
    val entityKey: String,
    val payload: String? = null,
    val retryCount: Int = 0,
    val lastError: String? = null,
    val createdAt: Long = 0L,
    val updatedAt: Long = 0L,
) {
    companion object {
        const val TYPE_UPLOAD_AUDIO = "UPLOAD_AUDIO"
        const val TYPE_DELETE_CLOUD_OBJECTS = "DELETE_CLOUD_OBJECTS"
    }
}

/** 用于元数据同步导出的本地歌单行（含墓碑与 audio_hash 列表）。 */
data class LocalPlaylistSyncRow(
    val id: Long,
    val syncUuid: String,
    val name: String,
    val trackHashes: List<String>,
    val updatedAt: Long,
    val deletedAt: Long?,
)

/** 用于元数据同步导出的本地歌词偏移行。 */
data class LocalLyricOffsetSyncRow(
    val trackId: String,
    val audioHash: String,
    val offsetMs: Long,
    val updatedAt: Long,
)

/** 用于元数据同步导出的本地评论行（含墓碑与 parent_uuid）。 */
data class LocalCommentSyncRow(
    val id: Long,
    val syncUuid: String,
    val trackId: String,
    val audioHash: String,
    val parentUuid: String?,
    val text: String,
    val emoji: String?,
    val createdAt: Long,
    val updatedAt: Long,
    val deletedAt: Long?,
)

/** 用于元数据同步导出的本机播放统计行。 */
data class LocalTrackStatSyncRow(
    val trackId: String,
    val audioHash: String,
    val title: String,
    val artist: String,
    val playCount: Long,
    val listenedMs: Long,
    val lastPlayedAt: Long,
    val updatedAt: Long,
)

/** 用于元数据同步导出的本机播放历史行。 */
data class LocalHistorySyncRow(
    val syncUuid: String,
    val audioHash: String,
    val startedAt: Long,
    val listenedMs: Long,
    val deviceId: String,
)
