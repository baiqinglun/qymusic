package com.qymusic.player.s3

import com.qymusic.player.data.CloudTrackRecord
import org.json.JSONArray
import org.json.JSONObject
import java.nio.charset.StandardCharsets

data class S3ShardRef(
    val key: String,
    val sha256: String,
    val updatedAt: Long,
)

data class S3Manifest(
    val schemaVersion: Int = SCHEMA_VERSION,
    val commitId: String,
    val updatedAt: Long,
    val updatedBy: String,
    val shards: Map<String, S3ShardRef>,
    val statDevices: List<String> = emptyList(),
    val historyDevices: List<String> = emptyList(),
) {
    fun toJsonBytes(): ByteArray {
        val shardsJson = JSONObject()
        shards.toSortedMap().forEach { (name, ref) ->
            shardsJson.put(
                name,
                JSONObject()
                    .put("key", ref.key)
                    .put("sha256", ref.sha256)
                    .put("updatedAt", ref.updatedAt),
            )
        }
        val obj = JSONObject()
            .put("schemaVersion", schemaVersion)
            .put("commitId", commitId)
            .put("updatedAt", updatedAt)
            .put("updatedBy", updatedBy)
            .put("shards", shardsJson)
            .put("statDevices", JSONArray(statDevices.distinct().sorted()))
            .put("historyDevices", JSONArray(historyDevices.distinct().sorted()))
        return obj.toString().toByteArray(StandardCharsets.UTF_8)
    }

    companion object {
        const val SCHEMA_VERSION = 1
        const val SHARD_CATALOG = "catalog"
        const val SHARD_PLAYLISTS = "playlists"
        const val SHARD_LYRIC_OFFSETS = "lyric_offsets"
        const val SHARD_COMMENTS = "comments"
        const val SHARD_CLIPS = "clips"

        fun fromJsonBytes(bytes: ByteArray): S3Manifest {
            val obj = JSONObject(String(bytes, StandardCharsets.UTF_8))
            val shardsObj = obj.optJSONObject("shards") ?: JSONObject()
            val shards = linkedMapOf<String, S3ShardRef>()
            shardsObj.keys().forEach { name ->
                val item = shardsObj.optJSONObject(name) ?: return@forEach
                shards[name] = S3ShardRef(
                    key = item.optString("key"),
                    sha256 = item.optString("sha256"),
                    updatedAt = item.optLong("updatedAt"),
                )
            }
            val statDevices = jsonArrayToStrings(obj.optJSONArray("statDevices"))
            val historyDevices = jsonArrayToStrings(obj.optJSONArray("historyDevices"))
            return S3Manifest(
                schemaVersion = obj.optInt("schemaVersion", SCHEMA_VERSION),
                commitId = obj.optString("commitId"),
                updatedAt = obj.optLong("updatedAt"),
                updatedBy = obj.optString("updatedBy"),
                shards = shards,
                statDevices = statDevices,
                historyDevices = historyDevices,
            )
        }
    }
}

data class S3CatalogEntry(
    val audioHash: String,
    val title: String,
    val artist: String,
    val album: String,
    val durationMs: Long,
    val quality: String,
    val bitrateKbps: Int = 0,
    val bitDepth: Int = 0,
    val sampleRateHz: Int = 0,
    val channelCount: Int = 0,
    val fileSize: Long = 0L,
    val ext: String = "",
    val mime: String = "",
    val audioObjectKey: String = "",
    val coverObjectKey: String? = null,
    val lyricObjectKey: String? = null,
    val audioUploaded: Boolean = false,
    val updatedAt: Long = 0L,
    val updatedBy: String = "",
    val deletedAt: Long? = null,
) {
    fun toCloudTrackRecord(): CloudTrackRecord = CloudTrackRecord(
        audioHash = audioHash,
        title = title,
        artist = artist,
        album = album,
        durationMs = durationMs,
        quality = quality,
        bitrateKbps = bitrateKbps,
        bitDepth = bitDepth,
        sampleRateHz = sampleRateHz,
        channelCount = channelCount,
        fileSize = fileSize,
        ext = ext,
        mime = mime,
        audioObjectKey = audioObjectKey,
        coverObjectKey = coverObjectKey,
        lyricObjectKey = lyricObjectKey,
        audioUploaded = audioUploaded,
        updatedAt = updatedAt,
        deletedAt = deletedAt,
    )

    companion object {
        fun fromCloudTrackRecord(rec: CloudTrackRecord, deviceId: String): S3CatalogEntry = S3CatalogEntry(
            audioHash = rec.audioHash,
            title = rec.title,
            artist = rec.artist,
            album = rec.album,
            durationMs = rec.durationMs,
            quality = rec.quality,
            bitrateKbps = rec.bitrateKbps,
            bitDepth = rec.bitDepth,
            sampleRateHz = rec.sampleRateHz,
            channelCount = rec.channelCount,
            fileSize = rec.fileSize,
            ext = rec.ext,
            mime = rec.mime,
            audioObjectKey = rec.audioObjectKey,
            coverObjectKey = rec.coverObjectKey,
            lyricObjectKey = rec.lyricObjectKey,
            audioUploaded = rec.audioUploaded,
            updatedAt = rec.updatedAt,
            updatedBy = deviceId,
            deletedAt = rec.deletedAt,
        )
    }
}

