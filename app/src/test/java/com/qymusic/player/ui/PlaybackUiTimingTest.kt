package com.qymusic.player.ui

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class PlaybackUiTimingTest {
    private fun position(
        nowMs: Long,
        playing: Boolean = true,
        speed: Float = 1f,
        duration: Long = 180_000L,
    ) = interpolatedPlaybackPosition(30_000L, 10_000L, nowMs, speed, duration, playing)

    @Test
    fun longScreenOffDoesNotExtrapolateOldPositionToSongEnd() {
        assertEquals(31_000L, position(3_610_000L))
    }

    @Test
    fun freshAnchorImmediatelyRestoresActualPosition() {
        assertEquals(120_020L, interpolatedPlaybackPosition(
            120_000L, 3_610_000L, 3_610_020L, 1f, 180_000L, true,
        ))
    }

    @Test
    fun foregroundInterpolationRespectsSpeedAndDuration() {
        assertEquals(30_300L, position(10_200L, speed = 1.5f))
        assertEquals(30_100L, position(10_200L, duration = 30_100L))
    }

    @Test
    fun pausedAndMissingAnchorDoNotAdvance() {
        assertEquals(30_000L, position(3_610_000L, playing = false))
        assertEquals(30_000L, interpolatedPlaybackPosition(30_000L, 0L, 10_000L, 1f, 180_000L, true))
    }

    @Test
    fun clockReversalAndInvalidSpeedCannotProduceNegativeOrInvalidPosition() {
        assertEquals(30_000L, position(9_000L))
        assertEquals(30_200L, position(10_200L, speed = Float.NaN))
        assertEquals(30_200L, position(10_200L, speed = Float.POSITIVE_INFINITY))
    }

    @Test
    fun longFrameGapDoesNotSpinThroughMissedRotations() {
        val angle = advancePlaybackRotation(45f, 3_600_000_000_000L, 18_000f)
        assertEquals(47f, angle, 0.001f)
    }

    @Test
    fun rotationWrapsAndRejectsClockReversal() {
        assertTrue(advancePlaybackRotation(359.9f, 16_000_000L, 18_000f) in 0f..1f)
        assertEquals(45f, advancePlaybackRotation(45f, -1L, 18_000f), 0f)
    }
}
