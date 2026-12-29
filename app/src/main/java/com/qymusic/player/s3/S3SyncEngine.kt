package com.qymusic.player.s3

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.media.MediaMetadataRetriever
import android.net.Uri
import android.provider.DocumentsContract
import android.util.Log
import com.qymusic.player.data.CachedTrack
import com.qymusic.player.data.ClipPlaybackRule
import com.qymusic.player.data.CloudTrackRecord
import com.qymusic.player.data.LocalAudioLink
import com.qymusic.player.data.LocalCommentSyncRow
import com.qymusic.player.data.LocalHistorySyncRow
import com.qymusic.player.data.LocalLyricOffsetSyncRow
import com.qymusic.player.data.LocalPlaylistSyncRow
import com.qymusic.player.data.MusicClip
import com.qymusic.player.data.MusicClipStore
import com.qymusic.player.data.QYMusicDatabase
import com.qymusic.player.data.RemoteTrackStatRecord
import com.qymusic.player.data.SyncOutboxTask
import com.qymusic.player.data.Track
import com.qymusic.player.data.s3TrackId
import com.qymusic.player.lyrics.LyricsRepository
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.IOException
import java.nio.charset.StandardCharsets

data class S3SyncUiState(
    val syncingMetadata: Boolean = false,
    val uploadingAudio: Boolean = false,
    val downloadingAudio: Boolean = false,
    val testingConnection: Boolean = false,
    val testResultMessage: String? = null,
    val testResultError: Boolean = false,
    val lastSyncAtMs: Long = 0L,
    val lastSyncSummary: String? = null,
    val lastError: String? = null,
    val hashingProgress: HashingProgress = HashingProgress(),
    val uploadCompleted: Int = 0,
    val uploadTotal: Int = 0,
    val currentUploadTitle: String? = null,
    val localS3StorageBytes: Long = 0L,
    val cloudOnlyTrackCount: Int = 0,
    val downloadedS3TrackCount: Int = 0,
    val totalCloudTrackCount: Int = 0,
    val pendingAudioUploadCount: Int = 0,
)

/**
 * QYMusic S3 同步总引擎：
 * - 元数据全量双向同步（曲库清单、歌单、歌词、≤512px 封面缩略图、歌词偏移、按设备 CRDT 播放统计、
 *   按设备去重播放历史、本地评论、音乐片段与规则），使用 `If-Match` 条件提交 `manifest.json`；
 * - 歌曲音频独立上传通道（流式 Multipart Upload，不把大文件读进内存，遵守仅 Wi-Fi 设置）；
 * - 歌曲按需边听边下 + 批量下载全部缺失音频；
 * - 删除二选一：「仅删本机音频（保留云端条目）」与「同时从云端删除（先写墓碑并条件提交 manifest.json 再异步删对象）」。
 */
