package com.qymusic.player.data

import android.content.Context
import org.json.JSONArray
import org.json.JSONObject

/** 片段类型预设：类型从预设里单选，标签是自由输入的自定义字段。 */
val CLIP_TYPES = listOf("前奏", "主歌", "副歌", "间奏", "尾奏")

/** 一条音乐片段：某首歌的 [startMs, endMs] 区间，带类型、名称与标签。 */
data class MusicClip(
    val id: String,
    val trackId: String,
    val name: String,
    val type: String = "",
    val tag: String = "",
    val startMs: Long,
    val endMs: Long,
    val createdAtMs: Long,
    val syncUuid: String = id,
    val audioHash: String? = null,
    val updatedAtMs: Long = createdAtMs,
    val deletedAtMs: Long? = null,
)

/** 一条片段播放规则：按歌曲名关键字 + 类型集合 + 标签集合筛选并连播。 */
data class ClipPlaybackRule(
    val id: String,
    val name: String,
    val query: String = "",
    val types: List<String> = emptyList(),
    val tags: List<String> = emptyList(),
    /** true = 类型与标签同时满足（与）；false = 满足其一即可（或）。 */
    val requireAll: Boolean = true,
    val createdAtMs: Long = 0L,
    val syncUuid: String = id,
    val updatedAtMs: Long = createdAtMs,
    val deletedAtMs: Long? = null,
)

/**
 * 片段筛选：歌曲名关键字（包含、忽略大小写）+ 类型集合 + 标签集合。
 * 类型与标签都有值时按 [requireAll] 取「与 / 或」，只有其一时按该条件单独筛选。
 */
fun clipMatchesFilter(
    clip: MusicClip,
    trackTitle: String,
    query: String,
    types: List<String>,
    tags: List<String>,
    requireAll: Boolean,
): Boolean {
    val queryOk = query.isBlank() ||
        trackTitle.lowercase().contains(query.trim().lowercase())
    val typeOk = types.isEmpty() || clip.type in types
    val tagOk = tags.isEmpty() || clip.tag in tags
    val combined = when {
        types.isNotEmpty() && tags.isNotEmpty() ->
            if (requireAll) typeOk && tagOk else typeOk || tagOk
        types.isNotEmpty() -> typeOk
        tags.isNotEmpty() -> tagOk
        else -> true
    }
    return queryOk && combined
}

/** 片段播放时，播放页 / 播放条标题去掉尾部的起止位置后缀（队列里仍显示全名）。 */
fun stripClipRangeSuffix(title: String): String =
    title.replace(Regex(""" \d{1,2}:\d{2}\.\d~\d{1,2}:\d{2}\.\d$"""), "")

fun musicClipDisplayName(trackTitle: String, startMs: Long, endMs: Long): String {
    fun fmt(ms: Long): String {
        val total = ms / 1000
        val cents = (ms % 1000) / 100
        return String.format(java.util.Locale.US, "%d:%02d.%d", total / 60, total % 60, cents)
    }
    return trackTitle + " " + fmt(startMs) + "~" + fmt(endMs)
}

/**
 * 音乐片段仓库：持久化在 SharedPreferences（JSON 数组），
 * 新片段插到最前，列表按创建时间倒序展示。播放规则也在这里持久化。
 */
class MusicClipStore(context: Context) {
    private val app = context.applicationContext
    private val prefs = app.getSharedPreferences(PREFERENCES_NAME, Context.MODE_PRIVATE)

    fun all(): List<MusicClip> = allIncludingDeleted().filter { it.deletedAtMs == null }

    fun allIncludingDeleted(): List<MusicClip> = runCatching {
        val array = JSONArray(prefs.getString(KEY_CLIPS, null).orEmpty())
        (0 until array.length()).mapNotNull { index ->
            val item = array.optJSONObject(index) ?: return@mapNotNull null
            val id = item.optString("id")
            val trackId = item.optString("trackId")
            if (id.isBlank() || trackId.isBlank()) return@mapNotNull null
            val tag = item.optString("tag")
            // 旧数据没有 type 字段：tag 命中类型预设的迁移为类型（tag 保留不丢数据）
            val storedType = item.optString("type")
            val createdAt = item.optLong("createdAtMs")
            val syncUuid = item.optString("syncUuid").ifBlank { id }
            val audioHash = item.optString("audioHash").takeIf { it.isNotBlank() }
                ?: extractS3AudioHash(trackId)
            val updatedAt = item.optLong("updatedAtMs", createdAt).takeIf { it > 0L } ?: createdAt
            val deletedAt = if (item.has("deletedAtMs") && !item.isNull("deletedAtMs")) {
                item.optLong("deletedAtMs").takeIf { it > 0L }
            } else {
                null
            }
            MusicClip(
                id = id,
                trackId = trackId,
                name = item.optString("name"),
                type = storedType.ifBlank {
                    CLIP_TYPES.firstOrNull { it == tag }.orEmpty()
                },
                tag = tag,
                startMs = item.optLong("startMs"),
                endMs = item.optLong("endMs"),
                createdAtMs = createdAt,
                syncUuid = syncUuid,
                audioHash = audioHash,
                updatedAtMs = updatedAt,
                deletedAtMs = deletedAt,
            )
        }
    }.getOrDefault(emptyList())

    fun forTrack(trackId: String, audioHash: String? = null): List<MusicClip> {
        val targetHash = audioHash?.takeIf { it.isNotBlank() } ?: extractS3AudioHash(trackId)
        return all().filter { clip ->
            clip.trackId == trackId ||
                (targetHash != null && clip.audioHash == targetHash)
        }
    }

