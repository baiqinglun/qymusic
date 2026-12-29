package com.qymusic.player.s3

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.text.SimpleDateFormat
import java.util.Locale
import java.util.TimeZone

class AwsSigV4SignerTest {

    private fun utcMs(iso: String): Long {
        val sdf = SimpleDateFormat("yyyyMMdd'T'HHmmss'Z'", Locale.US)
        sdf.timeZone = TimeZone.getTimeZone("UTC")
        return sdf.parse(iso)!!.time
    }

    /**
     * 验证 AWS 官方 S3 SigV4 GET Object + Range 头标准签名向量：
     * https://docs.aws.amazon.com/AmazonS3/latest/API/sig-v4-header-based-auth.html
     */
    @Test
    fun `matches official AWS S3 SigV4 GetObject Range test vector`() {
        val cfg = S3Config(
            endpoint = "https://s3.amazonaws.com",
            region = "us-east-1",
            bucket = "examplebucket",
            prefix = "",
            accessKeyId = "AKIAIOSFODNN7EXAMPLE",
            secretAccessKey = "wJalrXUtnFEMI/K7MDENG/bPxRfiCYEXAMPLEKEY",
            pathStyle = false,
        )
        val signed = AwsSigV4Signer.signRequest(
            config = cfg,
            method = "GET",
            objectKey = "test.txt",
            extraHeaders = mapOf("Range" to "bytes=0-9"),
            payloadSha256 = AwsSigV4Signer.EMPTY_PAYLOAD_SHA256,
            timestampMs = utcMs("20130524T000000Z"),
        )

        assertEquals("https://examplebucket.s3.amazonaws.com/test.txt", signed.url)
        assertEquals(
            "f0e8bdb87c964420e857bd35b5d6ed310bd44f0170aba48dd91039c6036bdb41",
            signed.signature,
        )
        assertTrue(
            signed.headers["Authorization"].orEmpty().contains(
                "SignedHeaders=host;range;x-amz-content-sha256;x-amz-date",
            ),
        )
    }

    @Test
    fun `supports path-style and virtual-hosted-style with custom port`() {
        val pathStyleCfg = S3Config(
            endpoint = "http://192.168.1.20:9000",
            region = "us-east-1",
            bucket = "music",
            accessKeyId = "minioadmin",
            secretAccessKey = "minioadmin123",
            pathStyle = true,
        )
        val pathTarget = AwsSigV4Signer.buildEndpointTarget(pathStyleCfg, "qymusic/meta/manifest.json")
        assertEquals("http://192.168.1.20:9000/music/qymusic/meta/manifest.json", pathTarget.url)
        assertEquals("192.168.1.20:9000", pathTarget.hostHeader)
        assertEquals("/music/qymusic/meta/manifest.json", pathTarget.canonicalUri)

        val virtualCfg = pathStyleCfg.copy(endpoint = "https://oss-cn-beijing.aliyuncs.com", pathStyle = false)
        val virtualTarget = AwsSigV4Signer.buildEndpointTarget(virtualCfg, "qymusic/meta/manifest.json")
        assertEquals(
            "https://music.oss-cn-beijing.aliyuncs.com/qymusic/meta/manifest.json",
            virtualTarget.url,
        )
        assertEquals("music.oss-cn-beijing.aliyuncs.com", virtualTarget.hostHeader)
        assertEquals("/qymusic/meta/manifest.json", virtualTarget.canonicalUri)
    }

    @Test
    fun `encodes Chinese paths and sorts query parameters per RFC 3986`() {
        val cfg = S3Config(
            endpoint = "https://s3.example.com",
            region = "ap-east-1",
            bucket = "my-bucket",
            accessKeyId = "AK",
            secretAccessKey = "SK",
            pathStyle = true,
        )
        val signed = AwsSigV4Signer.signRequest(
            config = cfg,
            method = "GET",
            objectKey = "曲库/周杰伦 - 晴天 (Live).flac",
            queryParams = mapOf(
                "prefix" to "音乐/测试",
                "list-type" to "2",
                "continuation-token" to "a+b/c=1",
            ),
            timestampMs = utcMs("20260101T120000Z"),
        )
        assertTrue(signed.url.contains("/my-bucket/%E6%9B%B2%E5%BA%93/"))
        assertTrue(signed.url.contains("%20-%20"))
        // Query 参数按 key 字典序排列且 RFC 3986 编码
        val queryPart = signed.url.substringAfter('?')
        assertEquals(
            "continuation-token=a%2Bb%2Fc%3D1&list-type=2&prefix=%E9%9F%B3%E4%B9%90%2F%E6%B5%8B%E8%AF%95",
            queryPart,
        )
        assertEquals(64, signed.signature.length)
    }

    @Test
    fun `presigned GET URL contains standard SigV4 query parameters`() {
        val cfg = S3Config(
            endpoint = "https://s3.amazonaws.com",
            region = "us-east-1",
            bucket = "examplebucket",
            accessKeyId = "AKIAIOSFODNN7EXAMPLE",
            secretAccessKey = "wJalrXUtnFEMI/K7MDENG/bPxRfiCYEXAMPLEKEY",
            pathStyle = false,
        )
        val url = AwsSigV4Signer.presignGetUrl(
            config = cfg,
            objectKey = "audio/ab/abcdef.flac",
            expiresSeconds = 600,
            timestampMs = utcMs("20260101T000000Z"),
        )
        assertTrue(url.startsWith("https://examplebucket.s3.amazonaws.com/audio/ab/abcdef.flac?"))
        assertTrue(url.contains("X-Amz-Algorithm=AWS4-HMAC-SHA256"))
        assertTrue(url.contains("X-Amz-Expires=600"))
        assertTrue(url.contains("X-Amz-SignedHeaders=host"))
        assertTrue(url.contains("X-Amz-Signature="))
    }
}