data class S3PlaylistEntry(
    val syncUuid: String,
    val name: String,
    val trackHashes: List<String>,
    val updatedAt: Long,
    val updatedBy: String = "",
    val deletedAt: Long? = null,
)

data class S3LyricOffsetEntry(
    val audioHash: String,
    val offsetMs: Long,
    val updatedAt: Long,
    val updatedBy: String = "",
)

data class S3CommentEntry(
    val syncUuid: String,
    val audioHash: String,
    val parentUuid: String?,
    val text: String,
    val emoji: String?,
    val createdAt: Long,
    val updatedAt: Long,
    val updatedBy: String = "",
    val deletedAt: Long? = null,
)

data class S3ClipEntry(
    val syncUuid: String,
    val audioHash: String,
    val name: String,
    val type: String,
    val tag: String,
    val startMs: Long,
    val endMs: Long,
    val createdAtMs: Long,
    val updatedAt: Long,
    val updatedBy: String = "",
    val deletedAt: Long? = null,
)

data class S3ClipRuleEntry(
    val syncUuid: String,
    val name: String,
    val query: String,
    val types: List<String>,
    val tags: List<String>,
    val requireAll: Boolean,
    val createdAtMs: Long,
    val updatedAt: Long,
    val updatedBy: String = "",
    val deletedAt: Long? = null,
)

data class S3ClipsBundle(
    val clips: List<S3ClipEntry> = emptyList(),
    val rules: List<S3ClipRuleEntry> = emptyList(),
)

data class S3DeviceTrackStat(
    val audioHash: String,
    val title: String,
    val artist: String,
    val playCount: Long,
    val listenedMs: Long,
    val lastPlayedAt: Long,
    val updatedAt: Long,
)

data class S3DeviceStatsShard(
    val deviceId: String,
    val updatedAt: Long,
    val tracks: Map<String, S3DeviceTrackStat>,
)

data class S3HistorySessionEntry(
    val syncUuid: String,
    val audioHash: String,
    val startedAt: Long,
    val listenedMs: Long,
    val deviceId: String,
)

data class S3DeviceHistoryShard(
    val deviceId: String,
    val updatedAt: Long,
    val sessions: List<S3HistorySessionEntry>,
)

object S3SyncCodec {
    fun encodeCatalog(entries: List<S3CatalogEntry>): ByteArray {
        val arr = JSONArray()
        entries.sortedBy { it.audioHash }.forEach { e ->
            arr.put(
                JSONObject()
                    .put("audioHash", e.audioHash)
                    .put("title", e.title)
                    .put("artist", e.artist)
                    .put("album", e.album)
                    .put("durationMs", e.durationMs)
                    .put("quality", e.quality)
                    .put("bitrateKbps", e.bitrateKbps)
                    .put("bitDepth", e.bitDepth)
                    .put("sampleRateHz", e.sampleRateHz)
                    .put("channelCount", e.channelCount)
                    .put("fileSize", e.fileSize)
                    .put("ext", e.ext)
                    .put("mime", e.mime)
                    .put("audioObjectKey", e.audioObjectKey)
                    .put("coverObjectKey", e.coverObjectKey ?: JSONObject.NULL)
                    .put("lyricObjectKey", e.lyricObjectKey ?: JSONObject.NULL)
                    .put("audioUploaded", e.audioUploaded)
                    .put("updatedAt", e.updatedAt)
                    .put("updatedBy", e.updatedBy)
                    .put("deletedAt", e.deletedAt ?: JSONObject.NULL),
            )
        }
        return JSONObject().put("tracks", arr).toString().toByteArray(StandardCharsets.UTF_8)
    }

