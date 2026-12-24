package com.qymusic.player.ui

import com.qymusic.player.lyrics.LyricLine
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class GearLyricGeometryTest {
    @Test fun portraitGearIsCroppedAtTopLeftAndLeavesRoomForLyrics() {
        val layout = gearLyricLayout(400f, 800f)
        assertTrue(layout.radius > 0f)
        assertTrue(layout.radius <= 400f * .72f)
        assertTrue(layout.radius < layout.headerHeight)
        assertTrue(layout.headerHeight <= 800f * .42f)
    }

    @Test fun landscapeAndInvalidSizesRemainBounded() {
        val layout = gearLyricLayout(800f, 400f)
        assertTrue(layout.headerHeight <= 400f * .42f)
        assertTrue(layout.radius < layout.headerHeight)
        assertEquals(GearLyricLayout(0f, 0f), gearLyricLayout(0f, 400f))
        assertEquals(GearLyricLayout(0f, 0f), gearLyricLayout(400f, 0f))
    }

    @Test fun eachLineAdvancesOneToothAtItsOwnTiming() {
        val lines = listOf(LyricLine(1000, "一"), LyricLine(3000, "二"), LyricLine(7000, "三"))
        val before = gearLyricState(lines, 999)
        assertEquals(-1, before.lineIndex)
        assertEquals(-1, before.toothIndex)
        val first = gearLyricState(lines, 1000)
        val midpoint = gearLyricState(lines, 2000)
        val second = gearLyricState(lines, 3000)
        assertEquals(0, first.toothIndex)
        assertEquals(.5f, midpoint.progress, .001f)
        assertEquals(1, second.toothIndex)
        assertEquals(22.5f, first.angle - second.angle, .001f)
        assertEquals(11.25f, first.angle - midpoint.angle, .001f)
        assertEquals(.5f, gearLyricState(lines, 5000).progress, .001f)
        assertEquals(2, gearLyricState(lines, 100000).toothIndex)
        assertEquals(0f, gearLyricState(lines, 100000).progress, .001f)
    }

    @Test fun seekAndFullRevolutionSelectCorrectTooth() {
        val lines = (0..18).map { LyricLine(it * 1000L, "第${it}句") }
        assertEquals(15, gearLyricState(lines, 15000).toothIndex)
        val first = gearLyricState(lines, 0)
        val afterFullTurn = gearLyricState(lines, 16000)
        assertEquals(0, afterFullTurn.toothIndex)
        assertEquals(first.angle, afterFullTurn.angle, .001f)
        assertEquals(2, gearLyricState(lines, 2000).lineIndex)
    }

    @Test fun sameTimestampAndEmptyLinesAreSafe() {
        val lines = listOf(LyricLine(1000, "一"), LyricLine(1000, "二"), LyricLine(2000, "三"))
        assertEquals(1, gearLyricState(lines, 1000).lineIndex)
        assertEquals(-1, gearLyricState(emptyList(), 1000).lineIndex)
    }
}
