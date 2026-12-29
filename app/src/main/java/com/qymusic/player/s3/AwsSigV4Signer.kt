package com.qymusic.player.s3

import java.net.URI
import java.nio.charset.StandardCharsets
import java.security.MessageDigest
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.TimeZone
import javax.crypto.Mac
import javax.crypto.spec.SecretKeySpec

data class SignedS3Request(
    val url: String,
    val headers: Map<String, String>,
    val canonicalRequest: String,
    val stringToSign: String,
    val signature: String,
)

/**
 * 纯 JVM 轻量 AWS Signature Version 4（AWS4-HMAC-SHA256）签名器。
 *
 * 兼容 AWS S3 / MinIO / Cloudflare R2 / 阿里云 OSS S3 兼容接口，
 * 支持 Path-Style 与 Virtual-Hosted-Style、UTF-8 中文路径、Query 编码与 Range 头签名。
 */
object AwsSigV4Signer {
    const val SERVICE = "s3"
    const val ALGORITHM = "AWS4-HMAC-SHA256"
    const val UNSIGNED_PAYLOAD = "UNSIGNED-PAYLOAD"
    const val EMPTY_PAYLOAD_SHA256 =
        "e3b0c44298fc1c149afbf4c8996fb92427ae41e4649b934ca495991b7852b855"

    private val HEX_UPPER = "0123456789ABCDEF".toCharArray()
    private val HEX_LOWER = "0123456789abcdef".toCharArray()

    /**
     * 计算目标对象的完整请求 URL、Host 头与规范化路径（已按 RFC 3986 编码）。
     */
    fun buildEndpointTarget(
        config: S3Config,
        objectKey: String = "",
        queryParams: Map<String, String> = emptyMap(),
    ): S3TargetUrl {
        val baseUri = URI(config.normalizedEndpoint)
        val scheme = baseUri.scheme?.lowercase(Locale.ROOT) ?: "https"
        val rawHost = baseUri.host ?: throw IllegalArgumentException("Invalid S3 endpoint host: ${config.endpoint}")
        val port = baseUri.port
        val basePath = baseUri.rawPath.orEmpty().trimEnd('/')
        val bucket = config.normalizedBucket
        val cleanKey = objectKey.trimStart('/')

        val effectiveHost: String
        val rawPathSegments = mutableListOf<String>()
        if (basePath.isNotBlank()) {
            basePath.trimStart('/').split('/').filter { it.isNotEmpty() }.forEach { rawPathSegments += it }
        }
        if (config.pathStyle) {
            effectiveHost = rawHost
            rawPathSegments += bucket
        } else {
            effectiveHost = "$bucket.$rawHost"
        }
        if (cleanKey.isNotEmpty()) {
            cleanKey.split('/').forEach { segment -> rawPathSegments += segment }
        }

        val canonicalUri = if (rawPathSegments.isEmpty()) {
            "/"
        } else {
            "/" + rawPathSegments.joinToString("/") { uriEncode(it, encodeSlash = true) }
        }
        val canonicalQuery = buildCanonicalQueryString(queryParams)
        val hostHeader = if (port == -1 || (scheme == "http" && port == 80) || (scheme == "https" && port == 443)) {
            effectiveHost
        } else {
            "$effectiveHost:$port"
        }
        val fullUrl = buildString {
            append(scheme).append("://").append(hostHeader).append(canonicalUri)
            if (canonicalQuery.isNotEmpty()) {
                append('?').append(canonicalQuery)
            }
        }
        return S3TargetUrl(
            url = fullUrl,
            hostHeader = hostHeader,
            canonicalUri = canonicalUri,
            canonicalQuery = canonicalQuery,
        )
    }

