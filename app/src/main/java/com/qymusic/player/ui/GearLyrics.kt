package com.qymusic.player.ui

import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.rotate
import androidx.compose.ui.platform.LocalDensity
import com.qymusic.player.data.AppSettings
import com.qymusic.player.lyrics.Lyrics
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.sin

/** 左上角露出旋转齿轮的一部分，下方沿用可滚动、可跳播的同步歌词。 */
@Composable
internal fun GearLyrics(
    lyrics: Lyrics,
    positionMs: Long,
    positionDiscontinuity: Long,
    settings: AppSettings,
    animate: Boolean,
    onPlayFrom: (Long) -> Unit,
    lyricInteractionEnabled: Boolean = true,
) {
    val position = remember(lyrics, positionDiscontinuity, animate) { Animatable(positionMs.toFloat()) }
    val filter = remember(lyrics) { RetroLyricPositionFilter(positionMs) }
    val latestPosition by rememberUpdatedState(positionMs)
    val latestAnimate by rememberUpdatedState(animate)
    val clock: () -> Long = remember(position) {
        { if (latestAnimate) position.value.toLong() else latestPosition }
    }
    LaunchedEffect(positionMs, positionDiscontinuity, animate) {
        val target = filter.update(positionMs, positionDiscontinuity, animate)
        if (!target.snap && abs(position.value - target.positionMs) < 1_500f) {
            position.animateTo(target.positionMs.toFloat(), tween(180, easing = LinearEasing))
        } else {
            position.snapTo(target.positionMs.toFloat())
        }
    }
    // 列表与齿轮共用显示时钟；50ms 量化避免歌词列表逐帧重排。
    val displayedPosition by remember(clock) {
        derivedStateOf { (clock() / 50L) * 50L }
    }
    val density = LocalDensity.current
    BoxWithConstraints(Modifier.fillMaxSize().clipToBounds()) {
        val widthPx = with(density) { maxWidth.toPx() }
        val heightPx = with(density) { maxHeight.toPx() }
        val layout = remember(widthPx, heightPx) { gearLyricLayout(widthPx, heightPx) }
        val outline = remember(layout.radius) { gearOutline(layout.radius) }
        val teeth = remember(layout.radius) {
            List(LYRIC_GEAR_TEETH) { index -> gearTooth(layout.radius, index) }
        }
        Column(Modifier.fillMaxSize()) {
            Canvas(
                modifier = Modifier.fillMaxWidth()
                    .height(with(density) { layout.headerHeight.toDp() })
                    .clipToBounds(),
            ) {
                val radius = layout.radius
                val ring = Color(0xFFFFD994)
                val state = gearLyricState(lyrics.lines, clock())
                rotate(state.angle, pivot = Offset.Zero) {
                    drawPath(outline, color = Color(0x9951433E))
                    if (state.toothIndex >= 0) {
                        drawPath(teeth[state.toothIndex], color = Color(0xFFFFC46D))
                    }
                    drawPath(outline, color = ring.copy(alpha = .85f), style = Stroke(width = radius * .025f))
                    drawCircle(ring.copy(alpha = .45f), radius = radius * .72f,
                        center = Offset.Zero, style = Stroke(width = radius * .012f))
                    drawCircle(ring.copy(alpha = .25f), radius = radius * .42f,
                        center = Offset.Zero, style = Stroke(width = radius * .01f))
                    for (bolt in 0 until 8) {
                        val theta = bolt * PI / 4
                        drawCircle(ring.copy(alpha = .6f), radius = radius * .017f,
                            center = Offset((cos(theta) * radius * .77f).toFloat(),
                                (sin(theta) * radius * .77f).toFloat()))
                    }
                }
            }
            Box(Modifier.fillMaxWidth().weight(1f)) {
                SyncedLyrics(
                    lyrics = lyrics,
                    positionMs = displayedPosition,
                    settings = settings,
                    animate = animate,
                    onPlayFrom = onPlayFrom,
                    karaokeMode = false,
                    lyricInteractionEnabled = lyricInteractionEnabled,
                )
            }
        }
    }
}

internal fun gearOutline(radius: Float): Path = Path().apply {
    for (i in 0 until LYRIC_GEAR_TEETH * 4) {
        val angle = 2 * PI * i / (LYRIC_GEAR_TEETH * 4) - PI / 2
        val r = radius * if (i % 4 == 1 || i % 4 == 2) 1f else .86f
        val x = (cos(angle) * r).toFloat()
        val y = (sin(angle) * r).toFloat()
        if (i == 0) moveTo(x, y) else lineTo(x, y)
    }
    close()
}

/** 单个齿对应当前歌词，随整个轮体一起移动。 */
private fun gearTooth(radius: Float, tooth: Int): Path = Path().apply {
    fun point(step: Int, scale: Float): Offset {
        val angle = 2 * PI * step / (LYRIC_GEAR_TEETH * 4) - PI / 2
        return Offset((cos(angle) * radius * scale).toFloat(), (sin(angle) * radius * scale).toFloat())
    }
    val first = tooth * 4
    val inner = point(first, .75f)
    moveTo(inner.x, inner.y)
    for (part in 0..4) {
        val vertex = point(first + part, if (part == 1 || part == 2) 1f else .86f)
        lineTo(vertex.x, vertex.y)
    }
    val last = point(first + 4, .75f)
    lineTo(last.x, last.y)
    close()
}
