package com.qymusic.player.s3

/**
 * 纯 JVM 多端冲突无丢失合并引擎（严格对应定稿架构设计规格第 3 节）。
 *
 * 所有合并函数均满足确定性、幂等性与交换律：
 * - `catalog`：按 audioHash LWW，audioUploaded 取 OR，墓碑 deletedAt 与复活（updatedAt > deletedAt 清空 deletedAt）
 * - `playlists`：按 syncUuid LWW by updatedAt（同毫秒按 deviceId 字典序决胜），保留墓碑
 * - `lyric_offsets`：按 audioHash LWW by updatedAt
 * - `comments`：按 syncUuid LWW by updatedAt（墓碑优先生效），保留 parentUuid 并重建合法父子引用
 * - `clips` & `rules`：按 syncUuid LWW by updatedAt + 墓碑
 * - `stats/<deviceId>`：跨设备按 audioHash 对 playCount 与 listenedMs 求和、lastPlayedAt 取最大（CRDT G-Counter）
 * - `history/<deviceId>`：按 syncUuid 并集去重，按 startedAt DESC 排序
 */
object S3SyncMerger {

    fun mergeCatalog(
        local: List<S3CatalogEntry>,
        remote: List<S3CatalogEntry>,
    ): List<S3CatalogEntry> {
        val merged = linkedMapOf<String, S3CatalogEntry>()
        (local + remote).forEach { entry ->
            val current = merged[entry.audioHash]
            merged[entry.audioHash] = if (current == null) {
                normalizeCatalogTombstone(entry)
            } else {
                mergeSingleCatalogEntry(current, entry)
            }
        }
        return merged.values.sortedBy { it.audioHash }
    }

    private fun mergeSingleCatalogEntry(a: S3CatalogEntry, b: S3CatalogEntry): S3CatalogEntry {
        val na = normalizeCatalogTombstone(a)
        val nb = normalizeCatalogTombstone(b)
        val winner = pickLww(na, nb, { it.updatedAt }, { it.updatedBy })
        val loser = if (winner === na) nb else na

        // 墓碑与复活判定：取双方最新的有效删除时间戳；若胜出者的活跃 updatedAt 严格大于最新 deletedAt，说明已重新上传复活
        val latestDeletedAt = listOfNotNull(na.deletedAt, nb.deletedAt).maxOrNull()
        val isAlive = if (latestDeletedAt == null) {
            true
        } else {
            winner.deletedAt == null && winner.updatedAt > latestDeletedAt
        }

        val effectiveDeletedAt = if (isAlive) null else latestDeletedAt
        val effectiveUpdatedAt = maxOf(winner.updatedAt, effectiveDeletedAt ?: 0L)

        // audioUploaded 取 OR（只要未删除且任一端已上传即视为已上传）
        val mergedAudioUploaded = if (isAlive) {
            na.audioUploaded || nb.audioUploaded
        } else {
            false
        }

        return winner.copy(
            title = winner.title.ifBlank { loser.title },
            artist = winner.artist.ifBlank { loser.artist },
            album = winner.album.ifBlank { loser.album },
            durationMs = if (winner.durationMs > 0L) winner.durationMs else loser.durationMs,
            quality = winner.quality.ifBlank { loser.quality },
            bitrateKbps = if (winner.bitrateKbps > 0) winner.bitrateKbps else loser.bitrateKbps,
            bitDepth = if (winner.bitDepth > 0) winner.bitDepth else loser.bitDepth,
            sampleRateHz = if (winner.sampleRateHz > 0) winner.sampleRateHz else loser.sampleRateHz,
            channelCount = if (winner.channelCount > 0) winner.channelCount else loser.channelCount,
            fileSize = if (winner.fileSize > 0L) winner.fileSize else loser.fileSize,
            ext = winner.ext.ifBlank { loser.ext },
            mime = winner.mime.ifBlank { loser.mime },
            audioObjectKey = winner.audioObjectKey.ifBlank { loser.audioObjectKey },
            coverObjectKey = winner.coverObjectKey ?: loser.coverObjectKey,
            lyricObjectKey = winner.lyricObjectKey ?: loser.lyricObjectKey,
            audioUploaded = mergedAudioUploaded,
            updatedAt = effectiveUpdatedAt,
            deletedAt = effectiveDeletedAt,
        )
    }

