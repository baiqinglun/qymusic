package com.qymusic.player.data

import android.content.ContentValues
import android.content.Context
import android.database.sqlite.SQLiteDatabase
import android.database.sqlite.SQLiteOpenHelper
import android.net.Uri
import java.util.UUID

data class PlaybackSummary(
    val totalPlays: Long = 0L,
    val totalListenedMs: Long = 0L,
    val trackCount: Int = 0,
)

data class TrackPlaybackStats(
    val trackId: String,
    val title: String,
    val artist: String,
    val playCount: Long,
    val listenedMs: Long,
    val lastPlayedAt: Long,
)

/** 一条播放历史，用于统计页的热力图聚合。 */
data class PlayHistoryEntry(
    val startedAt: Long,
    val listenedMs: Long,
)

/** 一次播放会话（最近播放列表用）。 */
data class PlaySessionRow(
    val trackId: String,
    val startedAtMs: Long,
    val listenedMs: Long,
)

/** 用户对某首歌发表的本地评论；parentId 为空是顶级评论，否则是对某条评论的回复。 */
data class TrackComment(
    val id: Long,
    val trackId: String,
    val text: String,
    val emoji: String?,
    val createdAtMs: Long,
    val parentId: Long? = null,
)

data class UserPlaylist(
    val id: Long,
    val name: String,
    val trackIds: List<String>,
    /** 用户自定义封面（图片 URI 字符串），为空时用第一首歌的封面或默认封面。 */
    val coverUri: String? = null,
    val syncUuid: String = "",
)

/**
 * 进程级线程安全 SQLite 单例（WAL + 外键约束，schema v7）。
 * 同步引擎、PlaybackService 与 MusicViewModel 共用同一实例，避免多实例写锁冲突。
 */
