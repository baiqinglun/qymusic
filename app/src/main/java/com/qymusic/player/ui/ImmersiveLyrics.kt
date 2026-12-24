package com.qymusic.player.ui

import androidx.compose.animation.Crossfade
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.Shadow
import androidx.compose.ui.graphics.drawscope.clipPath
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.text.TextLayoutResult
import androidx.compose.ui.text.drawText
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.ResolvedTextDirection
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.qymusic.player.data.AppSettings
import com.qymusic.player.lyrics.LrcParser
import com.qymusic.player.lyrics.LyricLine
import com.qymusic.player.lyrics.Lyrics
import kotlin.math.abs
import kotlin.math.roundToInt
import kotlin.math.sin

private val ImmersiveWarm = Color(0xFFFFB68A)
private val ImmersivePale = Color(0xFFF5ECF1)

/** 与播放进度共用时钟，界面不可见、暂停或跳播时不运行独立的无尽动画。 */
@Composable
internal fun ImmersiveLyrics(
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
    val activeIndex by remember(lyrics, clock) {
        derivedStateOf { LrcParser.findActiveLine(lyrics.lines, clock()) }
    }
    BoxWithConstraints(Modifier.fillMaxSize().clipToBounds()) {
        val density = LocalDensity.current
        val widthPx = with(density) { maxWidth.toPx() }
        val heightPx = with(density) { maxHeight.toPx() }
        Canvas(Modifier.fillMaxSize()) {
            val phase = clock() / 10000f
            val dx = sin(phase) * size.width * .06f
            drawCircle(
                brush = Brush.radialGradient(
                    colors = listOf(ImmersiveWarm.copy(alpha = .13f), Color.Transparent),
                    center = Offset(size.width * .47f + dx, size.height * .48f),
                    radius = size.minDimension * .72f,
                ),
                radius = size.minDimension * .72f,
                center = Offset(size.width * .47f + dx, size.height * .48f),
            )
            drawCircle(
                brush = Brush.radialGradient(
                    colors = listOf(Color(0xFFB27DA7).copy(alpha = .11f), Color.Transparent),
                    center = Offset(size.width * .7f - dx, size.height * .7f),
                    radius = size.minDimension * .65f,
                ),
                radius = size.minDimension * .65f,
                center = Offset(size.width * .7f - dx, size.height * .7f),
            )
        }
        val ambient = remember(lyrics, activeIndex) {
            val text = listOfNotNull(
                lyrics.lines.getOrNull(activeIndex - 1)?.text,
                lyrics.lines.getOrNull(activeIndex + 1)?.text,
            ).joinToString("")
            val glyphs = mutableListOf<String>()
            var offset = 0
            while (offset < text.length && glyphs.size < 8) {
                val next = offset + Character.charCount(text.codePointAt(offset))
                val glyph = text.substring(offset, next)
                if (!glyph.isBlank()) glyphs.add(glyph)
                offset = next
            }
            glyphs
        }
        ambient.forEachIndexed { index, glyph ->
            val left = index % 2 == 0
            val x = widthPx * if (left) (.02f + (index % 3) * .04f) else (.80f + (index % 3) * .04f)
            val y = heightPx * (.16f + (index / 2) * .19f)
            Text(
                text = glyph,
                color = ImmersiveWarm.copy(alpha = .16f),
                fontFamily = FontFamily.Serif,
                fontSize = (22 + index % 3 * 6).sp,
                modifier = Modifier.offset { IntOffset(x.roundToInt(), y.roundToInt()) }
                    .graphicsLayer {
                        val phase = clock() / 2800f + index * 1.4f
                        translationY = sin(phase) * heightPx * .018f
                        alpha = .65f + .35f * sin(phase * .7f)
                    },
            )
        }
        Crossfade(
            targetState = activeIndex,
            animationSpec = tween(350),
            modifier = Modifier.fillMaxSize(),
            label = "immersive-lyric-transition",
        ) { index ->
            val line = lyrics.lines.getOrNull(index)
            val next = lyrics.lines.getOrNull(index + 1)
            if (line != null) {
                Column(
                    modifier = Modifier.fillMaxSize().padding(horizontal = 40.dp),
                    verticalArrangement = Arrangement.Center,
                    horizontalAlignment = Alignment.CenterHorizontally,
                ) {
                    ImmersiveCurrentLine(line, next?.timeMs, settings, clock)
                    if (next != null) {
                        Spacer(Modifier.height(12.dp))
                        Text(
                            text = next.text,
                            modifier = Modifier.fillMaxWidth().clickable(enabled = lyricInteractionEnabled) { onPlayFrom(next.timeMs) },
                            color = ImmersivePale.copy(alpha = .48f),
                            fontFamily = FontFamily.Serif,
                            fontSize = (15f * settings.lyricFontScale).coerceIn(12f, 24f).sp,
                            lineHeight = (20f * settings.lyricFontScale).coerceIn(16f, 32f).sp,
                            textAlign = TextAlign.Center,
                        )
                    }
                }
            }
        }
    }
}

@Composable
internal fun ImmersiveCurrentLine(
    line: LyricLine,
    nextLineMs: Long?,
    settings: AppSettings,
    clock: () -> Long,
    highlightColor: Color = ImmersiveWarm,
) {
    val cues = remember(line, nextLineMs) { buildRetroLyricCues(line, nextLineMs) }
    var layout by remember(line) { mutableStateOf<TextLayoutResult?>(null) }
    val cells = remember(layout, line) {
        val result = layout
        if (result == null) emptyList() else buildList {
            var offset = 0
            while (offset < line.text.length) {
                val end = offset + Character.charCount(line.text.codePointAt(offset))
                add(RetroLyricCell(offset, end, result.getBoundingBox(offset),
                    result.getBidiRunDirection(offset) == ResolvedTextDirection.Rtl))
                offset = end
            }
        }
    }
    val size = (27f * settings.lyricFontScale).coerceIn(18f, 42f)
    Text(
        text = line.text,
        modifier = Modifier.fillMaxWidth().drawWithContent {
            drawContent()
            val result = layout
            if (result != null) {
                val path = Path()
                retroHighlightRects(cells, retroLyricCursor(cues, clock())).forEach(path::addRect)
                clipPath(path) { drawText(result, color = highlightColor, shadow = Shadow.None) }
            }
        },
        color = ImmersivePale,
        fontFamily = FontFamily.Serif,
        fontWeight = if (settings.lyricBold) FontWeight.Bold else FontWeight.Medium,
        fontSize = size.sp,
        lineHeight = (size * 1.3f).sp,
        textAlign = TextAlign.Center,
        onTextLayout = { layout = it },
    )
}
