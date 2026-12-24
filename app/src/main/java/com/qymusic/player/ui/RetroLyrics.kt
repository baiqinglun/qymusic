package com.qymusic.player.ui

import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.tween
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.animateScrollBy
import androidx.compose.foundation.interaction.collectIsDraggedAsState
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.Shadow
import androidx.compose.ui.graphics.drawscope.clipPath
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.TextLayoutResult
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.drawText
import androidx.compose.ui.text.font.Font
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.rememberTextMeasurer
import androidx.compose.ui.text.style.ResolvedTextDirection
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.unit.Constraints
import com.qymusic.player.R
import com.qymusic.player.data.AppSettings
import com.qymusic.player.data.LyricAlignment
import com.qymusic.player.lyrics.LrcParser
import com.qymusic.player.lyrics.LyricLine
import com.qymusic.player.lyrics.Lyrics
import kotlin.math.abs
import kotlinx.coroutines.delay

private val RetroPink = Color(0xFFE3A0B5)
private val RetroReverseInk = Color(0xFF09080B)
private val RetroFont = FontFamily(Font(R.font.fusion_pixel_12))
private val RetroStartPadding = 14.dp
private val RetroEndPadding = 20.dp
private val RetroMarkerWidth = 24.dp
private val RetroRowPadding = 8.dp

/** 静态 CRT 底纹配合仅当前行重绘的反显进度，熄屏时不保留动画时钟。 */
@Composable
internal fun RetroLyrics(
    lyrics: Lyrics,
    positionMs: Long,
    settings: AppSettings,
    animate: Boolean,
    onPlayFrom: (Long) -> Unit,
    positionDiscontinuity: Long,
    lyricInteractionEnabled: Boolean = true,
) {
    val uiActive = LocalPlaybackUiActive.current
    val lines = remember(lyrics) {
        if (lyrics.isSynchronized) lyrics.lines else lyrics.rawText.lineSequence()
            .map { LyricLine(0L, it) }.toList()
    }
    val listState = rememberLazyListState()
    val dragged by listState.interactionSource.collectIsDraggedAsState()
    var following by remember(lyrics) { mutableStateOf(true) }
    var snapOnResume by remember(lyrics) { mutableStateOf(true) }
    val running = animate && uiActive && lyrics.isSynchronized
    val animatedPosition = remember(lyrics, positionDiscontinuity, running) {
        Animatable(positionMs.toFloat())
    }
    val positionFilter = remember(lyrics) { RetroLyricPositionFilter(positionMs) }
    val latestPosition by rememberUpdatedState(positionMs)
    val latestRunning by rememberUpdatedState(running)
    val currentPosition: () -> Long = remember(animatedPosition) {
        { if (latestRunning) animatedPosition.value.toLong() else latestPosition }
    }
    // 活动行与反显共用显示时钟，只在实际换行时重组，避免提前切行后又读到上一行进度。
    val activeIndex by remember(lyrics, currentPosition) {
        derivedStateOf {
            if (lyrics.isSynchronized) LrcParser.findActiveLine(lines, currentPosition()) else -1
        }
    }
    LaunchedEffect(positionMs, running, positionDiscontinuity) {
        val target = positionFilter.update(positionMs, positionDiscontinuity, running)
        if (!target.snap && abs(animatedPosition.value - target.positionMs) < 1_500f) {
            animatedPosition.animateTo(target.positionMs.toFloat(), tween(180, easing = LinearEasing))
        } else {
            animatedPosition.snapTo(target.positionMs.toFloat())
        }
    }
    LaunchedEffect(dragged) {
        if (dragged) following = false else {
            delay(3_000L)
            following = true
        }
    }
    LaunchedEffect(uiActive) {
        snapOnResume = true
        if (uiActive) following = true
    }
    val density = LocalDensity.current
    val textMeasurer = rememberTextMeasurer(cacheSize = 16)
    val textStyle = remember(settings.lyricFontScale, settings.lyricBold, settings.lyricAlignment) {
        retroTextStyle(settings)
    }
    BoxWithConstraints(modifier = Modifier.fillMaxSize()) {
        val topPadding = if (lyrics.isSynchronized) {
            if (settings.lyricCenterStartEnd) maxHeight / 2 else maxHeight / 3
        } else 24.dp
        LaunchedEffect(activeIndex, uiActive, following, dragged, topPadding, lyrics, textStyle, maxWidth) {
            if (!uiActive || !following || dragged || activeIndex < 0) return@LaunchedEffect
            withFrameNanos { }
            val row = listState.layoutInfo.visibleItemsInfo.firstOrNull { it.index == activeIndex }
            if (snapOnResume || row == null) {
                // 先按实际可用宽度测量目标行，只定位一次，避免估算高度后再次反向校正。
                val rowHeight = row?.size ?: with(density) {
                    val textWidth = (maxWidth.roundToPx() - RetroStartPadding.roundToPx() -
                        RetroEndPadding.roundToPx() - RetroMarkerWidth.roundToPx()).coerceAtLeast(1)
                    textMeasurer.measure(
                        text = lines[activeIndex].text,
                        style = textStyle,
                        constraints = Constraints(maxWidth = textWidth),
                    ).size.height + 2 * RetroRowPadding.roundToPx()
                }
                listState.scrollToItem(activeIndex, rowHeight / 2)
                snapOnResume = false
            } else {
                val distance = retroLyricScrollDistance(
                    row.offset, row.size, listState.layoutInfo.viewportStartOffset,
                    with(density) { topPadding.toPx() },
                )
                if (abs(distance) >= 1f) {
                    // 按实测距离用无回弹曲线滚动，结束后不再按索引追加一次跳转校正。
                    listState.animateScrollBy(distance, tween(240, easing = FastOutSlowInEasing))
                }
            }
        }
        LazyColumn(
            state = listState,
            modifier = Modifier.fillMaxSize(),
            contentPadding = PaddingValues(start = RetroStartPadding, end = RetroEndPadding,
                top = topPadding, bottom = topPadding),
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            itemsIndexed(lines, key = { index, line -> "$index-${line.timeMs}" }) { index, line ->
                val active = index == activeIndex
                val cues = remember(line, lines.getOrNull(index + 1)?.timeMs) {
                    buildRetroLyricCues(line, lines.getOrNull(index + 1)?.timeMs)
                }
                RetroLyricRow(
                    line = line,
                    active = active,
                    color = if (active) RetroPink else RetroPink.copy(alpha = if (activeIndex < 0) .48f else .28f),
                    cues = cues,
                    currentPosition = currentPosition,
                    settings = settings,
                    modifier = Modifier.fillMaxWidth()
                        .semantics { selected = active }
                        .clickable(enabled = lyrics.isSynchronized && lyricInteractionEnabled, role = Role.Button) {
                            following = true
                            onPlayFrom(line.timeMs)
                        }
                        .padding(vertical = RetroRowPadding),
                )
            }
        }
    }
}