    fun decodeCatalog(bytes: ByteArray): List<S3CatalogEntry> {
        val arr = JSONObject(String(bytes, StandardCharsets.UTF_8)).optJSONArray("tracks") ?: return emptyList()
        return (0 until arr.length()).mapNotNull { i ->
            val o = arr.optJSONObject(i) ?: return@mapNotNull null
            val hash = o.optString("audioHash")
            if (hash.isBlank()) return@mapNotNull null
            S3CatalogEntry(
                audioHash = hash,
                title = o.optString("title"),
                artist = o.optString("artist"),
                album = o.optString("album"),
                durationMs = o.optLong("durationMs"),
                quality = o.optString("quality"),
                bitrateKbps = o.optInt("bitrateKbps"),
                bitDepth = o.optInt("bitDepth"),
                sampleRateHz = o.optInt("sampleRateHz"),
                channelCount = o.optInt("channelCount"),
                fileSize = o.optLong("fileSize"),
                ext = o.optString("ext"),
                mime = o.optString("mime"),
                audioObjectKey = o.optString("audioObjectKey"),
                coverObjectKey = optNullableString(o, "coverObjectKey"),
                lyricObjectKey = optNullableString(o, "lyricObjectKey"),
                audioUploaded = o.optBoolean("audioUploaded", false),
                updatedAt = o.optLong("updatedAt"),
                updatedBy = o.optString("updatedBy"),
                deletedAt = optNullableLong(o, "deletedAt"),
            )
        }
    }

    fun encodePlaylists(entries: List<S3PlaylistEntry>): ByteArray {
        val arr = JSONArray()
        entries.sortedBy { it.syncUuid }.forEach { e ->
            arr.put(
                JSONObject()
                    .put("syncUuid", e.syncUuid)
                    .put("name", e.name)
                    .put("trackHashes", JSONArray(e.trackHashes))
                    .put("updatedAt", e.updatedAt)
                    .put("updatedBy", e.updatedBy)
                    .put("deletedAt", e.deletedAt ?: JSONObject.NULL),
            )
        }
        return JSONObject().put("playlists", arr).toString().toByteArray(StandardCharsets.UTF_8)
    }

    fun decodePlaylists(bytes: ByteArray): List<S3PlaylistEntry> {
        val arr = JSONObject(String(bytes, StandardCharsets.UTF_8)).optJSONArray("playlists") ?: return emptyList()
        return (0 until arr.length()).mapNotNull { i ->
            val o = arr.optJSONObject(i) ?: return@mapNotNull null
            val uuid = o.optString("syncUuid")
            if (uuid.isBlank()) return@mapNotNull null
            S3PlaylistEntry(
                syncUuid = uuid,
                name = o.optString("name"),
                trackHashes = jsonArrayToStrings(o.optJSONArray("trackHashes")),
                updatedAt = o.optLong("updatedAt"),
                updatedBy = o.optString("updatedBy"),
                deletedAt = optNullableLong(o, "deletedAt"),
            )
        }
    }

    fun encodeLyricOffsets(entries: List<S3LyricOffsetEntry>): ByteArray {
        val arr = JSONArray()
        entries.sortedBy { it.audioHash }.forEach { e ->
            arr.put(
                JSONObject()
                    .put("audioHash", e.audioHash)
                    .put("offsetMs", e.offsetMs)
                    .put("updatedAt", e.updatedAt)
                    .put("updatedBy", e.updatedBy),
            )
        }
        return JSONObject().put("offsets", arr).toString().toByteArray(StandardCharsets.UTF_8)
    }

    fun decodeLyricOffsets(bytes: ByteArray): List<S3LyricOffsetEntry> {
        val arr = JSONObject(String(bytes, StandardCharsets.UTF_8)).optJSONArray("offsets") ?: return emptyList()
        return (0 until arr.length()).mapNotNull { i ->
            val o = arr.optJSONObject(i) ?: return@mapNotNull null
            val hash = o.optString("audioHash")
            if (hash.isBlank()) return@mapNotNull null
            S3LyricOffsetEntry(
                audioHash = hash,
                offsetMs = o.optLong("offsetMs"),
                updatedAt = o.optLong("updatedAt"),
                updatedBy = o.optString("updatedBy"),
            )
        }
    }

    fun encodeComments(entries: List<S3CommentEntry>): ByteArray {
        val arr = JSONArray()
        entries.sortedBy { it.syncUuid }.forEach { e ->
            arr.put(
                JSONObject()
                    .put("syncUuid", e.syncUuid)
                    .put("audioHash", e.audioHash)
                    .put("parentUuid", e.parentUuid ?: JSONObject.NULL)
                    .put("text", e.text)
                    .put("emoji", e.emoji ?: JSONObject.NULL)
                    .put("createdAt", e.createdAt)
                    .put("updatedAt", e.updatedAt)
                    .put("updatedBy", e.updatedBy)
                    .put("deletedAt", e.deletedAt ?: JSONObject.NULL),
            )
        }
        return JSONObject().put("comments", arr).toString().toByteArray(StandardCharsets.UTF_8)
    }

