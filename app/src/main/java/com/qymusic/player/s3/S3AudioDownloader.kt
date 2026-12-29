package com.qymusic.player.s3

import android.content.Context
import android.net.ConnectivityManager
import android.net.NetworkCapabilities
import android.net.Uri
import android.util.Log
import com.qymusic.player.data.LocalAudioLink
import com.qymusic.player.data.QYMusicDatabase
import com.qymusic.player.data.S3DownloadProgress
import com.qymusic.player.data.S3DownloadState
import com.qymusic.player.data.s3TrackId
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.IOException
import java.util.concurrent.ConcurrentHashMap

/**
 * 进程级单飞 S3 音频下载器（边听边下后台补洞 + 原子转正）：
 * - 运行在独立 `applicationScope` 上，**不绑定播放器生命周期与当前曲目**；
 * - 用户中途切歌或暂停后，后台仍继续补完剩余空洞并原子落盘到 `QYMusicS3/<hh>/<audio_hash>.<ext>`；
 * - 遵守用户的「仅 Wi-Fi」设置与主动取消入口。
 */
class S3AudioDownloader(
    context: Context,
    private val configStore: S3ConfigStore,
    private val database: QYMusicDatabase,
    private val onTrackPromoted: ((audioHash: String, file: File) -> Unit)? = null,
) {
    private val appContext = context.applicationContext
    private val applicationScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val activeJobs = ConcurrentHashMap<String, Job>()

    private val _downloads = MutableStateFlow<Map<String, S3DownloadProgress>>(emptyMap())
    val downloads: StateFlow<Map<String, S3DownloadProgress>> = _downloads.asStateFlow()

    /**
     * 触发单飞后台补洞与完整落盘。
     * @param bypassWifiCheck 仅在用户明确点击播放或手动单曲下载且确认允许时使用；默认严格遵守 `wifiOnlyAudioSync`。
     */
    fun ensureFullDownload(
        audioHash: String,
        bypassWifiCheck: Boolean = false,
    ): Boolean {
        val cleanHash = audioHash.trim().lowercase()
        if (cleanHash.isBlank()) return false

        val existing = activeJobs[cleanHash]
        if (existing != null && existing.isActive) return true

        val config = configStore.config.value
        if (!config.isConfigured) {
            updateProgress(
                S3DownloadProgress(
                    audioHash = cleanHash,
                    state = S3DownloadState.FAILED,
                    errorMessage = "尚未配置 S3 连接",
                ),
            )
            return false
        }

        if (!bypassWifiCheck && config.wifiOnlyAudioSync && !isWifiConnected()) {
            updateProgress(
                S3DownloadProgress(
                    audioHash = cleanHash,
                    state = S3DownloadState.FAILED,
                    errorMessage = "当前非 Wi-Fi 网络，已按「仅 Wi-Fi 同步音频」暂停后台下载",
                ),
            )
            return false
        }

        val cloudTrack = database.getCloudTrack(cleanHash)
        if (cloudTrack == null || cloudTrack.deletedAt != null || !cloudTrack.audioUploaded) {
            return false
        }

        val targetFile = S3StoragePaths.audioTargetFile(appContext, cleanHash, cloudTrack.ext)
        if (targetFile.exists() && targetFile.length() > 0L &&
            (cloudTrack.fileSize <= 0L || targetFile.length() == cloudTrack.fileSize)
        ) {
            recordLocalLink(cleanHash, targetFile)
            return true
        }

        val objectKey = cloudTrack.audioObjectKey.ifBlank {
            config.objectKey(S3StoragePaths.audioObjectRelativeKey(cleanHash, cloudTrack.ext))
        }
        val cacheKey = s3TrackId(cleanHash)
        S3PlaybackRegistry.registerFromCloudTrack(config, cloudTrack)

        val job = applicationScope.launch {
            updateProgress(
                S3DownloadProgress(
                    audioHash = cleanHash,
                    downloadedBytes = 0L,
                    totalBytes = cloudTrack.fileSize.takeIf { it > 0L } ?: -1L,
                    state = S3DownloadState.DOWNLOADING,
                ),
            )
            try {
                val client = S3Client(config)
                val core = S3GapFillerCore(
                    storage = androidGapStorage(),
                    fetcher = s3RangeFetcher(client),
                )
                val outcome = core.fillAndPromote(
                    audioHash = cleanHash,
                    cacheKey = cacheKey,
                    objectKey = objectKey,
                    knownTotalBytes = cloudTrack.fileSize,
                    targetFile = targetFile,
                    onProgress = { downloaded, total ->
                        // 后台补洞期间持续检查仅 Wi-Fi 策略
                        val liveConfig = configStore.config.value
                        if (!bypassWifiCheck && liveConfig.wifiOnlyAudioSync && !isWifiConnected()) {
                            throw WifiRequiredException()
                        }
                        updateProgress(
                            S3DownloadProgress(
                                audioHash = cleanHash,
                                downloadedBytes = downloaded,
                                totalBytes = total,
                                state = if (downloaded >= total && total > 0L) {
                                    S3DownloadState.FINALIZING
                                } else {
                                    S3DownloadState.DOWNLOADING
                                },
                            ),
                        )
                    },
                )
                recordLocalLink(cleanHash, outcome.targetFile)
                S3StreamCache.scheduleCleanupAfterPromotion(appContext, cacheKey)
                updateProgress(
                    S3DownloadProgress(
                        audioHash = cleanHash,
                        downloadedBytes = outcome.totalBytes,
                        totalBytes = outcome.totalBytes,
                        state = S3DownloadState.COMPLETED,
                    ),
                )
                onTrackPromoted?.invoke(cleanHash, outcome.targetFile)
                Log.i(TAG, "S3 音频原子落盘完成: hash=$cleanHash size=${outcome.totalBytes}B net=${outcome.networkBytesFetched}B")
            } catch (_: CancellationException) {
                updateProgress(
                    S3DownloadProgress(
                        audioHash = cleanHash,
                        state = S3DownloadState.CANCELLED,
                    ),
                )
            } catch (wifiErr: WifiRequiredException) {
                updateProgress(
                    S3DownloadProgress(
                        audioHash = cleanHash,
                        state = S3DownloadState.FAILED,
                        errorMessage = wifiErr.message,
                    ),
                )
            } catch (e: Exception) {
                Log.w(TAG, "S3 音频后台补洞失败 hash=$cleanHash: ${e.message}", e)
                updateProgress(
                    S3DownloadProgress(
                        audioHash = cleanHash,
                        state = S3DownloadState.FAILED,
                        errorMessage = e.message ?: e.javaClass.simpleName,
                    ),
                )
            } finally {
                activeJobs.remove(cleanHash)
            }
        }
        activeJobs[cleanHash] = job
        return true
    }

    fun cancelDownload(audioHash: String) {
        val cleanHash = audioHash.trim().lowercase()
        activeJobs.remove(cleanHash)?.cancel()
        _downloads.update { it - cleanHash }
    }

    fun cancelAllDownloads() {
        val snapshot = activeJobs.values.toList()
        activeJobs.clear()
        snapshot.forEach { it.cancel() }
        _downloads.value = emptyMap()
    }

    fun activeDownloadCount(): Int = activeJobs.size

    fun isWifiConnected(): Boolean {
        val cm = appContext.getSystemService(Context.CONNECTIVITY_SERVICE) as? ConnectivityManager
            ?: return true
        val net = cm.activeNetwork ?: return false
        val caps = cm.getNetworkCapabilities(net) ?: return false
        return caps.hasTransport(NetworkCapabilities.TRANSPORT_WIFI) ||
            caps.hasTransport(NetworkCapabilities.TRANSPORT_ETHERNET)
    }

    private fun recordLocalLink(audioHash: String, file: File) {
        database.upsertLocalAudioLink(
            LocalAudioLink(
                localUri = Uri.fromFile(file).toString(),
                audioHash = audioHash,
                sourceType = LocalAudioLink.SOURCE_S3_MANAGED,
                fileSize = file.length(),
                modifiedAt = file.lastModified(),
                localState = LocalAudioLink.LOCAL_STATE_LOCAL,
                updatedAt = System.currentTimeMillis(),
            ),
        )
    }

    private fun updateProgress(progress: S3DownloadProgress) {
        _downloads.update { map ->
            if (progress.state == S3DownloadState.COMPLETED || progress.state == S3DownloadState.CANCELLED) {
                map - progress.audioHash
            } else {
                map + (progress.audioHash to progress)
            }
        }
    }

    private fun androidGapStorage(): GapCacheStorage = object : GapCacheStorage {
        override fun getCachedSpans(cacheKey: String): List<ByteSpan> =
            S3StreamCache.getCachedSpans(appContext, cacheKey)

        override fun writeSpan(
            cacheKey: String,
            offset: Long,
            data: ByteArray,
            length: Int,
            totalBytes: Long,
        ): Boolean = S3StreamCache.writeChunk(appContext, cacheKey, offset, data, length, totalBytes)

        override fun copyCompleteToPartFileAndHash(
            cacheKey: String,
            totalBytes: Long,
            partFile: File,
        ): Pair<Long, String> =
            S3StreamCache.copyCompleteToPartFileAndHash(appContext, cacheKey, totalBytes, partFile)

        override fun removeCache(cacheKey: String) {
            S3StreamCache.remove(appContext, cacheKey)
        }
    }

    private fun s3RangeFetcher(client: S3Client): S3RangeFetcher = object : S3RangeFetcher {
        override suspend fun headLength(objectKey: String): Long =
            client.headObject(objectKey).contentLength

        override suspend fun fetchRange(
            objectKey: String,
            startByte: Long,
            endByteInclusive: Long,
        ): ByteArray {
            val out = ByteArrayOutputStream((endByteInclusive - startByte + 1L).toInt().coerceAtLeast(1024))
            client.getObjectRange(objectKey, startByte, endByteInclusive) { buf, len ->
                out.write(buf, 0, len)
            }
            return out.toByteArray()
        }
    }

    private class WifiRequiredException : IOException("当前非 Wi-Fi 网络，已暂停后台音频下载")

    private companion object {
        const val TAG = "QYS3Download"
    }
}