    /**
     * 对 S3 REST 请求进行 SigV4 Header 签名。
     *
     * @param payloadSha256 请求体 SHA-256 小写十六进制，或 [UNSIGNED_PAYLOAD]（用于流式上传）。
     * @param extraHeaders 额外请求头（如 `Range`、`Content-Type`、`If-Match`、`If-None-Match`）。
     * @param timestampMs 签名时间戳（毫秒），单测可注入固定时间验证标准签名向量。
     */
    fun signRequest(
        config: S3Config,
        method: String,
        objectKey: String = "",
        queryParams: Map<String, String> = emptyMap(),
        extraHeaders: Map<String, String> = emptyMap(),
        payloadSha256: String = EMPTY_PAYLOAD_SHA256,
        timestampMs: Long = System.currentTimeMillis(),
    ): SignedS3Request {
        val target = buildEndpointTarget(config, objectKey, queryParams)
        val amzDate = formatAmzDate(timestampMs)
        val dateStamp = amzDate.substring(0, 8)
        val region = config.normalizedRegion

        val normalizedHeaders = sortedMapOf<String, String>()
        normalizedHeaders["host"] = target.hostHeader
        normalizedHeaders["x-amz-content-sha256"] = payloadSha256
        normalizedHeaders["x-amz-date"] = amzDate
        extraHeaders.forEach { (k, v) ->
            val lower = k.trim().lowercase(Locale.ROOT)
            if (lower.isNotEmpty()) {
                normalizedHeaders[lower] = collapseWhitespace(v)
            }
        }

        val canonicalHeaders = buildString {
            normalizedHeaders.forEach { (k, v) ->
                append(k).append(':').append(v).append('\n')
            }
        }
        val signedHeaders = normalizedHeaders.keys.joinToString(";")
        val canonicalRequest = listOf(
            method.uppercase(Locale.ROOT),
            target.canonicalUri,
            target.canonicalQuery,
            canonicalHeaders,
            signedHeaders,
            payloadSha256,
        ).joinToString("\n")

        val credentialScope = "$dateStamp/$region/$SERVICE/aws4_request"
        val stringToSign = listOf(
            ALGORITHM,
            amzDate,
            credentialScope,
            sha256Hex(canonicalRequest.toByteArray(StandardCharsets.UTF_8)),
        ).joinToString("\n")

        val signingKey = deriveSigningKey(config.secretAccessKey, dateStamp, region, SERVICE)
        val signature = hmacSha256Hex(signingKey, stringToSign)
        val authorization = "$ALGORITHM Credential=${config.accessKeyId.trim()}/$credentialScope, " +
            "SignedHeaders=$signedHeaders, Signature=$signature"

        val finalHeaders = LinkedHashMap<String, String>()
        extraHeaders.forEach { (k, v) -> finalHeaders[k] = v }
        finalHeaders["Host"] = target.hostHeader
        finalHeaders["x-amz-date"] = amzDate
        finalHeaders["x-amz-content-sha256"] = payloadSha256
        finalHeaders["Authorization"] = authorization

        return SignedS3Request(
            url = target.url,
            headers = finalHeaders,
            canonicalRequest = canonicalRequest,
            stringToSign = stringToSign,
            signature = signature,
        )
    }

    /**
     * 生成预签名 GET/HEAD URL（可用于外部或播放器按需刷新）。
     */
    fun presignGetUrl(
        config: S3Config,
        objectKey: String,
        expiresSeconds: Int = 900,
        timestampMs: Long = System.currentTimeMillis(),
    ): String {
        val amzDate = formatAmzDate(timestampMs)
        val dateStamp = amzDate.substring(0, 8)
        val region = config.normalizedRegion
        val credentialScope = "$dateStamp/$region/$SERVICE/aws4_request"

        val baseTarget = buildEndpointTarget(config, objectKey)
        val query = linkedMapOf(
            "X-Amz-Algorithm" to ALGORITHM,
            "X-Amz-Credential" to "${config.accessKeyId.trim()}/$credentialScope",
            "X-Amz-Date" to amzDate,
            "X-Amz-Expires" to expiresSeconds.coerceIn(1, 604800).toString(),
            "X-Amz-SignedHeaders" to "host",
        )
        val canonicalQuery = buildCanonicalQueryString(query)
        val canonicalHeaders = "host:${baseTarget.hostHeader}\n"
        val canonicalRequest = listOf(
            "GET",
            baseTarget.canonicalUri,
            canonicalQuery,
            canonicalHeaders,
            "host",
            UNSIGNED_PAYLOAD,
        ).joinToString("\n")

        val stringToSign = listOf(
            ALGORITHM,
            amzDate,
            credentialScope,
            sha256Hex(canonicalRequest.toByteArray(StandardCharsets.UTF_8)),
        ).joinToString("\n")
        val signingKey = deriveSigningKey(config.secretAccessKey, dateStamp, region, SERVICE)
        val signature = hmacSha256Hex(signingKey, stringToSign)

        val finalQuery = "$canonicalQuery&X-Amz-Signature=$signature"
        val scheme = URI(config.normalizedEndpoint).scheme?.lowercase(Locale.ROOT) ?: "https"
        return "$scheme://${baseTarget.hostHeader}${baseTarget.canonicalUri}?$finalQuery"
    }