@Composable
private fun RetroLyricRow(
    line: LyricLine,
    active: Boolean,
    color: Color,
    cues: List<RetroLyricCue>,
    currentPosition: () -> Long,
    settings: AppSettings,
    modifier: Modifier,
) {
    var textLayout by remember(line) { mutableStateOf<TextLayoutResult?>(null) }
    val fontSize = (22f * settings.lyricFontScale).sp
    val textHeightPx = with(LocalDensity.current) { fontSize.toPx() }
    val highlightCells = remember(textLayout, line.text, active, textHeightPx) {
        val layout = textLayout
        if (!active || layout == null) emptyList() else buildList {
            var offset = 0
            while (offset < line.text.length) {
                val end = offset + Character.charCount(line.text.codePointAt(offset))
                add(RetroLyricCell(
                    startOffset = offset,
                    endOffset = end,
                    bounds = retroTextCellBounds(
                        bounds = layout.getBoundingBox(offset),
                        textHeight = textHeightPx,
                        firstLineBounds = layout.getBoundingBox(0),
                        firstBaseline = layout.getLineBaseline(0),
                        lineBaseline = layout.getLineBaseline(layout.getLineForOffset(offset)),
                    ),
                    rightToLeft = layout.getBidiRunDirection(offset) == ResolvedTextDirection.Rtl,
                ))
                offset = end
            }
        }
    }
    Row(modifier, verticalAlignment = Alignment.Top) {
        Text(
            text = if (active) ">" else " ",
            modifier = Modifier.width(RetroMarkerWidth).alignByBaseline().clearAndSetSemantics { },
            fontFamily = RetroFont,
            fontSize = fontSize,
            lineHeight = fontSize * 1.6f,
            color = RetroPink,
        )
        Text(
            text = line.text,
            color = color,
            style = retroTextStyle(settings).copy(
                shadow = if (active) Shadow(RetroPink.copy(alpha = .3f), blurRadius = 3f) else Shadow.None,
            ),
            onTextLayout = { textLayout = it },
            modifier = Modifier.weight(1f).alignByBaseline().drawWithContent {
                drawContent()
                val layout = textLayout
                if (active && layout != null && line.text.isNotEmpty()) {
                    val cursor = retroLyricCursor(cues, currentPosition())
                    val path = Path()
                    retroHighlightRects(highlightCells, cursor).forEach(path::addRect)
                    drawPath(path, RetroPink)
                    clipPath(path) { drawText(layout, color = RetroReverseInk, shadow = Shadow.None) }
                }
            },
        )
    }
}

/** 测量与显示共用排版参数，长句换行和字号调整后仍能一次居中。 */
private fun retroTextStyle(settings: AppSettings): TextStyle {
    val size = (22f * settings.lyricFontScale).sp
    return TextStyle(
        fontFamily = RetroFont,
        fontSize = size,
        lineHeight = size * 1.6f,
        fontWeight = if (settings.lyricBold) FontWeight.Bold else FontWeight.Normal,
        textAlign = when (settings.lyricAlignment) {
            LyricAlignment.LEFT -> TextAlign.Start
            LyricAlignment.CENTER -> TextAlign.Center
            LyricAlignment.RIGHT -> TextAlign.End
        },
    )
}
