package com.qymusic.player.s3

import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import java.io.ByteArrayOutputStream
import java.io.IOException
import java.io.InputStream
import java.net.HttpURLConnection
import java.net.URL
import java.nio.charset.StandardCharsets

data class S3HeadResult(
    val exists: Boolean,
    val contentLength: Long = -1L,
    val etag: String? = null,
    val contentType: String? = null,
)

data class S3GetResult(
    val statusCode: Int,
    val bytes: ByteArray,
    val etag: String?,
    val contentLength: Long,
)

data class S3RangeResult(
    val statusCode: Int,
    val bytesRead: Long,
    val totalLength: Long,
    val etag: String?,
)

data class S3PutResult(
    val statusCode: Int,
    val etag: String?,
    val responseBody: String = "",
) {
    val isSuccess: Boolean get() = statusCode in 200..299
    val isPreconditionFailed: Boolean get() = statusCode == 412
}

data class S3ObjectSummary(
    val key: String,
    val size: Long,
    val etag: String?,
    val lastModified: String?,
)

class S3HttpException(
    val statusCode: Int,
    val errorBody: String,
    message: String = "S3 HTTP $statusCode: ${errorBody.take(300)}",
) : IOException(message)

/**
 * 基于原生 HttpURLConnection 的轻量 S3 REST 客户端（零第三方 SDK）。
 *
 * 支持：
 * - HEAD / GET / GET Range（流式回调，不缓存大文件到内存）
 * - PUT（支持 If-Match / If-None-Match 条件写）
 * - 流式 PUT 与 Multipart Upload（>5MB 自动分片上传，异常/取消自动 Abort）
 * - DELETE / ListObjectsV2（分页）/ testConnection
 */
