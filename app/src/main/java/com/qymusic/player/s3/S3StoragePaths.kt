package com.qymusic.player.s3

import android.content.Context
import android.os.Environment
import java.io.File
import java.util.Locale

/**
 * S3 同步相关本地路径管理：
 * - 按需下载的永久音频：优先 `getExternalFilesDir(DIRECTORY_MUSIC)/QYMusicS3/<hh>/<audio_hash>.<ext>`，
 *   不可用时回退 `filesDir/s3_music/<hh>/<audio_hash>.<ext>`；
 * - 独立流式边听边下缓存：`noBackupFilesDir/s3_stream_cache`（与 256MB `preview_audio_cache` 物理隔离）；
 * - 轻量化元数据资产缓存：`filesDir/s3_assets/covers/<hash>.jpg`、`filesDir/s3_assets/lyrics/<hash>.lrc`。
 */
object S3StoragePaths {
    private const val AUDIO_SUBDIR = "QYMusicS3"
    private const val FALLBACK_AUDIO_SUBDIR = "s3_music"
    private const val STREAM_CACHE_DIR = "s3_stream_cache"
    private const val ASSETS_DIR = "s3_assets"

    fun audioRootDir(context: Context): File {
        val externalMusic = runCatching {
            context.applicationContext.getExternalFilesDir(Environment.DIRECTORY_MUSIC)
        }.getOrNull()
        val root = if (externalMusic != null && (externalMusic.exists() || externalMusic.mkdirs())) {
            File(externalMusic, AUDIO_SUBDIR)
        } else {
            File(context.applicationContext.filesDir, FALLBACK_AUDIO_SUBDIR)
        }
        if (!root.exists()) root.mkdirs()
        return root
    }

    fun audioTargetFile(context: Context, audioHash: String, ext: String): File {
        val cleanHash = audioHash.lowercase(Locale.ROOT)
        val bucketPrefix = cleanHash.take(2).ifBlank { "00" }
        val cleanExt = ext.trim().trimStart('.').lowercase(Locale.ROOT).ifBlank { "bin" }
        val dir = File(audioRootDir(context), bucketPrefix)
        if (!dir.exists()) dir.mkdirs()
        return File(dir, "$cleanHash.$cleanExt")
    }

    fun audioPartFile(targetFile: File): File =
        File(targetFile.parentFile, "${targetFile.name}.part")

    fun streamCacheDir(context: Context): File {
        val base = runCatching { context.applicationContext.noBackupFilesDir }.getOrNull()
            ?: context.applicationContext.filesDir
        return File(base, STREAM_CACHE_DIR).apply { if (!exists()) mkdirs() }
    }

    fun coverCacheFile(context: Context, audioHash: String): File {
        val dir = File(File(context.applicationContext.filesDir, ASSETS_DIR), "covers")
        if (!dir.exists()) dir.mkdirs()
        return File(dir, "${audioHash.lowercase(Locale.ROOT)}.jpg")
    }

    fun lyricCacheFile(context: Context, audioHash: String): File {
        val dir = File(File(context.applicationContext.filesDir, ASSETS_DIR), "lyrics")
        if (!dir.exists()) dir.mkdirs()
        return File(dir, "${audioHash.lowercase(Locale.ROOT)}.lrc")
    }

    fun audioObjectRelativeKey(audioHash: String, ext: String): String {
        val cleanHash = audioHash.lowercase(Locale.ROOT)
        val hh = cleanHash.take(2).ifBlank { "00" }
        val cleanExt = ext.trim().trimStart('.').lowercase(Locale.ROOT).ifBlank { "bin" }
        return "audio/$hh/$cleanHash.$cleanExt"
    }

    fun coverObjectRelativeKey(audioHash: String): String =
        "assets/covers/${audioHash.lowercase(Locale.ROOT)}.jpg"

    fun lyricObjectRelativeKey(audioHash: String): String =
        "assets/lyrics/${audioHash.lowercase(Locale.ROOT)}.lrc"

    /** 统计本机 S3 已下载音频目录总占用字节数。 */
    fun totalDownloadedAudioBytes(context: Context): Long {
        val dirs = listOfNotNull(
            runCatching {
                context.applicationContext.getExternalFilesDir(Environment.DIRECTORY_MUSIC)
                    ?.let { File(it, AUDIO_SUBDIR) }
            }.getOrNull(),
            File(context.applicationContext.filesDir, FALLBACK_AUDIO_SUBDIR),
        ).distinctBy { it.absolutePath }
        return dirs.sumOf { dir ->
            if (!dir.exists()) 0L
            else dir.walkTopDown().filter { it.isFile }.sumOf { it.length() }
        }
    }

    /** 仅删除本机 S3 已下载音频文件（不触碰云端对象和元数据）。 */
    fun clearAllLocalDownloadedAudio(context: Context): Int {
        var deletedCount = 0
        val dirs = listOfNotNull(
            runCatching {
                context.applicationContext.getExternalFilesDir(Environment.DIRECTORY_MUSIC)
                    ?.let { File(it, AUDIO_SUBDIR) }
            }.getOrNull(),
            File(context.applicationContext.filesDir, FALLBACK_AUDIO_SUBDIR),
        ).distinctBy { it.absolutePath }
        dirs.forEach { dir ->
            if (!dir.exists()) return@forEach
            dir.walkTopDown().filter { it.isFile }.forEach { file ->
                if (file.delete()) deletedCount++
            }
        }
        return deletedCount
    }
}
