package com.qymusic.player.ui

import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.tween
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.rememberTextMeasurer
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Constraints
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.qymusic.player.data.AppSettings
import com.qymusic.player.lyrics.LrcParser
import com.qymusic.player.lyrics.Lyrics
import kotlin.math.abs

private val GravityPaper = listOf(
    Color(0xFFF4EBDF), Color(0xFFE7C895), Color(0xFFF2C9CA),
    Color(0xFFC8DDCF), Color(0xFFD4D8EC), Color(0xFFE8CEE6),
    Color(0xFFF3D8BA), Color(0xFFBFDADB), Color(0xFFE5E4B8),
)
private val GravityInk = Color(0xFF42465A)
private const val GravityScatterMs = 500f

/** 用播放时钟驱动落下与散开，暂停、跳播及界面不可见时不额外运行计时器。 */
@Composable
internal fun GravityLyrics(
    lyrics: Lyrics,
    positionMs: Long,
    positionDiscontinuity: Long,
    settings: AppSettings,
    animate: Boolean,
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
    BoxWithConstraints(Modifier.fillMaxSize().clip(RoundedCornerShape(0.dp))) {
        val density = LocalDensity.current
        val widthPx = with(density) { maxWidth.toPx() }
        val heightPx = with(density) { maxHeight.toPx() }
        val maxPaperWidth = (maxWidth / 3 - 6.dp).coerceAtLeast(20.dp)
        val fontSize = (22f * settings.lyricFontScale).coerceIn(15f, 36f).sp
        val fontWeight = if (settings.lyricBold) FontWeight.Bold else FontWeight.SemiBold
        val textStyle = TextStyle(fontSize = fontSize, lineHeight = fontSize * 1.05f,
            fontWeight = fontWeight, textAlign = TextAlign.Center)
        val measurer = rememberTextMeasurer(cacheSize = 48)
        val indices = listOf(activeIndex - 1, activeIndex).filter { it in lyrics.lines.indices }
        indices.forEach { lineIndex ->
            val line = lyrics.lines[lineIndex]
            key(lineIndex, line) {
                val nextMs = lyrics.lines.getOrNull(lineIndex + 1)?.timeMs
                val words = remember(line, nextMs) { gravityLyricWords(line, nextMs) }
                val specs = remember(words, widthPx, heightPx, maxPaperWidth, textStyle, density) {
                    val paddingX = with(density) { 10.dp.toPx() }
                    val paddingY = with(density) { 6.dp.toPx() }
                    val textWidth = with(density) { (maxPaperWidth - 10.dp).roundToPx().coerceAtLeast(1) }
                    words.mapIndexed { index, word ->
                        val measured = measurer.measure(
                            text = word.text,
                            style = textStyle,
                            constraints = Constraints(maxWidth = textWidth),
                            maxLines = 2,
                            overflow = TextOverflow.Ellipsis,
                        )
                        val paperWidth = (measured.size.width + paddingX).coerceAtMost(widthPx)
                        val paperHeight = (measured.size.height + paddingY).coerceAtMost(heightPx * .9f)
                        val seed = line.text.hashCode() xor (index * 0x45d9f3b)
                        // 落点集中在画面中部，不同词带轻微横向速度以产生碰撞。
                        val fraction = .18f + (seed ushr 4).mod(641) / 1000f
                        val drift = ((seed ushr 15).mod(201) - 100) / 100f
                        GravityBodySpec(
                            timeMs = word.timeMs,
                            width = paperWidth.coerceAtLeast(1f),
                            height = paperHeight.coerceAtLeast(1f),
                            spawnX = widthPx * fraction - paperWidth / 2f,
                            initialVx = drift * widthPx * .035f,
                            initialAngle = ((seed ushr 23).mod(13) - 6).toFloat(),
                        )
                    }
                }
                val world = remember(line, specs, widthPx, heightPx, positionDiscontinuity) {
                    GravityPhysicsWorld(widthPx, heightPx, line.timeMs, specs)
                }
                val outgoing = lineIndex != activeIndex
                words.forEachIndexed { index, word ->
                    val body = world.bodies[index]
                    Text(
                        text = word.text,
                        modifier = Modifier
                            .graphicsLayer {
                                val now = clock()
                                world.advanceTo(now)
                                val scatter = if (outgoing && nextMs != null) {
                                    ((now - nextMs) / GravityScatterMs).coerceIn(0f, 1f)
                                } else 0f
                                val drift = if (index % 2 == 0) -1f else 1f
                                alpha = if (body.visible) 1f - scatter else 0f
                                translationX = body.x + scatter * drift * widthPx * .30f
                                translationY = body.y + scatter * scatter * heightPx * .22f
                                rotationZ = body.angle + scatter * drift * 35f
                            }
                            .widthIn(max = maxPaperWidth)
                            .clip(RoundedCornerShape(5.dp))
                            .background(GravityPaper[(index * 5 + lineIndex * 2).mod(GravityPaper.size)])
                            .padding(horizontal = 5.dp, vertical = 3.dp),
                        color = GravityInk,
                        style = textStyle,
                        maxLines = 2,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
            }
        }
    }
}