class QYMusicDatabase private constructor(context: Context) : SQLiteOpenHelper(
    context.applicationContext,
    DATABASE_NAME,
    null,
    DATABASE_VERSION,
) {
    override fun onConfigure(db: SQLiteDatabase) {
        super.onConfigure(db)
        db.enableWriteAheadLogging()
        db.setForeignKeyConstraintsEnabled(true)
    }

    override fun onCreate(db: SQLiteDatabase) {
        db.execSQL(
            """
            CREATE TABLE $TABLE_TRACK_STATS (
                track_id TEXT PRIMARY KEY,
                title TEXT NOT NULL,
                artist TEXT NOT NULL,
                play_count INTEGER NOT NULL DEFAULT 0,
                listened_ms INTEGER NOT NULL DEFAULT 0,
                last_played_at INTEGER NOT NULL DEFAULT 0,
                audio_hash TEXT,
                updated_at INTEGER NOT NULL DEFAULT 0
            )
            """.trimIndent(),
        )
        db.execSQL(
            """
            CREATE TABLE $TABLE_PLAY_HISTORY (
                id INTEGER PRIMARY KEY AUTOINCREMENT,
                track_id TEXT NOT NULL,
                started_at INTEGER NOT NULL,
                listened_ms INTEGER NOT NULL DEFAULT 0,
                sync_uuid TEXT,
                audio_hash TEXT,
                device_id TEXT
            )
            """.trimIndent(),
        )
        db.execSQL(
            """
            CREATE TABLE $TABLE_PLAYLISTS (
                id INTEGER PRIMARY KEY AUTOINCREMENT,
                name TEXT NOT NULL,
                cover_uri TEXT,
                created_at INTEGER NOT NULL,
                sync_uuid TEXT,
                updated_at INTEGER NOT NULL DEFAULT 0,
                deleted_at INTEGER
            )
            """.trimIndent(),
        )
        db.execSQL(
            """
            CREATE TABLE $TABLE_PLAYLIST_TRACKS (
                playlist_id INTEGER NOT NULL,
                track_id TEXT NOT NULL,
                position INTEGER NOT NULL,
                audio_hash TEXT,
                PRIMARY KEY (playlist_id, track_id)
            )
            """.trimIndent(),
        )
        db.execSQL(
            "CREATE INDEX idx_play_history_started_at ON $TABLE_PLAY_HISTORY(started_at)",
        )
        createLyricOffsetsTable(db)
        createTrackCacheTable(db)
        createTrackCommentsTable(db)
        createS3Tables(db)
        ensureV7IndexesAndDefaults(db)
    }

    override fun onUpgrade(db: SQLiteDatabase, oldVersion: Int, newVersion: Int) {
        // 只做增量迁移，避免升级时丢掉用户的歌单和播放统计。
        if (oldVersion < 2) {
            addColumnIfMissing(db, TABLE_PLAYLISTS, COLUMN_COVER_URI, "TEXT")
        }
        if (oldVersion < 3) {
            createTrackCacheTable(db)
        }
        if (oldVersion < 4) {
            createLyricOffsetsTable(db)
        }
        if (oldVersion < 5) {
            createTrackCommentsTable(db)
        }
        if (oldVersion < 6) {
            addColumnIfMissing(db, TABLE_TRACK_COMMENTS, "parent_id", "INTEGER")
        }
        if (oldVersion < 7) {
            migrateToV7(db)
        }
    }

    private fun migrateToV7(db: SQLiteDatabase) {
        createS3Tables(db)
        addColumnIfMissing(db, TABLE_PLAYLISTS, COLUMN_SYNC_UUID, "TEXT")
        addColumnIfMissing(db, TABLE_PLAYLISTS, COLUMN_UPDATED_AT, "INTEGER NOT NULL DEFAULT 0")
        addColumnIfMissing(db, TABLE_PLAYLISTS, COLUMN_DELETED_AT, "INTEGER")

        addColumnIfMissing(db, TABLE_PLAYLIST_TRACKS, COLUMN_AUDIO_HASH, "TEXT")

        addColumnIfMissing(db, TABLE_TRACK_STATS, COLUMN_AUDIO_HASH, "TEXT")
        addColumnIfMissing(db, TABLE_TRACK_STATS, COLUMN_UPDATED_AT, "INTEGER NOT NULL DEFAULT 0")

        addColumnIfMissing(db, TABLE_PLAY_HISTORY, COLUMN_SYNC_UUID, "TEXT")
        addColumnIfMissing(db, TABLE_PLAY_HISTORY, COLUMN_AUDIO_HASH, "TEXT")
        addColumnIfMissing(db, TABLE_PLAY_HISTORY, COLUMN_DEVICE_ID, "TEXT")

        addColumnIfMissing(db, TABLE_LYRIC_OFFSETS, COLUMN_AUDIO_HASH, "TEXT")
        addColumnIfMissing(db, TABLE_LYRIC_OFFSETS, COLUMN_UPDATED_AT, "INTEGER NOT NULL DEFAULT 0")

        addColumnIfMissing(db, TABLE_TRACK_COMMENTS, COLUMN_SYNC_UUID, "TEXT")
        addColumnIfMissing(db, TABLE_TRACK_COMMENTS, COLUMN_PARENT_UUID, "TEXT")
        addColumnIfMissing(db, TABLE_TRACK_COMMENTS, COLUMN_AUDIO_HASH, "TEXT")
        addColumnIfMissing(db, TABLE_TRACK_COMMENTS, COLUMN_UPDATED_AT, "INTEGER NOT NULL DEFAULT 0")
        addColumnIfMissing(db, TABLE_TRACK_COMMENTS, COLUMN_DELETED_AT, "INTEGER")

        ensureV7IndexesAndDefaults(db)
    }

    private fun ensureV7IndexesAndDefaults(db: SQLiteDatabase) {
        val deviceId = getOrCreateDeviceIdInternal(db)
        val now = System.currentTimeMillis()

        // 回填歌单 sync_uuid 与 updated_at
        val playlistIds = mutableListOf<Pair<Long, Long>>()
        db.rawQuery(
            "SELECT id, created_at FROM $TABLE_PLAYLISTS WHERE sync_uuid IS NULL OR sync_uuid = ''",
            null,
        ).use { cursor ->
            while (cursor.moveToNext()) {
                playlistIds += cursor.getLong(0) to cursor.getLong(1)
            }
        }
        playlistIds.forEach { (id, createdAt) ->
            db.update(
                TABLE_PLAYLISTS,
                ContentValues().apply {
                    put(COLUMN_SYNC_UUID, UUID.randomUUID().toString())
                    put(COLUMN_UPDATED_AT, if (createdAt > 0L) createdAt else now)
                },
                "$COLUMN_ID = ?",
                arrayOf(id.toString()),
            )
        }
        db.execSQL("UPDATE $TABLE_PLAYLISTS SET updated_at = created_at WHERE updated_at = 0")

        // 回填播放历史 sync_uuid 与 device_id
        val historyIds = mutableListOf<Long>()
        db.rawQuery(
            "SELECT id FROM $TABLE_PLAY_HISTORY WHERE sync_uuid IS NULL OR sync_uuid = ''",
            null,
        ).use { cursor ->
            while (cursor.moveToNext()) {
                historyIds += cursor.getLong(0)
            }
        }
        historyIds.forEach { id ->
            db.update(
                TABLE_PLAY_HISTORY,
                ContentValues().apply {
                    put(COLUMN_SYNC_UUID, UUID.randomUUID().toString())
                    put(COLUMN_DEVICE_ID, deviceId)
                },
                "$COLUMN_ID = ?",
                arrayOf(id.toString()),
            )
        }
        db.execSQL(
            "UPDATE $TABLE_PLAY_HISTORY SET device_id = ? WHERE device_id IS NULL OR device_id = ''",
            arrayOf(deviceId),
        )

        // 回填评论 sync_uuid 与 parent_uuid
        val commentIds = mutableListOf<Pair<Long, Long>>()
        db.rawQuery(
            "SELECT id, created_at FROM $TABLE_TRACK_COMMENTS WHERE sync_uuid IS NULL OR sync_uuid = ''",
            null,
        ).use { cursor ->
            while (cursor.moveToNext()) {
                commentIds += cursor.getLong(0) to cursor.getLong(1)
            }
        }
        commentIds.forEach { (id, createdAt) ->
            db.update(
                TABLE_TRACK_COMMENTS,
                ContentValues().apply {
                    put(COLUMN_SYNC_UUID, UUID.randomUUID().toString())
                    put(COLUMN_UPDATED_AT, if (createdAt > 0L) createdAt else now)
                },
                "$COLUMN_ID = ?",
                arrayOf(id.toString()),
            )
        }
        db.execSQL(
            """
            UPDATE $TABLE_TRACK_COMMENTS
            SET parent_uuid = (
                SELECT p.sync_uuid FROM $TABLE_TRACK_COMMENTS p
                WHERE p.id = $TABLE_TRACK_COMMENTS.parent_id
            )
            WHERE parent_id IS NOT NULL AND (parent_uuid IS NULL OR parent_uuid = '')
            """.trimIndent(),
        )
        db.execSQL("UPDATE $TABLE_TRACK_COMMENTS SET updated_at = created_at WHERE updated_at = 0")

        db.execSQL(
            "CREATE UNIQUE INDEX IF NOT EXISTS idx_playlists_sync_uuid ON $TABLE_PLAYLISTS(sync_uuid)",
        )
        db.execSQL(
            "CREATE UNIQUE INDEX IF NOT EXISTS idx_play_history_sync_uuid ON $TABLE_PLAY_HISTORY(sync_uuid)",
        )
        db.execSQL(
            "CREATE UNIQUE INDEX IF NOT EXISTS idx_track_comments_sync_uuid ON $TABLE_TRACK_COMMENTS(sync_uuid)",
        )
        db.execSQL(
            "CREATE INDEX IF NOT EXISTS idx_local_audio_links_hash ON $TABLE_LOCAL_AUDIO_LINKS(audio_hash)",
        )
        db.execSQL(
            "CREATE UNIQUE INDEX IF NOT EXISTS idx_sync_outbox_unique ON $TABLE_SYNC_OUTBOX(task_type, entity_key)",
        )
    }

    private fun createS3Tables(db: SQLiteDatabase) {
        db.execSQL(
            """
            CREATE TABLE IF NOT EXISTS $TABLE_CLOUD_TRACKS (
                audio_hash TEXT PRIMARY KEY,
                title TEXT NOT NULL,
                artist TEXT NOT NULL DEFAULT '',
                album TEXT NOT NULL DEFAULT '',
                duration_ms INTEGER NOT NULL DEFAULT 0,
                quality TEXT NOT NULL DEFAULT '',
                bitrate_kbps INTEGER NOT NULL DEFAULT 0,
                bit_depth INTEGER NOT NULL DEFAULT 0,
                sample_rate_hz INTEGER NOT NULL DEFAULT 0,
                channel_count INTEGER NOT NULL DEFAULT 0,
                file_size INTEGER NOT NULL DEFAULT 0,
                ext TEXT NOT NULL DEFAULT '',
                mime TEXT NOT NULL DEFAULT '',
                audio_object_key TEXT NOT NULL DEFAULT '',
                cover_object_key TEXT,
                lyric_object_key TEXT,
                audio_uploaded INTEGER NOT NULL DEFAULT 0,
                updated_at INTEGER NOT NULL DEFAULT 0,
                deleted_at INTEGER
            )
            """.trimIndent(),
        )
        db.execSQL(
            """
            CREATE TABLE IF NOT EXISTS $TABLE_LOCAL_AUDIO_LINKS (
                local_uri TEXT PRIMARY KEY,
                audio_hash TEXT NOT NULL,
                source_type TEXT NOT NULL,
                file_size INTEGER NOT NULL DEFAULT 0,
                modified_at INTEGER NOT NULL DEFAULT 0,
                local_state TEXT NOT NULL DEFAULT 'LOCAL',
                updated_at INTEGER NOT NULL DEFAULT 0
            )
            """.trimIndent(),
        )
        db.execSQL(
            """
            CREATE TABLE IF NOT EXISTS $TABLE_REMOTE_TRACK_STATS (
                device_id TEXT NOT NULL,
                audio_hash TEXT NOT NULL,
                title TEXT NOT NULL DEFAULT '',
                artist TEXT NOT NULL DEFAULT '',
                play_count INTEGER NOT NULL DEFAULT 0,
                listened_ms INTEGER NOT NULL DEFAULT 0,
                last_played_at INTEGER NOT NULL DEFAULT 0,
                updated_at INTEGER NOT NULL DEFAULT 0,
                PRIMARY KEY (device_id, audio_hash)
            )
            """.trimIndent(),
        )
        db.execSQL(
            """
            CREATE TABLE IF NOT EXISTS $TABLE_SYNC_STATE (
                key TEXT PRIMARY KEY,
                value TEXT
            )
            """.trimIndent(),
        )
        db.execSQL(
            """
            CREATE TABLE IF NOT EXISTS $TABLE_SYNC_OUTBOX (
                id INTEGER PRIMARY KEY AUTOINCREMENT,
                task_type TEXT NOT NULL,
                entity_key TEXT NOT NULL,
                payload TEXT,
                retry_count INTEGER NOT NULL DEFAULT 0,
                last_error TEXT,
                created_at INTEGER NOT NULL,
                updated_at INTEGER NOT NULL
            )
            """.trimIndent(),
        )
    }

    private fun createTrackCommentsTable(db: SQLiteDatabase) {
        db.execSQL(
            """
            CREATE TABLE IF NOT EXISTS $TABLE_TRACK_COMMENTS (
                id INTEGER PRIMARY KEY AUTOINCREMENT,
                track_id TEXT NOT NULL,
                text TEXT NOT NULL,
                emoji TEXT,
                created_at INTEGER NOT NULL,
                parent_id INTEGER,
                sync_uuid TEXT,
                parent_uuid TEXT,
                audio_hash TEXT,
                updated_at INTEGER NOT NULL DEFAULT 0,
                deleted_at INTEGER
            )
            """.trimIndent(),
        )
        db.execSQL(
            "CREATE INDEX IF NOT EXISTS idx_track_comments_track ON $TABLE_TRACK_COMMENTS(track_id)",
        )
    }

    private fun createLyricOffsetsTable(db: SQLiteDatabase) {
        db.execSQL(
            """
            CREATE TABLE IF NOT EXISTS $TABLE_LYRIC_OFFSETS (
                track_id TEXT PRIMARY KEY,
                offset_ms INTEGER NOT NULL DEFAULT 0,
                audio_hash TEXT,
                updated_at INTEGER NOT NULL DEFAULT 0
            )
            """.trimIndent(),
        )
    }

    private fun createTrackCacheTable(db: SQLiteDatabase) {
        db.execSQL(
            """
            CREATE TABLE IF NOT EXISTS $TABLE_TRACK_CACHE (
                track_id TEXT PRIMARY KEY,
                uri TEXT NOT NULL,
                title TEXT NOT NULL,
                artist TEXT NOT NULL,
                album TEXT NOT NULL,
                duration_ms INTEGER NOT NULL DEFAULT 0,
                folder_name TEXT NOT NULL DEFAULT '',
                relative_path TEXT NOT NULL DEFAULT '',
                lyric_uri TEXT,
                quality TEXT NOT NULL DEFAULT '',
                bitrate_kbps INTEGER NOT NULL DEFAULT 0,
                bit_depth INTEGER NOT NULL DEFAULT 0,
                sample_rate_hz INTEGER NOT NULL DEFAULT 0,
                channel_count INTEGER NOT NULL DEFAULT 0,
                file_size INTEGER NOT NULL DEFAULT 0,
                modified_at INTEGER NOT NULL DEFAULT 0
            )
            """.trimIndent(),
        )
    }

    private fun addColumnIfMissing(
        db: SQLiteDatabase,
        table: String,
        column: String,
        definition: String,
    ) {
        val existing = mutableSetOf<String>()
        db.rawQuery("PRAGMA table_info($table)", null).use { cursor ->
            val nameIdx = cursor.getColumnIndex("name")
            while (cursor.moveToNext()) {
                if (nameIdx >= 0) existing += cursor.getString(nameIdx)
            }
        }
        if (column !in existing) {
            db.execSQL("ALTER TABLE $table ADD COLUMN $column $definition")
        }
    }

    // =========================================================================
    // 同步状态 & 设备标识
    // =========================================================================

    fun getOrCreateDeviceId(): String = inTransaction { db ->
        getOrCreateDeviceIdInternal(db)
    }

    private fun getOrCreateDeviceIdInternal(db: SQLiteDatabase): String {
        db.rawQuery(
            "SELECT value FROM $TABLE_SYNC_STATE WHERE key = ?",
            arrayOf(SYNC_KEY_DEVICE_ID),
        ).use { cursor ->
            if (cursor.moveToFirst()) {
                val existing = cursor.getString(0)
                if (!existing.isNullOrBlank()) return existing
            }
        }
        val created = UUID.randomUUID().toString()
        db.insertWithOnConflict(
            TABLE_SYNC_STATE,
            null,
            ContentValues().apply {
                put("key", SYNC_KEY_DEVICE_ID)
                put("value", created)
            },
            SQLiteDatabase.CONFLICT_REPLACE,
        )
        return created
    }

    fun getSyncState(key: String): String? =
        readableDatabase.rawQuery(
            "SELECT value FROM $TABLE_SYNC_STATE WHERE key = ?",
            arrayOf(key),
        ).use { cursor ->
            if (cursor.moveToFirst()) cursor.getString(0) else null
        }

    fun setSyncState(key: String, value: String?) {
        if (value == null) {
            writableDatabase.delete(TABLE_SYNC_STATE, "key = ?", arrayOf(key))
        } else {
            writableDatabase.insertWithOnConflict(
                TABLE_SYNC_STATE,
                null,
                ContentValues().apply {
                    put("key", key)
                    put("value", value)
                },
                SQLiteDatabase.CONFLICT_REPLACE,
            )
        }
    }

    // =========================================================================
    // 播放统计与历史（支持跨设备 CRDT 求和与 sync_uuid 去重）
    // =========================================================================

    fun recordPlayStart(track: Track, startedAt: Long) {
        inTransaction { db ->
            val audioHash = resolveAudioHash(db, track.id, track.audioHash)
            val deviceId = getOrCreateDeviceIdInternal(db)
            ensureTrackStatsRow(db, track, audioHash, startedAt)
            db.execSQL(
                """
                UPDATE $TABLE_TRACK_STATS
                SET play_count = play_count + 1,
                    title = ?,
                    artist = ?,
                    last_played_at = ?,
                    audio_hash = COALESCE(audio_hash, ?),
                    updated_at = ?
                WHERE track_id = ?
                """.trimIndent(),
                arrayOf<Any?>(track.title, track.artist, startedAt, audioHash, startedAt, track.id),
            )
            db.insert(
                TABLE_PLAY_HISTORY,
                null,
                ContentValues().apply {
                    put(COLUMN_TRACK_ID, track.id)
                    put(COLUMN_STARTED_AT, startedAt)
                    put(COLUMN_LISTENED_MS, 0L)
                    put(COLUMN_SYNC_UUID, UUID.randomUUID().toString())
                    put(COLUMN_AUDIO_HASH, audioHash)
                    put(COLUMN_DEVICE_ID, deviceId)
                },
            )
        }
    }

    fun addListenedTime(track: Track, listenedMs: Long, historyStartedAt: Long?) {
        if (listenedMs <= 0L) return
        val now = System.currentTimeMillis()
        inTransaction { db ->
            val audioHash = resolveAudioHash(db, track.id, track.audioHash)
            ensureTrackStatsRow(db, track, audioHash, now)
            db.execSQL(
                """
                UPDATE $TABLE_TRACK_STATS
                SET listened_ms = listened_ms + ?,
                    title = ?,
                    artist = ?,
                    audio_hash = COALESCE(audio_hash, ?),
                    updated_at = ?
                WHERE track_id = ?
                """.trimIndent(),
                arrayOf<Any?>(listenedMs, track.title, track.artist, audioHash, now, track.id),
            )
            if (historyStartedAt != null) {
                db.execSQL(
                    """
                    UPDATE $TABLE_PLAY_HISTORY
                    SET listened_ms = listened_ms + ?
                    WHERE track_id = ? AND started_at = ?
                    """.trimIndent(),
                    arrayOf<Any?>(listenedMs, track.id, historyStartedAt),
                )
            }
        }
    }

    /** 汇总统计：本机 track_stats + 其他设备 remote_track_stats 按 audio_hash CRDT 求和。 */
    fun getPlaybackSummary(): PlaybackSummary {
        val merged = getTrackStats()
        return PlaybackSummary(
            trackCount = merged.size,
            totalPlays = merged.sumOf { it.playCount },
            totalListenedMs = merged.sumOf { it.listenedMs },
        )
    }

    /** 各曲目播放统计：合并本机与其他设备分片（play_count/listened_ms 求和，last_played_at 取最大）。 */
    fun getTrackStats(): List<TrackPlaybackStats> {
        val selfDeviceId = getSyncState(SYNC_KEY_DEVICE_ID).orEmpty()
        val aggregated = LinkedHashMap<String, TrackPlaybackStats>()
        val db = readableDatabase

        // 1. 本机统计
        db.rawQuery(
            """
            SELECT track_id, title, artist, play_count, listened_ms, last_played_at, audio_hash
            FROM $TABLE_TRACK_STATS
            WHERE play_count > 0 OR listened_ms > 0
            """.trimIndent(),
            null,
        ).use { cursor ->
            while (cursor.moveToNext()) {
                val trackId = cursor.getString(0)
                val title = cursor.getString(1)
                val artist = cursor.getString(2)
                val playCount = cursor.getLong(3)
                val listenedMs = cursor.getLong(4)
                val lastPlayedAt = cursor.getLong(5)
                val audioHash = cursor.getString(6)?.takeIf { it.isNotBlank() }
                    ?: extractS3AudioHash(trackId)
                val key = audioHash ?: trackId
                val existing = aggregated[key]
                aggregated[key] = if (existing == null) {
                    TrackPlaybackStats(
                        trackId = trackId,
                        title = title,
                        artist = artist,
                        playCount = playCount,
                        listenedMs = listenedMs,
                        lastPlayedAt = lastPlayedAt,
                    )
                } else {
                    existing.copy(
                        title = existing.title.ifBlank { title },
                        artist = existing.artist.ifBlank { artist },
                        playCount = existing.playCount + playCount,
                        listenedMs = existing.listenedMs + listenedMs,
                        lastPlayedAt = maxOf(existing.lastPlayedAt, lastPlayedAt),
                    )
                }
            }
        }

        // 2. 累加其他设备分片
        val hashToLocalUri = getPreferredLocalUriByHash(db)
        db.rawQuery(
            """
            SELECT device_id, audio_hash, title, artist, play_count, listened_ms, last_played_at
            FROM $TABLE_REMOTE_TRACK_STATS
            WHERE device_id != ? AND (play_count > 0 OR listened_ms > 0)
            """.trimIndent(),
            arrayOf(selfDeviceId),
        ).use { cursor ->
            while (cursor.moveToNext()) {
                val audioHash = cursor.getString(1)
                val title = cursor.getString(2)
                val artist = cursor.getString(3)
                val playCount = cursor.getLong(4)
                val listenedMs = cursor.getLong(5)
                val lastPlayedAt = cursor.getLong(6)
                val existing = aggregated[audioHash]
                aggregated[audioHash] = if (existing == null) {
                    TrackPlaybackStats(
                        trackId = hashToLocalUri[audioHash] ?: s3TrackId(audioHash),
                        title = title,
                        artist = artist,
                        playCount = playCount,
                        listenedMs = listenedMs,
                        lastPlayedAt = lastPlayedAt,
                    )
                } else {
                    existing.copy(
                        title = existing.title.ifBlank { title },
                        artist = existing.artist.ifBlank { artist },
                        playCount = existing.playCount + playCount,
                        listenedMs = existing.listenedMs + listenedMs,
                        lastPlayedAt = maxOf(existing.lastPlayedAt, lastPlayedAt),
                    )
                }
            }
        }

        return aggregated.values.sortedWith(
            compareByDescending<TrackPlaybackStats> { it.lastPlayedAt }
                .thenByDescending { it.playCount },
        )
    }

    /** 时间区间 [sinceMs, untilMs) 内的播放次数与总时长。 */
    fun getRangeSummary(sinceMs: Long, untilMs: Long = Long.MAX_VALUE): PlaybackSummary {
        readableDatabase.rawQuery(
            """
            SELECT COUNT(*), COALESCE(SUM(listened_ms), 0)
            FROM $TABLE_PLAY_HISTORY
            WHERE started_at >= ? AND started_at < ?
            """.trimIndent(),
            arrayOf(sinceMs.toString(), untilMs.toString()),
        ).use { cursor ->
            if (!cursor.moveToFirst()) return PlaybackSummary()
            return PlaybackSummary(
                totalPlays = cursor.getLong(0),
                totalListenedMs = cursor.getLong(1),
            )
        }
    }

    /** 最近播放：按开始时间倒序的播放会话（每个会话一行）。 */
    fun getRecentPlaySessions(limit: Int = 60): List<PlaySessionRow> {
        val result = mutableListOf<PlaySessionRow>()
        readableDatabase.rawQuery(
            """
            SELECT track_id, started_at, listened_ms
            FROM $TABLE_PLAY_HISTORY
            ORDER BY started_at DESC
            LIMIT ?
            """.trimIndent(),
            arrayOf(limit.toString()),
        ).use { cursor ->
            while (cursor.moveToNext()) {
                result += PlaySessionRow(
                    trackId = cursor.getString(0),
                    startedAtMs = cursor.getLong(1),
                    listenedMs = cursor.getLong(2),
                )
            }
        }
        return result
    }

    /** 时间区间 [sinceMs, untilMs) 内的播放历史，用于按小时/天/月聚合热力图。 */
    fun getRangeHistory(sinceMs: Long, untilMs: Long = Long.MAX_VALUE): List<PlayHistoryEntry> {
        val result = mutableListOf<PlayHistoryEntry>()
        readableDatabase.rawQuery(
            """
            SELECT started_at, listened_ms
            FROM $TABLE_PLAY_HISTORY
            WHERE started_at >= ? AND started_at < ?
            ORDER BY started_at ASC
            """.trimIndent(),
            arrayOf(sinceMs.toString(), untilMs.toString()),
        ).use { cursor ->
            while (cursor.moveToNext()) {
                result += PlayHistoryEntry(
                    startedAt = cursor.getLong(0),
                    listenedMs = cursor.getLong(1),
                )
            }
        }
        return result
    }

    /** 时间区间 [sinceMs, untilMs) 内播放次数最多的歌曲（按 audio_hash 归并跨设备记录）。 */
    fun getRangeTopTracks(
        sinceMs: Long,
        untilMs: Long = Long.MAX_VALUE,
        limit: Int = TOP_TRACK_LIMIT,
    ): List<TrackPlaybackStats> {
        val result = mutableListOf<TrackPlaybackStats>()
        readableDatabase.rawQuery(
            """
            SELECT MIN(h.track_id) AS track_id,
                   COALESCE(MAX(NULLIF(s.title, '')), MAX(NULLIF(c.title, '')), '') AS title,
                   COALESCE(MAX(NULLIF(s.artist, '')), MAX(NULLIF(c.artist, '')), '') AS artist,
                   COUNT(*) AS plays,
                   COALESCE(SUM(h.listened_ms), 0) AS listened,
                   MAX(h.started_at) AS last_played
            FROM $TABLE_PLAY_HISTORY h
            LEFT JOIN $TABLE_TRACK_STATS s ON s.track_id = h.track_id
            LEFT JOIN $TABLE_CLOUD_TRACKS c ON c.audio_hash = h.audio_hash
            WHERE h.started_at >= ? AND h.started_at < ?
            GROUP BY COALESCE(NULLIF(h.audio_hash, ''), h.track_id)
            ORDER BY plays DESC, listened DESC
            LIMIT ?
            """.trimIndent(),
            arrayOf(sinceMs.toString(), untilMs.toString(), limit.toString()),
        ).use { cursor ->
            while (cursor.moveToNext()) {
                result += TrackPlaybackStats(
                    trackId = cursor.getString(0),
                    title = cursor.getString(1),
                    artist = cursor.getString(2),
                    playCount = cursor.getLong(3),
                    listenedMs = cursor.getLong(4),
                    lastPlayedAt = cursor.getLong(5),
                )
            }
        }
        return result
    }

    // =========================================================================
    // 歌单（支持 sync_uuid + updated_at + deleted_at 墓碑）
    // =========================================================================

    fun createPlaylist(name: String, initialTrackId: String? = null): Long {
        val now = System.currentTimeMillis()
        return inTransaction { db ->
            val playlistId = db.insert(
                TABLE_PLAYLISTS,
                null,
                ContentValues().apply {
                    put(COLUMN_NAME, name.trim())
                    put(COLUMN_CREATED_AT, now)
                    put(COLUMN_SYNC_UUID, UUID.randomUUID().toString())
                    put(COLUMN_UPDATED_AT, now)
                },
            )
            if (initialTrackId != null) {
                insertPlaylistTrack(db, playlistId, initialTrackId, 0)
            }
            playlistId
        }
    }

    fun getPlaylists(): List<UserPlaylist> {
        val playlists = mutableListOf<PlaylistHeader>()
        readableDatabase.rawQuery(
            """
            SELECT id, name, $COLUMN_COVER_URI, COALESCE(sync_uuid, '')
            FROM $TABLE_PLAYLISTS
            WHERE deleted_at IS NULL
            ORDER BY created_at ASC
            """.trimIndent(),
            null,
        ).use { cursor ->
            while (cursor.moveToNext()) {
                playlists += PlaylistHeader(
                    id = cursor.getLong(0),
                    name = cursor.getString(1),
                    coverUri = cursor.getString(2),
                    syncUuid = cursor.getString(3),
                )
            }
        }

        val hashToLocal = getPreferredLocalUriByHash(readableDatabase)
        return playlists.map { header ->
            val trackIds = mutableListOf<String>()
            readableDatabase.rawQuery(
                """
                SELECT track_id, audio_hash
                FROM $TABLE_PLAYLIST_TRACKS
                WHERE playlist_id = ?
                ORDER BY position ASC
                """.trimIndent(),
                arrayOf(header.id.toString()),
            ).use { cursor ->
                while (cursor.moveToNext()) {
                    val storedId = cursor.getString(0)
                    val hash = cursor.getString(1)?.takeIf { it.isNotBlank() }
                        ?: extractS3AudioHash(storedId)
                    // 若该 audio_hash 在本机有 SAF URI，则优先映射到本机 Track.id，否则保留存储 ID（如 s3:<hash>）
                    val resolvedId = if (hash != null && storedId.startsWith(S3_TRACK_ID_PREFIX)) {
                        hashToLocal[hash] ?: storedId
                    } else {
                        storedId
                    }
                    if (resolvedId !in trackIds) trackIds += resolvedId
                }
            }
            UserPlaylist(
                id = header.id,
                name = header.name,
                trackIds = trackIds,
                coverUri = header.coverUri,
                syncUuid = header.syncUuid,
            )
        }
    }

    fun setPlaylistCover(playlistId: Long, coverUri: String?) {
        writableDatabase.update(
            TABLE_PLAYLISTS,
            ContentValues().apply {
                put(COLUMN_COVER_URI, coverUri)
                put(COLUMN_UPDATED_AT, System.currentTimeMillis())
            },
            "$COLUMN_ID = ?",
            arrayOf(playlistId.toString()),
        )
    }

    fun renamePlaylist(playlistId: Long, name: String) {
        writableDatabase.update(
            TABLE_PLAYLISTS,
            ContentValues().apply {
                put(COLUMN_NAME, name.trim())
                put(COLUMN_UPDATED_AT, System.currentTimeMillis())
            },
            "$COLUMN_ID = ?",
            arrayOf(playlistId.toString()),
        )
    }

    fun addTrackToPlaylist(playlistId: Long, trackId: String) {
        val now = System.currentTimeMillis()
        inTransaction { db ->
            val nextPosition = db.rawQuery(
                "SELECT COALESCE(MAX(position), -1) + 1 FROM $TABLE_PLAYLIST_TRACKS WHERE playlist_id = ?",
                arrayOf(playlistId.toString()),
            ).use { cursor ->
                if (cursor.moveToFirst()) cursor.getInt(0) else 0
            }
            insertPlaylistTrack(db, playlistId, trackId, nextPosition)
            touchPlaylist(db, playlistId, now)
        }
    }

    fun removeTrackFromPlaylist(playlistId: Long, trackId: String) {
        val now = System.currentTimeMillis()
        inTransaction { db ->
            val audioHash = resolveAudioHash(db, trackId, null)
            if (audioHash != null) {
                db.delete(
                    TABLE_PLAYLIST_TRACKS,
                    "$COLUMN_PLAYLIST_ID = ? AND ($COLUMN_TRACK_ID = ? OR $COLUMN_AUDIO_HASH = ?)",
                    arrayOf(playlistId.toString(), trackId, audioHash),
                )
            } else {
                db.delete(
                    TABLE_PLAYLIST_TRACKS,
                    "$COLUMN_PLAYLIST_ID = ? AND $COLUMN_TRACK_ID = ?",
                    arrayOf(playlistId.toString(), trackId),
                )
            }
            touchPlaylist(db, playlistId, now)
        }
    }

    fun deletePlaylist(playlistId: Long) {
        val now = System.currentTimeMillis()
        inTransaction { db ->
            db.delete(TABLE_PLAYLIST_TRACKS, "$COLUMN_PLAYLIST_ID = ?", arrayOf(playlistId.toString()))
            db.update(
                TABLE_PLAYLISTS,
                ContentValues().apply {
                    put(COLUMN_DELETED_AT, now)
                    put(COLUMN_UPDATED_AT, now)
                },
                "$COLUMN_ID = ?",
                arrayOf(playlistId.toString()),
            )
        }
    }

    private fun touchPlaylist(db: SQLiteDatabase, playlistId: Long, now: Long) {
        db.update(
            TABLE_PLAYLISTS,
            ContentValues().apply { put(COLUMN_UPDATED_AT, now) },
            "$COLUMN_ID = ?",
            arrayOf(playlistId.toString()),
        )
    }

    // =========================================================================
    // 扫描缓存（track_cache 保持独立，不影响 cloud_tracks）
    // =========================================================================

    fun loadTrackCache(): Map<String, CachedTrack> {
        val result = mutableMapOf<String, CachedTrack>()
        readableDatabase.rawQuery(
            """
            SELECT track_id, uri, title, artist, album, duration_ms, folder_name,
                   relative_path, lyric_uri, quality, bitrate_kbps, bit_depth,
                   sample_rate_hz, channel_count, file_size, modified_at
            FROM $TABLE_TRACK_CACHE
            """.trimIndent(),
            null,
        ).use { cursor ->
            while (cursor.moveToNext()) {
                val id = cursor.getString(0)
                val track = Track(
                    id = id,
                    uri = Uri.parse(cursor.getString(1)),
                    title = cursor.getString(2),
                    artist = cursor.getString(3),
                    album = cursor.getString(4),
                    durationMs = cursor.getLong(5),
                    folderName = cursor.getString(6),
                    relativePath = cursor.getString(7),
                    lyricUri = cursor.getString(8)?.let(Uri::parse),
                    quality = cursor.getString(9),
                    bitrateKbps = cursor.getInt(10),
                    bitDepth = cursor.getInt(11),
                    sampleRateHz = cursor.getInt(12),
                    channelCount = cursor.getInt(13),
                )
                result[id] = CachedTrack(
                    track = track,
                    fileSize = cursor.getLong(14),
                    modifiedAt = cursor.getLong(15),
                )
            }
        }
        return result
    }

    fun replaceTrackCache(entries: Collection<CachedTrack>) {
        inTransaction { db ->
            db.delete(TABLE_TRACK_CACHE, null, null)
            entries.forEach { entry ->
                val track = entry.track
                db.insertWithOnConflict(
                    TABLE_TRACK_CACHE,
                    null,
                    ContentValues().apply {
                        put(COLUMN_TRACK_ID, track.id)
                        put(COLUMN_URI, track.uri.toString())
                        put(COLUMN_TITLE, track.title)
                        put(COLUMN_ARTIST, track.artist)
                        put(COLUMN_ALBUM, track.album)
                        put(COLUMN_DURATION_MS, track.durationMs)
                        put(COLUMN_FOLDER_NAME, track.folderName)
                        put(COLUMN_RELATIVE_PATH, track.relativePath)
                        put(COLUMN_LYRIC_URI, track.lyricUri?.toString())
                        put(COLUMN_QUALITY, track.quality)
                        put(COLUMN_BITRATE_KBPS, track.bitrateKbps)
                        put(COLUMN_BIT_DEPTH, track.bitDepth)
                        put(COLUMN_SAMPLE_RATE_HZ, track.sampleRateHz)
                        put(COLUMN_CHANNEL_COUNT, track.channelCount)
                        put(COLUMN_FILE_SIZE, entry.fileSize)
                        put(COLUMN_MODIFIED_AT, entry.modifiedAt)
                    },
                    SQLiteDatabase.CONFLICT_REPLACE,
                )
            }
        }
    }

    // =========================================================================
    // 歌词偏移
    // =========================================================================

    fun getLyricOffset(trackId: String, audioHash: String? = null): Long {
        val db = readableDatabase
        db.rawQuery(
            "SELECT offset_ms FROM $TABLE_LYRIC_OFFSETS WHERE track_id = ?",
            arrayOf(trackId),
        ).use { cursor ->
            if (cursor.moveToFirst()) return cursor.getLong(0)
        }
        val hash = audioHash?.takeIf { it.isNotBlank() } ?: resolveAudioHash(db, trackId, null)
        if (hash != null) {
            db.rawQuery(
                "SELECT offset_ms FROM $TABLE_LYRIC_OFFSETS WHERE audio_hash = ? ORDER BY updated_at DESC LIMIT 1",
                arrayOf(hash),
            ).use { cursor ->
                if (cursor.moveToFirst()) return cursor.getLong(0)
            }
        }
        return 0L
    }

    fun setLyricOffset(trackId: String, offsetMs: Long, audioHash: String? = null) {
        val now = System.currentTimeMillis()
        inTransaction { db ->
            val resolvedHash = resolveAudioHash(db, trackId, audioHash)
            db.insertWithOnConflict(
                TABLE_LYRIC_OFFSETS,
                null,
                ContentValues().apply {
                    put(COLUMN_TRACK_ID, trackId)
                    put(COLUMN_OFFSET_MS, offsetMs)
                    put(COLUMN_AUDIO_HASH, resolvedHash)
                    put(COLUMN_UPDATED_AT, now)
                },
                SQLiteDatabase.CONFLICT_REPLACE,
            )
        }
    }

    // =========================================================================
    // 本地评论（支持 sync_uuid + parent_uuid + 软删除墓碑）
    // =========================================================================

    fun commentsForTrack(trackId: String, audioHash: String? = null): List<TrackComment> {
        if (trackId.isBlank() && audioHash.isNullOrBlank()) return emptyList()
        val db = readableDatabase
        val resolvedHash = audioHash?.takeIf { it.isNotBlank() } ?: resolveAudioHash(db, trackId, null)
        val result = mutableListOf<TrackComment>()
        val sql: String
        val args: Array<String>
        if (resolvedHash != null) {
            sql = """
                SELECT id, track_id, text, emoji, created_at, parent_id
                FROM $TABLE_TRACK_COMMENTS
                WHERE deleted_at IS NULL AND (track_id = ? OR audio_hash = ?)
                ORDER BY created_at DESC, id DESC
            """.trimIndent()
            args = arrayOf(trackId, resolvedHash)
        } else {
            sql = """
                SELECT id, track_id, text, emoji, created_at, parent_id
                FROM $TABLE_TRACK_COMMENTS
                WHERE deleted_at IS NULL AND track_id = ?
                ORDER BY created_at DESC, id DESC
            """.trimIndent()
            args = arrayOf(trackId)
        }
        db.rawQuery(sql, args).use { cursor ->
            while (cursor.moveToNext()) {
                val parentId = cursor.getLong(5)
                result += TrackComment(
                    id = cursor.getLong(0),
                    trackId = cursor.getString(1),
                    text = cursor.getString(2),
                    emoji = cursor.getString(3),
                    createdAtMs = cursor.getLong(4),
                    parentId = if (cursor.isNull(5)) null else parentId,
                )
            }
        }
        return result
    }

    fun addComment(
        trackId: String,
        text: String,
        emoji: String?,
        parentId: Long? = null,
        audioHash: String? = null,
    ): Long {
        val now = System.currentTimeMillis()
        return inTransaction { db ->
            val resolvedHash = resolveAudioHash(db, trackId, audioHash)
            val parentUuid = parentId?.let { pid ->
                db.rawQuery(
                    "SELECT sync_uuid FROM $TABLE_TRACK_COMMENTS WHERE id = ?",
                    arrayOf(pid.toString()),
                ).use { c -> if (c.moveToFirst()) c.getString(0) else null }
            }
            db.insert(
                TABLE_TRACK_COMMENTS,
                null,
                ContentValues().apply {
                    put(COLUMN_TRACK_ID, trackId)
                    put("text", text)
                    put("emoji", emoji)
                    put("created_at", now)
                    if (parentId != null) put("parent_id", parentId)
                    put(COLUMN_SYNC_UUID, UUID.randomUUID().toString())
                    put(COLUMN_PARENT_UUID, parentUuid)
                    put(COLUMN_AUDIO_HASH, resolvedHash)
                    put(COLUMN_UPDATED_AT, now)
                },
            )
        }
    }

    fun deleteComment(id: Long) {
        val now = System.currentTimeMillis()
        inTransaction { db ->
            db.update(
                TABLE_TRACK_COMMENTS,
                ContentValues().apply {
                    put(COLUMN_DELETED_AT, now)
                    put(COLUMN_UPDATED_AT, now)
                },
                "id = ? OR parent_id = ?",
                arrayOf(id.toString(), id.toString()),
            )
        }
    }

    // =========================================================================
    // S3 云端曲库（cloud_tracks）与本地指纹映射（local_audio_links）
    // =========================================================================

    fun getAllCloudTracks(includeDeleted: Boolean = false): List<CloudTrackRecord> {
        val result = mutableListOf<CloudTrackRecord>()
        val where = if (includeDeleted) "" else "WHERE deleted_at IS NULL"
        readableDatabase.rawQuery(
            """
            SELECT audio_hash, title, artist, album, duration_ms, quality,
                   bitrate_kbps, bit_depth, sample_rate_hz, channel_count,
                   file_size, ext, mime, audio_object_key, cover_object_key,
                   lyric_object_key, audio_uploaded, updated_at, deleted_at
            FROM $TABLE_CLOUD_TRACKS
            $where
            """.trimIndent(),
            null,
        ).use { cursor ->
            while (cursor.moveToNext()) {
                result += readCloudTrackRow(cursor)
            }
        }
        return result
    }

    fun getCloudTrack(audioHash: String): CloudTrackRecord? =
        readableDatabase.rawQuery(
            """
            SELECT audio_hash, title, artist, album, duration_ms, quality,
                   bitrate_kbps, bit_depth, sample_rate_hz, channel_count,
                   file_size, ext, mime, audio_object_key, cover_object_key,
                   lyric_object_key, audio_uploaded, updated_at, deleted_at
            FROM $TABLE_CLOUD_TRACKS
            WHERE audio_hash = ?
            """.trimIndent(),
            arrayOf(audioHash),
        ).use { cursor ->
            if (cursor.moveToFirst()) readCloudTrackRow(cursor) else null
        }

    fun upsertCloudTracks(records: Collection<CloudTrackRecord>) {
        if (records.isEmpty()) return
        inTransaction { db ->
            records.forEach { rec ->
                db.insertWithOnConflict(
                    TABLE_CLOUD_TRACKS,
                    null,
                    ContentValues().apply {
                        put(COLUMN_AUDIO_HASH, rec.audioHash)
                        put(COLUMN_TITLE, rec.title)
                        put(COLUMN_ARTIST, rec.artist)
                        put(COLUMN_ALBUM, rec.album)
                        put(COLUMN_DURATION_MS, rec.durationMs)
                        put(COLUMN_QUALITY, rec.quality)
                        put(COLUMN_BITRATE_KBPS, rec.bitrateKbps)
                        put(COLUMN_BIT_DEPTH, rec.bitDepth)
                        put(COLUMN_SAMPLE_RATE_HZ, rec.sampleRateHz)
                        put(COLUMN_CHANNEL_COUNT, rec.channelCount)
                        put(COLUMN_FILE_SIZE, rec.fileSize)
                        put("ext", rec.ext)
                        put("mime", rec.mime)
                        put("audio_object_key", rec.audioObjectKey)
                        put("cover_object_key", rec.coverObjectKey)
                        put("lyric_object_key", rec.lyricObjectKey)
                        put("audio_uploaded", if (rec.audioUploaded) 1 else 0)
                        put(COLUMN_UPDATED_AT, rec.updatedAt)
                        if (rec.deletedAt != null) {
                            put(COLUMN_DELETED_AT, rec.deletedAt)
                        } else {
                            putNull(COLUMN_DELETED_AT)
                        }
                    },
                    SQLiteDatabase.CONFLICT_REPLACE,
                )
            }
        }
    }

    fun markCloudTrackDeleted(audioHash: String, deletedAtMs: Long = System.currentTimeMillis()) {
        writableDatabase.update(
            TABLE_CLOUD_TRACKS,
            ContentValues().apply {
                put(COLUMN_DELETED_AT, deletedAtMs)
                put(COLUMN_UPDATED_AT, deletedAtMs)
            },
            "$COLUMN_AUDIO_HASH = ?",
            arrayOf(audioHash),
        )
    }

    fun markCloudTrackAudioUploaded(audioHash: String, objectKey: String, fileSize: Long) {
        val now = System.currentTimeMillis()
        writableDatabase.update(
            TABLE_CLOUD_TRACKS,
            ContentValues().apply {
                put("audio_uploaded", 1)
                put("audio_object_key", objectKey)
                if (fileSize > 0L) put(COLUMN_FILE_SIZE, fileSize)
                put(COLUMN_UPDATED_AT, now)
                putNull(COLUMN_DELETED_AT)
            },
            "$COLUMN_AUDIO_HASH = ?",
            arrayOf(audioHash),
        )
    }

    fun getAllLocalAudioLinks(): List<LocalAudioLink> {
        val result = mutableListOf<LocalAudioLink>()
        readableDatabase.rawQuery(
            """
            SELECT local_uri, audio_hash, source_type, file_size, modified_at, local_state, updated_at
            FROM $TABLE_LOCAL_AUDIO_LINKS
            """.trimIndent(),
            null,
        ).use { cursor ->
            while (cursor.moveToNext()) {
                result += LocalAudioLink(
                    localUri = cursor.getString(0),
                    audioHash = cursor.getString(1),
                    sourceType = cursor.getString(2),
                    fileSize = cursor.getLong(3),
                    modifiedAt = cursor.getLong(4),
                    localState = cursor.getString(5),
                    updatedAt = cursor.getLong(6),
                )
            }
        }
        return result
    }

    fun getLocalAudioLinksByHash(audioHash: String): List<LocalAudioLink> {
        val result = mutableListOf<LocalAudioLink>()
        readableDatabase.rawQuery(
            """
            SELECT local_uri, audio_hash, source_type, file_size, modified_at, local_state, updated_at
            FROM $TABLE_LOCAL_AUDIO_LINKS
            WHERE audio_hash = ?
            """.trimIndent(),
            arrayOf(audioHash),
        ).use { cursor ->
            while (cursor.moveToNext()) {
                result += LocalAudioLink(
                    localUri = cursor.getString(0),
                    audioHash = cursor.getString(1),
                    sourceType = cursor.getString(2),
                    fileSize = cursor.getLong(3),
                    modifiedAt = cursor.getLong(4),
                    localState = cursor.getString(5),
                    updatedAt = cursor.getLong(6),
                )
            }
        }
        return result
    }

    fun upsertLocalAudioLink(link: LocalAudioLink) {
        writableDatabase.insertWithOnConflict(
            TABLE_LOCAL_AUDIO_LINKS,
            null,
            ContentValues().apply {
                put("local_uri", link.localUri)
                put(COLUMN_AUDIO_HASH, link.audioHash)
                put("source_type", link.sourceType)
                put(COLUMN_FILE_SIZE, link.fileSize)
                put(COLUMN_MODIFIED_AT, link.modifiedAt)
                put("local_state", link.localState)
                put(COLUMN_UPDATED_AT, link.updatedAt)
            },
            SQLiteDatabase.CONFLICT_REPLACE,
        )
    }

    fun deleteLocalAudioLinkByUri(localUri: String) {
        writableDatabase.delete(
            TABLE_LOCAL_AUDIO_LINKS,
            "local_uri = ?",
            arrayOf(localUri),
        )
    }

    fun deleteLocalAudioLinksByHashAndSource(audioHash: String, sourceType: String? = null) {
        if (sourceType == null) {
            writableDatabase.delete(
                TABLE_LOCAL_AUDIO_LINKS,
                "$COLUMN_AUDIO_HASH = ?",
                arrayOf(audioHash),
            )
        } else {
            writableDatabase.delete(
                TABLE_LOCAL_AUDIO_LINKS,
                "$COLUMN_AUDIO_HASH = ? AND source_type = ?",
                arrayOf(audioHash, sourceType),
            )
        }
    }

    fun deleteAllS3ManagedLocalLinks() {
        writableDatabase.delete(
            TABLE_LOCAL_AUDIO_LINKS,
            "source_type = ?",
            arrayOf(LocalAudioLink.SOURCE_S3_MANAGED),
        )
    }

    /** 幂等回填存量表中的 audio_hash 列（基于 local_uri -> audio_hash 映射）。 */
    fun backfillAudioHashes(uriToHash: Map<String, String>) {
        if (uriToHash.isEmpty()) return
        inTransaction { db ->
            val tables = listOf(
                TABLE_TRACK_STATS,
                TABLE_PLAY_HISTORY,
                TABLE_PLAYLIST_TRACKS,
                TABLE_LYRIC_OFFSETS,
                TABLE_TRACK_COMMENTS,
            )
            uriToHash.forEach { (uri, hash) ->
                tables.forEach { table ->
                    db.execSQL(
                        "UPDATE $table SET audio_hash = ? WHERE track_id = ? AND (audio_hash IS NULL OR audio_hash = '')",
                        arrayOf(hash, uri),
                    )
                }
            }
        }
    }

    // =========================================================================
    // 远端设备统计分片（remote_track_stats）与同步导入/导出辅助
    // =========================================================================

    fun replaceRemoteTrackStatsForDevice(deviceId: String, records: Collection<RemoteTrackStatRecord>) {
        inTransaction { db ->
            db.delete(TABLE_REMOTE_TRACK_STATS, "device_id = ?", arrayOf(deviceId))
            records.forEach { rec ->
                db.insertWithOnConflict(
                    TABLE_REMOTE_TRACK_STATS,
                    null,
                    ContentValues().apply {
                        put(COLUMN_DEVICE_ID, rec.deviceId)
                        put(COLUMN_AUDIO_HASH, rec.audioHash)
                        put(COLUMN_TITLE, rec.title)
                        put(COLUMN_ARTIST, rec.artist)
                        put(COLUMN_PLAY_COUNT, rec.playCount)
                        put(COLUMN_LISTENED_MS, rec.listenedMs)
                        put(COLUMN_LAST_PLAYED_AT, rec.lastPlayedAt)
                        put(COLUMN_UPDATED_AT, rec.updatedAt)
                    },
                    SQLiteDatabase.CONFLICT_REPLACE,
                )
            }
        }
    }

    fun exportSelfTrackStatsForSync(): List<LocalTrackStatSyncRow> {
        val result = mutableListOf<LocalTrackStatSyncRow>()
        readableDatabase.rawQuery(
            """
            SELECT track_id, audio_hash, title, artist, play_count, listened_ms, last_played_at, updated_at
            FROM $TABLE_TRACK_STATS
            WHERE (play_count > 0 OR listened_ms > 0) AND audio_hash IS NOT NULL AND audio_hash != ''
            """.trimIndent(),
            null,
        ).use { cursor ->
            while (cursor.moveToNext()) {
                result += LocalTrackStatSyncRow(
                    trackId = cursor.getString(0),
                    audioHash = cursor.getString(1),
                    title = cursor.getString(2),
                    artist = cursor.getString(3),
                    playCount = cursor.getLong(4),
                    listenedMs = cursor.getLong(5),
                    lastPlayedAt = cursor.getLong(6),
                    updatedAt = cursor.getLong(7),
                )
            }
        }
        return result
    }

    fun exportSelfPlayHistoryForSync(limit: Int = 2000): List<LocalHistorySyncRow> {
        val selfDeviceId = getOrCreateDeviceId()
        val result = mutableListOf<LocalHistorySyncRow>()
        readableDatabase.rawQuery(
            """
            SELECT sync_uuid, audio_hash, started_at, listened_ms, COALESCE(device_id, ?)
            FROM $TABLE_PLAY_HISTORY
            WHERE (device_id = ? OR device_id IS NULL OR device_id = '')
              AND sync_uuid IS NOT NULL AND sync_uuid != ''
              AND audio_hash IS NOT NULL AND audio_hash != ''
            ORDER BY started_at DESC
            LIMIT ?
            """.trimIndent(),
            arrayOf(selfDeviceId, selfDeviceId, limit.toString()),
        ).use { cursor ->
            while (cursor.moveToNext()) {
                result += LocalHistorySyncRow(
                    syncUuid = cursor.getString(0),
                    audioHash = cursor.getString(1),
                    startedAt = cursor.getLong(2),
                    listenedMs = cursor.getLong(3),
                    deviceId = cursor.getString(4),
                )
            }
        }
        return result
    }

    fun importRemotePlayHistory(sessions: Collection<LocalHistorySyncRow>) {
        if (sessions.isEmpty()) return
        inTransaction { db ->
            val hashToLocal = getPreferredLocalUriByHash(db)
            sessions.forEach { session ->
                val trackId = hashToLocal[session.audioHash] ?: s3TrackId(session.audioHash)
                db.insertWithOnConflict(
                    TABLE_PLAY_HISTORY,
                    null,
                    ContentValues().apply {
                        put(COLUMN_TRACK_ID, trackId)
                        put(COLUMN_STARTED_AT, session.startedAt)
                        put(COLUMN_LISTENED_MS, session.listenedMs)
                        put(COLUMN_SYNC_UUID, session.syncUuid)
                        put(COLUMN_AUDIO_HASH, session.audioHash)
                        put(COLUMN_DEVICE_ID, session.deviceId)
                    },
                    SQLiteDatabase.CONFLICT_IGNORE,
                )
            }
        }
    }

    fun exportPlaylistsForSync(): List<LocalPlaylistSyncRow> {
        val result = mutableListOf<LocalPlaylistSyncRow>()
        val db = readableDatabase
        db.rawQuery(
            """
            SELECT id, COALESCE(sync_uuid, ''), name, updated_at, deleted_at
            FROM $TABLE_PLAYLISTS
            WHERE sync_uuid IS NOT NULL AND sync_uuid != ''
            """.trimIndent(),
            null,
        ).use { cursor ->
            while (cursor.moveToNext()) {
                val id = cursor.getLong(0)
                val syncUuid = cursor.getString(1)
                val name = cursor.getString(2)
                val updatedAt = cursor.getLong(3)
                val deletedAt = if (cursor.isNull(4)) null else cursor.getLong(4)
                val hashes = mutableListOf<String>()
                if (deletedAt == null) {
                    db.rawQuery(
                        """
                        SELECT track_id, audio_hash
                        FROM $TABLE_PLAYLIST_TRACKS
                        WHERE playlist_id = ?
                        ORDER BY position ASC
                        """.trimIndent(),
                        arrayOf(id.toString()),
                    ).use { tc ->
                        while (tc.moveToNext()) {
                            val tid = tc.getString(0)
                            val hash = tc.getString(1)?.takeIf { it.isNotBlank() }
                                ?: resolveAudioHash(db, tid, null)
                            if (hash != null && hash !in hashes) hashes += hash
                        }
                    }
                }
                result += LocalPlaylistSyncRow(
                    id = id,
                    syncUuid = syncUuid,
                    name = name,
                    trackHashes = hashes,
                    updatedAt = updatedAt,
                    deletedAt = deletedAt,
                )
            }
        }
        return result
    }

    fun applyMergedPlaylists(rows: Collection<LocalPlaylistSyncRow>) {
        if (rows.isEmpty()) return
        inTransaction { db ->
            val hashToLocal = getPreferredLocalUriByHash(db)
            rows.forEach { row ->
                val existingId = db.rawQuery(
                    "SELECT id FROM $TABLE_PLAYLISTS WHERE sync_uuid = ?",
                    arrayOf(row.syncUuid),
                ).use { c -> if (c.moveToFirst()) c.getLong(0) else null }

                val playlistId = if (existingId == null) {
                    db.insert(
                        TABLE_PLAYLISTS,
                        null,
                        ContentValues().apply {
                            put(COLUMN_NAME, row.name)
                            put(COLUMN_CREATED_AT, row.updatedAt.takeIf { it > 0L } ?: System.currentTimeMillis())
                            put(COLUMN_SYNC_UUID, row.syncUuid)
                            put(COLUMN_UPDATED_AT, row.updatedAt)
                            if (row.deletedAt != null) put(COLUMN_DELETED_AT, row.deletedAt)
                        },
                    )
                } else {
                    db.update(
                        TABLE_PLAYLISTS,
                        ContentValues().apply {
                            put(COLUMN_NAME, row.name)
                            put(COLUMN_UPDATED_AT, row.updatedAt)
                            if (row.deletedAt != null) {
                                put(COLUMN_DELETED_AT, row.deletedAt)
                            } else {
                                putNull(COLUMN_DELETED_AT)
                            }
                        },
                        "$COLUMN_ID = ?",
                        arrayOf(existingId.toString()),
                    )
                    existingId
                }

                db.delete(TABLE_PLAYLIST_TRACKS, "$COLUMN_PLAYLIST_ID = ?", arrayOf(playlistId.toString()))
                if (row.deletedAt == null) {
                    row.trackHashes.forEachIndexed { index, hash ->
                        val trackId = hashToLocal[hash] ?: s3TrackId(hash)
                        db.insertWithOnConflict(
                            TABLE_PLAYLIST_TRACKS,
                            null,
                            ContentValues().apply {
                                put(COLUMN_PLAYLIST_ID, playlistId)
                                put(COLUMN_TRACK_ID, trackId)
                                put(COLUMN_POSITION, index)
                                put(COLUMN_AUDIO_HASH, hash)
                            },
                            SQLiteDatabase.CONFLICT_REPLACE,
                        )
                    }
                }
            }
        }
    }

    fun exportLyricOffsetsForSync(): List<LocalLyricOffsetSyncRow> {
        val result = mutableListOf<LocalLyricOffsetSyncRow>()
        readableDatabase.rawQuery(
            """
            SELECT track_id, audio_hash, offset_ms, updated_at
            FROM $TABLE_LYRIC_OFFSETS
            WHERE audio_hash IS NOT NULL AND audio_hash != ''
            """.trimIndent(),
            null,
        ).use { cursor ->
            while (cursor.moveToNext()) {
                result += LocalLyricOffsetSyncRow(
                    trackId = cursor.getString(0),
                    audioHash = cursor.getString(1),
                    offsetMs = cursor.getLong(2),
                    updatedAt = cursor.getLong(3),
                )
            }
        }
        return result
    }

    fun applyMergedLyricOffsets(rows: Collection<LocalLyricOffsetSyncRow>) {
        if (rows.isEmpty()) return
        inTransaction { db ->
            val hashToLocal = getPreferredLocalUriByHash(db)
            rows.forEach { row ->
                val targetTrackId = hashToLocal[row.audioHash] ?: row.trackId.ifBlank { s3TrackId(row.audioHash) }
                db.insertWithOnConflict(
                    TABLE_LYRIC_OFFSETS,
                    null,
                    ContentValues().apply {
                        put(COLUMN_TRACK_ID, targetTrackId)
                        put(COLUMN_OFFSET_MS, row.offsetMs)
                        put(COLUMN_AUDIO_HASH, row.audioHash)
                        put(COLUMN_UPDATED_AT, row.updatedAt)
                    },
                    SQLiteDatabase.CONFLICT_REPLACE,
                )
            }
        }
    }

    fun exportCommentsForSync(): List<LocalCommentSyncRow> {
        val result = mutableListOf<LocalCommentSyncRow>()
        readableDatabase.rawQuery(
            """
            SELECT id, sync_uuid, track_id, audio_hash, parent_uuid, text, emoji, created_at, updated_at, deleted_at
            FROM $TABLE_TRACK_COMMENTS
            WHERE sync_uuid IS NOT NULL AND sync_uuid != ''
              AND audio_hash IS NOT NULL AND audio_hash != ''
            """.trimIndent(),
            null,
        ).use { cursor ->
            while (cursor.moveToNext()) {
                result += LocalCommentSyncRow(
                    id = cursor.getLong(0),
                    syncUuid = cursor.getString(1),
                    trackId = cursor.getString(2),
                    audioHash = cursor.getString(3),
                    parentUuid = cursor.getString(4)?.takeIf { it.isNotBlank() },
                    text = cursor.getString(5),
                    emoji = cursor.getString(6),
                    createdAt = cursor.getLong(7),
                    updatedAt = cursor.getLong(8),
                    deletedAt = if (cursor.isNull(9)) null else cursor.getLong(9),
                )
            }
        }
        return result
    }

    fun applyMergedComments(rows: Collection<LocalCommentSyncRow>) {
        if (rows.isEmpty()) return
        inTransaction { db ->
            val hashToLocal = getPreferredLocalUriByHash(db)
            // 第一遍：写入/更新所有评论（先不绑 parent_id，防止父评论还没插）
            rows.forEach { row ->
                val trackId = hashToLocal[row.audioHash] ?: row.trackId.ifBlank { s3TrackId(row.audioHash) }
                val existingId = db.rawQuery(
                    "SELECT id FROM $TABLE_TRACK_COMMENTS WHERE sync_uuid = ?",
                    arrayOf(row.syncUuid),
                ).use { c -> if (c.moveToFirst()) c.getLong(0) else null }

                val values = ContentValues().apply {
                    put(COLUMN_TRACK_ID, trackId)
                    put("text", row.text)
                    put("emoji", row.emoji)
                    put("created_at", row.createdAt)
                    put(COLUMN_SYNC_UUID, row.syncUuid)
                    put(COLUMN_PARENT_UUID, row.parentUuid)
                    put(COLUMN_AUDIO_HASH, row.audioHash)
                    put(COLUMN_UPDATED_AT, row.updatedAt)
                    if (row.deletedAt != null) {
                        put(COLUMN_DELETED_AT, row.deletedAt)
                    } else {
                        putNull(COLUMN_DELETED_AT)
                    }
                }
                if (existingId == null) {
                    db.insert(TABLE_TRACK_COMMENTS, null, values)
                } else {
                    db.update(TABLE_TRACK_COMMENTS, values, "$COLUMN_ID = ?", arrayOf(existingId.toString()))
                }
            }
            // 第二遍：根据 parent_uuid 重建本机 parent_id 树结构；若父评论被删则子评论升级为顶级评论
            val uuidToActiveId = mutableMapOf<String, Long>()
            db.rawQuery(
                "SELECT id, sync_uuid FROM $TABLE_TRACK_COMMENTS WHERE deleted_at IS NULL AND sync_uuid IS NOT NULL",
                null,
            ).use { cursor ->
                while (cursor.moveToNext()) {
                    uuidToActiveId[cursor.getString(1)] = cursor.getLong(0)
                }
            }
            rows.forEach { row ->
                val resolvedParentId = row.parentUuid?.let(uuidToActiveId::get)
                db.update(
                    TABLE_TRACK_COMMENTS,
                    ContentValues().apply {
                        if (resolvedParentId != null) {
                            put("parent_id", resolvedParentId)
                        } else {
                            putNull("parent_id")
                        }
                    },
                    "$COLUMN_SYNC_UUID = ?",
                    arrayOf(row.syncUuid),
                )
            }
        }
    }

    // =========================================================================
    // Sync Outbox（后台任务队列）
    // =========================================================================

    fun enqueueOutboxTask(taskType: String, entityKey: String, payload: String? = null) {
        val now = System.currentTimeMillis()
        writableDatabase.insertWithOnConflict(
            TABLE_SYNC_OUTBOX,
            null,
            ContentValues().apply {
                put("task_type", taskType)
                put("entity_key", entityKey)
                put("payload", payload)
                put("retry_count", 0)
                put("last_error", null as String?)
                put("created_at", now)
                put("updated_at", now)
            },
            SQLiteDatabase.CONFLICT_REPLACE,
        )
    }

    fun getOutboxTasks(taskType: String? = null): List<SyncOutboxTask> {
        val result = mutableListOf<SyncOutboxTask>()
        val sql = if (taskType == null) {
            "SELECT id, task_type, entity_key, payload, retry_count, last_error, created_at, updated_at FROM $TABLE_SYNC_OUTBOX ORDER BY created_at ASC"
        } else {
            "SELECT id, task_type, entity_key, payload, retry_count, last_error, created_at, updated_at FROM $TABLE_SYNC_OUTBOX WHERE task_type = ? ORDER BY created_at ASC"
        }
        val args = if (taskType == null) null else arrayOf(taskType)
        readableDatabase.rawQuery(sql, args).use { cursor ->
            while (cursor.moveToNext()) {
                result += SyncOutboxTask(
                    id = cursor.getLong(0),
                    taskType = cursor.getString(1),
                    entityKey = cursor.getString(2),
                    payload = cursor.getString(3),
                    retryCount = cursor.getInt(4),
                    lastError = cursor.getString(5),
                    createdAt = cursor.getLong(6),
                    updatedAt = cursor.getLong(7),
                )
            }
        }
        return result
    }

    fun removeOutboxTask(taskType: String, entityKey: String) {
        writableDatabase.delete(
            TABLE_SYNC_OUTBOX,
            "task_type = ? AND entity_key = ?",
            arrayOf(taskType, entityKey),
        )
    }

    fun recordOutboxError(taskId: Long, error: String?) {
        writableDatabase.execSQL(
            "UPDATE $TABLE_SYNC_OUTBOX SET retry_count = retry_count + 1, last_error = ?, updated_at = ? WHERE id = ?",
            arrayOf<Any?>(error, System.currentTimeMillis(), taskId),
        )
    }

    // =========================================================================
    // 内部辅助
    // =========================================================================

    private fun resolveAudioHash(db: SQLiteDatabase, trackId: String, hint: String?): String? {
        if (!hint.isNullOrBlank()) return hint
        extractS3AudioHash(trackId)?.let { return it }
        return db.rawQuery(
            "SELECT audio_hash FROM $TABLE_LOCAL_AUDIO_LINKS WHERE local_uri = ? LIMIT 1",
            arrayOf(trackId),
        ).use { cursor ->
            if (cursor.moveToFirst()) cursor.getString(0)?.takeIf { it.isNotBlank() } else null
        }
    }

    /** 查每个 audio_hash 对应的本机 SAF URI（优先 SAF；无 SAF 则不覆写 s3:<hash>）。 */
    private fun getPreferredLocalUriByHash(db: SQLiteDatabase): Map<String, String> {
        val map = mutableMapOf<String, String>()
        db.rawQuery(
            """
            SELECT l.audio_hash, l.local_uri
            FROM $TABLE_LOCAL_AUDIO_LINKS l
            INNER JOIN $TABLE_TRACK_CACHE c ON c.track_id = l.local_uri
            WHERE l.source_type = ? AND l.local_state = ?
            """.trimIndent(),
            arrayOf(LocalAudioLink.SOURCE_SAF, LocalAudioLink.LOCAL_STATE_LOCAL),
        ).use { cursor ->
            while (cursor.moveToNext()) {
                map.putIfAbsent(cursor.getString(0), cursor.getString(1))
            }
        }
        return map
    }

    private fun ensureTrackStatsRow(
        db: SQLiteDatabase,
        track: Track,
        audioHash: String?,
        now: Long,
    ) {
        db.insertWithOnConflict(
            TABLE_TRACK_STATS,
            null,
            ContentValues().apply {
                put(COLUMN_TRACK_ID, track.id)
                put(COLUMN_TITLE, track.title)
                put(COLUMN_ARTIST, track.artist)
                put(COLUMN_AUDIO_HASH, audioHash)
                put(COLUMN_UPDATED_AT, now)
            },
            SQLiteDatabase.CONFLICT_IGNORE,
        )
    }

    private fun insertPlaylistTrack(
        db: SQLiteDatabase,
        playlistId: Long,
        trackId: String,
        position: Int,
    ) {
        val audioHash = resolveAudioHash(db, trackId, null)
        db.insertWithOnConflict(
            TABLE_PLAYLIST_TRACKS,
            null,
            ContentValues().apply {
                put(COLUMN_PLAYLIST_ID, playlistId)
                put(COLUMN_TRACK_ID, trackId)
                put(COLUMN_POSITION, position)
                put(COLUMN_AUDIO_HASH, audioHash)
            },
            SQLiteDatabase.CONFLICT_IGNORE,
        )
    }

    private fun readCloudTrackRow(cursor: android.database.Cursor): CloudTrackRecord =
        CloudTrackRecord(
            audioHash = cursor.getString(0),
            title = cursor.getString(1),
            artist = cursor.getString(2),
            album = cursor.getString(3),
            durationMs = cursor.getLong(4),
            quality = cursor.getString(5),
            bitrateKbps = cursor.getInt(6),
            bitDepth = cursor.getInt(7),
            sampleRateHz = cursor.getInt(8),
            channelCount = cursor.getInt(9),
            fileSize = cursor.getLong(10),
            ext = cursor.getString(11),
            mime = cursor.getString(12),
            audioObjectKey = cursor.getString(13),
            coverObjectKey = cursor.getString(14)?.takeIf { it.isNotBlank() },
            lyricObjectKey = cursor.getString(15)?.takeIf { it.isNotBlank() },
            audioUploaded = cursor.getInt(16) != 0,
            updatedAt = cursor.getLong(17),
            deletedAt = if (cursor.isNull(18)) null else cursor.getLong(18),
        )

    private fun <T> inTransaction(block: (SQLiteDatabase) -> T): T {
        val db = writableDatabase
        db.beginTransaction()
        return try {
            val result = block(db)
            db.setTransactionSuccessful()
            result
        } finally {
            db.endTransaction()
        }
    }

    private data class PlaylistHeader(
        val id: Long,
        val name: String,
        val coverUri: String?,
        val syncUuid: String,
    )

    companion object {
        const val DATABASE_NAME = "qy_music.db"
        const val DATABASE_VERSION = 7

        const val SYNC_KEY_DEVICE_ID = "device_id"
        const val SYNC_KEY_LAST_MANIFEST_ETAG = "last_manifest_etag"
        const val SYNC_KEY_LAST_SYNC_AT = "last_sync_at"
        const val SYNC_KEY_LAST_SYNC_STATUS = "last_sync_status"

        @Volatile
        private var instance: QYMusicDatabase? = null

        fun getInstance(context: Context): QYMusicDatabase =
            instance ?: synchronized(this) {
                instance ?: QYMusicDatabase(context.applicationContext).also { instance = it }
            }

        /** 统计页「播放次数前 N」的条数。 */
        private const val TOP_TRACK_LIMIT = 20

        private const val TABLE_TRACK_STATS = "track_stats"
        private const val TABLE_PLAY_HISTORY = "play_history"
        private const val TABLE_PLAYLISTS = "playlists"
        private const val TABLE_PLAYLIST_TRACKS = "playlist_tracks"
        private const val TABLE_TRACK_CACHE = "track_cache"
        private const val TABLE_LYRIC_OFFSETS = "lyric_offsets"
        private const val TABLE_TRACK_COMMENTS = "track_comments"
        private const val TABLE_CLOUD_TRACKS = "cloud_tracks"
        private const val TABLE_LOCAL_AUDIO_LINKS = "local_audio_links"
        private const val TABLE_REMOTE_TRACK_STATS = "remote_track_stats"
        private const val TABLE_SYNC_STATE = "sync_state"
        private const val TABLE_SYNC_OUTBOX = "sync_outbox"

        private const val COLUMN_ID = "id"
        private const val COLUMN_COVER_URI = "cover_uri"
        private const val COLUMN_URI = "uri"
        private const val COLUMN_ALBUM = "album"
        private const val COLUMN_DURATION_MS = "duration_ms"
        private const val COLUMN_FOLDER_NAME = "folder_name"
        private const val COLUMN_RELATIVE_PATH = "relative_path"
        private const val COLUMN_LYRIC_URI = "lyric_uri"
        private const val COLUMN_QUALITY = "quality"
        private const val COLUMN_BITRATE_KBPS = "bitrate_kbps"
        private const val COLUMN_BIT_DEPTH = "bit_depth"
        private const val COLUMN_SAMPLE_RATE_HZ = "sample_rate_hz"
        private const val COLUMN_CHANNEL_COUNT = "channel_count"
        private const val COLUMN_FILE_SIZE = "file_size"
        private const val COLUMN_MODIFIED_AT = "modified_at"
        private const val COLUMN_TRACK_ID = "track_id"
        private const val COLUMN_TITLE = "title"
        private const val COLUMN_ARTIST = "artist"
        private const val COLUMN_PLAY_COUNT = "play_count"
        private const val COLUMN_LISTENED_MS = "listened_ms"
        private const val COLUMN_LAST_PLAYED_AT = "last_played_at"
        private const val COLUMN_STARTED_AT = "started_at"
        private const val COLUMN_NAME = "name"
        private const val COLUMN_CREATED_AT = "created_at"
        private const val COLUMN_PLAYLIST_ID = "playlist_id"
        private const val COLUMN_POSITION = "position"
        private const val COLUMN_OFFSET_MS = "offset_ms"
        private const val COLUMN_AUDIO_HASH = "audio_hash"
        private const val COLUMN_SYNC_UUID = "sync_uuid"
        private const val COLUMN_PARENT_UUID = "parent_uuid"
        private const val COLUMN_UPDATED_AT = "updated_at"
        private const val COLUMN_DELETED_AT = "deleted_at"
        private const val COLUMN_DEVICE_ID = "device_id"
    }
}