    fun decodeComments(bytes: ByteArray): List<S3CommentEntry> {
        val arr = JSONObject(String(bytes, StandardCharsets.UTF_8)).optJSONArray("comments") ?: return emptyList()
        return (0 until arr.length()).mapNotNull { i ->
            val o = arr.optJSONObject(i) ?: return@mapNotNull null
            val uuid = o.optString("syncUuid")
            val hash = o.optString("audioHash")
            if (uuid.isBlank() || hash.isBlank()) return@mapNotNull null
            S3CommentEntry(
                syncUuid = uuid,
                audioHash = hash,
                parentUuid = optNullableString(o, "parentUuid"),
                text = o.optString("text"),
                emoji = optNullableString(o, "emoji"),
                createdAt = o.optLong("createdAt"),
                updatedAt = o.optLong("updatedAt"),
                updatedBy = o.optString("updatedBy"),
                deletedAt = optNullableLong(o, "deletedAt"),
            )
        }
    }

    fun encodeClips(bundle: S3ClipsBundle): ByteArray {
        val clipsArr = JSONArray()
        bundle.clips.sortedBy { it.syncUuid }.forEach { c ->
            clipsArr.put(
                JSONObject()
                    .put("syncUuid", c.syncUuid)
                    .put("audioHash", c.audioHash)
                    .put("name", c.name)
                    .put("type", c.type)
                    .put("tag", c.tag)
                    .put("startMs", c.startMs)
                    .put("endMs", c.endMs)
                    .put("createdAtMs", c.createdAtMs)
                    .put("updatedAt", c.updatedAt)
                    .put("updatedBy", c.updatedBy)
                    .put("deletedAt", c.deletedAt ?: JSONObject.NULL),
            )
        }
        val rulesArr = JSONArray()
        bundle.rules.sortedBy { it.syncUuid }.forEach { r ->
            rulesArr.put(
                JSONObject()
                    .put("syncUuid", r.syncUuid)
                    .put("name", r.name)
                    .put("query", r.query)
                    .put("types", JSONArray(r.types))
                    .put("tags", JSONArray(r.tags))
                    .put("requireAll", r.requireAll)
                    .put("createdAtMs", r.createdAtMs)
                    .put("updatedAt", r.updatedAt)
                    .put("updatedBy", r.updatedBy)
                    .put("deletedAt", r.deletedAt ?: JSONObject.NULL),
            )
        }
        return JSONObject()
            .put("clips", clipsArr)
            .put("rules", rulesArr)
            .toString()
            .toByteArray(StandardCharsets.UTF_8)
    }

    fun decodeClips(bytes: ByteArray): S3ClipsBundle {
        val root = JSONObject(String(bytes, StandardCharsets.UTF_8))
        val clipsArr = root.optJSONArray("clips") ?: JSONArray()
        val clips = (0 until clipsArr.length()).mapNotNull { i ->
            val o = clipsArr.optJSONObject(i) ?: return@mapNotNull null
            val uuid = o.optString("syncUuid")
            val hash = o.optString("audioHash")
            if (uuid.isBlank() || hash.isBlank()) return@mapNotNull null
            S3ClipEntry(
                syncUuid = uuid,
                audioHash = hash,
                name = o.optString("name"),
                type = o.optString("type"),
                tag = o.optString("tag"),
                startMs = o.optLong("startMs"),
                endMs = o.optLong("endMs"),
                createdAtMs = o.optLong("createdAtMs"),
                updatedAt = o.optLong("updatedAt"),
                updatedBy = o.optString("updatedBy"),
                deletedAt = optNullableLong(o, "deletedAt"),
            )
        }
        val rulesArr = root.optJSONArray("rules") ?: JSONArray()
        val rules = (0 until rulesArr.length()).mapNotNull { i ->
            val o = rulesArr.optJSONObject(i) ?: return@mapNotNull null
            val uuid = o.optString("syncUuid")
            if (uuid.isBlank()) return@mapNotNull null
            S3ClipRuleEntry(
                syncUuid = uuid,
                name = o.optString("name"),
                query = o.optString("query"),
                types = jsonArrayToStrings(o.optJSONArray("types")),
                tags = jsonArrayToStrings(o.optJSONArray("tags")),
                requireAll = o.optBoolean("requireAll", true),
                createdAtMs = o.optLong("createdAtMs"),
                updatedAt = o.optLong("updatedAt"),
                updatedBy = o.optString("updatedBy"),
                deletedAt = optNullableLong(o, "deletedAt"),
            )
        }
        return S3ClipsBundle(clips = clips, rules = rules)
    }

