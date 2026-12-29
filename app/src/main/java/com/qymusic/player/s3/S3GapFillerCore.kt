package com.qymusic.player.s3

import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import java.io.File
import java.io.IOException

class S3HashMismatchException(
    val expectedHash: String,
    val actualHash: String,
) : IOException("音频 SHA-256 校验失败: 期望 $expectedHash，实际 $actualHash")

/** 抽象缓存后端，便于 S3GapFillerCore 同时在 Android SimpleCache 与 JVM 单测中复用。 */
interface GapCacheStorage {
    fun getCachedSpans(cacheKey: String): List<ByteSpan>
    fun writeSpan(cacheKey: String, offset: Long, data: ByteArray, length: Int, totalBytes: Long): Boolean
    fun copyCompleteToPartFileAndHash(cacheKey: String, totalBytes: Long, partFile: File): Pair<Long, String>
    fun removeCache(cacheKey: String)
}

/** 抽象远端 Range 拉取接口。 */
interface S3RangeFetcher {
    suspend fun headLength(objectKey: String): Long
    suspend fun fetchRange(objectKey: String, startByte: Long, endByteInclusive: Long): ByteArray
}

data class GapFillOutcome(
    val targetFile: File,
    val totalBytes: Long,
    val sha256: String,
    val networkBytesFetched: Long,
    val rangeRequestCount: Int,
)

/**
 * 边听边下后台补洞 + 校验 + 原子转正核心算法（纯 JVM，100% 单测覆盖）：
 * 1. 只请求 SimpleCache 中尚未覆盖的字节空洞区间（避免与前台播放重复下载流量）；
 * 2. 写分片遇锁争用时短退避重试，避免与前台 ExoPlayer 抢锁导致卡顿；
 * 3. 全区间连续覆盖后流式拷贝到 `.part` 并校验字节数与全量 SHA-256；
 * 4. 校验失败立即删除 `.part` 并清理坏缓存、拒绝转正；校验通过原子 `renameTo` 正式文件。
 */
class S3GapFillerCore(
    private val storage: GapCacheStorage,
    private val fetcher: S3RangeFetcher,
    private val chunkSizeBytes: Long = S3GapPlanner.DEFAULT_CHUNK_SIZE_BYTES,
    private val lockRetryDelayMs: Long = 80L,
    private val maxLockContentionRetries: Int = 40,
) {
    suspend fun fillAndPromote(
        audioHash: String,
        cacheKey: String,
        objectKey: String,
        knownTotalBytes: Long,
        targetFile: File,
        onProgress: ((downloadedBytes: Long, totalBytes: Long) -> Unit)? = null,
    ): GapFillOutcome {
        currentCoroutineContext().ensureActive()
        val totalBytes = if (knownTotalBytes > 0L) {
            knownTotalBytes
        } else {
            fetcher.headLength(objectKey)
        }
        if (totalBytes <= 0L) {
            throw IOException("无法获取 S3 对象总大小: $objectKey")
        }

        var networkFetched = 0L
        var rangeRequests = 0
        var lockRetries = 0

        while (true) {
            currentCoroutineContext().ensureActive()
            val spans = storage.getCachedSpans(cacheKey)
            val cachedNow = S3GapPlanner.cachedBytesCount(totalBytes, spans)
            onProgress?.invoke(cachedNow, totalBytes)
            if (S3GapPlanner.isComplete(totalBytes, spans)) {
                break
            }

            val gaps = S3GapPlanner.missingGaps(totalBytes, spans)
            val chunks = S3GapPlanner.chunkGaps(gaps, chunkSizeBytes)
            if (chunks.isEmpty()) break

            var madeProgress = false
            for (chunk in chunks) {
                currentCoroutineContext().ensureActive()
                // 每次请求前重读缓存：若前台播放器刚刚已经拉完这一块，直接跳过不产生重复流量！
                val latestGaps = S3GapPlanner.missingGaps(totalBytes, storage.getCachedSpans(cacheKey))
                val stillNeeded = latestGaps.any { gap ->
                    gap.first <= chunk.last && gap.last >= chunk.first
                }
                if (!stillNeeded) continue

                val bytes = fetcher.fetchRange(objectKey, chunk.first, chunk.last)
                val expectedLen = (chunk.last - chunk.first + 1L).toInt()
                if (bytes.size != expectedLen) {
                    throw IOException(
                        "Range GET 返回字节数不匹配: 请求 ${chunk.first}-${chunk.last} ($expectedLen B)，实际 ${bytes.size} B",
                    )
                }
                networkFetched += bytes.size
                rangeRequests++

                val written = storage.writeSpan(cacheKey, chunk.first, bytes, bytes.size, totalBytes)
                if (written) {
                    madeProgress = true
                    lockRetries = 0
                    val updatedCached = S3GapPlanner.cachedBytesCount(
                        totalBytes,
                        storage.getCachedSpans(cacheKey),
                    )
                    onProgress?.invoke(updatedCached, totalBytes)
                } else {
                    lockRetries++
                    if (lockRetries > maxLockContentionRetries) {
                        throw IOException("S3 流式缓存写入持续锁争用，请稍后重试")
                    }
                    delay(lockRetryDelayMs)
                    break // 重新拉取最新空洞列表
                }
            }

            if (!madeProgress) {
                delay(lockRetryDelayMs)
            }
        }

        currentCoroutineContext().ensureActive()
        val partFile = S3StoragePaths.audioPartFile(targetFile)
        val (copiedBytes, actualSha256) = storage.copyCompleteToPartFileAndHash(
            cacheKey = cacheKey,
            totalBytes = totalBytes,
            partFile = partFile,
        )

        if (copiedBytes != totalBytes || !actualSha256.equals(audioHash, ignoreCase = true)) {
            runCatching { partFile.delete() }
            storage.removeCache(cacheKey)
            if (copiedBytes != totalBytes) {
                throw IOException("导出文件字节数不完整: 期望 $totalBytes，实际 $copiedBytes")
            }
            throw S3HashMismatchException(expectedHash = audioHash, actualHash = actualSha256)
        }

        targetFile.parentFile?.mkdirs()
        if (targetFile.exists()) {
            targetFile.delete()
        }
        if (!partFile.renameTo(targetFile)) {
            runCatching { partFile.delete() }
            throw IOException("原子重命名本地音频文件失败: ${targetFile.absolutePath}")
        }

        onProgress?.invoke(totalBytes, totalBytes)
        return GapFillOutcome(
            targetFile = targetFile,
            totalBytes = totalBytes,
            sha256 = actualSha256,
            networkBytesFetched = networkFetched,
            rangeRequestCount = rangeRequests,
        )
    }
}
