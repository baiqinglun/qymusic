package com.qymusic.player.ui

import com.qymusic.player.lyrics.LyricLine

internal data class GravityWord(val text: String, val timeMs: Long)

private val gravityWordsPattern = Regex(
    "[\\p{IsHan}\\p{IsHiragana}\\p{IsKatakana}\\p{IsHangul}]|" +
        "(?:(?![\\p{IsHan}\\p{IsHiragana}\\p{IsKatakana}\\p{IsHangul}])[\\p{L}\\p{N}])+" +
        "(?:['’](?:(?![\\p{IsHan}])[\\p{L}])+) ?|[^\\s]".replace(") ?", ")?"),
)

/** 长句合并相邻词，避免大量卡片溢出屏幕；时间仍由首个字符决定。 */
internal fun gravityLyricWords(line: LyricLine, nextLineMs: Long?): List<GravityWord> {
    val matches = gravityWordsPattern.findAll(line.text).toList()
    if (matches.isEmpty()) return emptyList()
    val cues = buildRetroLyricCues(line, nextLineMs)
    val groupSize = ((matches.size + 17) / 18).coerceAtLeast(1)
    return matches.chunked(groupSize).map { group ->
        val start = group.first().range.first
        val end = group.last().range.last + 1
        val cue = cues.firstOrNull { start >= it.startOffset && start < (it.characterEnds.lastOrNull() ?: it.startOffset) }
        val time = if (cue == null || cue.characterEnds.isEmpty()) line.timeMs else {
            val index = cue.characterEnds.count { it <= start }
            cue.startMs + ((cue.endMs - cue.startMs) * index / cue.characterEnds.size)
        }
        GravityWord(line.text.substring(start, end), time)
    }
}
