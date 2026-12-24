package com.qymusic.player.ui

import androidx.compose.animation.Crossfade
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.tween
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.widthIn
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.blur
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.qymusic.player.data.AppSettings
import com.qymusic.player.lyrics.LrcParser
import com.qymusic.player.lyrics.Lyrics
import kotlin.math.abs
import kotlin.math.sin

private val CollagePaper = listOf(
    Color(0xFF414D3F) to Color(0xFFF4E799),
    Color(0xFFF3E7DB) to Color(0xFF46506B),
    Color(0xFFF3DCD1) to Color(0xFF9B464C),
    Color(0xFF687C6A) to Color(0xFFF4EEE0),
    Color(0xFFDAC299) to Color(0xFF3E4957),
    Color(0xFFD7D8E1) to Color(0xFF65506A),
)
private val CollageFonts = listOf(FontFamily.SansSerif, FontFamily.Serif, FontFamily.Monospace)
private val DepthBlue = Color(0xFF8EC2FF)

/** 通过播放器时间驱动图层；切歌、跳播和不可见时重新锚定。 */
@Composable
private fun rememberArtworkLyricClock(
    lyrics: Lyrics,
    positionMs: Long,
    discontinuity: Long,
    animate: Boolean,
): () -> Long {
    val position = remember(lyrics, discontinuity, animate) { Animatable(positionMs.toFloat()) }
    val filter = remember(lyrics) { RetroLyricPositionFilter(positionMs) }
    val latestPosition by rememberUpdatedState(positionMs)
    val latestAnimate by rememberUpdatedState(animate)
    val clock: () -> Long = remember(position) {
        { if (latestAnimate) position.value.toLong() else latestPosition }
    }
    LaunchedEffect(positionMs, discontinuity, animate) {
        val target = filter.update(positionMs, discontinuity, animate)
        if (!target.snap && abs(position.value - target.positionMs) < 1_500f) {
            position.animateTo(target.positionMs.toFloat(), tween(180, easing = LinearEasing))
        } else {
            position.snapTo(target.positionMs.toFloat())
        }
    }
    return clock
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun CollageLyrics(
    lyrics: Lyrics,
    positionMs: Long,
    positionDiscontinuity: Long,
    settings: AppSettings,
    animate: Boolean,
) {
    val clock = rememberArtworkLyricClock(lyrics, positionMs, positionDiscontinuity, animate)
    val activeIndex by remember(lyrics, clock) {
        derivedStateOf { LrcParser.findActiveLine(lyrics.lines, clock()) }
    }
    Crossfade(
        targetState = activeIndex,
        animationSpec = tween(300),
        modifier = Modifier.fillMaxSize().clipToBounds(),
        label = "collage-lyric-transition",
    ) { index ->
        val line = lyrics.lines.getOrNull(index)
        if (line != null) {
            val next = lyrics.lines.getOrNull(index + 1)?.timeMs
            val words = remember(line, next) { gravityLyricWords(line, next) }
            Box(Modifier.fillMaxSize().padding(horizontal = 24.dp), contentAlignment = Alignment.Center) {
                FlowRow(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.Center,
                    verticalArrangement = Arrangement.spacedBy(3.dp),
                ) {
                    words.forEachIndexed { wordIndex, word ->
                        val (paper, ink) = CollagePaper[(wordIndex + index).mod(CollagePaper.size)]
                        val rotation = ((wordIndex * 23 + index * 11).mod(9) - 4).toFloat()
                        val fontSize = (27f * settings.lyricFontScale *
                            if (wordIndex % 4 == 0) 1.05f else 1f).coerceIn(16f, 38f)
                        Text(
                            text = word.text,
                            modifier = Modifier
                                .padding(horizontal = 1.dp, vertical = 2.dp)
                                .graphicsLayer {
                                    val entrance = ((clock() - word.timeMs) / 230f).coerceIn(0f, 1f)
                                    alpha = .14f + .86f * entrance
                                    translationY = (1f - entrance) * -12.dp.toPx()
                                    scaleX = .9f + .1f * entrance
                                    scaleY = scaleX
                                    rotationZ = rotation
                                }
                                .background(paper)
                                .widthIn(max = 220.dp)
                                .padding(horizontal = 4.dp, vertical = 2.dp),
                            color = ink,
                            fontFamily = CollageFonts[(wordIndex + index).mod(CollageFonts.size)],
                            fontWeight = if (settings.lyricBold || wordIndex % 3 == 0) FontWeight.Bold else FontWeight.Medium,
                            fontSize = fontSize.sp,
                            lineHeight = (fontSize * 1.15f).sp,
                            textAlign = TextAlign.Center,
                        )
                    }
                }
            }
        }
    }
}

@Composable
internal fun DepthLyrics(
    lyrics: Lyrics,
    positionMs: Long,
    positionDiscontinuity: Long,
    settings: AppSettings,
    animate: Boolean,
) {
    val clock = rememberArtworkLyricClock(lyrics, positionMs, positionDiscontinuity, animate)
    val activeIndex by remember(lyrics, clock) {
        derivedStateOf { LrcParser.findActiveLine(lyrics.lines, clock()) }
    }
    Box(Modifier.fillMaxSize().clipToBounds(), contentAlignment = Alignment.Center) {
        if (activeIndex >= 0) {
            // 周边歌词分别位于较远的图层，缓慢向前移动；中心文字保持清晰。
            listOf(-3, -2, -1, 1, 2, 3).forEach { distance ->
                val line = lyrics.lines.getOrNull(activeIndex + distance)
                if (line != null) {
                    val current = lyrics.lines[activeIndex]
                    val end = lyrics.lines.getOrNull(activeIndex + 1)?.timeMs ?: current.timeMs + 4_000L
                    Text(
                        text = line.text,
                        modifier = Modifier.fillMaxWidth()
                            .offset(y = (distance * 68).dp)
                            .blur(if (abs(distance) == 1) 1.5.dp else 3.dp)
                            .graphicsLayer {
                                val progress = ((clock() - current.timeMs).toFloat() /
                                    (end - current.timeMs).coerceAtLeast(1L)).coerceIn(0f, 1f)
                                val depth = (0.8f - abs(distance) * .12f + progress * .05f).coerceIn(.36f, .9f)
                                scaleX = depth
                                scaleY = depth
                                translationY = (progress - .5f) * 20.dp.toPx()
                                translationX = sin(progress * 2.5f + distance) * 14.dp.toPx()
                                rotationX = if (distance > 0) -7f else 7f
                                cameraDistance = 12f * density
                                alpha = if (abs(distance) == 1) .30f else .16f
                            },
                        color = DepthBlue,
                        fontFamily = FontFamily.Serif,
                        fontSize = (23f * settings.lyricFontScale).coerceIn(16f, 34f).sp,
                        lineHeight = (30f * settings.lyricFontScale).coerceIn(20f, 45f).sp,
                        textAlign = TextAlign.Center,
                    )
                }
            }
        }
        Crossfade(targetState = activeIndex, animationSpec = tween(350), label = "depth-lyric-transition") { index ->
            val line = lyrics.lines.getOrNull(index)
            if (line != null) {
                Column(
                    modifier = Modifier.fillMaxWidth().padding(horizontal = 32.dp),
                    horizontalAlignment = Alignment.CenterHorizontally,
                ) {
                    ImmersiveCurrentLine(
                        line = line,
                        nextLineMs = lyrics.lines.getOrNull(index + 1)?.timeMs,
                        settings = settings,
                        clock = clock,
                        highlightColor = DepthBlue,
                    )
                }
            }
        }
    }
}
