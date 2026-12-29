package com.qymusic.player.playback

import android.content.Context
import android.net.Uri
import android.util.Log
import androidx.media3.common.util.UnstableApi
import androidx.media3.datasource.DataSource
import androidx.media3.datasource.DataSpec
import androidx.media3.datasource.DefaultDataSource
import androidx.media3.datasource.DefaultHttpDataSource
import androidx.media3.datasource.ResolvingDataSource
import androidx.media3.datasource.TransferListener
import androidx.media3.datasource.cache.CacheDataSink
import androidx.media3.datasource.cache.CacheDataSource
import androidx.media3.datasource.cache.CacheKeyFactory
import androidx.media3.datasource.cache.SimpleCache
import com.qymusic.player.data.OnlineRequestHeaders
import com.qymusic.player.s3.AwsSigV4Signer
import com.qymusic.player.s3.S3PlaybackRegistry
import com.qymusic.player.s3.S3StreamCache
import java.io.IOException
import java.util.concurrent.CopyOnWriteArraySet

/**
 * 音频统一数据源分流工厂：
 * 1. S3 云端曲目（`s3://` 或 `DataSpec.key` 以 `s3:` 开头）：
 *    走独立 `S3StreamCache`（`noBackupFilesDir/s3_stream_cache`，与 256MB `preview_audio_cache` 彻底物理隔离）
 *    + `ResolvingDataSource` 实时注入 AWS SigV4 签名头与目标 URL，支持 250ms 快起播与任意 Seek Range。
 * 2. 在线试听曲目（`http` / `https`）：
 *    保持现有 256MB `preview_audio_cache` 链路不变。
 * 3. 本地文件（`content://` / `file://`）：
 *    走 `DefaultDataSource` 零网络直读。
 */
