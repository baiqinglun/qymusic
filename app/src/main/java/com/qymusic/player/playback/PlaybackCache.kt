package com.qymusic.player.playback

import android.content.Context
import androidx.media3.common.util.UnstableApi
import androidx.media3.database.StandaloneDatabaseProvider
import androidx.media3.datasource.DataSource
import androidx.media3.datasource.cache.LeastRecentlyUsedCacheEvictor
import androidx.media3.datasource.cache.SimpleCache
import androidx.media3.datasource.cache.ContentMetadata
import java.io.File

/** 在线音频缓存的进程级单例与操作入口：同一目录全应用只允许一个 SimpleCache 实例。 */
@androidx.annotation.OptIn(UnstableApi::class)
object PlaybackCache {
    private const val DIR = "preview_audio_cache"
    private const val MAX_BYTES = 256L * 1024 * 1024

    @Volatile
    private var cache: SimpleCache? = null

    fun get(context: Context): SimpleCache = cache ?: synchronized(this) {
        cache ?: SimpleCache(
            File(context.cacheDir, DIR),
            LeastRecentlyUsedCacheEvictor(MAX_BYTES),
            StandaloneDatabaseProvider(context),
        ).also { cache = it }
    }

    /**
     * 播放器的数据源工厂。缓存 key 来自 MediaItem.customCacheKey（songId|音质），
     * 不是完整 URL；这样平台重新签名、换直链后仍能命中同一份缓存。
     */
    fun dataSourceFactory(context: Context): DataSource.Factory =
        OnlineDataSourceFactory(context.applicationContext, get(context))

    /**
     * 某个缓存 key 已写入的字节数。
     * 总长度未知时直接累加已提交分片，包含拖动播放后不连续的缓存。
     */
    fun cachedBytes(
        context: Context,
        key: String,
        contentLength: Long = -1L,
    ): Long = runCatching {
        val simpleCache = get(context)
        if (contentLength > 0L) {
            simpleCache.getCachedBytes(key, 0, contentLength)
        } else {
            simpleCache.getCachedSpans(key).sumOf { it.length }
        }
    }.getOrDefault(0L)

    /** 总长度必须已知且覆盖整个文件，才能直接保存到本地。 */
    fun completeLength(context: Context, key: String): Long? = runCatching {
        val simpleCache = get(context)
        val total = ContentMetadata.getContentLength(simpleCache.getContentMetadata(key))
            .takeIf { it > 0L }
            ?: OnlinePlaybackRegistry.find(key)?.contentLengthBytes
            ?: return@runCatching null
        total.takeIf {
            isCacheComplete(total, simpleCache.getCachedSpans(key).map { it.position to it.length })
        }
    }.getOrNull()

    /** 缓存目录当前总占用，用于缓存页汇总；比把各条 DB 记录相加更准。 */
    fun cacheSpace(context: Context): Long = runCatching {
        get(context).getCacheSpace()
    }.getOrDefault(0L)

    fun keys(context: Context): Set<String> = runCatching {
        get(context).keys
    }.getOrDefault(emptySet())

    fun remove(context: Context, key: String) {
        runCatching { get(context).removeResource(key) }
    }

    fun clear(context: Context) {
        runCatching {
            val simpleCache = get(context)
            simpleCache.keys.forEach { key -> simpleCache.removeResource(key) }
        }
    }
}

/** 只按字节数相加无法识别中间的空洞，必须核对从文件开头到结尾的连续覆盖。 */
internal fun isCacheComplete(totalBytes: Long, ranges: List<Pair<Long, Long>>): Boolean {
    if (totalBytes <= 0L) return false
    var covered = 0L
    for ((position, length) in ranges.sortedBy { it.first }) {
        if (position < 0L || length <= 0L || position > covered) return false
        val end = if (length > Long.MAX_VALUE - position) Long.MAX_VALUE else position + length
        covered = maxOf(covered, end)
        if (covered >= totalBytes) return true
    }
    return false
}