class S3SyncEngine(
    context: Context,
    val configStore: S3ConfigStore,
    private val database: QYMusicDatabase,
    private val clipStore: MusicClipStore,
    private val lyricsRepository: LyricsRepository,
    private val onLibraryDataChanged: () -> Unit,
) {
    private val appContext = context.applicationContext
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val syncMutex = Mutex()
    private var bulkUploadJob: Job? = null
    private var bulkDownloadJob: Job? = null

    val downloader = S3AudioDownloader(
        context = appContext,
        configStore = configStore,
        database = database,
        onTrackPromoted = { _, _ ->
            refreshStorageCounters()
            onLibraryDataChanged()
        },
    )

    val mergedLibrary = MergedLibraryRepository(appContext, database)

    private val _state = MutableStateFlow(
        S3SyncUiState(
            lastSyncAtMs = database.getSyncState(QYMusicDatabase.SYNC_KEY_LAST_SYNC_AT)?.toLongOrNull() ?: 0L,
            lastSyncSummary = database.getSyncState(QYMusicDatabase.SYNC_KEY_LAST_SYNC_STATUS),
            localS3StorageBytes = S3StoragePaths.totalDownloadedAudioBytes(appContext),
        ),
    )
    val state: StateFlow<S3SyncUiState> = _state.asStateFlow()

    init {
        S3PlaybackRegistry.attachConfigProvider { configStore.config.value }
        S3SyncForegroundService.onCancelCallback = {
            cancelBulkOperations()
            downloader.cancelAllDownloads()
        }
    }

    fun refreshStorageCounters(snapshot: MergedLibrarySnapshot? = null) {
        scope.launch {
            val bytes = S3StoragePaths.totalDownloadedAudioBytes(appContext)
            val snap = snapshot ?: mergedLibrary.buildMergedLibrary(downloads = downloader.downloads.value)
            val pendingUpload = computePendingAudioUploads().size
            _state.update {
                it.copy(
                    localS3StorageBytes = bytes,
                    cloudOnlyTrackCount = snap.cloudOnlyCount,
                    downloadedS3TrackCount = snap.downloadedS3Count,
                    totalCloudTrackCount = snap.totalCloudCount,
                    pendingAudioUploadCount = pendingUpload,
                )
            }
        }
    }

    fun runBackgroundHashing(cachedTracks: Collection<CachedTrack>) {
        if (cachedTracks.isEmpty()) return
        scope.launch {
            runCatching {
                S3AudioHasher.ensureLocalHashes(
                    context = appContext,
                    database = database,
                    clipStore = clipStore,
                    cachedTracks = cachedTracks,
                    onProgress = { progress ->
                        _state.update { it.copy(hashingProgress = progress) }
                    },
                )
            }.onSuccess {
                refreshStorageCounters()
                onLibraryDataChanged()
            }.onFailure { err ->
                Log.w(TAG, "本地音频指纹计算异常: ${err.message}")
            }
        }
    }

    suspend fun testConnection(configOverride: S3Config? = null): Result<String> {
        val cfg = configOverride ?: configStore.config.value
        _state.update { it.copy(testingConnection = true, testResultMessage = null, testResultError = false) }
        val res = withContext(Dispatchers.IO) {
            S3Client(cfg).testConnection()
        }
        _state.update {
            it.copy(
                testingConnection = false,
                testResultMessage = res.getOrElse { e -> e.message ?: "连接失败" },
                testResultError = res.isFailure,
            )
        }
        return res
    }

    /**
     * 执行一次全量元数据双向同步（含条件提交 manifest.json 与 412 冲突重试）。
     */
    suspend fun syncMetadataNow(): Result<String> = withContext(Dispatchers.IO) {
        val cfg = configStore.config.value
        val validationError = cfg.validate()
        if (validationError != null) {
            _state.update { it.copy(lastError = validationError) }
            return@withContext Result.failure(IllegalStateException(validationError))
        }
        if (!cfg.metadataSyncEnabled) {
            return@withContext Result.failure(IllegalStateException("元数据同步已关闭"))
        }

        syncMutex.withLock {
            _state.update { it.copy(syncingMetadata = true, lastError = null) }
            try {
                // 1. 先确保本地已扫描曲目完成增量 SHA-256 指纹与回填
                val localCache = database.loadTrackCache()
                if (localCache.isNotEmpty()) {
                    S3AudioHasher.ensureLocalHashes(
                        context = appContext,
                        database = database,
                        clipStore = clipStore,
                        cachedTracks = localCache.values,
                        onProgress = { p -> _state.update { it.copy(hashingProgress = p) } },
                    )
                }

                val client = S3Client(cfg)
                val deviceId = database.getOrCreateDeviceId()
                val manifestKey = cfg.objectKey("meta/manifest.json")
                val committer = S3ManifestCommitter(client = client, manifestKey = manifestKey)

                // 2. 拉取远端最新 manifest（如桶为空则返回 null）
                val initialRemote = committer.fetchRemoteManifest()

                // 3. 准备本地待上传封面/歌词轻量资产
                val localAssets = prepareAndUploadLocalAssets(cfg, client, localCache)

                // 4. 在条件提交循环中完成拉取差异分片 → 无丢失合并 → 写入分片 → 条件提交 manifest.json
                var finalCatalog: List<S3CatalogEntry> = emptyList()
                var finalPlaylists: List<S3PlaylistEntry> = emptyList()
                var finalOffsets: List<S3LyricOffsetEntry> = emptyList()
                var finalComments: List<S3CommentEntry> = emptyList()
                var finalClips = S3ClipsBundle()
                val importedRemoteStats = linkedMapOf<String, S3DeviceStatsShard>()
                val importedRemoteHistory = mutableListOf<S3DeviceHistoryShard>()

                val commitResult = committer.commitWithRetry(
                    initialRemoteManifest = initialRemote?.first,
                    initialRemoteEtag = initialRemote?.second,
                ) { remoteManifest, _, commitId ->
                    val now = System.currentTimeMillis()
                    val remoteCatalog = remoteManifest?.shards?.get(S3Manifest.SHARD_CATALOG)?.key
                        ?.let { client.getObjectBytes(it)?.bytes }
                        ?.let(S3SyncCodec::decodeCatalog)
                        .orEmpty()
                    val remotePlaylists = remoteManifest?.shards?.get(S3Manifest.SHARD_PLAYLISTS)?.key
                        ?.let { client.getObjectBytes(it)?.bytes }
                        ?.let(S3SyncCodec::decodePlaylists)
                        .orEmpty()
                    val remoteOffsets = remoteManifest?.shards?.get(S3Manifest.SHARD_LYRIC_OFFSETS)?.key
                        ?.let { client.getObjectBytes(it)?.bytes }
                        ?.let(S3SyncCodec::decodeLyricOffsets)
                        .orEmpty()
                    val remoteComments = remoteManifest?.shards?.get(S3Manifest.SHARD_COMMENTS)?.key
                        ?.let { client.getObjectBytes(it)?.bytes }
                        ?.let(S3SyncCodec::decodeComments)
                        .orEmpty()
                    val remoteClips = remoteManifest?.shards?.get(S3Manifest.SHARD_CLIPS)?.key
                        ?.let { client.getObjectBytes(it)?.bytes }
                        ?.let(S3SyncCodec::decodeClips)
                        ?: S3ClipsBundle()

                    // 拉取其他设备的 stats 与 history 分片（每设备独立写，天然无冲突）
                    importedRemoteStats.clear()
                    importedRemoteHistory.clear()
                    remoteManifest?.statDevices.orEmpty()
                        .filter { it.isNotBlank() && it != deviceId }
                        .forEach { otherDev ->
                            val key = cfg.objectKey("meta/stats/$otherDev.json")
                            client.getObjectBytes(key)?.bytes?.let { bytes ->
                                importedRemoteStats[otherDev] = S3SyncCodec.decodeDeviceStats(bytes)
                            }
                        }
                    remoteManifest?.historyDevices.orEmpty()
                        .filter { it.isNotBlank() && it != deviceId }
                        .forEach { otherDev ->
                            val key = cfg.objectKey("meta/history/$otherDev.json")
                            client.getObjectBytes(key)?.bytes?.let { bytes ->
                                importedRemoteHistory += S3SyncCodec.decodeDeviceHistory(bytes)
                            }
                        }

                    // 收集本机各域数据并与远端合并
                    val localCatalog = buildLocalCatalogEntries(cfg, deviceId, localCache, localAssets)
                    finalCatalog = S3SyncMerger.mergeCatalog(localCatalog, remoteCatalog)

                    val localPlaylists = database.exportPlaylistsForSync().map { row ->
                        S3PlaylistEntry(
                            syncUuid = row.syncUuid,
                            name = row.name,
                            trackHashes = row.trackHashes,
                            updatedAt = row.updatedAt,
                            updatedBy = deviceId,
                            deletedAt = row.deletedAt,
                        )
                    }
                    finalPlaylists = S3SyncMerger.mergePlaylists(localPlaylists, remotePlaylists)

                    val localOffsets = database.exportLyricOffsetsForSync().map { row ->
                        S3LyricOffsetEntry(
                            audioHash = row.audioHash,
                            offsetMs = row.offsetMs,
                            updatedAt = row.updatedAt,
                            updatedBy = deviceId,
                        )
                    }
                    finalOffsets = S3SyncMerger.mergeLyricOffsets(localOffsets, remoteOffsets)

                    val localComments = database.exportCommentsForSync().map { row ->
                        S3CommentEntry(
                            syncUuid = row.syncUuid,
                            audioHash = row.audioHash,
                            parentUuid = row.parentUuid,
                            text = row.text,
                            emoji = row.emoji,
                            createdAt = row.createdAt,
                            updatedAt = row.updatedAt,
                            updatedBy = deviceId,
                            deletedAt = row.deletedAt,
                        )
                    }
                    finalComments = S3SyncMerger.mergeComments(localComments, remoteComments)

                    val localClips = clipStore.allIncludingDeleted().mapNotNull { clip ->
                        val hash = clip.audioHash ?: return@mapNotNull null
                        S3ClipEntry(
                            syncUuid = clip.syncUuid.ifBlank { clip.id },
                            audioHash = hash,
                            name = clip.name,
                            type = clip.type,
                            tag = clip.tag,
                            startMs = clip.startMs,
                            endMs = clip.endMs,
                            createdAtMs = clip.createdAtMs,
                            updatedAt = clip.updatedAtMs,
                            updatedBy = deviceId,
                            deletedAt = clip.deletedAtMs,
                        )
                    }
                    val localRules = clipStore.allRulesIncludingDeleted().map { rule ->
                        S3ClipRuleEntry(
                            syncUuid = rule.syncUuid.ifBlank { rule.id },
                            name = rule.name,
                            query = rule.query,
                            types = rule.types,
                            tags = rule.tags,
                            requireAll = rule.requireAll,
                            createdAtMs = rule.createdAtMs,
                            updatedAt = rule.updatedAtMs,
                            updatedBy = deviceId,
                            deletedAt = rule.deletedAtMs,
                        )
                    }
                    finalClips = S3ClipsBundle(
                        clips = S3SyncMerger.mergeClips(localClips, remoteClips.clips),
                        rules = S3SyncMerger.mergeClipRules(localRules, remoteClips.rules),
                    )

                    // 导出本设备专属 stats 与 history 分片
                    val selfStatsMap = linkedMapOf<String, S3DeviceTrackStat>()
                    database.exportSelfTrackStatsForSync().forEach { row ->
                        val prev = selfStatsMap[row.audioHash]
                        selfStatsMap[row.audioHash] = if (prev == null) {
                            S3DeviceTrackStat(
                                audioHash = row.audioHash,
                                title = row.title,
                                artist = row.artist,
                                playCount = row.playCount,
                                listenedMs = row.listenedMs,
                                lastPlayedAt = row.lastPlayedAt,
                                updatedAt = row.updatedAt,
                            )
                        } else {
                            prev.copy(
                                playCount = prev.playCount + row.playCount,
                                listenedMs = prev.listenedMs + row.listenedMs,
                                lastPlayedAt = maxOf(prev.lastPlayedAt, row.lastPlayedAt),
                                updatedAt = maxOf(prev.updatedAt, row.updatedAt),
                            )
                        }
                    }
                    val selfStatsBytes = S3SyncCodec.encodeDeviceStats(
                        S3DeviceStatsShard(deviceId = deviceId, updatedAt = now, tracks = selfStatsMap),
                    )
                    val selfHistoryEntries = database.exportSelfPlayHistoryForSync(HISTORY_LIMIT_PER_DEVICE).map {
                        S3HistorySessionEntry(
                            syncUuid = it.syncUuid,
                            audioHash = it.audioHash,
                            startedAt = it.startedAt,
                            listenedMs = it.listenedMs,
                            deviceId = deviceId,
                        )
                    }
                    val selfHistoryBytes = S3SyncCodec.encodeDeviceHistory(
                        S3DeviceHistoryShard(deviceId = deviceId, updatedAt = now, sessions = selfHistoryEntries),
                    )

                    val catalogBytes = S3SyncCodec.encodeCatalog(finalCatalog)
                    val playlistsBytes = S3SyncCodec.encodePlaylists(finalPlaylists)
                    val offsetsBytes = S3SyncCodec.encodeLyricOffsets(finalOffsets)
                    val commentsBytes = S3SyncCodec.encodeComments(finalComments)
                    val clipsBytes = S3SyncCodec.encodeClips(finalClips)

                    val catalogKey = cfg.objectKey("meta/catalog.json")
                    val playlistsKey = cfg.objectKey("meta/playlists.json")
                    val offsetsKey = cfg.objectKey("meta/lyric_offsets.json")
                    val commentsKey = cfg.objectKey("meta/comments.json")
                    val clipsKey = cfg.objectKey("meta/clips.json")
                    val selfStatsKey = cfg.objectKey("meta/stats/$deviceId.json")
                    val selfHistoryKey = cfg.objectKey("meta/history/$deviceId.json")

                    val shards = linkedMapOf(
                        S3Manifest.SHARD_CATALOG to S3ShardRef(catalogKey, AwsSigV4Signer.sha256Hex(catalogBytes), now),
                        S3Manifest.SHARD_PLAYLISTS to S3ShardRef(playlistsKey, AwsSigV4Signer.sha256Hex(playlistsBytes), now),
                        S3Manifest.SHARD_LYRIC_OFFSETS to S3ShardRef(offsetsKey, AwsSigV4Signer.sha256Hex(offsetsBytes), now),
                        S3Manifest.SHARD_COMMENTS to S3ShardRef(commentsKey, AwsSigV4Signer.sha256Hex(commentsBytes), now),
                        S3Manifest.SHARD_CLIPS to S3ShardRef(clipsKey, AwsSigV4Signer.sha256Hex(clipsBytes), now),
                    )

                    val shardPayloads = linkedMapOf<String, ByteArray>()
                    // 仅上传内容有变化的共享分片 + 本机设备分片
                    val prevShards = remoteManifest?.shards.orEmpty()
                    if (prevShards[S3Manifest.SHARD_CATALOG]?.sha256 != shards[S3Manifest.SHARD_CATALOG]?.sha256) {
                        shardPayloads[catalogKey] = catalogBytes
                    }
                    if (prevShards[S3Manifest.SHARD_PLAYLISTS]?.sha256 != shards[S3Manifest.SHARD_PLAYLISTS]?.sha256) {
                        shardPayloads[playlistsKey] = playlistsBytes
                    }
                    if (prevShards[S3Manifest.SHARD_LYRIC_OFFSETS]?.sha256 != shards[S3Manifest.SHARD_LYRIC_OFFSETS]?.sha256) {
                        shardPayloads[offsetsKey] = offsetsBytes
                    }
                    if (prevShards[S3Manifest.SHARD_COMMENTS]?.sha256 != shards[S3Manifest.SHARD_COMMENTS]?.sha256) {
                        shardPayloads[commentsKey] = commentsBytes
                    }
                    if (prevShards[S3Manifest.SHARD_CLIPS]?.sha256 != shards[S3Manifest.SHARD_CLIPS]?.sha256) {
                        shardPayloads[clipsKey] = clipsBytes
                    }
                    shardPayloads[selfStatsKey] = selfStatsBytes
                    shardPayloads[selfHistoryKey] = selfHistoryBytes

                    val statDevices = (remoteManifest?.statDevices.orEmpty() + deviceId).distinct().sorted()
                    val historyDevices = (remoteManifest?.historyDevices.orEmpty() + deviceId).distinct().sorted()

                    val manifest = S3Manifest(
                        schemaVersion = S3Manifest.SCHEMA_VERSION,
                        commitId = commitId,
                        updatedAt = now,
                        updatedBy = deviceId,
                        shards = shards,
                        statDevices = statDevices,
                        historyDevices = historyDevices,
                    )
                    ManifestCommitProposal(manifest = manifest, shardPayloads = shardPayloads)
                }

                // 5. 将合并后的全域数据落盘到本机 SQLite & MusicClipStore
                database.upsertCloudTracks(finalCatalog.map { it.toCloudTrackRecord() })
                database.applyMergedPlaylists(
                    finalPlaylists.map {
                        LocalPlaylistSyncRow(
                            id = 0L,
                            syncUuid = it.syncUuid,
                            name = it.name,
                            trackHashes = it.trackHashes,
                            updatedAt = it.updatedAt,
                            deletedAt = it.deletedAt,
                        )
                    },
                )
                database.applyMergedLyricOffsets(
                    finalOffsets.map {
                        LocalLyricOffsetSyncRow(
                            trackId = s3TrackId(it.audioHash),
                            audioHash = it.audioHash,
                            offsetMs = it.offsetMs,
                            updatedAt = it.updatedAt,
                        )
                    },
                )
                database.applyMergedComments(
                    finalComments.map {
                        LocalCommentSyncRow(
                            id = 0L,
                            syncUuid = it.syncUuid,
                            trackId = s3TrackId(it.audioHash),
                            audioHash = it.audioHash,
                            parentUuid = it.parentUuid,
                            text = it.text,
                            emoji = it.emoji,
                            createdAt = it.createdAt,
                            updatedAt = it.updatedAt,
                            deletedAt = it.deletedAt,
                        )
                    },
                )
                applyMergedClipsToStore(finalClips)

                importedRemoteStats.forEach { (otherDev, shard) ->
                    database.replaceRemoteTrackStatsForDevice(
                        otherDev,
                        shard.tracks.values.map { st ->
                            RemoteTrackStatRecord(
                                deviceId = otherDev,
                                audioHash = st.audioHash,
                                title = st.title,
                                artist = st.artist,
                                playCount = st.playCount,
                                listenedMs = st.listenedMs,
                                lastPlayedAt = st.lastPlayedAt,
                                updatedAt = st.updatedAt,
                            )
                        },
                    )
                }
                val mergedHistory = S3SyncMerger.mergeHistoryAcrossDevices(importedRemoteHistory)
                database.importRemotePlayHistory(
                    mergedHistory.map {
                        LocalHistorySyncRow(
                            syncUuid = it.syncUuid,
                            audioHash = it.audioHash,
                            startedAt = it.startedAt,
                            listenedMs = it.listenedMs,
                            deviceId = it.deviceId,
                        )
                    },
                )

                // 6. 处理待删除云端对象队列（上次可能因断网留在 outbox）
                drainDeleteOutbox(client)

                // 7. 记录同步状态
                val syncTime = System.currentTimeMillis()
                val activeCloudCount = finalCatalog.count { it.deletedAt == null && it.audioUploaded }
                val summary = "同步成功：云端曲目 $activeCloudCount 首，歌单 ${finalPlaylists.count { it.deletedAt == null }} 个"
                database.setSyncState(QYMusicDatabase.SYNC_KEY_LAST_MANIFEST_ETAG, commitResult.etag)
                database.setSyncState(QYMusicDatabase.SYNC_KEY_LAST_SYNC_AT, syncTime.toString())
                database.setSyncState(QYMusicDatabase.SYNC_KEY_LAST_SYNC_STATUS, summary)

                _state.update {
                    it.copy(
                        syncingMetadata = false,
                        lastSyncAtMs = syncTime,
                        lastSyncSummary = summary,
                        lastError = null,
                    )
                }
                refreshStorageCounters()
                onLibraryDataChanged()

                // 若用户显式开启了自动上传或自动下载（默认均关闭），按策略在后台触发
                if (cfg.autoUploadAudio) {
                    startUploadPendingAudio()
                }
                if (cfg.autoDownloadAudio) {
                    startDownloadAllMissingAudio()
                }
                Result.success(summary)
            } catch (cancelled: CancellationException) {
                _state.update { it.copy(syncingMetadata = false) }
                throw cancelled
            } catch (e: Exception) {
                val msg = e.message ?: e.javaClass.simpleName
                Log.w(TAG, "S3 元数据同步失败: $msg", e)
                _state.update { it.copy(syncingMetadata = false, lastError = msg) }
                Result.failure(e)
            }
        }
    }

    /** 按需下载单首曲目的轻量封面（≤512px JPEG）到本地 assets 缓存目录。 */
    suspend fun ensureCoverAssetCached(audioHash: String): File? = withContext(Dispatchers.IO) {
        val localFile = S3StoragePaths.coverCacheFile(appContext, audioHash)
        if (localFile.exists() && localFile.length() > 0L) return@withContext localFile
        val cfg = configStore.config.value
        if (!cfg.isConfigured) return@withContext null
        val cloud = database.getCloudTrack(audioHash) ?: return@withContext null
        val key = cloud.coverObjectKey?.takeIf { it.isNotBlank() }
            ?: cfg.objectKey(S3StoragePaths.coverObjectRelativeKey(audioHash))
        runCatching {
            val res = S3Client(cfg).getObjectBytes(key) ?: return@runCatching null
            if (res.bytes.isEmpty()) return@runCatching null
            val part = File(localFile.parentFile, "${localFile.name}.part")
            part.writeBytes(res.bytes)
            if (localFile.exists()) localFile.delete()
            part.renameTo(localFile)
            localFile
        }.getOrNull()
    }

    /** 按需下载单首曲目的 .lrc 伴生歌词到本地 assets 缓存目录。 */
    suspend fun ensureLyricAssetCached(audioHash: String): File? = withContext(Dispatchers.IO) {
        val localFile = S3StoragePaths.lyricCacheFile(appContext, audioHash)
        if (localFile.exists() && localFile.length() > 0L) return@withContext localFile
        val cfg = configStore.config.value
        if (!cfg.isConfigured) return@withContext null
        val cloud = database.getCloudTrack(audioHash) ?: return@withContext null
        val key = cloud.lyricObjectKey?.takeIf { it.isNotBlank() }
            ?: cfg.objectKey(S3StoragePaths.lyricObjectRelativeKey(audioHash))
        runCatching {
            val res = S3Client(cfg).getObjectBytes(key) ?: return@runCatching null
            if (res.bytes.isEmpty()) return@runCatching null
            val part = File(localFile.parentFile, "${localFile.name}.part")
            part.writeBytes(res.bytes)
            if (localFile.exists()) localFile.delete()
            part.renameTo(localFile)
            localFile
        }.getOrNull()
    }

    /** 启动批量上传所有尚未上传到 S3 的本地歌曲音频。 */
    fun startUploadPendingAudio() {
        if (bulkUploadJob?.isActive == true) return
        val cfg = configStore.config.value
        if (!cfg.isConfigured) {
            _state.update { it.copy(lastError = "请先完善 S3 连接配置") }
            return
        }
        if (cfg.wifiOnlyAudioSync && !downloader.isWifiConnected()) {
            _state.update { it.copy(lastError = "当前非 Wi-Fi 网络，已按「仅 Wi-Fi 同步音频」跳过上传") }
            return
        }

        bulkUploadJob = scope.launch {
            _state.update { it.copy(uploadingAudio = true, lastError = null, uploadCompleted = 0, uploadTotal = 0) }
            try {
                val localCache = database.loadTrackCache()
                if (localCache.isNotEmpty()) {
                    S3AudioHasher.ensureLocalHashes(
                        context = appContext,
                        database = database,
                        clipStore = clipStore,
                        cachedTracks = localCache.values,
                        onProgress = { p -> _state.update { it.copy(hashingProgress = p) } },
                    )
                }

                val pending = computePendingAudioUploads()
                if (pending.isEmpty()) {
                    _state.update {
                        it.copy(
                            uploadingAudio = false,
                            lastSyncSummary = "所有本地歌曲音频均已同步至 S3",
                            pendingAudioUploadCount = 0,
                        )
                    }
                    return@launch
                }

                val client = S3Client(cfg)
                val total = pending.size
                var uploadedCount = 0
                _state.update { it.copy(uploadTotal = total, uploadCompleted = 0) }
                S3SyncForegroundService.updateProgress(
                    appContext,
                    title = "正在上传歌曲音频至 S3",
                    message = "0 / $total",
                    progress = 0,
                    max = total,
                )

                for ((cached, audioHash) in pending) {
                    currentCoroutineContext().ensureActive()
                    if (configStore.config.value.wifiOnlyAudioSync && !downloader.isWifiConnected()) {
                        throw IOException("已离开 Wi-Fi 网络，暂停音频上传")
                    }
                    val track = cached.track
                    val ext = track.extension.ifBlank { "flac" }
                    val objectKey = cfg.objectKey(S3StoragePaths.audioObjectRelativeKey(audioHash, ext))
                    _state.update { it.copy(currentUploadTitle = track.title) }
                    S3SyncForegroundService.updateProgress(
                        appContext,
                        title = "正在上传：${track.title}",
                        message = "$uploadedCount / $total",
                        progress = uploadedCount,
                        max = total,
                    )

                    // 内容寻址去重：先 HEAD 检查桶中是否已有相同 audio_hash 对象
                    val head = client.headObject(objectKey)
                    if (!head.exists || (cached.fileSize > 0L && head.contentLength != cached.fileSize)) {
                        val contentLength = resolveUriLength(track.uri, cached.fileSize)
                        client.putObjectStream(
                            objectKey = objectKey,
                            contentLength = contentLength,
                            contentType = mimeForExt(ext),
                            openStream = {
                                appContext.contentResolver.openInputStream(track.uri)
                                    ?: throw IOException("无法打开本地音频流: ${track.title}")
                            },
                        )
                    }

                    // 先确保 cloud_tracks 中存在记录，再标记 audio_uploaded = 1
                    val now = System.currentTimeMillis()
                    val existingCloud = database.getCloudTrack(audioHash)
                    if (existingCloud == null) {
                        database.upsertCloudTracks(
                            listOf(
                                CloudTrackRecord(
                                    audioHash = audioHash,
                                    title = track.title,
                                    artist = track.artist,
                                    album = track.album,
                                    durationMs = track.durationMs,
                                    quality = track.quality,
                                    bitrateKbps = track.bitrateKbps,
                                    bitDepth = track.bitDepth,
                                    sampleRateHz = track.sampleRateHz,
                                    channelCount = track.channelCount,
                                    fileSize = cached.fileSize,
                                    ext = ext,
                                    mime = mimeForExt(ext),
                                    audioObjectKey = objectKey,
                                    audioUploaded = true,
                                    updatedAt = now,
                                    deletedAt = null,
                                ),
                            ),
                        )
                    } else {
                        database.markCloudTrackAudioUploaded(audioHash, objectKey, cached.fileSize)
                    }

                    uploadedCount++
                    _state.update { it.copy(uploadCompleted = uploadedCount) }
                }

                // 音频上传完成后提交一次 manifest.json，让另一台设备可见
                syncMetadataNow()
                _state.update {
                    it.copy(
                        uploadingAudio = false,
                        currentUploadTitle = null,
                        lastSyncSummary = "音频上传完成：共处理 $uploadedCount 首",
                    )
                }
            } catch (_: CancellationException) {
                _state.update { it.copy(uploadingAudio = false, currentUploadTitle = null) }
            } catch (e: Exception) {
                Log.w(TAG, "批量上传音频失败: ${e.message}", e)
                _state.update {
                    it.copy(
                        uploadingAudio = false,
                        currentUploadTitle = null,
                        lastError = e.message ?: e.javaClass.simpleName,
                    )
                }
            } finally {
                S3SyncForegroundService.stop(appContext)
                refreshStorageCounters()
            }
        }
    }

    /** 批量下载全部云端缺失音频（遵守仅 Wi-Fi 设置）。 */
    fun startDownloadAllMissingAudio() {
        if (bulkDownloadJob?.isActive == true) return
        val cfg = configStore.config.value
        if (!cfg.isConfigured) {
            _state.update { it.copy(lastError = "请先完善 S3 连接配置") }
            return
        }
        if (cfg.wifiOnlyAudioSync && !downloader.isWifiConnected()) {
            _state.update { it.copy(lastError = "当前非 Wi-Fi 网络，已按「仅 Wi-Fi 同步音频」跳过批量下载") }
            return
        }

        bulkDownloadJob = scope.launch {
            _state.update { it.copy(downloadingAudio = true, lastError = null) }
            try {
                val snap = mergedLibrary.buildMergedLibrary(downloads = downloader.downloads.value)
                val cloudOnlyTracks = snap.tracks.filter { it.isCloudOnly && !it.audioHash.isNullOrBlank() }
                val total = cloudOnlyTracks.size
                if (total == 0) {
                    _state.update {
                        it.copy(downloadingAudio = false, lastSyncSummary = "本机已包含全部云端歌曲音频")
                    }
                    return@launch
                }
                S3SyncForegroundService.updateProgress(
                    appContext,
                    title = "正在下载云端歌曲音频",
                    message = "共 $total 首",
                    progress = 0,
                    max = total,
                )
                cloudOnlyTracks.forEachIndexed { idx, track ->
                    currentCoroutineContext().ensureActive()
                    val hash = track.audioHash ?: return@forEachIndexed
                    S3SyncForegroundService.updateProgress(
                        appContext,
                        title = "正在下载：${track.title}",
                        message = "${idx + 1} / $total",
                        progress = idx,
                        max = total,
                    )
                    downloader.ensureFullDownload(hash, bypassWifiCheck = false)
                }
                _state.update { it.copy(downloadingAudio = false) }
            } catch (_: CancellationException) {
                _state.update { it.copy(downloadingAudio = false) }
            } catch (e: Exception) {
                _state.update { it.copy(downloadingAudio = false, lastError = e.message) }
            } finally {
                S3SyncForegroundService.stop(appContext)
            }
        }
    }

    fun cancelBulkOperations() {
        bulkUploadJob?.cancel()
        bulkUploadJob = null
        bulkDownloadJob?.cancel()
        bulkDownloadJob = null
        _state.update { it.copy(uploadingAudio = false, downloadingAudio = false, currentUploadTitle = null) }
        S3SyncForegroundService.stop(appContext)
    }

    /** 仅清理本机 S3 已下载音频目录（保留云端与所有元数据），曲目自动恢复为 CLOUD_ONLY。 */
    suspend fun clearAllLocalS3Audio(): Int = withContext(Dispatchers.IO) {
        downloader.cancelAllDownloads()
        val count = S3StoragePaths.clearAllLocalDownloadedAudio(appContext)
        database.deleteAllS3ManagedLocalLinks()
        refreshStorageCounters()
        onLibraryDataChanged()
        count
    }

    /**
     * 删除选项 A：仅删本机音频（保留云端条目，不写云端墓碑）。
     * 删除本机 `QYMusicS3` 文件（若为 SAF 文件也执行 SAF 删除），清除本地映射，后续可重新边听边下。
     */
    suspend fun deleteTrackLocalOnly(track: Track): Result<Boolean> = withContext(Dispatchers.IO) {
        runCatching {
            val hash = track.audioHash
            if (hash != null) {
                downloader.cancelDownload(hash)
                S3StreamCache.remove(appContext, s3TrackId(hash))
                // 1. 删除 QYMusicS3 目录内对应的音频文件
                database.getLocalAudioLinksByHash(hash)
                    .filter { it.sourceType == LocalAudioLink.SOURCE_S3_MANAGED }
                    .forEach { link ->
                        runCatching {
                            val uri = Uri.parse(link.localUri)
                            if (uri.scheme == "file") uri.path?.let(::File)?.delete()
                        }
                    }
                database.getCloudTrack(hash)?.let { cloud ->
                    runCatching {
                        S3StoragePaths.audioTargetFile(appContext, hash, cloud.ext).delete()
                    }
                }
                database.deleteLocalAudioLinksByHashAndSource(hash, LocalAudioLink.SOURCE_S3_MANAGED)
            }
            // 2. 若当前条目本身是 SAF 文件，也删除本机 SAF 文件并移出本地映射
            if (track.uri.scheme == "content") {
                val deleted = runCatching {
                    DocumentsContract.deleteDocument(appContext.contentResolver, track.uri)
                }.getOrDefault(false)
                if (deleted) {
                    track.lyricUri?.let { lyricUri ->
                        runCatching { DocumentsContract.deleteDocument(appContext.contentResolver, lyricUri) }
                    }
                    database.deleteLocalAudioLinkByUri(track.id)
                }
            } else if (track.uri.scheme == "file") {
                runCatching { track.uri.path?.let(::File)?.delete() }
                database.deleteLocalAudioLinkByUri(track.uri.toString())
            }
            refreshStorageCounters()
            onLibraryDataChanged()
            true
        }
    }

    /**
     * 删除选项 B：同时从云端删除（严格两阶段顺序，防另一台手机读到 404 悬挂引用）：
     * 1. 先写 `cloud_tracks.deleted_at` 墓碑并条件提交 `manifest.json` 成功；
     * 2. 提交成功后再异步删除 S3 上对应的 `audio/`、`assets/covers/`、`assets/lyrics/` 对象并删除本机文件。
     */
    suspend fun deleteTrackFromCloudAndLocal(track: Track): Result<Boolean> = withContext(Dispatchers.IO) {
        val hash = track.audioHash
            ?: return@withContext Result.failure(IllegalStateException("该歌曲缺少内容指纹，无法从云端删除"))
        val cfg = configStore.config.value
        val validation = cfg.validate()
        if (validation != null) {
            return@withContext Result.failure(IllegalStateException("云端删除需要有效 S3 配置：$validation"))
        }

        val cloud = database.getCloudTrack(hash)
        val keysToDelete = listOfNotNull(
            cloud?.audioObjectKey?.takeIf { it.isNotBlank() }
                ?: cfg.objectKey(S3StoragePaths.audioObjectRelativeKey(hash, track.extension.ifBlank { "flac" })),
            cloud?.coverObjectKey?.takeIf { it.isNotBlank() }
                ?: cfg.objectKey(S3StoragePaths.coverObjectRelativeKey(hash)),
            cloud?.lyricObjectKey?.takeIf { it.isNotBlank() }
                ?: cfg.objectKey(S3StoragePaths.lyricObjectRelativeKey(hash)),
        )

        // 第一阶段：写入本地墓碑并先条件提交 manifest.json
        val now = System.currentTimeMillis()
        database.markCloudTrackDeleted(hash, now)
        val syncResult = syncMetadataNow()
        if (syncResult.isFailure) {
            return@withContext Result.failure(
                syncResult.exceptionOrNull() ?: IOException("条件提交删除墓碑失败"),
            )
        }

        // 第二阶段：manifest.json 提交成功后，登记待删对象 outbox 并异步删除远端对象 + 本机文件
        keysToDelete.forEach { key ->
            database.enqueueOutboxTask(SyncOutboxTask.TYPE_DELETE_CLOUD_OBJECTS, key)
        }
        deleteTrackLocalOnly(track)
        runCatching { S3StoragePaths.coverCacheFile(appContext, hash).delete() }
        runCatching { S3StoragePaths.lyricCacheFile(appContext, hash).delete() }

        scope.launch {
            drainDeleteOutbox(S3Client(cfg))
        }
        Result.success(true)
    }

    private suspend fun drainDeleteOutbox(client: S3Client) {
        val tasks = database.getOutboxTasks(SyncOutboxTask.TYPE_DELETE_CLOUD_OBJECTS)
        for (task in tasks) {
            runCatching {
                client.deleteObject(task.entityKey)
            }.onSuccess {
                database.removeOutboxTask(task.taskType, task.entityKey)
            }.onFailure { err ->
                database.recordOutboxError(task.id, err.message)
            }
        }
    }

    private fun computePendingAudioUploads(): List<Pair<CachedTrack, String>> {
        val localCache = database.loadTrackCache()
        val links = database.getAllLocalAudioLinks()
            .filter { it.sourceType == LocalAudioLink.SOURCE_SAF }
            .associateBy { it.localUri }
        val cloudByHash = database.getAllCloudTracks(includeDeleted = true).associateBy { it.audioHash }

        val pending = mutableListOf<Pair<CachedTrack, String>>()
        val seenHashes = hashSetOf<String>()
        localCache.values.forEach { cached ->
            val hash = links[cached.track.id]?.audioHash ?: return@forEach
            if (!seenHashes.add(hash)) return@forEach
            val cloud = cloudByHash[hash]
            if (cloud == null || !cloud.audioUploaded || cloud.deletedAt != null) {
                pending += cached to hash
            }
        }
        return pending
    }

    private suspend fun prepareAndUploadLocalAssets(
        cfg: S3Config,
        client: S3Client,
        localCache: Map<String, CachedTrack>,
    ): Map<String, Pair<String?, String?>> {
        val links = database.getAllLocalAudioLinks()
            .filter { it.sourceType == LocalAudioLink.SOURCE_SAF }
            .associateBy { it.localUri }
        val existingCloud = database.getAllCloudTracks(includeDeleted = true).associateBy { it.audioHash }
        val result = linkedMapOf<String, Pair<String?, String?>>()

        for (cached in localCache.values) {
            currentCoroutineContext().ensureActive()
            val hash = links[cached.track.id]?.audioHash ?: continue
            val existing = existingCloud[hash]
            var coverKey = existing?.coverObjectKey
            var lyricKey = existing?.lyricObjectKey

            // 1. 提取并上传压缩封面缩略图（≤512px JPEG）
            if (coverKey.isNullOrBlank()) {
                val targetCoverKey = cfg.objectKey(S3StoragePaths.coverObjectRelativeKey(hash))
                val coverBytes = extractCompressedCoverJpeg(cached.track)
                if (coverBytes != null && coverBytes.isNotEmpty()) {
                    val localCover = S3StoragePaths.coverCacheFile(appContext, hash)
                    runCatching { localCover.writeBytes(coverBytes) }
                    val put = runCatching {
                        client.putObjectBytes(targetCoverKey, coverBytes, "image/jpeg")
                    }.getOrNull()
                    if (put?.isSuccess == true) {
                        coverKey = targetCoverKey
                    }
                }
            }

            // 2. 提取并上传轻量 UTF-8 .lrc 歌词
            if (lyricKey.isNullOrBlank()) {
                val targetLyricKey = cfg.objectKey(S3StoragePaths.lyricObjectRelativeKey(hash))
                val lrcText = runCatching { lyricsRepository.load(cached.track)?.rawText }.getOrNull()
                if (!lrcText.isNullOrBlank()) {
                    val lrcBytes = lrcText.toByteArray(StandardCharsets.UTF_8)
                    val localLrc = S3StoragePaths.lyricCacheFile(appContext, hash)
                    runCatching { localLrc.writeBytes(lrcBytes) }
                    val put = runCatching {
                        client.putObjectBytes(targetLyricKey, lrcBytes, "text/plain; charset=utf-8")
                    }.getOrNull()
                    if (put?.isSuccess == true) {
                        lyricKey = targetLyricKey
                    }
                }
            }

            if (coverKey != null || lyricKey != null) {
                result[hash] = coverKey to lyricKey
            }
        }
        return result
    }

    private fun buildLocalCatalogEntries(
        cfg: S3Config,
        deviceId: String,
        localCache: Map<String, CachedTrack>,
        uploadedAssets: Map<String, Pair<String?, String?>>,
    ): List<S3CatalogEntry> {
        val byHash = linkedMapOf<String, S3CatalogEntry>()
        database.getAllCloudTracks(includeDeleted = true).forEach { rec ->
            byHash[rec.audioHash] = S3CatalogEntry.fromCloudTrackRecord(rec, deviceId)
        }
        val links = database.getAllLocalAudioLinks()
            .filter { it.sourceType == LocalAudioLink.SOURCE_SAF }
            .associateBy { it.localUri }

        localCache.values.forEach { cached ->
            val hash = links[cached.track.id]?.audioHash ?: return@forEach
            val existing = byHash[hash]
            val track = cached.track
            val ext = track.extension.ifBlank { "flac" }
            val assets = uploadedAssets[hash]
            if (existing == null) {
                byHash[hash] = S3CatalogEntry(
                    audioHash = hash,
                    title = track.title,
                    artist = track.artist,
                    album = track.album,
                    durationMs = track.durationMs,
                    quality = track.quality,
                    bitrateKbps = track.bitrateKbps,
                    bitDepth = track.bitDepth,
                    sampleRateHz = track.sampleRateHz,
                    channelCount = track.channelCount,
                    fileSize = cached.fileSize,
                    ext = ext,
                    mime = mimeForExt(ext),
                    audioObjectKey = cfg.objectKey(S3StoragePaths.audioObjectRelativeKey(hash, ext)),
                    coverObjectKey = assets?.first,
                    lyricObjectKey = assets?.second,
                    audioUploaded = false,
                    updatedAt = cached.modifiedAt.takeIf { it > 0L } ?: System.currentTimeMillis(),
                    updatedBy = deviceId,
                    deletedAt = null,
                )
            } else if (existing.deletedAt == null) {
                byHash[hash] = existing.copy(
                    coverObjectKey = existing.coverObjectKey ?: assets?.first,
                    lyricObjectKey = existing.lyricObjectKey ?: assets?.second,
                    updatedBy = deviceId,
                )
            }
        }
        return byHash.values.toList()
    }

    private fun applyMergedClipsToStore(bundle: S3ClipsBundle) {
        val localTracksByHash = database.getAllLocalAudioLinks()
            .filter { it.sourceType == LocalAudioLink.SOURCE_SAF }
            .associate { it.audioHash to it.localUri }

        val mergedClips = bundle.clips.map { c ->
            MusicClip(
                id = c.syncUuid,
                trackId = localTracksByHash[c.audioHash] ?: s3TrackId(c.audioHash),
                name = c.name,
                type = c.type,
                tag = c.tag,
                startMs = c.startMs,
                endMs = c.endMs,
                createdAtMs = c.createdAtMs,
                syncUuid = c.syncUuid,
                audioHash = c.audioHash,
                updatedAtMs = c.updatedAt,
                deletedAtMs = c.deletedAt,
            )
        }
        val mergedRules = bundle.rules.map { r ->
            ClipPlaybackRule(
                id = r.syncUuid,
                name = r.name,
                query = r.query,
                types = r.types,
                tags = r.tags,
                requireAll = r.requireAll,
                createdAtMs = r.createdAtMs,
                syncUuid = r.syncUuid,
                updatedAtMs = r.updatedAt,
                deletedAtMs = r.deletedAt,
            )
        }
        clipStore.replaceAll(mergedClips)
        clipStore.replaceAllRules(mergedRules)
    }

    private fun extractCompressedCoverJpeg(track: Track): ByteArray? {
        val retriever = MediaMetadataRetriever()
        val raw = try {
            retriever.setDataSource(appContext, track.uri)
            retriever.embeddedPicture
        } catch (_: Exception) {
            null
        } finally {
            runCatching { retriever.release() }
        } ?: return null

        val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        BitmapFactory.decodeByteArray(raw, 0, raw.size, bounds)
        val maxSide = maxOf(bounds.outWidth, bounds.outHeight)
        if (maxSide <= 0) return null
        var sample = 1
        while (maxSide / (sample * 2) >= COVER_MAX_EDGE_PX) {
            sample *= 2
        }
        val decoded = BitmapFactory.decodeByteArray(
            raw,
            0,
            raw.size,
            BitmapFactory.Options().apply { inSampleSize = sample },
        ) ?: return null

        val scaled = if (maxOf(decoded.width, decoded.height) > COVER_MAX_EDGE_PX) {
            val scale = COVER_MAX_EDGE_PX.toFloat() / maxOf(decoded.width, decoded.height).toFloat()
            Bitmap.createScaledBitmap(
                decoded,
                (decoded.width * scale).toInt().coerceAtLeast(1),
                (decoded.height * scale).toInt().coerceAtLeast(1),
                true,
            )
        } else {
            decoded
        }
        val out = ByteArrayOutputStream()
        scaled.compress(Bitmap.CompressFormat.JPEG, COVER_JPEG_QUALITY, out)
        if (scaled !== decoded) scaled.recycle()
        decoded.recycle()
        return out.toByteArray()
    }

    private fun resolveUriLength(uri: Uri, cachedSize: Long): Long {
        if (cachedSize > 0L) return cachedSize
        return runCatching {
            appContext.contentResolver.openAssetFileDescriptor(uri, "r")?.use { it.length }
        }.getOrNull()?.takeIf { it > 0L } ?: 0L
    }

    private fun mimeForExt(ext: String): String = when (ext.lowercase()) {
        "mp3" -> "audio/mpeg"
        "flac" -> "audio/flac"
        "m4a", "mp4" -> "audio/mp4"
        "ogg", "opus" -> "audio/ogg"
        "wav" -> "audio/wav"
        "aac" -> "audio/aac"
        else -> "application/octet-stream"
    }

    private companion object {
        const val TAG = "QYS3Sync"
        const val COVER_MAX_EDGE_PX = 512
        const val COVER_JPEG_QUALITY = 84
        const val HISTORY_LIMIT_PER_DEVICE = 2000
    }
}