    private fun normalizeCatalogTombstone(entry: S3CatalogEntry): S3CatalogEntry {
        val del = entry.deletedAt ?: return entry
        return if (entry.updatedAt > del) {
            // 复活：删除之后又有新的上传/更新
            entry.copy(deletedAt = null)
        } else {
            entry.copy(updatedAt = maxOf(entry.updatedAt, del), audioUploaded = false)
        }
    }

    fun mergePlaylists(
        local: List<S3PlaylistEntry>,
        remote: List<S3PlaylistEntry>,
    ): List<S3PlaylistEntry> {
        val merged = linkedMapOf<String, S3PlaylistEntry>()
        (local + remote).forEach { entry ->
            val current = merged[entry.syncUuid]
            merged[entry.syncUuid] = if (current == null) {
                entry
            } else {
                pickLww(current, entry, { it.updatedAt }, { it.updatedBy })
            }
        }
        return merged.values.sortedBy { it.syncUuid }
    }

    fun mergeLyricOffsets(
        local: List<S3LyricOffsetEntry>,
        remote: List<S3LyricOffsetEntry>,
    ): List<S3LyricOffsetEntry> {
        val merged = linkedMapOf<String, S3LyricOffsetEntry>()
        (local + remote).forEach { entry ->
            val current = merged[entry.audioHash]
            merged[entry.audioHash] = if (current == null) {
                entry
            } else {
                pickLww(current, entry, { it.updatedAt }, { it.updatedBy })
            }
        }
        return merged.values.sortedBy { it.audioHash }
    }

    fun mergeComments(
        local: List<S3CommentEntry>,
        remote: List<S3CommentEntry>,
    ): List<S3CommentEntry> {
        val merged = linkedMapOf<String, S3CommentEntry>()
        (local + remote).forEach { entry ->
            val current = merged[entry.syncUuid]
            merged[entry.syncUuid] = if (current == null) {
                entry
            } else {
                mergeSingleComment(current, entry)
            }
        }
        // 重建树引用一致性：若父评论已删除或不存在，保留子评论并按规范将其 parentUuid 置空（降级为顶级评论，不丢失评论）
        val activeUuids = merged.values.filter { it.deletedAt == null }.map { it.syncUuid }.toSet()
        return merged.values.map { item ->
            if (item.deletedAt == null && item.parentUuid != null && item.parentUuid !in activeUuids) {
                item.copy(parentUuid = null)
            } else {
                item
            }
        }.sortedBy { it.syncUuid }
    }

    private fun mergeSingleComment(a: S3CommentEntry, b: S3CommentEntry): S3CommentEntry {
        // 墓碑在同时间戳或更新时间戳下优先生效
        val aEff = maxOf(a.updatedAt, a.deletedAt ?: 0L)
        val bEff = maxOf(b.updatedAt, b.deletedAt ?: 0L)
        return when {
            aEff != bEff -> if (aEff > bEff) a else b
            a.deletedAt != null && b.deletedAt == null -> a
            b.deletedAt != null && a.deletedAt == null -> b
            else -> if (a.updatedBy >= b.updatedBy) a else b
        }
    }

    fun mergeClips(
        local: List<S3ClipEntry>,
        remote: List<S3ClipEntry>,
    ): List<S3ClipEntry> {
        val merged = linkedMapOf<String, S3ClipEntry>()
        (local + remote).forEach { entry ->
            val current = merged[entry.syncUuid]
            merged[entry.syncUuid] = if (current == null) {
                entry
            } else {
                val aEff = maxOf(current.updatedAt, current.deletedAt ?: 0L)
                val bEff = maxOf(entry.updatedAt, entry.deletedAt ?: 0L)
                when {
                    aEff != bEff -> if (aEff > bEff) current else entry
                    current.deletedAt != null && entry.deletedAt == null -> current
                    entry.deletedAt != null && current.deletedAt == null -> entry
                    else -> if (current.updatedBy >= entry.updatedBy) current else entry
                }
            }
        }
        return merged.values.sortedBy { it.syncUuid }
    }

