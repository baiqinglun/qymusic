package com.qymusic.player.ui

import androidx.compose.ui.geometry.Rect
import com.qymusic.player.lyrics.LyricLine
import com.qymusic.player.lyrics.LyricSegment
import com.qymusic.player.lyrics.LrcParser
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Assert.assertFalse
import org.junit.Test

class RetroLyricTimingTest {
    @Test
    fun highlightCellExcludesExtraLineSpacing() {
        assertEquals(Rect(0f, 6f, 20f, 26f), retroTextCellBounds(Rect(0f, 0f, 20f, 32f), 20f, Rect(0f, 0f, 20f, 32f), 24f, 24f))
        assertEquals(Rect(0f, 38f, 20f, 58f), retroTextCellBounds(Rect(0f, 32f, 20f, 64f), 20f, Rect(0f, 0f, 20f, 32f), 24f, 56f))
    }

    @Test
    fun wrappedLineHighlightFollowsBaselineWhenCellSpacingIsAsymmetric() {
        val first = Rect(0f, 0f, 20f, 24f)
        val second = Rect(0f, 24f, 20f, 64f)
        assertEquals(Rect(0f, 2f, 20f, 22f), retroTextCellBounds(first, 20f, first, 20f, 20f))
        assertEquals(Rect(0f, 42f, 20f, 62f), retroTextCellBounds(second, 20f, first, 20f, 60f))
    }

    @Test
    fun highlightAreaKeepsGrowingAcrossHalfWidthFullWidthAndWrappedCharacters() {
        val cues = buildRetroLyricCues(LyricLine(0L, "A你B"), 3_000L)
        val cells = listOf(
            RetroLyricCell(0, 1, Rect(0f, 0f, 10f, 20f)),
            RetroLyricCell(1, 2, Rect(10f, 0f, 30f, 20f)),
            RetroLyricCell(2, 3, Rect(0f, 30f, 10f, 50f)),
        )
        var previousArea = 0f
        for (timeMs in 0L..3_000L step 5L) {
            val rects = retroHighlightRects(cells, retroLyricCursor(cues, timeMs))
            val area = rects.sumOf { (it.width * it.height).toDouble() }.toFloat()
            assertTrue("跨字符或换行时已填充的色块不能缩小", area >= previousArea)
            previousArea = area
        }
        assertEquals(800f, previousArea, 0f)
    }

    @Test
    fun highlightKeepsCompletedCellsWhenEmojiOrRtlCellIsPartiallyFilled() {
        val cells = listOf(
            RetroLyricCell(0, 1, Rect(0f, 0f, 10f, 20f)),
            RetroLyricCell(1, 3, Rect(10f, 0f, 30f, 20f)),
            RetroLyricCell(3, 4, Rect(30f, 0f, 50f, 20f), rightToLeft = true),
        )
        assertEquals(listOf(Rect(0f, 0f, 10f, 20f), Rect(10f, 0f, 20f, 20f)),
            retroHighlightRects(cells, RetroLyricCursor(1, 3, .5f)))
        assertEquals(listOf(Rect(0f, 0f, 10f, 20f), Rect(10f, 0f, 30f, 20f), Rect(40f, 0f, 50f, 20f)),
            retroHighlightRects(cells, RetroLyricCursor(3, 4, .5f)))
    }

    @Test
    fun ordinaryPlaybackDoesNotRewindOnSmallPositionCorrections() {
        val clock = RetroLyricPositionFilter(1_000L)
        clock.update(1_000L, 0L, true)
        assertEquals(1_200L, clock.update(1_200L, 0L, true).positionMs)
        val correction = clock.update(1_194L, 0L, true)
        assertEquals(1_200L, correction.positionMs)
        assertFalse(correction.snap)
        assertEquals(1_400L, clock.update(1_400L, 0L, true).positionMs)
    }

    @Test
    fun activeLineDoesNotJumpBackAtTimestampBoundaries() {
        val clock = RetroLyricPositionFilter(999L)
        val lines = listOf(LyricLine(1_000L, "第一句"), LyricLine(2_000L, "第二句"))
        var previousIndex = -1
        for (sample in listOf(999L, 1_001L, 999L, 1_200L, 1_999L, 2_001L, 1_999L, 2_200L)) {
            val current = LrcParser.findActiveLine(lines, clock.update(sample, 0L, true).positionMs)
            assertTrue("连续播放时不应退回上一句", current >= previousIndex)
            previousIndex = current
        }
    }

    @Test
    fun intentionalSmallBackwardSeekIsAppliedImmediately() {
        val clock = RetroLyricPositionFilter(1_200L)
        clock.update(1_200L, 0L, true)
        val seek = clock.update(1_180L, 1L, true)
        assertEquals(1_180L, seek.positionMs)
        assertTrue(seek.snap)
        assertEquals(1_180L, clock.update(1_178L, 1L, true).positionMs)
    }

    @Test
    fun repeatAndLargeBackwardJumpsResetWithoutReverseAnimation() {
        val clock = RetroLyricPositionFilter(179_000L)
        clock.update(179_000L, 0L, true)
        val repeat = clock.update(0L, 1L, true)
        assertEquals(RetroLyricPosition(0L, true), repeat)
        clock.update(12_000L, 1L, true)
        assertEquals(RetroLyricPosition(3_000L, true), clock.update(3_000L, 1L, true))
    }

