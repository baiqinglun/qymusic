package com.qymusic.player.ui

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class MusicSpectrumTest {

    @Test
    fun smoothSpectrumBands_approachesTargetGradually() {
        val current = floatArrayOf(0f, 0.2f)
        val target = floatArrayOf(1f, 0.8f)

        val next = smoothSpectrumBands(current, target, dtSeconds = 1f / 60f)

        assertTrue(next[0] > 0f && next[0] < 0.2f)
        assertTrue(next[1] > 0.2f && next[1] < 0.35f)
    }

    @Test
    fun smoothSpectrumBands_decaysSlowerThanAttack() {
        val dt = 1f / 60f
        val risen = smoothSpectrumBands(floatArrayOf(0f), floatArrayOf(1f), dtSeconds = dt)[0]
        val fallen = 1f - smoothSpectrumBands(floatArrayOf(1f), floatArrayOf(0f), dtSeconds = dt)[0]

        assertTrue("回落步幅应小于上升步幅", fallen < risen)
    }

    @Test
    fun smoothSpectrumBands_clampsOutOfRangeAndPadsMissingBands() {
        val current = floatArrayOf(0.5f, 0.5f)
        val target = floatArrayOf(2.5f)

        val next = smoothSpectrumBands(current, target, dtSeconds = 0.05f)

        assertTrue(next[0] in 0.5f..1f)
        assertTrue(next[1] in 0f..0.5f)
        assertEquals(2, next.size)
    }

    @Test
    fun coverSpectrumIndices_stayWithinBoundsAndMirrorSymmetrically() {
        val counts = listOf(MIN_COVER_COUNT, 77, DEFAULT_COVER_COUNT, MAX_COVER_COUNT)
        for (count in counts) {
            for (i in 0 until count) {
                val colorIndex = coverSpectrumColorIndex(i, count, paletteSize = 144)
                val bandIndex = coverSpectrumBandIndex(i, count, bandCount = 48)
                assertTrue(colorIndex in 0 until 144)
                assertTrue(bandIndex in 0 until 48)
            }
            assertEquals(
                coverSpectrumBandIndex(0, count, 48),
                coverSpectrumBandIndex(count - 1, count, 48),
            )
            assertEquals(143, coverSpectrumColorIndex(count - 1, count, 144))
        }
    }
}