    fun upsert(clip: MusicClip) {
        val now = System.currentTimeMillis()
        val normalized = clip.copy(
            syncUuid = clip.syncUuid.ifBlank { clip.id },
            audioHash = clip.audioHash?.takeIf { it.isNotBlank() } ?: extractS3AudioHash(clip.trackId),
            updatedAtMs = maxOf(clip.updatedAtMs, now),
            deletedAtMs = null,
        )
        val list = allIncludingDeleted().toMutableList()
        list.removeAll { it.id == normalized.id || it.syncUuid == normalized.syncUuid }
        list.add(0, normalized)
        save(list)
    }

    fun remove(clipId: String) {
        val now = System.currentTimeMillis()
        val updated = allIncludingDeleted().map { clip ->
            if (clip.id == clipId || clip.syncUuid == clipId) {
                clip.copy(updatedAtMs = now, deletedAtMs = now)
            } else {
                clip
            }
        }
        save(updated)
    }

    fun replaceAll(clips: List<MusicClip>) {
        save(clips.sortedByDescending { it.createdAtMs })
    }

    fun backfillAudioHashes(trackIdToHash: Map<String, String>) {
        if (trackIdToHash.isEmpty()) return
        var changed = false
        val updated = allIncludingDeleted().map { clip ->
            val resolvedHash = clip.audioHash ?: trackIdToHash[clip.trackId]
            if (resolvedHash != null && resolvedHash != clip.audioHash) {
                changed = true
                clip.copy(audioHash = resolvedHash)
            } else {
                clip
            }
        }
        if (changed) save(updated)
    }

    private fun save(list: List<MusicClip>) {
        val array = JSONArray()
        list.forEach { clip ->
            array.put(
                JSONObject()
                    .put("id", clip.id)
                    .put("trackId", clip.trackId)
                    .put("name", clip.name)
                    .put("type", clip.type)
                    .put("tag", clip.tag)
                    .put("startMs", clip.startMs)
                    .put("endMs", clip.endMs)
                    .put("createdAtMs", clip.createdAtMs)
                    .put("syncUuid", clip.syncUuid.ifBlank { clip.id })
                    .put("audioHash", clip.audioHash ?: JSONObject.NULL)
                    .put("updatedAtMs", clip.updatedAtMs)
                    .put("deletedAtMs", clip.deletedAtMs ?: JSONObject.NULL),
            )
        }
        prefs.edit().putString(KEY_CLIPS, array.toString()).apply()
    }

    fun allRules(): List<ClipPlaybackRule> =
        allRulesIncludingDeleted().filter { it.deletedAtMs == null }

    fun allRulesIncludingDeleted(): List<ClipPlaybackRule> = runCatching {
        val array = JSONArray(prefs.getString(KEY_RULES, null).orEmpty())
        (0 until array.length()).mapNotNull { index ->
            val item = array.optJSONObject(index) ?: return@mapNotNull null
            val id = item.optString("id")
            if (id.isBlank()) return@mapNotNull null
            val createdAt = item.optLong("createdAtMs")
            val syncUuid = item.optString("syncUuid").ifBlank { id }
            val updatedAt = item.optLong("updatedAtMs", createdAt).takeIf { it > 0L } ?: createdAt
            val deletedAt = if (item.has("deletedAtMs") && !item.isNull("deletedAtMs")) {
                item.optLong("deletedAtMs").takeIf { it > 0L }
            } else {
                null
            }
            ClipPlaybackRule(
                id = id,
                name = item.optString("name"),
                query = item.optString("query"),
                types = item.optString("types").split('|').filter { it.isNotBlank() },
                tags = item.optString("tags").split('|').filter { it.isNotBlank() },
                requireAll = item.optBoolean("requireAll", true),
                createdAtMs = createdAt,
                syncUuid = syncUuid,
                updatedAtMs = updatedAt,
                deletedAtMs = deletedAt,
            )
        }
    }.getOrDefault(emptyList())

    fun upsertRule(rule: ClipPlaybackRule) {
        val now = System.currentTimeMillis()
        val normalized = rule.copy(
            syncUuid = rule.syncUuid.ifBlank { rule.id },
            updatedAtMs = maxOf(rule.updatedAtMs, now),
            deletedAtMs = null,
        )
        val list = allRulesIncludingDeleted().toMutableList()
        list.removeAll { it.id == normalized.id || it.syncUuid == normalized.syncUuid }
        list.add(0, normalized)
        saveRules(list)
    }

    fun removeRule(ruleId: String) {
        val now = System.currentTimeMillis()
        val updated = allRulesIncludingDeleted().map { rule ->
            if (rule.id == ruleId || rule.syncUuid == ruleId) {
                rule.copy(updatedAtMs = now, deletedAtMs = now)
            } else {
                rule
            }
        }
        saveRules(updated)
    }

    fun replaceAllRules(rules: List<ClipPlaybackRule>) {
        saveRules(rules.sortedByDescending { it.createdAtMs })
    }

    private fun saveRules(list: List<ClipPlaybackRule>) {
        val array = JSONArray()
        list.forEach { rule ->
            array.put(
                JSONObject()
                    .put("id", rule.id)
                    .put("name", rule.name)
                    .put("query", rule.query)
                    .put("types", rule.types.joinToString("|"))
                    .put("tags", rule.tags.joinToString("|"))
                    .put("requireAll", rule.requireAll)
                    .put("createdAtMs", rule.createdAtMs)
                    .put("syncUuid", rule.syncUuid.ifBlank { rule.id })
                    .put("updatedAtMs", rule.updatedAtMs)
                    .put("deletedAtMs", rule.deletedAtMs ?: JSONObject.NULL),
            )
        }
        prefs.edit().putString(KEY_RULES, array.toString()).apply()
    }

    private companion object {
        const val PREFERENCES_NAME = "music_clip_store"
        const val KEY_CLIPS = "clips"
        const val KEY_RULES = "rules"
    }
}