@androidx.annotation.OptIn(UnstableApi::class)
class OnlineDataSourceFactory(
    private val context: Context,
    private val cache: SimpleCache,
) : DataSource.Factory {

    override fun createDataSource(): DataSource = SplitDataSource(context, cache)

    private class SplitDataSource(
        private val context: Context,
        private val previewCache: SimpleCache,
    ) : DataSource {
        private val listeners = CopyOnWriteArraySet<TransferListener>()
        private var active: DataSource? = null
        private var s3Source: DataSource? = null
        private var httpSource: DataSource? = null
        private var otherSource: DataSource? = null

        override fun addTransferListener(transferListener: TransferListener) {
            listeners.add(transferListener)
        }

        override fun open(dataSpec: DataSpec): Long {
            val isS3 = isS3DataSpec(dataSpec)
            val source = sourceFor(dataSpec, isS3)
            listeners.forEach(source::addTransferListener)
            active = source
            return try {
                // CacheDataSink 只有收到此标记才会按 512KB 提交分片，否则整首读完前大小始终为 0。
                val cacheSpec = dataSpec.buildUpon()
                    .setFlags(dataSpec.flags or DataSpec.FLAG_ALLOW_CACHE_FRAGMENTATION)
                    .build()
                val length = source.open(cacheSpec)
                recordContentLength(dataSpec, source, isS3)
                length
            } catch (error: IOException) {
                active = null
                runCatching { source.close() }
                throw error
            }
        }

        private fun isS3DataSpec(dataSpec: DataSpec): Boolean {
            val scheme = dataSpec.uri.scheme.orEmpty().lowercase()
            return scheme == "s3" || S3PlaybackRegistry.isS3CacheKey(dataSpec.key)
        }

        private fun sourceFor(dataSpec: DataSpec, isS3: Boolean): DataSource {
            if (isS3) {
                s3Source?.let { return it }
                return createS3Source().also { s3Source = it }
            }
            val scheme = dataSpec.uri.scheme.orEmpty().lowercase()
            if (scheme == "http" || scheme == "https") {
                httpSource?.let { return it }
                return createHttpSource().also { httpSource = it }
            }
            otherSource?.let { return it }
            return DefaultDataSource.Factory(context).createDataSource().also {
                otherSource = it
            }
        }

        /**
         * S3 边听边下流式数据源：
         * - 使用独立 `S3StreamCache`（NoOpCacheEvictor），绝不挤占或被 256MB `preview_audio_cache` 淘汰；
         * - 每次上游打开（包括 Seek 触发的新 Range 请求）都实时按当前 S3Config 计算 AWS SigV4 签名头；
         * - 不将 `Range` 编入 SignedHeaders，允许 `DefaultHttpDataSource` 自由附加字节区间。
         */
        private fun createS3Source(): DataSource {
            val s3Cache = S3StreamCache.get(context)
            val httpFactory = DefaultHttpDataSource.Factory()
                .setUserAgent(OnlineRequestHeaders.USER_AGENT)
                .setConnectTimeoutMs(CONNECT_TIMEOUT_MS)
                .setReadTimeoutMs(READ_TIMEOUT_MS)
                .setAllowCrossProtocolRedirects(true)

            val resolver = ResolvingDataSource.Resolver { dataSpec ->
                val cacheKey = dataSpec.key
                    ?: dataSpec.uri.lastPathSegment?.substringBeforeLast('.')?.let { "s3:$it" }
                val record = S3PlaybackRegistry.findOrLoad(context, cacheKey)
                    ?: throw IOException("未找到 S3 曲目映射: $cacheKey")
                val cfg = S3PlaybackRegistry.currentConfig(context)
                cfg.validate()?.let { throw IOException("S3 配置无效: $it") }

                val signed = AwsSigV4Signer.signRequest(
                    config = cfg,
                    method = "GET",
                    objectKey = record.objectKey,
                    payloadSha256 = AwsSigV4Signer.EMPTY_PAYLOAD_SHA256,
                )
                // DefaultHttpDataSource 会根据 URL 自动设置 Host，只注入 SigV4 必需头避免重复 Host
                val authHeaders = linkedMapOf(
                    "Authorization" to signed.headers.getValue("Authorization"),
                    "x-amz-date" to signed.headers.getValue("x-amz-date"),
                    "x-amz-content-sha256" to signed.headers.getValue("x-amz-content-sha256"),
                )
                dataSpec.buildUpon()
                    .setUri(Uri.parse(signed.url))
                    .setKey(record.cacheKey)
                    .setHttpRequestHeaders(authHeaders)
                    .build()
            }

            val resolvingFactory = ResolvingDataSource.Factory(httpFactory, resolver)
            return CacheDataSource.Factory()
                .setCache(s3Cache)
                .setCacheWriteDataSinkFactory(
                    CacheDataSink.Factory()
                        .setCache(s3Cache)
                        .setFragmentSize(CACHE_FRAGMENT_SIZE_BYTES),
                )
                .setCacheKeyFactory(
                    CacheKeyFactory { dataSpec ->
                        dataSpec.key?.takeIf(String::isNotBlank)
                            ?: dataSpec.uri.toString()
                    },
                )
                .setUpstreamDataSourceFactory(resolvingFactory)
                .setFlags(CacheDataSource.FLAG_IGNORE_CACHE_ON_ERROR)
                .createDataSource()
        }

        private fun createHttpSource(): DataSource {
            val httpFactory = DefaultHttpDataSource.Factory()
                .setUserAgent(OnlineRequestHeaders.USER_AGENT)
                .setConnectTimeoutMs(CONNECT_TIMEOUT_MS)
                .setReadTimeoutMs(READ_TIMEOUT_MS)
                .setAllowCrossProtocolRedirects(true)
                .setDefaultRequestProperties(OnlineRequestHeaders.defaultHeaders())

            val resolver = ResolvingDataSource.Resolver { dataSpec ->
                val headers = OnlinePlaybackRegistry.headersFor(dataSpec.key)
                if (headers.isEmpty()) {
                    dataSpec
                } else {
                    dataSpec.buildUpon().setHttpRequestHeaders(headers).build()
                }
            }
            val resolvingFactory = ResolvingDataSource.Factory(httpFactory, resolver)

            return CacheDataSource.Factory()
                .setCache(previewCache)
                .setCacheWriteDataSinkFactory(
                    CacheDataSink.Factory()
                        .setCache(previewCache)
                        .setFragmentSize(CACHE_FRAGMENT_SIZE_BYTES),
                )
                .setCacheKeyFactory(
                    CacheKeyFactory { dataSpec ->
                        dataSpec.key?.takeIf(String::isNotBlank)
                            ?: dataSpec.uri.toString()
                    },
                )
                .setUpstreamDataSourceFactory(resolvingFactory)
                .setFlags(CacheDataSource.FLAG_IGNORE_CACHE_ON_ERROR)
                .createDataSource()
        }

        private fun recordContentLength(dataSpec: DataSpec, source: DataSource, isS3: Boolean) {
            val key = dataSpec.key ?: return
            val total = totalBytesOf(source.responseHeaders) ?: return
            if (isS3) {
                S3PlaybackRegistry.recordContentLength(key, total)
                S3StreamCache.recordContentLength(context, key, total)
            } else {
                OnlinePlaybackRegistry.recordContentLength(key, total, source.uri?.toString())
            }
            Log.i(CACHE_LOG_TAG, "contentLength key=$key total=${total}B s3=$isS3")
        }

        override fun read(buffer: ByteArray, offset: Int, length: Int): Int {
            val source = active ?: throw IOException("数据源未打开")
            return source.read(buffer, offset, length)
        }

        override fun getUri(): Uri? = active?.uri

        override fun getResponseHeaders(): Map<String, List<String>> =
            active?.responseHeaders.orEmpty()

        override fun close() {
            active?.close()
            active = null
        }
    }
}

private const val CONNECT_TIMEOUT_MS = 8_000
private const val READ_TIMEOUT_MS = 15_000
private const val CACHE_FRAGMENT_SIZE_BYTES = 512L * 1024L
private const val CACHE_LOG_TAG = "QYCache"

/**
 * 总长度优先取 Content-Range 的 total：拖动进度时会发 Range 请求，
 * 这时 Content-Length 只是本次区间长度，拿它当总长度会把缓存判成“快满了”。
 */
private fun totalBytesOf(headers: Map<String, List<String>>): Long? {
    val contentRange = headerValue(headers, "Content-Range")
    val totalFromRange = contentRange
        ?.substringAfterLast('/', "")
        ?.trim()
        ?.toLongOrNull()
        ?.takeIf { it > 0L }
    if (totalFromRange != null) return totalFromRange
    return headerValue(headers, "Content-Length")
        ?.trim()
        ?.toLongOrNull()
        ?.takeIf { it > 0L }
}

private fun headerValue(headers: Map<String, List<String>>, name: String): String? =
    headers.entries
        .firstOrNull { it.key.equals(name, ignoreCase = true) }
        ?.value
        ?.firstOrNull()
