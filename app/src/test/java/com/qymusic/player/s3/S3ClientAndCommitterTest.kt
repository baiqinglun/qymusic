package com.qymusic.player.s3

import com.sun.net.httpserver.HttpExchange
import com.sun.net.httpserver.HttpServer
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.IOException
import java.net.InetSocketAddress
import java.nio.charset.StandardCharsets
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger

class S3ClientAndCommitterTest {

    private lateinit var server: HttpServer
    private lateinit var config: S3Config

    private data class StoredObj(val bytes: ByteArray, val etag: String)

    private val objects = ConcurrentHashMap<String, StoredObj>()
    private val multipartUploads = ConcurrentHashMap<String, MutableMap<Int, ByteArray>>()
    private val abortedUploadIds = ConcurrentHashMap.newKeySet<String>()
    private val etagCounter = AtomicInteger(1)
    private val failPartNumber = AtomicInteger(-1)
    private val dropResponseOnceForKey = ConcurrentHashMap<String, AtomicBoolean>()
    private val injectConcurrentUpdateOnceForKey = ConcurrentHashMap<String, () -> Unit>()

    @Before
    fun setUp() {
        server = HttpServer.create(InetSocketAddress("127.0.0.1", 0), 0)
        server.createContext("/") { ex -> handleRequest(ex) }
        server.start()
        config = S3Config(
            endpoint = "http://127.0.0.1:${server.address.port}",
            region = "us-east-1",
            bucket = "test-bucket",
            prefix = "qymusic",
            accessKeyId = "TESTAK",
            secretAccessKey = "TESTSK",
            pathStyle = true,
        )
    }

    @After
    fun tearDown() {
        server.stop(0)
    }

    @Test
    fun `manifest conditional commit retries on 412 conflict and merges without loss`() = runBlocking {
        val client = S3Client(config)
        val manifestKey = config.objectKey("meta/manifest.json")
        val playlistsKey = config.objectKey("meta/playlists.json")

        // 预置初始清单（etag = e1）
        val p1 = S3PlaylistEntry("pl-1", "初始歌单", listOf("h1"), updatedAt = 100L, updatedBy = "devA")
        val initPlBytes = S3SyncCodec.encodePlaylists(listOf(p1))
        objects[playlistsKey] = StoredObj(initPlBytes, "pl-e1")
        val initManifest = S3Manifest(
            commitId = "c0",
            updatedAt = 100L,
            updatedBy = "devA",
            shards = mapOf(
                S3Manifest.SHARD_PLAYLISTS to S3ShardRef(playlistsKey, AwsSigV4Signer.sha256Hex(initPlBytes), 100L),
            ),
        )
        objects[manifestKey] = StoredObj(initManifest.toJsonBytes(), "m-e1")

        // 模拟在本端第一次 PUT manifest.json 前，设备 B 抢先提交了 pl-B（导致 412 冲突）
        injectConcurrentUpdateOnceForKey[manifestKey] = {
            val pB = S3PlaylistEntry("pl-B", "设备B歌单", listOf("h2"), updatedAt = 200L, updatedBy = "devB")
            val plBBytes = S3SyncCodec.encodePlaylists(listOf(p1, pB))
            objects[playlistsKey] = StoredObj(plBBytes, "pl-e2")
            val mB = S3Manifest(
                commitId = "cB",
                updatedAt = 200L,
                updatedBy = "devB",
                shards = mapOf(
                    S3Manifest.SHARD_PLAYLISTS to S3ShardRef(playlistsKey, AwsSigV4Signer.sha256Hex(plBBytes), 200L),
                ),
            )
            objects[manifestKey] = StoredObj(mB.toJsonBytes(), "m-e2")
        }

        val committer = S3ManifestCommitter(client, manifestKey, maxAttempts = 3)
        val localNew = S3PlaylistEntry("pl-A", "设备A歌单", listOf("h3"), updatedAt = 210L, updatedBy = "devA")
        val initial = committer.fetchRemoteManifest()!!

        val result = committer.commitWithRetry(initial.first, initial.second) { remoteManifest, _, commitId ->
            val remotePl = remoteManifest?.shards?.get(S3Manifest.SHARD_PLAYLISTS)?.key
                ?.let { client.getObjectBytes(it)?.bytes }
                ?.let(S3SyncCodec::decodePlaylists)
                .orEmpty()
            val merged = S3SyncMerger.mergePlaylists(listOf(p1, localNew), remotePl)
            val bytes = S3SyncCodec.encodePlaylists(merged)
            val newManifest = S3Manifest(
                commitId = commitId,
                updatedAt = 220L,
                updatedBy = "devA",
                shards = mapOf(
                    S3Manifest.SHARD_PLAYLISTS to S3ShardRef(playlistsKey, AwsSigV4Signer.sha256Hex(bytes), 220L),
                ),
            )
            ManifestCommitProposal(newManifest, mapOf(playlistsKey to bytes))
        }

        assertEquals(2, result.attempts)
        assertFalse(result.recoveredFromLostResponse)
        // 验证最终服务端同时保留了 p1、设备 B 的 pl-B 和设备 A 的 pl-A，零丢失！
        val finalPlaylists = S3SyncCodec.decodePlaylists(objects[playlistsKey]!!.bytes)
        assertEquals(setOf("pl-1", "pl-A", "pl-B"), finalPlaylists.map { it.syncUuid }.toSet())
    }