    fun encodeDeviceStats(shard: S3DeviceStatsShard): ByteArray {
        val arr = JSONArray()
        shard.tracks.values.sortedBy { it.audioHash }.forEach { t ->
            arr.put(
                JSONObject()
                    .put("audioHash", t.audioHash)
                    .put("title", t.title)
                    .put("artist", t.artist)
                    .put("playCount", t.playCount)
                    .put("listenedMs", t.listenedMs)
                    .put("lastPlayedAt", t.lastPlayedAt)
                    .put("updatedAt", t.updatedAt),
            )
        }
        return JSONObject()
            .put("deviceId", shard.deviceId)
            .put("updatedAt", shard.updatedAt)
            .put("tracks", arr)
            .toString()
            .toByteArray(StandardCharsets.UTF_8)
    }

    fun decodeDeviceStats(bytes: ByteArray): S3DeviceStatsShard {
        val root = JSONObject(String(bytes, StandardCharsets.UTF_8))
        val deviceId = root.optString("deviceId")
        val updatedAt = root.optLong("updatedAt")
        val arr = root.optJSONArray("tracks") ?: JSONArray()
        val map = linkedMapOf<String, S3DeviceTrackStat>()
        for (i in 0 until arr.length()) {
            val o = arr.optJSONObject(i) ?: continue
            val hash = o.optString("audioHash")
            if (hash.isBlank()) continue
            map[hash] = S3DeviceTrackStat(
                audioHash = hash,
                title = o.optString("title"),
                artist = o.optString("artist"),
                playCount = o.optLong("playCount"),
                listenedMs = o.optLong("listenedMs"),
                lastPlayedAt = o.optLong("lastPlayedAt"),
                updatedAt = o.optLong("updatedAt"),
            )
        }
        return S3DeviceStatsShard(deviceId = deviceId, updatedAt = updatedAt, tracks = map)
    }

    fun encodeDeviceHistory(shard: S3DeviceHistoryShard): ByteArray {
        val arr = JSONArray()
        shard.sessions.forEach { s ->
            arr.put(
                JSONObject()
                    .put("syncUuid", s.syncUuid)
                    .put("audioHash", s.audioHash)
                    .put("startedAt", s.startedAt)
                    .put("listenedMs", s.listenedMs)
                    .put("deviceId", s.deviceId),
            )
        }
        return JSONObject()
            .put("deviceId", shard.deviceId)
            .put("updatedAt", shard.updatedAt)
            .put("sessions", arr)
            .toString()
            .toByteArray(StandardCharsets.UTF_8)
    }

    fun decodeDeviceHistory(bytes: ByteArray): S3DeviceHistoryShard {
        val root = JSONObject(String(bytes, StandardCharsets.UTF_8))
        val deviceId = root.optString("deviceId")
        val updatedAt = root.optLong("updatedAt")
        val arr = root.optJSONArray("sessions") ?: JSONArray()
        val sessions = (0 until arr.length()).mapNotNull { i ->
            val o = arr.optJSONObject(i) ?: return@mapNotNull null
            val uuid = o.optString("syncUuid")
            val hash = o.optString("audioHash")
            if (uuid.isBlank() || hash.isBlank()) return@mapNotNull null
            S3HistorySessionEntry(
                syncUuid = uuid,
                audioHash = hash,
                startedAt = o.optLong("startedAt"),
                listenedMs = o.optLong("listenedMs"),
                deviceId = o.optString("deviceId").ifBlank { deviceId },
            )
        }
        return S3DeviceHistoryShard(deviceId = deviceId, updatedAt = updatedAt, sessions = sessions)
    }
}

private fun jsonArrayToStrings(array: JSONArray?): List<String> {
    if (array == null) return emptyList()
    return (0 until array.length()).mapNotNull { i ->
        array.optString(i)?.takeIf { it.isNotBlank() }
    }
}

private fun optNullableString(obj: JSONObject, key: String): String? =
    if (obj.has(key) && !obj.isNull(key)) obj.optString(key).takeIf { it.isNotBlank() } else null

private fun optNullableLong(obj: JSONObject, key: String): Long? =
    if (obj.has(key) && !obj.isNull(key)) obj.optLong(key).takeIf { it > 0L } else null
