package com.qymusic.player.s3

import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.async
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File
import java.io.FileOutputStream
import java.security.MessageDigest
import java.util.concurrent.CopyOnWriteArrayList

class S3GapFillerTest {

    @get:Rule
    val tempFolder = TemporaryFolder()

    /** 内存模拟 SimpleCache 字节分片存储，用于精确验证空洞补全、零重复拉取和原子转正。 */
    private class InMemoryGapStorage(private val totalSize: Int) : GapCacheStorage {
        private val data = ByteArray(totalSize)
        private val spans = CopyOnWriteArrayList<ByteSpan>()
        var removedKeys = mutableListOf<String>()

        fun prefill(offset: Int, bytes: ByteArray) {
            System.arraycopy(bytes, 0, data, offset, bytes.size)
            spans += ByteSpan(offset.toLong(), bytes.size.toLong())
        }

        override fun getCachedSpans(cacheKey: String): List<ByteSpan> = spans.toList()

        override fun writeSpan(
            cacheKey: String,
            offset: Long,
            data: ByteArray,
            length: Int,
            totalBytes: Long,
        ): Boolean {
            System.arraycopy(data, 0, this.data, offset.toInt(), length)
            spans += ByteSpan(offset, length.toLong())
            return true
        }

        override fun copyCompleteToPartFileAndHash(
            cacheKey: String,
            totalBytes: Long,
            partFile: File,
        ): Pair<Long, String> {
            partFile.parentFile?.mkdirs()
            val digest = MessageDigest.getInstance("SHA-256")
            FileOutputStream(partFile).use { out ->
                out.write(data, 0, totalBytes.toInt())
                digest.update(data, 0, totalBytes.toInt())
            }
            return totalBytes to AwsSigV4Signer.toHexLower(digest.digest())
        }

        override fun removeCache(cacheKey: String) {
            spans.clear()
            removedKeys += cacheKey
        }
    }

    private class RecordingFetcher(
        private val sourceBytes: ByteArray,
        private val corruptByteIndex: Int? = null,
        private val perRequestDelayMs: Long = 0L,
    ) : S3RangeFetcher {
        val requestedRanges = CopyOnWriteArrayList<LongRange>()

        override suspend fun headLength(objectKey: String): Long = sourceBytes.size.toLong()

        override suspend fun fetchRange(
            objectKey: String,
            startByte: Long,
            endByteInclusive: Long,
        ): ByteArray {
            if (perRequestDelayMs > 0L) delay(perRequestDelayMs)
            requestedRanges += startByte..endByteInclusive
            val slice = sourceBytes.copyOfRange(startByte.toInt(), endByteInclusive.toInt() + 1)
            if (corruptByteIndex != null && corruptByteIndex.toLong() in startByte..endByteInclusive) {
                val localIdx = corruptByteIndex - startByte.toInt()
                slice[localIdx] = (slice[localIdx].toInt() xor 0xFF).toByte()
            }
            return slice
        }
    }

    @Test
    fun `seek to 80 percent leaves hole and gap filler fetches ONLY missing bytes`() = runBlocking {
        val total = 100 * 1024 // 100 KB
        val audio = ByteArray(total) { i -> ((i * 17 + 3) and 0xFF).toByte() }
        val expectedHash = AwsSigV4Signer.sha256Hex(audio)

        val storage = InMemoryGapStorage(total)
        // 模拟播放器先播了前 15KB，然后立刻 Seek 到 80KB~95KB，留下 [15KB..80KB) 和 [95KB..100KB) 两处空洞
        storage.prefill(0, audio.copyOfRange(0, 15 * 1024))
        storage.prefill(80 * 1024, audio.copyOfRange(80 * 1024, 95 * 1024))

        val fetcher = RecordingFetcher(audio)
        val filler = S3GapFillerCore(
            storage = storage,
            fetcher = fetcher,
            chunkSizeBytes = 16 * 1024L,
        )
        val targetFile = File(tempFolder.root, "QYMusicS3/aa/$expectedHash.flac")

        val outcome = filler.fillAndPromote(
            audioHash = expectedHash,
            cacheKey = "s3:$expectedHash",
            objectKey = "audio/aa/$expectedHash.flac",
            knownTotalBytes = total.toLong(),
            targetFile = targetFile,
        )

        val expectedMissing = (65 + 5) * 1024L
        assertEquals(expectedMissing, outcome.networkBytesFetched)
        // 验证任何一次 Range 请求都不与已缓存区间 [0, 15KB) 或 [80KB, 95KB) 重叠
        for (range in fetcher.requestedRanges) {
            assertFalse("Overlapped cached head: $range", range.first < 15 * 1024L)
            val overlapsSeekSegment = range.first < 95 * 1024L && range.last >= 80 * 1024L
            assertFalse("Overlapped cached seek segment: $range", overlapsSeekSegment)
        }
        assertTrue(targetFile.exists())
        assertFalse(S3StoragePaths.audioPartFile(targetFile).exists())
        assertArrayEquals(audio, targetFile.readBytes())
    }