    @Test
    fun `manifest commit recovers idempotently when PUT succeeds on server but response is lost`() = runBlocking {
        val client = S3Client(config)
        val manifestKey = config.objectKey("meta/manifest.json")
        dropResponseOnceForKey[manifestKey] = AtomicBoolean(true)

        val committer = S3ManifestCommitter(client, manifestKey, maxAttempts = 3)
        val result = committer.commitWithRetry(null, null) { _, _, commitId ->
            val manifest = S3Manifest(
                commitId = commitId,
                updatedAt = 500L,
                updatedBy = "devA",
                shards = emptyMap(),
            )
            ManifestCommitProposal(manifest, emptyMap())
        }

        assertTrue(result.recoveredFromLostResponse)
        assertEquals(1, result.attempts)
        assertNotNull(objects[manifestKey])
    }

    @Test
    fun `streaming multipart upload splits large payload and reassembles identically`() = runBlocking {
        // 用小阈值（128KB）和 50KB 分片验证完整 Multipart 协议（Initiate -> UploadPart x3 -> Complete）
        val client = S3Client(
            config = config,
            multipartThresholdBytes = 128 * 1024L,
            multipartPartSizeBytes = 50 * 1024,
        )
        val payload = ByteArray(140 * 1024) { i -> ((i * 31) and 0xFF).toByte() }
        val key = config.objectKey("audio/ab/test_multipart.flac")
        var maxReported = 0L

        val res = client.putObjectStream(
            objectKey = key,
            contentLength = payload.size.toLong(),
            contentType = "audio/flac",
            openStream = { ByteArrayInputStream(payload) },
            onProgress = { sent, _ -> maxReported = maxOf(maxReported, sent) },
        )

        assertTrue(res.isSuccess)
        assertEquals(payload.size.toLong(), maxReported)
        val stored = objects[key]
        assertNotNull(stored)
        assertArrayEquals(payload, stored!!.bytes)
    }

    @Test
    fun `multipart upload aborts cleanly when a part fails`() = runBlocking {
        val client = S3Client(
            config = config,
            multipartThresholdBytes = 64 * 1024L,
            multipartPartSizeBytes = 40 * 1024,
        )
        failPartNumber.set(2)
        val payload = ByteArray(100 * 1024) { 7 }
        val key = config.objectKey("audio/cd/fail_multipart.flac")

        var failed = false
        try {
            client.putObjectStream(
                objectKey = key,
                contentLength = payload.size.toLong(),
                contentType = "audio/flac",
                openStream = { ByteArrayInputStream(payload) },
            )
        } catch (_: IOException) {
            failed = true
        }
        assertTrue(failed)
        assertTrue("Expected AbortMultipartUpload to be invoked", abortedUploadIds.isNotEmpty())
        assertFalse(objects.containsKey(key))
    }

