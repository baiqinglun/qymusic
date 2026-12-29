package com.qymusic.player.s3

import android.content.Context
import android.net.Uri
import com.qymusic.player.data.CachedTrack
import com.qymusic.player.data.LocalAudioLink
import com.qymusic.player.data.MusicClipStore
import com.qymusic.player.data.QYMusicDatabase
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext
import java.io.File
import java.io.InputStream
import java.security.MessageDigest

data class HashingProgress(
    val running: Boolean = false,
    val completed: Int = 0,
    val total: Int = 0,
)

/**
 * 音频内容指纹计算器：
 * - 全量 SHA-256 小写十六进制（64 位），严格使用 128 KB 流式缓冲（禁整文件读入内存）；
 * - 按 `(local_uri, file_size, modified_at)` 缓存在 `local_audio_links` 中，未变文件直接跳过；
 * - 完成后幂等回填存量数据库表与 MusicClipStore 中的 `audio_hash` 列。
 */
object S3AudioHasher {
    private const val BUFFER_SIZE = 128 * 1024

    fun sha256OfStream(input: InputStream): String {
        val digest = MessageDigest.getInstance("SHA-256")
        val buffer = ByteArray(BUFFER_SIZE)
        while (true) {
            val read = input.read(buffer)
            if (read <= 0) break
            digest.update(buffer, 0, read)
        }
        return AwsSigV4Signer.toHexLower(digest.digest())
    }

    fun sha256OfFile(file: File): String =
        file.inputStream().use(::sha256OfStream)

    fun sha256OfUri(context: Context, uri: Uri): String? = runCatching {
        context.contentResolver.openInputStream(uri)?.use(::sha256OfStream)
    }.getOrNull()

    /**
     * 对本地 SAF 扫描缓存中的音频执行增量指纹计算并落库，同时回填历史数据表的 `audio_hash`。
     * 返回 `local_uri -> audio_hash` 全量映射。
     */
    suspend fun ensureLocalHashes(
        context: Context,
        database: QYMusicDatabase,
        clipStore: MusicClipStore,
        cachedTracks: Collection<CachedTrack>,
        onProgress: ((HashingProgress) -> Unit)? = null,
    ): Map<String, String> = withContext(Dispatchers.IO) {
        val existingLinks = database.getAllLocalAudioLinks().associateBy { it.localUri }
        val total = cachedTracks.size
        val uriToHash = linkedMapOf<String, String>()
        var done = 0
        onProgress?.invoke(HashingProgress(running = total > 0, completed = 0, total = total))

        for (entry in cachedTracks) {
            currentCoroutineContext().ensureActive()
            val uriStr = entry.track.id
            val prev = existingLinks[uriStr]
            val hash = if (
                prev != null &&
                prev.audioHash.length == 64 &&
                prev.fileSize == entry.fileSize &&
                prev.modifiedAt == entry.modifiedAt
            ) {
                prev.audioHash
            } else {
                val computed = sha256OfUri(context, entry.track.uri)
                if (computed != null) {
                    database.upsertLocalAudioLink(
                        LocalAudioLink(
                            localUri = uriStr,
                            audioHash = computed,
                            sourceType = LocalAudioLink.SOURCE_SAF,
                            fileSize = entry.fileSize,
                            modifiedAt = entry.modifiedAt,
                            localState = LocalAudioLink.LOCAL_STATE_LOCAL,
                            updatedAt = System.currentTimeMillis(),
                        ),
                    )
                }
                computed
            }
            if (hash != null) {
                uriToHash[uriStr] = hash
            }
            done++
            onProgress?.invoke(HashingProgress(running = done < total, completed = done, total = total))
        }

        if (uriToHash.isNotEmpty()) {
            database.backfillAudioHashes(uriToHash)
            clipStore.backfillAudioHashes(uriToHash)
        }
        onProgress?.invoke(HashingProgress(running = false, completed = total, total = total))
        uriToHash
    }
}
