package com.qymusic.player.ui

/** 大齿轮只露出左上角一部分，歌词区保留在其下方。 */
internal data class GearLyricLayout(val radius: Float, val headerHeight: Float)

internal fun gearLyricLayout(width: Float, height: Float): GearLyricLayout {
    if (width <= 0f || height <= 0f) return GearLyricLayout(0f, 0f)
    val headerHeight = minOf(width * .75f, height * .42f)
    return GearLyricLayout(
        radius = minOf(width * .72f, headerHeight * .95f),
        headerHeight = headerHeight,
    )
}

internal const val LYRIC_GEAR_TEETH = 16
private const val GEAR_TOOTH_DEGREES = 360f / LYRIC_GEAR_TEETH
// 第一个齿的齿顶中心在 -81.5625°，初始旋转后位于左上齿轮可见的 45° 方位。
private const val GEAR_INITIAL_ANGLE = 126.5625f

internal data class GearLyricState(val lineIndex: Int, val toothIndex: Int, val progress: Float, val angle: Float)

/** 一句歌词对应一个齿，句间按各自时间平滑推进一个齿距；最后一句保持在其齿位。 */
internal fun gearLyricState(lines: List<com.qymusic.player.lyrics.LyricLine>, positionMs: Long): GearLyricState {
    val index = com.qymusic.player.lyrics.LrcParser.findActiveLine(lines, positionMs)
    if (index < 0) return GearLyricState(-1, -1, 0f, GEAR_INITIAL_ANGLE)
    val next = lines.getOrNull(index + 1)
    val duration = next?.timeMs?.minus(lines[index].timeMs) ?: 0L
    val progress = if (duration > 0L) {
        ((positionMs - lines[index].timeMs).toDouble() / duration).toFloat().coerceIn(0f, 1f)
    } else 0f
    val tooth = index.mod(LYRIC_GEAR_TEETH)
    return GearLyricState(index, tooth, progress, GEAR_INITIAL_ANGLE - (tooth + progress) * GEAR_TOOTH_DEGREES)
}