    @Test
    fun `background gap filler continues to atomic promotion after player scope cancels on track switch`() = runBlocking {
        val total = 64 * 1024
        val audio = ByteArray(total) { i -> (i and 0xFF).toByte() }
        val expectedHash = AwsSigV4Signer.sha256Hex(audio)
        val storage = InMemoryGapStorage(total)
        storage.prefill(0, audio.copyOfRange(0, 8 * 1024))

        val fetcher = RecordingFetcher(audio, perRequestDelayMs = 10L)
        val filler = S3GapFillerCore(storage, fetcher, chunkSizeBytes = 16 * 1024L)
        val targetFile = File(tempFolder.root, "QYMusicS3/bb/$expectedHash.mp3")

        // 独立后台下载协程作用域（模拟 S3AudioDownloader 的 applicationScope）
        val backgroundScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
        // 模拟前台播放器协程作用域（切歌/暂停即取消）
        val playerScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
        try {
            val bgDeferred = backgroundScope.async {
                filler.fillAndPromote(
                    audioHash = expectedHash,
                    cacheKey = "s3:$expectedHash",
                    objectKey = "audio/bb/$expectedHash.mp3",
                    knownTotalBytes = total.toLong(),
                    targetFile = targetFile,
                )
            }
            // 中途取消播放器作用域（模拟用户切歌/暂停）
            playerScope.cancel()

            val outcome = bgDeferred.await()
            assertEquals(expectedHash, outcome.sha256)
            assertTrue(targetFile.exists())
            assertArrayEquals(audio, targetFile.readBytes())
        } finally {
            backgroundScope.cancel()
        }
    }

    @Test
    fun `sha256 mismatch rejects atomic promotion and deletes part file and bad cache`() = runBlocking {
        val total = 32 * 1024
        val audio = ByteArray(total) { i -> ((i * 13) and 0xFF).toByte() }
        val expectedHash = AwsSigV4Signer.sha256Hex(audio)
        val storage = InMemoryGapStorage(total)
        // 模拟服务端在字节 10000 处损坏 1 字节
        val fetcher = RecordingFetcher(audio, corruptByteIndex = 10_000)
        val filler = S3GapFillerCore(storage, fetcher, chunkSizeBytes = 16 * 1024L)
        val targetFile = File(tempFolder.root, "QYMusicS3/cc/$expectedHash.flac")

        var caughtHashMismatch = false
        try {
            filler.fillAndPromote(
                audioHash = expectedHash,
                cacheKey = "s3:$expectedHash",
                objectKey = "audio/cc/$expectedHash.flac",
                knownTotalBytes = total.toLong(),
                targetFile = targetFile,
            )
        } catch (_: S3HashMismatchException) {
            caughtHashMismatch = true
        }

        assertTrue("Expected S3HashMismatchException", caughtHashMismatch)
        assertFalse("Corrupted file must not be promoted", targetFile.exists())
        assertFalse("Temp .part file must be deleted", S3StoragePaths.audioPartFile(targetFile).exists())
        assertTrue("Bad cache key must be evicted", "s3:$expectedHash" in storage.removedKeys)
    }
}