    fun buildCanonicalQueryString(params: Map<String, String>): String {
        if (params.isEmpty()) return ""
        return params.entries
            .map { (k, v) -> uriEncode(k, encodeSlash = true) to uriEncode(v, encodeSlash = true) }
            .sortedWith(compareBy<Pair<String, String>> { it.first }.thenBy { it.second })
            .joinToString("&") { (k, v) -> "$k=$v" }
    }

    /** RFC 3986 URI 编码（AWS SigV4 严格规范：非 A-Z a-z 0-9 - _ . ~ 字节转大写 %XX）。 */
    fun uriEncode(input: String, encodeSlash: Boolean): String {
        val bytes = input.toByteArray(StandardCharsets.UTF_8)
        val sb = StringBuilder(bytes.size * 2)
        for (b in bytes) {
            val ch = b.toInt() and 0xFF
            val isUnreserved = (ch in 'A'.code..'Z'.code) ||
                (ch in 'a'.code..'z'.code) ||
                (ch in '0'.code..'9'.code) ||
                ch == '_'.code || ch == '-'.code || ch == '~'.code || ch == '.'.code
            when {
                isUnreserved -> sb.append(ch.toChar())
                ch == '/'.code && !encodeSlash -> sb.append('/')
                else -> {
                    sb.append('%')
                    sb.append(HEX_UPPER[(ch ushr 4) and 0x0F])
                    sb.append(HEX_UPPER[ch and 0x0F])
                }
            }
        }
        return sb.toString()
    }

    fun sha256Hex(bytes: ByteArray): String {
        val digest = MessageDigest.getInstance("SHA-256").digest(bytes)
        return toHexLower(digest)
    }

    fun deriveSigningKey(
        secretAccessKey: String,
        dateStamp: String,
        region: String,
        service: String = SERVICE,
    ): ByteArray {
        val kSecret = ("AWS4$secretAccessKey").toByteArray(StandardCharsets.UTF_8)
        val kDate = hmacSha256(kSecret, dateStamp)
        val kRegion = hmacSha256(kDate, region)
        val kService = hmacSha256(kRegion, service)
        return hmacSha256(kService, "aws4_request")
    }

    private fun hmacSha256Hex(key: ByteArray, data: String): String =
        toHexLower(hmacSha256(key, data))

    private fun hmacSha256(key: ByteArray, data: String): ByteArray {
        val mac = Mac.getInstance("HmacSHA256")
        mac.init(SecretKeySpec(key, "HmacSHA256"))
        return mac.doFinal(data.toByteArray(StandardCharsets.UTF_8))
    }

    private fun formatAmzDate(timestampMs: Long): String {
        val sdf = SimpleDateFormat("yyyyMMdd'T'HHmmss'Z'", Locale.US)
        sdf.timeZone = TimeZone.getTimeZone("UTC")
        return sdf.format(Date(timestampMs))
    }

    private fun collapseWhitespace(value: String): String =
        value.trim().replace(Regex("\\s+"), " ")

    internal fun toHexLower(bytes: ByteArray): String {
        val out = CharArray(bytes.size * 2)
        bytes.forEachIndexed { idx, b ->
            val v = b.toInt() and 0xFF
            out[idx * 2] = HEX_LOWER[v ushr 4]
            out[idx * 2 + 1] = HEX_LOWER[v and 0x0F]
        }
        return String(out)
    }
}

data class S3TargetUrl(
    val url: String,
    val hostHeader: String,
    val canonicalUri: String,
    val canonicalQuery: String,
)
