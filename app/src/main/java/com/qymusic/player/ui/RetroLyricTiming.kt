package com.qymusic.player.ui

import com.qymusic.player.lyrics.LyricLine
import com.qymusic.player.lyrics.LyricSegment

/** 字符边界使用 UTF-16 偏移，按 Unicode 码点推进，避免反显切断 emoji 代理对。 */
internal data class RetroLyricCue(
    val startOffset: Int,
    val characterEnds: List<Int>,
    val startMs: Long,
    val endMs: Long,
)

internal data class RetroLyricCursor(
    val completedOffset: Int,
    val nextOffset: Int,
    val fraction: Float,
)

internal data class RetroLyricPosition(val positionMs: Long, val snap: Boolean)

/** 播放中忽略一个采样周期内的小幅校正，真实 seek（包括很小的回退）仍立即生效。 */
internal class RetroLyricPositionFilter(initialPositionMs: Long) {
    private var acceptedPosition = initialPositionMs
    private var lastDiscontinuity = 0L
    private var wasRunning = false
    private var initialized = false

    fun update(positionMs: Long, discontinuity: Long, running: Boolean): RetroLyricPosition {
        val reset = !initialized || lastDiscontinuity != discontinuity || wasRunning != running || !running
        val smallCorrection = !reset && positionMs < acceptedPosition && acceptedPosition - positionMs <= 250L
        val target = if (smallCorrection) acceptedPosition else positionMs
        val result = RetroLyricPosition(target, reset || target < acceptedPosition)
        acceptedPosition = target
        lastDiscontinuity = discontinuity
        wasRunning = running
        initialized = true
        return result
    }
}

/** 将真实行中心滚到视觉锚点，不依赖 LazyColumn 的弹簧追踪与估算高度。 */
internal fun retroLyricScrollDistance(
    rowOffset: Int,
    rowHeight: Int,
    viewportStartOffset: Int,
    anchorPx: Float,
): Float = rowOffset - viewportStartOffset + rowHeight / 2f - anchorPx

internal fun buildRetroLyricCues(line: LyricLine, nextLineMs: Long?): List<RetroLyricCue> {
    if (line.text.isEmpty()) return emptyList()
    fun cue(start: Int, end: Int, startMs: Long, proposedEndMs: Long?, fallbackMs: Long): RetroLyricCue {
        val ends = buildList {
            var offset = start
            while (offset < end) {
                offset = (offset + Character.charCount(line.text.codePointAt(offset))).coerceAtMost(end)
                add(offset)
            }
        }
        return RetroLyricCue(start, ends, startMs,
            proposedEndMs?.takeIf { it > startMs } ?: (startMs + fallbackMs))
    }
    val segments = mutableListOf<LyricSegment>()
    line.segments.forEach { segment ->
        val previous = segments.lastOrNull()
        if (previous?.timeMs == segment.timeMs) {
            segments[segments.lastIndex] = previous.copy(text = previous.text + segment.text)
        } else {
            segments += segment
        }
    }
    val joined = segments.joinToString("") { it.text }
    // 原始字段与显示文本不一致时使用整行时间，避免把反显位置画到错误字符上。
    if (segments.isEmpty() || joined.trim() != line.text ||
        segments.zipWithNext().any { (first, second) -> first.timeMs > second.timeMs }
    ) {
        return listOf(cue(0, line.text.length, line.timeMs, nextLineMs, 4_000L))
    }
    val trimOffset = joined.indexOf(line.text)
    var offset = 0
    return buildList {
        segments.forEachIndexed { index, segment ->
            val start = (offset - trimOffset).coerceIn(0, line.text.length)
            offset += segment.text.length
            val end = (offset - trimOffset).coerceIn(0, line.text.length)
            if (end > start) {
                val startMs = maxOf(line.timeMs, segment.timeMs)
                val endMs = segments.getOrNull(index + 1)?.timeMs ?: nextLineMs
                add(cue(start, end, startMs, endMs, 1_500L))
            }
        }
    }
}

internal fun retroLyricCursor(cues: List<RetroLyricCue>, positionMs: Long): RetroLyricCursor {
    var completed = 0
    for (cue in cues) {
        if (positionMs < cue.startMs) break
        if (positionMs >= cue.endMs) {
            completed = cue.characterEnds.lastOrNull() ?: completed
            continue
        }
        val progress = ((positionMs - cue.startMs).toDouble() / (cue.endMs - cue.startMs))
            .coerceIn(0.0, 1.0) * cue.characterEnds.size
        val index = progress.toInt().coerceAtMost(cue.characterEnds.size)
        val start = cue.characterEnds.getOrNull(index - 1) ?: cue.startOffset
        val end = cue.characterEnds.getOrNull(index) ?: start
        return RetroLyricCursor(start, end, (progress - index).toFloat())
    }
    return RetroLyricCursor(completed, completed, 0f)
}
