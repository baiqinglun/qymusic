package com.qymusic.player.s3

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class S3SyncMergerTest {

    @Test
    fun `catalog merge applies LWW, audioUploaded OR, tombstone deletion, and resurrection`() {
        val local = listOf(
            // 1. 同曲目：本机已上传音频，远端未上传但标题更新
            S3CatalogEntry(
                audioHash = "hash1",
                title = "Old Title",
                artist = "Artist",
                album = "Album",
                durationMs = 200_000L,
                quality = "SQ",
                audioUploaded = true,
                updatedAt = 100L,
                updatedBy = "devA",
            ),
            // 2. 删除墓碑：本机于 t=300 删除
            S3CatalogEntry(
                audioHash = "hash2",
                title = "To Delete",
                artist = "A",
                album = "",
                durationMs = 100_000L,
                quality = "HQ",
                audioUploaded = false,
                updatedAt = 300L,
                updatedBy = "devA",
                deletedAt = 300L,
            ),
            // 3. 复活：曾于 t=200 被删除，后在 t=500 重新上传（updatedAt > deletedAt）
            S3CatalogEntry(
                audioHash = "hash3",
                title = "Resurrected",
                artist = "B",
                album = "",
                durationMs = 180_000L,
                quality = "Hi-Res",
                audioUploaded = true,
                updatedAt = 500L,
                updatedBy = "devA",
                deletedAt = null,
            ),
        )
        val remote = listOf(
            S3CatalogEntry(
                audioHash = "hash1",
                title = "New Title",
                artist = "Artist",
                album = "Album",
                durationMs = 200_000L,
                quality = "SQ",
                audioUploaded = false,
                updatedAt = 250L,
                updatedBy = "devB",
            ),
            S3CatalogEntry(
                audioHash = "hash2",
                title = "To Delete",
                artist = "A",
                album = "",
                durationMs = 100_000L,
                quality = "HQ",
                audioUploaded = true,
                updatedAt = 200L,
                updatedBy = "devB",
                deletedAt = null,
            ),
            S3CatalogEntry(
                audioHash = "hash3",
                title = "Old Deleted",
                artist = "B",
                album = "",
                durationMs = 180_000L,
                quality = "Hi-Res",
                audioUploaded = false,
                updatedAt = 200L,
                updatedBy = "devB",
                deletedAt = 200L,
            ),
        )

        val merged = S3SyncMerger.mergeCatalog(local, remote).associateBy { it.audioHash }

        // hash1: 标题取远端更新，但 audioUploaded 取 OR 为 true
        assertEquals("New Title", merged["hash1"]!!.title)
        assertTrue(merged["hash1"]!!.audioUploaded)
        assertNull(merged["hash1"]!!.deletedAt)

        // hash2: 被墓碑删除
        assertEquals(300L, merged["hash2"]!!.deletedAt)
        assertFalse(merged["hash2"]!!.audioUploaded)

        // hash3: 复活成功，deletedAt 为 null 且 audioUploaded 为 true
        assertNull(merged["hash3"]!!.deletedAt)
        assertTrue(merged["hash3"]!!.audioUploaded)
        assertEquals("Resurrected", merged["hash3"]!!.title)
    }

    @Test
    fun `playlists merge uses LWW by updatedAt with deterministic deviceId tiebreak`() {
        val local = listOf(
            S3PlaylistEntry("u1", "A-Edit", listOf("h1", "h2"), updatedAt = 1000L, updatedBy = "devA"),
            S3PlaylistEntry("u2", "LocalOnly", listOf("h3"), updatedAt = 500L, updatedBy = "devA"),
        )
        val remote = listOf(
            // 同毫秒冲突：devB > devA（字典序决胜）
            S3PlaylistEntry("u1", "B-Edit", listOf("h1", "h4"), updatedAt = 1000L, updatedBy = "devB"),
            S3PlaylistEntry("u3", "RemoteOnly", listOf("h5"), updatedAt = 600L, updatedBy = "devB"),
        )

        val merged = S3SyncMerger.mergePlaylists(local, remote).associateBy { it.syncUuid }
        assertEquals(3, merged.size)
        assertEquals("B-Edit", merged["u1"]!!.name)
        assertEquals(listOf("h1", "h4"), merged["u1"]!!.trackHashes)
        assertEquals("LocalOnly", merged["u2"]!!.name)
        assertEquals("RemoteOnly", merged["u3"]!!.name)
    }

    @Test
    fun `stats CRDT sums playCount and listenedMs across devices without double counting`() {
        val devA = S3DeviceStatsShard(
            deviceId = "devA",
            updatedAt = 100L,
            tracks = mapOf(
                "h1" to S3DeviceTrackStat("h1", "Song 1", "Singer", playCount = 5, listenedMs = 50_000, lastPlayedAt = 1000, updatedAt = 100),
            ),
        )
        val devB = S3DeviceStatsShard(
            deviceId = "devB",
            updatedAt = 200L,
            tracks = mapOf(
                "h1" to S3DeviceTrackStat("h1", "Song 1", "Singer", playCount = 3, listenedMs = 30_000, lastPlayedAt = 2000, updatedAt = 200),
                "h2" to S3DeviceTrackStat("h2", "Song 2", "Singer2", playCount = 2, listenedMs = 15_000, lastPlayedAt = 1500, updatedAt = 200),
            ),
        )
        // 传入 devA 的旧版本验证同设备幂等不重复累加
        val devAOld = devA.copy(updatedAt = 50L)

        val sum = S3SyncMerger.aggregateStatsAcrossDevices(listOf(devAOld, devA, devB))
        assertEquals(8L, sum["h1"]!!.playCount)
        assertEquals(80_000L, sum["h1"]!!.listenedMs)
        assertEquals(2000L, sum["h1"]!!.lastPlayedAt)
        assertEquals(2L, sum["h2"]!!.playCount)
    }

    @Test
    fun `history merge deduplicates by syncUuid and orders descending by startedAt`() {
        val shardA = S3DeviceHistoryShard(
            deviceId = "devA",
            updatedAt = 100,
            sessions = listOf(
                S3HistorySessionEntry("s1", "h1", startedAt = 1000L, listenedMs = 12_000L, deviceId = "devA"),
                S3HistorySessionEntry("s2", "h2", startedAt = 3000L, listenedMs = 20_000L, deviceId = "devA"),
            ),
        )
        val shardB = S3DeviceHistoryShard(
            deviceId = "devB",
            updatedAt = 200,
            sessions = listOf(
                // 重复 syncUuid（s1），保留更长的 listenedMs
                S3HistorySessionEntry("s1", "h1", startedAt = 1000L, listenedMs = 18_000L, deviceId = "devA"),
                S3HistorySessionEntry("s3", "h1", startedAt = 2000L, listenedMs = 9_000L, deviceId = "devB"),
            ),
        )

        val merged = S3SyncMerger.mergeHistoryAcrossDevices(listOf(shardA, shardB))
        assertEquals(listOf("s2", "s3", "s1"), merged.map { it.syncUuid })
        assertEquals(18_000L, merged.first { it.syncUuid == "s1" }.listenedMs)
    }

    @Test
    fun `comments merge preserves thread parentUuid and promotes orphan when parent is deleted`() {
        val local = listOf(
            S3CommentEntry("c-root-alive", "h1", null, "Root 1", null, 100, 100, "devA", null),
            S3CommentEntry("c-child-1", "h1", "c-root-alive", "Reply 1", null, 150, 150, "devA", null),
            // 父评论在远端被删
            S3CommentEntry("c-root-dead", "h1", null, "Root 2", null, 100, 100, "devA", null),
            S3CommentEntry("c-child-orphan", "h1", "c-root-dead", "Reply to deleted", null, 160, 160, "devA", null),
        )
        val remote = listOf(
            S3CommentEntry("c-root-dead", "h1", null, "Root 2", null, 100, 300, "devB", deletedAt = 300),
        )

        val merged = S3SyncMerger.mergeComments(local, remote).associateBy { it.syncUuid }
        assertEquals("c-root-alive", merged["c-child-1"]!!.parentUuid)
        assertEquals(300L, merged["c-root-dead"]!!.deletedAt)
        // 父评论被删后，子评论保留但降级为顶级评论（parentUuid = null）
        assertNull(merged["c-child-orphan"]!!.deletedAt)
        assertNull(merged["c-child-orphan"]!!.parentUuid)
    }

    @Test
    fun `clips and clip rules merge respects tombstones`() {
        val localClips = listOf(
            S3ClipEntry("clip1", "h1", "副歌", "副歌", "燃", 10_000, 40_000, 100, updatedAt = 200, updatedBy = "devA", deletedAt = 200),
            S3ClipEntry("clip2", "h1", "前奏", "前奏", "", 0, 15_000, 120, updatedAt = 120, updatedBy = "devA", deletedAt = null),
        )
        val remoteClips = listOf(
            S3ClipEntry("clip1", "h1", "副歌", "副歌", "燃", 10_000, 40_000, 100, updatedAt = 150, updatedBy = "devB", deletedAt = null),
        )
        val mergedClips = S3SyncMerger.mergeClips(localClips, remoteClips).associateBy { it.syncUuid }
        assertEquals(200L, mergedClips["clip1"]!!.deletedAt)
        assertNull(mergedClips["clip2"]!!.deletedAt)
    }
}