    fun mergeClipRules(
        local: List<S3ClipRuleEntry>,
        remote: List<S3ClipRuleEntry>,
    ): List<S3ClipRuleEntry> {
        val merged = linkedMapOf<String, S3ClipRuleEntry>()
        (local + remote).forEach { entry ->
            val current = merged[entry.syncUuid]
            merged[entry.syncUuid] = if (current == null) {
                entry
            } else {
                val aEff = maxOf(current.updatedAt, current.deletedAt ?: 0L)
                val bEff = maxOf(entry.updatedAt, entry.deletedAt ?: 0L)
                when {
                    aEff != bEff -> if (aEff > bEff) current else entry
                    current.deletedAt != null && entry.deletedAt == null -> current
                    entry.deletedAt != null && current.deletedAt == null -> entry
                    else -> if (current.updatedBy >= entry.updatedBy) current else entry
                }
            }
        }
        return merged.values.sortedBy { it.syncUuid }
    }

    /**
     * 按设备分片 CRDT 聚合统计：对所有设备的 playCount、listenedMs 求和，lastPlayedAt 取最大值。
     * 同一设备多次传入以 updatedAt 更新的分片为准（保证幂等）。
     */
    fun aggregateStatsAcrossDevices(shards: List<S3DeviceStatsShard>): Map<String, S3DeviceTrackStat> {
        val latestByDevice = linkedMapOf<String, S3DeviceStatsShard>()
        shards.forEach { shard ->
            val prev = latestByDevice[shard.deviceId]
            if (prev == null || shard.updatedAt >= prev.updatedAt) {
                latestByDevice[shard.deviceId] = shard
            }
        }
        val summed = linkedMapOf<String, S3DeviceTrackStat>()
        latestByDevice.values.forEach { shard ->
            shard.tracks.values.forEach { stat ->
                val acc = summed[stat.audioHash]
                summed[stat.audioHash] = if (acc == null) {
                    stat
                } else {
                    acc.copy(
                        title = acc.title.ifBlank { stat.title },
                        artist = acc.artist.ifBlank { stat.artist },
                        playCount = acc.playCount + stat.playCount,
                        listenedMs = acc.listenedMs + stat.listenedMs,
                        lastPlayedAt = maxOf(acc.lastPlayedAt, stat.lastPlayedAt),
                        updatedAt = maxOf(acc.updatedAt, stat.updatedAt),
                    )
                }
            }
        }
        return summed
    }

    /**
     * 按设备分片播放历史合并：按 syncUuid 并集去重，保留更长的 listenedMs，按 startedAt DESC 排序。
     */
    fun mergeHistoryAcrossDevices(
        shards: List<S3DeviceHistoryShard>,
    ): List<S3HistorySessionEntry> {
        val byUuid = linkedMapOf<String, S3HistorySessionEntry>()
        shards.forEach { shard ->
            shard.sessions.forEach { session ->
                val prev = byUuid[session.syncUuid]
                byUuid[session.syncUuid] = if (prev == null) {
                    session
                } else {
                    prev.copy(
                        listenedMs = maxOf(prev.listenedMs, session.listenedMs),
                    )
                }
            }
        }
        return byUuid.values.sortedWith(
            compareByDescending<S3HistorySessionEntry> { it.startedAt }
                .thenBy { it.syncUuid },
        )
    }

    private inline fun <T> pickLww(
        a: T,
        b: T,
        updatedAtOf: (T) -> Long,
        deviceIdOf: (T) -> String,
    ): T {
        val ta = updatedAtOf(a)
        val tb = updatedAtOf(b)
        return when {
            ta > tb -> a
            tb > ta -> b
            else -> if (deviceIdOf(a) >= deviceIdOf(b)) a else b
        }
    }
}