    @Test
    fun visibilityChangesReanchorToActualPlayerPosition() {
        val clock = RetroLyricPositionFilter(1_200L)
        clock.update(1_200L, 0L, true)
        assertEquals(RetroLyricPosition(1_190L, true), clock.update(1_190L, 0L, false))
        clock.update(90_000L, 0L, false)
        assertEquals(RetroLyricPosition(89_990L, true), clock.update(89_990L, 0L, true))
    }

    @Test
    fun scrollingUsesMeasuredRowCenterAndStopsExactlyAtAnchor() {
        assertEquals(200f, retroLyricScrollDistance(170, 60, -200, 200f), 0f)
        assertEquals(0f, retroLyricScrollDistance(-30, 60, -200, 200f), 0f)
        assertEquals(20f, retroLyricScrollDistance(-130, 300, -200, 200f), 0f)
        assertEquals(0f, retroLyricScrollDistance(-150, 300, -200, 200f), 0f)
    }

    @Test
    fun previousLineSeekAndUpperThirdAnchorRemainAvailable() {
        assertEquals(-120f, retroLyricScrollDistance(-160, 80, -200, 200f), 0f)
        assertEquals(210f, retroLyricScrollDistance(300, 60, 0, 120f), 0f)
    }

    private val line = LyricLine(1_000L, "你好世界", listOf(
        LyricSegment(1_000L, "你好"), LyricSegment(2_000L, "世界"),
    ))

    @Test
    fun wordTimestampsDriveCharacterSelection() {
        val cues = buildRetroLyricCues(line, 3_000L)
        assertEquals(RetroLyricCursor(0, 0, 0f), retroLyricCursor(cues, 500L))
        assertEquals(RetroLyricCursor(1, 2, .5f), retroLyricCursor(cues, 1_750L))
        assertEquals(RetroLyricCursor(2, 3, 0f), retroLyricCursor(cues, 2_000L))
        assertEquals(RetroLyricCursor(4, 4, 0f), retroLyricCursor(cues, 3_000L))
    }

    @Test
    fun seekingBackRestoresEarlierHighlight() {
        val cues = buildRetroLyricCues(line, 3_000L)
        assertEquals(4, retroLyricCursor(cues, 5_000L).completedOffset)
        assertEquals(0, retroLyricCursor(cues, 1_250L).completedOffset)
    }

    @Test
    fun lineOnlyLyricsUseNextLineBoundary() {
        val cues = buildRetroLyricCues(line.copy(segments = emptyList()), 5_000L)
        assertEquals(RetroLyricCursor(2, 3, 0f), retroLyricCursor(cues, 3_000L))
        assertEquals(RetroLyricCursor(4, 4, 0f), retroLyricCursor(cues, 5_000L))
    }

    @Test
    fun emojiIsNotSplitAtUtf16SurrogateBoundary() {
        val cues = buildRetroLyricCues(LyricLine(1_000L, "A🎵好"), 4_000L)
        assertEquals(RetroLyricCursor(1, 3, .5f), retroLyricCursor(cues, 2_500L))
    }

    @Test
    fun trimmedSegmentTextMatchesDisplayedOffsets() {
        val cues = buildRetroLyricCues(LyricLine(1_000L, "你好", listOf(
            LyricSegment(1_000L, " 你"), LyricSegment(2_000L, "好 "),
        )), 3_000L)
        assertEquals(RetroLyricCursor(0, 1, .5f), retroLyricCursor(cues, 1_500L))
        assertEquals(2, retroLyricCursor(cues, 3_000L).completedOffset)
    }

    @Test
    fun simultaneousWordsAreMergedIntoOneTimedRange() {
        val cues = buildRetroLyricCues(LyricLine(1_000L, "你好呀", listOf(
            LyricSegment(1_000L, "你"), LyricSegment(1_000L, "好"), LyricSegment(2_000L, "呀"),
        )), 3_000L)
        assertEquals(2, cues.size)
        assertEquals(RetroLyricCursor(1, 2, 0f), retroLyricCursor(cues, 1_500L))
    }

    @Test
    fun invalidWordMetadataFallsBackToWholeLine() {
        val mismatch = buildRetroLyricCues(line.copy(text = "新歌词"), 5_000L)
        assertEquals(1, mismatch.size)
        val reversed = buildRetroLyricCues(line.copy(segments = listOf(
            LyricSegment(2_000L, "你好"), LyricSegment(1_000L, "世界"),
        )), 5_000L)
        assertEquals(1, reversed.size)
        assertEquals(1_000L, reversed.single().startMs)
    }

    @Test
    fun lastLineHasFiniteFallbackAndEmptyLinesAreSafe() {
        val cues = buildRetroLyricCues(line, null)
        assertTrue(cues.all { it.endMs > it.startMs })
        assertEquals(4, retroLyricCursor(cues, 60_000L).completedOffset)
        assertTrue(buildRetroLyricCues(LyricLine(0L, ""), null).isEmpty())
        assertEquals(RetroLyricCursor(0, 0, 0f), retroLyricCursor(emptyList(), 1_000L))
    }
}
