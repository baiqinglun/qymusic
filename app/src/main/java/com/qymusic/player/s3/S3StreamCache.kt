package com.qymusic.player.s3

import android.content.Context
import android.net.Uri
import androidx.media3.common.util.UnstableApi
import androidx.media3.database.StandaloneDatabaseProvider
import androidx.media3.datasource.DataSpec
import androidx.media3.datasource.cache.CacheDataSink
import androidx.media3.datasource.cache.CacheDataSource
import androidx.media3.datasource.cache.ContentMetadata
import androidx.media3.datasource.cache.ContentMetadataMutations
import androidx.media3.datasource.cache.NoOpCacheEvictor
import androidx.media3.datasource.cache.SimpleCache
import java.io.File
import java.io.FileOutputStream
import java.io.IOException
import java.security.MessageDigest
import java.util.concurrent.ConcurrentHashMap

/**
 * S3 边听边下专用 SimpleCache 单例（与 256MB `preview_audio_cache` 彻底物理隔离）：
 * - 目录位于 `noBackupFilesDir/s3_stream_cache`（不会被系统缓存清理策略误清，也已排除云备份）；
 * - 使用 `NoOpCacheEvictor`，防止大体积无损 FLAC 边听边下中途被 LRU 淘汰；
 * - 已原子转正的条目会在播放器不再持有该 `cacheKey` 后自动清理，释放临时空间。
 */
@androidx.annotation.OptIn(UnstableApi::class)
object S3StreamCache {
    private const val CACHE_FRAGMENT_SIZE_BYTES = 512L * 1024L
    private const val COPY_BUFFER_SIZE = 128 * 1024

    @Volatile
    private var cache: SimpleCache? = null

    @Volatile
    private var activePlaybackKey: String? = null

    private val pendingCleanupKeys = ConcurrentHashMap.newKeySet<String>()

    fun get(context: Context): SimpleCache = cache ?: synchronized(this) {
        cache ?: SimpleCache(
            S3StoragePaths.streamCacheDir(context),
            NoOpCacheEvictor(),
            StandaloneDatabaseProvider(context.applicationContext),
        ).also { cache = it }
    }

    /** 记录当前播放器正在持有的 S3 cacheKey；切歌后清理之前等待释放的已完成临时分片。 */
    fun setActivePlaybackKey(context: Context, cacheKey: String?) {
        val previous = activePlaybackKey
        activePlaybackKey = cacheKey
        if (previous != null && previous != cacheKey && pendingCleanupKeys.remove(previous)) {
            remove(context, previous)
        }
    }

    /** 音频原子转正后调用：若当前没在播放这首歌立刻删分片，正在播则等切歌后再删。 */
    fun scheduleCleanupAfterPromotion(context: Context, cacheKey: String) {
        if (activePlaybackKey == cacheKey) {
            pendingCleanupKeys.add(cacheKey)
        } else {
            pendingCleanupKeys.remove(cacheKey)
            remove(context, cacheKey)
        }
    }

    fun getCachedSpans(context: Context, cacheKey: String): List<ByteSpan> = runCatching {
        get(context).getCachedSpans(cacheKey).map { span ->
            ByteSpan(start = span.position, length = span.length)
        }
    }.getOrDefault(emptyList())

    fun getContentLength(context: Context, cacheKey: String): Long = runCatching {
        ContentMetadata.getContentLength(get(context).getContentMetadata(cacheKey))
    }.getOrDefault(-1L)

    fun recordContentLength(context: Context, cacheKey: String, totalBytes: Long) {
        if (totalBytes <= 0L) return
        runCatching {
            val mutations = ContentMetadataMutations()
            ContentMetadataMutations.setContentLength(mutations, totalBytes)
            get(context).applyContentMetadataMutations(cacheKey, mutations)
        }
    }

    /**
     * 将 GapFiller 拉取的空洞数据块写入独立 S3 SimpleCache。
     * 若目标区间正被前台 ExoPlayer 锁定产生争用，返回 false 由上层短退避重试，避免阻塞播放。
     */
    fun writeChunk(
        context: Context,
        cacheKey: String,
        offset: Long,
        data: ByteArray,
        length: Int,
        totalBytes: Long,
    ): Boolean {
        val simpleCache = get(context)
        if (totalBytes > 0L) {
            recordContentLength(context, cacheKey, totalBytes)
        }
        val sink = CacheDataSink(simpleCache, CACHE_FRAGMENT_SIZE_BYTES)
        val spec = DataSpec.Builder()
            .setUri(Uri.parse("s3://cache/$cacheKey"))
            .setKey(cacheKey)
            .setPosition(offset)
            .setLength(length.toLong())
            .setFlags(DataSpec.FLAG_ALLOW_CACHE_FRAGMENTATION)
            .build()
        return try {
            sink.open(spec)
            sink.write(data, 0, length)
            sink.close()
            true
        } catch (_: Exception) {
            runCatching { sink.close() }
            false
        }
    }

    /**
     * 从独立 S3 SimpleCache（upstream = null，纯本地零网络）以 128 KB 流式拷贝至 `.part` 文件，
     * 同时边拷贝边计算全量 SHA-256。
     */
    fun copyCompleteToPartFileAndHash(
        context: Context,
        cacheKey: String,
        totalBytes: Long,
        partFile: File,
    ): Pair<Long, String> {
        val simpleCache = get(context)
        val cacheDataSource = CacheDataSource.Factory()
            .setCache(simpleCache)
            .setUpstreamDataSourceFactory(null)
            .createDataSource()
        val spec = DataSpec.Builder()
            .setUri(Uri.parse("s3://cache/$cacheKey"))
            .setKey(cacheKey)
            .setPosition(0L)
            .setLength(totalBytes)
            .build()

        partFile.parentFile?.mkdirs()
        val digest = MessageDigest.getInstance("SHA-256")
        val buffer = ByteArray(COPY_BUFFER_SIZE)
        var written = 0L
        try {
            cacheDataSource.open(spec)
            FileOutputStream(partFile).use { output ->
                while (written < totalBytes) {
                    val toRead = minOf(buffer.size.toLong(), totalBytes - written).toInt()
                    val count = cacheDataSource.read(buffer, 0, toRead)
                    if (count <= 0) break
                    output.write(buffer, 0, count)
                    digest.update(buffer, 0, count)
                    written += count
                }
                output.fd.sync()
            }
        } catch (e: Exception) {
            runCatching { partFile.delete() }
            throw IOException("从 S3 缓存导出本地文件失败: ${e.message}", e)
        } finally {
            runCatching { cacheDataSource.close() }
        }
        return written to AwsSigV4Signer.toHexLower(digest.digest())
    }

    fun remove(context: Context, cacheKey: String) {
        runCatching { get(context).removeResource(cacheKey) }
    }

    fun cacheSpace(context: Context): Long = runCatching {
        get(context).getCacheSpace()
    }.getOrDefault(0L)
}