open class S3Client(
    val config: S3Config,
    private val connectTimeoutMs: Int = DEFAULT_CONNECT_TIMEOUT_MS,
    private val readTimeoutMs: Int = DEFAULT_READ_TIMEOUT_MS,
    private val multipartThresholdBytes: Long = DEFAULT_MULTIPART_THRESHOLD_BYTES,
    private val multipartPartSizeBytes: Int = DEFAULT_MULTIPART_PART_SIZE_BYTES,
) {
    open suspend fun testConnection(): Result<String> = runCatching {
        config.validate()?.let { throw IllegalArgumentException(it) }
        val query = linkedMapOf(
            "list-type" to "2",
            "max-keys" to "1",
        )
        if (config.normalizedPrefix.isNotBlank()) {
            query["prefix"] = "${config.normalizedPrefix}/"
        }
        val signed = AwsSigV4Signer.signRequest(
            config = config,
            method = "GET",
            objectKey = "",
            queryParams = query,
        )
        executeConnection(signed, "GET") { conn ->
            val code = conn.responseCode
            val body = readBodySafely(conn, code)
            if (code !in 200..299) {
                throw S3HttpException(code, body, "连接失败 (HTTP $code): ${extractXmlTag(body, "Message") ?: body.take(180)}")
            }
            "连接成功（Bucket: ${config.normalizedBucket}）"
        }
    }

    open suspend fun headObject(objectKey: String): S3HeadResult {
        currentCoroutineContext().ensureActive()
        val signed = AwsSigV4Signer.signRequest(
            config = config,
            method = "HEAD",
            objectKey = objectKey,
        )
        return executeConnection(signed, "HEAD") { conn ->
            val code = conn.responseCode
            if (code == 404) {
                S3HeadResult(exists = false)
            } else if (code in 200..299) {
                val len = conn.getHeaderField("Content-Length")?.toLongOrNull() ?: -1L
                S3HeadResult(
                    exists = true,
                    contentLength = len,
                    etag = normalizeEtag(conn.getHeaderField("ETag")),
                    contentType = conn.getHeaderField("Content-Type"),
                )
            } else {
                throw S3HttpException(code, readBodySafely(conn, code))
            }
        }
    }

    open suspend fun getObjectBytes(objectKey: String): S3GetResult? {
        currentCoroutineContext().ensureActive()
        val signed = AwsSigV4Signer.signRequest(
            config = config,
            method = "GET",
            objectKey = objectKey,
        )
        return executeConnection(signed, "GET") { conn ->
            val code = conn.responseCode
            if (code == 404) return@executeConnection null
            if (code !in 200..299) {
                throw S3HttpException(code, readBodySafely(conn, code))
            }
            val bytes = conn.inputStream.use { input -> readAllBytesCancellable(input) }
            S3GetResult(
                statusCode = code,
                bytes = bytes,
                etag = normalizeEtag(conn.getHeaderField("ETag")),
                contentLength = conn.getHeaderField("Content-Length")?.toLongOrNull() ?: bytes.size.toLong(),
            )
        }
    }

    /**
     * 流式 Range GET：按 [startByte]..[endByteInclusive] 分块读取，通过 [onChunk] 写出，
     * 绝不把大音频文件缓存到内存。
     */
    open suspend fun getObjectRange(
        objectKey: String,
        startByte: Long,
        endByteInclusive: Long? = null,
        onChunk: suspend (buffer: ByteArray, length: Int) -> Unit,
    ): S3RangeResult {
        currentCoroutineContext().ensureActive()
        val rangeHeader = if (endByteInclusive != null) {
            "bytes=$startByte-$endByteInclusive"
        } else {
            "bytes=$startByte-"
        }
        val signed = AwsSigV4Signer.signRequest(
            config = config,
            method = "GET",
            objectKey = objectKey,
            extraHeaders = mapOf("Range" to rangeHeader),
        )
        return executeConnection(signed, "GET") { conn ->
            val code = conn.responseCode
            if (code !in 200..299) {
                throw S3HttpException(code, readBodySafely(conn, code))
            }
            val totalLength = parseTotalLengthFromHeaders(
                contentRange = conn.getHeaderField("Content-Range"),
                contentLength = conn.getHeaderField("Content-Length"),
            )
            val etag = normalizeEtag(conn.getHeaderField("ETag"))
            var readTotal = 0L
            val buf = ByteArray(STREAM_BUFFER_SIZE)
            conn.inputStream.use { input ->
                while (true) {
                    currentCoroutineContext().ensureActive()
                    val count = input.read(buf)
                    if (count <= 0) break
                    onChunk(buf, count)
                    readTotal += count
                }
            }
            S3RangeResult(
                statusCode = code,
                bytesRead = readTotal,
                totalLength = totalLength,
                etag = etag,
            )
        }
    }

    /**
     * 小对象（JSON/封面/歌词）上传，支持 `If-Match` 与 `If-None-Match` 条件写防覆盖。
     */
    open suspend fun putObjectBytes(
        objectKey: String,
        bytes: ByteArray,
        contentType: String = "application/octet-stream",
        ifMatch: String? = null,
        ifNoneMatch: String? = null,
    ): S3PutResult {
        currentCoroutineContext().ensureActive()
        val extra = linkedMapOf("Content-Type" to contentType)
        if (!ifMatch.isNullOrBlank()) extra["If-Match"] = formatConditionEtag(ifMatch)
        if (!ifNoneMatch.isNullOrBlank()) extra["If-None-Match"] = ifNoneMatch
        val payloadHash = AwsSigV4Signer.sha256Hex(bytes)
        val signed = AwsSigV4Signer.signRequest(
            config = config,
            method = "PUT",
            objectKey = objectKey,
            extraHeaders = extra,
            payloadSha256 = payloadHash,
        )
        return executeConnection(signed, "PUT", contentLength = bytes.size.toLong()) { conn ->
            conn.doOutput = true
            conn.setFixedLengthStreamingMode(bytes.size.toLong())
            conn.outputStream.use { out ->
                out.write(bytes)
                out.flush()
            }
            val code = conn.responseCode
            val body = readBodySafely(conn, code)
            S3PutResult(
                statusCode = code,
                etag = normalizeEtag(conn.getHeaderField("ETag")),
                responseBody = body,
            )
        }
    }

    /**
     * 流式上传大文件（禁止 readBytes）：
     * - `contentLength <= multipartThresholdBytes`（默认 5MB）：单次流式 PUT（UNSIGNED-PAYLOAD）；
     * - `contentLength > multipartThresholdBytes`：标准 S3 Multipart Upload（5–8MB 分片，异常/取消自动 Abort）。
     */
    open suspend fun putObjectStream(
        objectKey: String,
        contentLength: Long,
        contentType: String = "application/octet-stream",
        openStream: () -> InputStream,
        onProgress: ((uploadedBytes: Long, totalBytes: Long) -> Unit)? = null,
    ): S3PutResult {
        currentCoroutineContext().ensureActive()
        if (contentLength <= 0L) {
            return putObjectBytes(objectKey, ByteArray(0), contentType)
        }
        if (contentLength <= multipartThresholdBytes) {
            return putSingleStream(objectKey, contentLength, contentType, openStream, onProgress)
        }
        return putMultipartStream(objectKey, contentLength, contentType, openStream, onProgress)
    }

    private suspend fun putSingleStream(
        objectKey: String,
        contentLength: Long,
        contentType: String,
        openStream: () -> InputStream,
        onProgress: ((Long, Long) -> Unit)?,
    ): S3PutResult {
        val signed = AwsSigV4Signer.signRequest(
            config = config,
            method = "PUT",
            objectKey = objectKey,
            extraHeaders = mapOf("Content-Type" to contentType),
            payloadSha256 = AwsSigV4Signer.UNSIGNED_PAYLOAD,
        )
        return executeConnection(signed, "PUT", contentLength = contentLength) { conn ->
            conn.doOutput = true
            conn.setFixedLengthStreamingMode(contentLength)
            var sent = 0L
            val buf = ByteArray(STREAM_BUFFER_SIZE)
            openStream().use { input ->
                conn.outputStream.use { out ->
                    while (true) {
                        currentCoroutineContext().ensureActive()
                        val read = input.read(buf)
                        if (read <= 0) break
                        out.write(buf, 0, read)
                        sent += read
                        onProgress?.invoke(sent, contentLength)
                    }
                    out.flush()
                }
            }
            val code = conn.responseCode
            val body = readBodySafely(conn, code)
            if (code !in 200..299) {
                throw S3HttpException(code, body)
            }
            S3PutResult(
                statusCode = code,
                etag = normalizeEtag(conn.getHeaderField("ETag")),
                responseBody = body,
            )
        }
    }

    private suspend fun putMultipartStream(
        objectKey: String,
        contentLength: Long,
        contentType: String,
        openStream: () -> InputStream,
        onProgress: ((Long, Long) -> Unit)?,
    ): S3PutResult {
        val uploadId = initiateMultipartUpload(objectKey, contentType)
        val completedParts = mutableListOf<Pair<Int, String>>()
        try {
            var remaining = contentLength
            var uploaded = 0L
            var partNumber = 1
            openStream().use { input ->
                while (remaining > 0L) {
                    currentCoroutineContext().ensureActive()
                    val partSize = minOf(remaining, multipartPartSizeBytes.toLong()).toInt()
                    val partEtag = uploadPart(
                        objectKey = objectKey,
                        uploadId = uploadId,
                        partNumber = partNumber,
                        partLength = partSize.toLong(),
                        input = input,
                        onChunkSent = { delta ->
                            uploaded += delta
                            onProgress?.invoke(uploaded, contentLength)
                        },
                    )
                    completedParts += partNumber to partEtag
                    remaining -= partSize
                    partNumber++
                }
            }
            return completeMultipartUpload(objectKey, uploadId, completedParts)
        } catch (t: Throwable) {
            // 任何失败或取消都必须 Abort，避免桶里残留孤儿分片计费。
            runCatching { abortMultipartUpload(objectKey, uploadId) }
            throw t
        }
    }

    private suspend fun initiateMultipartUpload(objectKey: String, contentType: String): String {
        val signed = AwsSigV4Signer.signRequest(
            config = config,
            method = "POST",
            objectKey = objectKey,
            queryParams = mapOf("uploads" to ""),
            extraHeaders = mapOf("Content-Type" to contentType),
            payloadSha256 = AwsSigV4Signer.EMPTY_PAYLOAD_SHA256,
        )
        return executeConnection(signed, "POST") { conn ->
            conn.doOutput = true
            conn.setFixedLengthStreamingMode(0)
            conn.outputStream.use { }
            val code = conn.responseCode
            val body = readBodySafely(conn, code)
            if (code !in 200..299) {
                throw S3HttpException(code, body)
            }
            extractXmlTag(body, "UploadId")
                ?: throw IOException("InitiateMultipartUpload missing UploadId: ${body.take(200)}")
        }
    }

    private suspend fun uploadPart(
        objectKey: String,
        uploadId: String,
        partNumber: Int,
        partLength: Long,
        input: InputStream,
        onChunkSent: (Int) -> Unit,
    ): String {
        val signed = AwsSigV4Signer.signRequest(
            config = config,
            method = "PUT",
            objectKey = objectKey,
            queryParams = linkedMapOf(
                "partNumber" to partNumber.toString(),
                "uploadId" to uploadId,
            ),
            payloadSha256 = AwsSigV4Signer.UNSIGNED_PAYLOAD,
        )
        return executeConnection(signed, "PUT", contentLength = partLength) { conn ->
            conn.doOutput = true
            conn.setFixedLengthStreamingMode(partLength)
            var left = partLength
            val buf = ByteArray(STREAM_BUFFER_SIZE)
            conn.outputStream.use { out ->
                while (left > 0L) {
                    currentCoroutineContext().ensureActive()
                    val want = minOf(buf.size.toLong(), left).toInt()
                    val read = input.read(buf, 0, want)
                    if (read <= 0) throw IOException("Unexpected EOF while reading multipart part #$partNumber")
                    out.write(buf, 0, read)
                    left -= read
                    onChunkSent(read)
                }
                out.flush()
            }
            val code = conn.responseCode
            val body = readBodySafely(conn, code)
            if (code !in 200..299) {
                throw S3HttpException(code, body)
            }
            normalizeEtag(conn.getHeaderField("ETag"))
                ?: throw IOException("UploadPart #$partNumber missing ETag")
        }
    }

    private suspend fun completeMultipartUpload(
        objectKey: String,
        uploadId: String,
        parts: List<Pair<Int, String>>,
    ): S3PutResult {
        val xml = buildString {
            append("<CompleteMultipartUpload>")
            parts.forEach { (num, etag) ->
                append("<Part><PartNumber>").append(num).append("</PartNumber><ETag>\"")
                    .append(etag.trim('"')).append("\"</ETag></Part>")
            }
            append("</CompleteMultipartUpload>")
        }
        val xmlBytes = xml.toByteArray(StandardCharsets.UTF_8)
        val signed = AwsSigV4Signer.signRequest(
            config = config,
            method = "POST",
            objectKey = objectKey,
            queryParams = mapOf("uploadId" to uploadId),
            extraHeaders = mapOf("Content-Type" to "application/xml"),
            payloadSha256 = AwsSigV4Signer.sha256Hex(xmlBytes),
        )
        return executeConnection(signed, "POST", contentLength = xmlBytes.size.toLong()) { conn ->
            conn.doOutput = true
            conn.setFixedLengthStreamingMode(xmlBytes.size.toLong())
            conn.outputStream.use { it.write(xmlBytes) }
            val code = conn.responseCode
            val body = readBodySafely(conn, code)
            if (code !in 200..299) {
                throw S3HttpException(code, body)
            }
            val etag = normalizeEtag(conn.getHeaderField("ETag"))
                ?: normalizeEtag(extractXmlTag(body, "ETag"))
            S3PutResult(statusCode = code, etag = etag, responseBody = body)
        }
    }

    private fun abortMultipartUpload(objectKey: String, uploadId: String) {
        val signed = AwsSigV4Signer.signRequest(
            config = config,
            method = "DELETE",
            objectKey = objectKey,
            queryParams = mapOf("uploadId" to uploadId),
        )
        val conn = (URL(signed.url).openConnection() as HttpURLConnection).apply {
            connectTimeout = connectTimeoutMs
            readTimeout = readTimeoutMs
            requestMethod = "DELETE"
            signed.headers.forEach { (k, v) -> setRequestProperty(k, v) }
        }
        try {
            conn.responseCode
        } finally {
            runCatching { conn.disconnect() }
        }
    }

    open suspend fun deleteObject(objectKey: String): Boolean {
        currentCoroutineContext().ensureActive()
        val signed = AwsSigV4Signer.signRequest(
            config = config,
            method = "DELETE",
            objectKey = objectKey,
        )
        return executeConnection(signed, "DELETE") { conn ->
            val code = conn.responseCode
            if (code in 200..299 || code == 404) {
                true
            } else {
                throw S3HttpException(code, readBodySafely(conn, code))
            }
        }
    }

    open suspend fun listObjectsV2(prefix: String): List<S3ObjectSummary> {
        val results = mutableListOf<S3ObjectSummary>()
        var continuationToken: String? = null
        while (true) {
            currentCoroutineContext().ensureActive()
            val query = linkedMapOf(
                "list-type" to "2",
                "prefix" to prefix,
            )
            if (!continuationToken.isNullOrBlank()) {
                query["continuation-token"] = continuationToken
            }
            val signed = AwsSigV4Signer.signRequest(
                config = config,
                method = "GET",
                objectKey = "",
                queryParams = query,
            )
            val body = executeConnection(signed, "GET") { conn ->
                val code = conn.responseCode
                val text = readBodySafely(conn, code)
                if (code !in 200..299) {
                    throw S3HttpException(code, text)
                }
                text
            }
            results += parseListObjectsV2Xml(body)
            val truncated = extractXmlTag(body, "IsTruncated").equals("true", ignoreCase = true)
            continuationToken = if (truncated) extractXmlTag(body, "NextContinuationToken") else null
            if (!truncated || continuationToken.isNullOrBlank()) break
        }
        return results
    }

    private suspend inline fun <T> executeConnection(
        signed: SignedS3Request,
        method: String,
        contentLength: Long = -1L,
        block: (HttpURLConnection) -> T,
    ): T {
        val conn = (URL(signed.url).openConnection() as HttpURLConnection).apply {
            connectTimeout = connectTimeoutMs
            readTimeout = readTimeoutMs
            requestMethod = method
            instanceFollowRedirects = false
            useCaches = false
            signed.headers.forEach { (k, v) -> setRequestProperty(k, v) }
            if (contentLength >= 0L) {
                setRequestProperty("Content-Length", contentLength.toString())
            }
        }
        return try {
            block(conn)
        } finally {
            runCatching { conn.disconnect() }
        }
    }

    private suspend fun readAllBytesCancellable(input: InputStream): ByteArray {
        val out = ByteArrayOutputStream()
        val buf = ByteArray(STREAM_BUFFER_SIZE)
        while (true) {
            currentCoroutineContext().ensureActive()
            val read = input.read(buf)
            if (read <= 0) break
            out.write(buf, 0, read)
        }
        return out.toByteArray()
    }

    private fun readBodySafely(conn: HttpURLConnection, statusCode: Int): String = runCatching {
        val stream = if (statusCode in 200..299) conn.inputStream else conn.errorStream
        stream?.use { it.readBytes().toString(StandardCharsets.UTF_8) }.orEmpty()
    }.getOrDefault("")

    companion object {
        const val DEFAULT_CONNECT_TIMEOUT_MS = 10_000
        const val DEFAULT_READ_TIMEOUT_MS = 30_000
        const val DEFAULT_MULTIPART_THRESHOLD_BYTES = 5L * 1024L * 1024L
        const val DEFAULT_MULTIPART_PART_SIZE_BYTES = 5 * 1024 * 1024
        const val STREAM_BUFFER_SIZE = 128 * 1024

        internal fun normalizeEtag(raw: String?): String? =
            raw?.trim()?.removePrefix("W/")?.trim('"')?.takeIf { it.isNotBlank() }

        internal fun formatConditionEtag(etag: String): String {
            val clean = etag.trim()
            return if (clean.startsWith("\"") && clean.endsWith("\"")) clean else "\"$clean\""
        }

        internal fun parseTotalLengthFromHeaders(
            contentRange: String?,
            contentLength: String?,
        ): Long {
            val fromRange = contentRange
                ?.substringAfterLast('/', "")
                ?.trim()
                ?.toLongOrNull()
                ?.takeIf { it > 0L }
            if (fromRange != null) return fromRange
            return contentLength?.trim()?.toLongOrNull()?.takeIf { it > 0L } ?: -1L
        }

        internal fun extractXmlTag(xml: String, tag: String): String? {
            val regex = Regex("<$tag>(.*?)</$tag>", setOf(RegexOption.DOT_MATCHES_ALL))
            return regex.find(xml)?.groupValues?.getOrNull(1)?.let(::unescapeXml)
        }

        internal fun parseListObjectsV2Xml(xml: String): List<S3ObjectSummary> {
            val contentsRegex = Regex("<Contents>(.*?)</Contents>", setOf(RegexOption.DOT_MATCHES_ALL))
            return contentsRegex.findAll(xml).mapNotNull { match ->
                val block = match.groupValues[1]
                val key = extractXmlTag(block, "Key") ?: return@mapNotNull null
                val size = extractXmlTag(block, "Size")?.toLongOrNull() ?: 0L
                val etag = normalizeEtag(extractXmlTag(block, "ETag"))
                val lastMod = extractXmlTag(block, "LastModified")
                S3ObjectSummary(key = key, size = size, etag = etag, lastModified = lastMod)
            }.toList()
        }

        private fun unescapeXml(text: String): String = text
            .replace("&amp;", "&")
            .replace("&lt;", "<")
            .replace("&gt;", ">")
            .replace("&quot;", "\"")
            .replace("&apos;", "'")
    }
}