    private fun handleRequest(ex: HttpExchange) {
        val rawPath = ex.requestURI.rawPath.trimStart('/')
        val bucketPrefix = "${config.normalizedBucket}/"
        val key = if (rawPath.startsWith(bucketPrefix)) rawPath.removePrefix(bucketPrefix) else rawPath
        val query = parseQuery(ex.requestURI.rawQuery)

        when {
            // ListObjectsV2
            ex.requestMethod == "GET" && query["list-type"] == "2" -> {
                val prefix = query["prefix"].orEmpty()
                val xml = buildString {
                    append("<ListBucketResult><IsTruncated>false</IsTruncated>")
                    objects.keys.filter { it.startsWith(prefix) }.sorted().forEach { k ->
                        val o = objects[k]!!
                        append("<Contents><Key>$k</Key><Size>${o.bytes.size}</Size><ETag>\"${o.etag}\"</ETag></Contents>")
                    }
                    append("</ListBucketResult>")
                }
                sendText(ex, 200, xml)
            }

            // Initiate Multipart Upload
            ex.requestMethod == "POST" && query.containsKey("uploads") -> {
                val uid = "upload-${etagCounter.getAndIncrement()}"
                multipartUploads[uid] = ConcurrentHashMap()
                sendText(ex, 200, "<InitiateMultipartUploadResult><UploadId>$uid</UploadId></InitiateMultipartUploadResult>")
            }

            // Upload Part
            ex.requestMethod == "PUT" && query.containsKey("uploadId") && query.containsKey("partNumber") -> {
                val uid = query["uploadId"]!!
                val partNum = query["partNumber"]!!.toInt()
                val data = ex.requestBody.readBytes()
                if (failPartNumber.get() == partNum) {
                    sendText(ex, 500, "<Error><Code>InternalError</Code></Error>")
                    return
                }
                multipartUploads[uid]?.put(partNum, data)
                val partEtag = "part-$partNum-${data.size}"
                ex.responseHeaders.add("ETag", "\"$partEtag\"")
                sendText(ex, 200, "")
            }

            // Complete Multipart Upload
            ex.requestMethod == "POST" && query.containsKey("uploadId") -> {
                val uid = query["uploadId"]!!
                ex.requestBody.readBytes()
                val parts = multipartUploads.remove(uid) ?: emptyMap()
                val assembled = ByteArrayOutputStream()
                parts.toSortedMap().values.forEach { assembled.write(it) }
                val finalBytes = assembled.toByteArray()
                val etag = "mp-${etagCounter.getAndIncrement()}"
                objects[key] = StoredObj(finalBytes, etag)
                ex.responseHeaders.add("ETag", "\"$etag\"")
                sendText(ex, 200, "<CompleteMultipartUploadResult><ETag>\"$etag\"</ETag></CompleteMultipartUploadResult>")
            }

            // Abort Multipart Upload
            ex.requestMethod == "DELETE" && query.containsKey("uploadId") -> {
                val uid = query["uploadId"]!!
                multipartUploads.remove(uid)
                abortedUploadIds += uid
                ex.sendResponseHeaders(204, -1)
                ex.close()
            }

            // PUT Object with If-Match / If-None-Match
            ex.requestMethod == "PUT" -> {
                val body = ex.requestBody.readBytes()
                injectConcurrentUpdateOnceForKey.remove(key)?.invoke()

                val existing = objects[key]
                val ifMatch = ex.requestHeaders.getFirst("If-Match")?.trim('"')
                val ifNoneMatch = ex.requestHeaders.getFirst("If-None-Match")
                if (ifNoneMatch == "*" && existing != null) {
                    sendText(ex, 412, "<Error><Code>PreconditionFailed</Code></Error>")
                    return
                }
                if (ifMatch != null && (existing == null || existing.etag != ifMatch)) {
                    sendText(ex, 412, "<Error><Code>PreconditionFailed</Code></Error>")
                    return
                }
                val newEtag = "etag-${etagCounter.getAndIncrement()}"
                objects[key] = StoredObj(body, newEtag)

                // 模拟“服务端已写成功但响应丢失/断连”
                val dropFlag = dropResponseOnceForKey[key]
                if (dropFlag != null && dropFlag.compareAndSet(true, false)) {
                    ex.close()
                    return
                }
                ex.responseHeaders.add("ETag", "\"$newEtag\"")
                sendText(ex, 200, "")
            }

            // GET Object
            ex.requestMethod == "GET" -> {
                val obj = objects[key]
                if (obj == null) {
                    sendText(ex, 404, "<Error><Code>NoSuchKey</Code></Error>")
                    return
                }
                ex.responseHeaders.add("ETag", "\"${obj.etag}\"")
                ex.sendResponseHeaders(200, obj.bytes.size.toLong())
                ex.responseBody.use { it.write(obj.bytes) }
            }

            // HEAD Object
            ex.requestMethod == "HEAD" -> {
                val obj = objects[key]
                if (obj == null) {
                    ex.sendResponseHeaders(404, -1)
                } else {
                    ex.responseHeaders.add("ETag", "\"${obj.etag}\"")
                    ex.responseHeaders.add("Content-Length", obj.bytes.size.toString())
                    ex.sendResponseHeaders(200, -1)
                }
                ex.close()
            }

            // DELETE Object
            ex.requestMethod == "DELETE" -> {
                objects.remove(key)
                ex.sendResponseHeaders(204, -1)
                ex.close()
            }

            else -> sendText(ex, 405, "Method Not Allowed")
        }
    }

    private fun sendText(ex: HttpExchange, status: Int, text: String) {
        val bytes = text.toByteArray(StandardCharsets.UTF_8)
        ex.sendResponseHeaders(status, bytes.size.toLong())
        ex.responseBody.use { it.write(bytes) }
    }

    private fun parseQuery(raw: String?): Map<String, String> {
        if (raw.isNullOrBlank()) return emptyMap()
        return raw.split('&').associate { pair ->
            val idx = pair.indexOf('=')
            if (idx < 0) pair to "" else pair.substring(0, idx) to pair.substring(idx + 1)
        }
    }
}
