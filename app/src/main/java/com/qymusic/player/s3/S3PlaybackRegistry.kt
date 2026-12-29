package com.qymusic.player.s3

import android.content.Context
import com.qymusic.player.data.CloudTrackRecord
import com.qymusic.player.data.QYMusicDatabase
import com.qymusic.player.data.S3_TRACK_ID_PREFIX
import com.qymusic.player.data.extractS3AudioHash
import com.qymusic.player.data.s3TrackId
import java.util.concurrent.ConcurrentHashMap

data class S3PlaybackRecord(
    val cacheKey: String,
    val audioHash: String,
    val objectKey: String,
    val ext: String,
    val contentLengthBytes: Long = -1L,
)

/**
 * S3 流式播放的进程级注册表：
 * 让 `PlaybackService` 与 `OnlineDataSourceFactory` 仅凭 `DataSpec.key = "s3:<audio_hash>"`
 * 就能动态签名每一次 GET / Range 请求，支持任意 Seek 与冷启动恢复，永不过期。
 */
object S3PlaybackRegistry {
    private val records = ConcurrentHashMap<String, S3PlaybackRecord>()

    @Volatile
    private var configProvider: (() -> S3Config)? = null

    fun attachConfigProvider(provider: () -> S3Config) {
        configProvider = provider
    }

    fun isS3CacheKey(cacheKey: String?): Boolean =
        cacheKey != null && cacheKey.startsWith(S3_TRACK_ID_PREFIX)

    fun register(record: S3PlaybackRecord) {
        val prev = records[record.cacheKey]
        val merged = if (prev != null && prev.contentLengthBytes > 0L && record.contentLengthBytes <= 0L) {
            record.copy(contentLengthBytes = prev.contentLengthBytes)
        } else {
            record
        }
        records[record.cacheKey] = merged
    }

    fun registerFromCloudTrack(config: S3Config, track: CloudTrackRecord): S3PlaybackRecord {
        val cacheKey = s3TrackId(track.audioHash)
        val objectKey = track.audioObjectKey.ifBlank {
            config.objectKey(S3StoragePaths.audioObjectRelativeKey(track.audioHash, track.ext))
        }
        val rec = S3PlaybackRecord(
            cacheKey = cacheKey,
            audioHash = track.audioHash,
            objectKey = objectKey,
            ext = track.ext,
            contentLengthBytes = track.fileSize.takeIf { it > 0L } ?: -1L,
        )
        register(rec)
        return rec
    }

    fun findOrLoad(context: Context, cacheKey: String?): S3PlaybackRecord? {
        if (cacheKey.isNullOrBlank()) return null
        records[cacheKey]?.let { return it }
        val hash = extractS3AudioHash(cacheKey) ?: return null
        val cloud = runCatching {
            QYMusicDatabase.getInstance(context).getCloudTrack(hash)
        }.getOrNull() ?: return null
        val cfg = currentConfig(context)
        return registerFromCloudTrack(cfg, cloud)
    }

    fun currentConfig(context: Context): S3Config =
        configProvider?.invoke() ?: S3ConfigStore(context).load()

    fun recordContentLength(cacheKey: String?, totalBytes: Long) {
        if (cacheKey.isNullOrBlank() || totalBytes <= 0L) return
        records.computeIfPresent(cacheKey) { _, old ->
            old.copy(contentLengthBytes = totalBytes)
        }
    }
}
