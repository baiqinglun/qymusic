package com.qymusic.player.playback

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class PlaybackCacheCoverageTest {
    @Test
    fun completeFragmentsCanBeSaved() {
        assertTrue(isCacheComplete(1_000L, listOf(0L to 512L, 512L to 488L)))
    }

    @Test
    fun fragmentOrderDoesNotAffectCompleteness() {
        assertTrue(isCacheComplete(1_000L, listOf(512L to 488L, 0L to 512L)))
    }

    @Test
    fun seekingHoleCannotBeSavedEvenWhenByteSumEqualsFileSize() {
        assertFalse(isCacheComplete(1_000L, listOf(0L to 500L, 750L to 500L)))
    }

    @Test
    fun missingBeginningOrEndingCannotBeSaved() {
        assertFalse(isCacheComplete(1_000L, listOf(100L to 1_000L)))
        assertFalse(isCacheComplete(1_000L, listOf(0L to 999L)))
    }

    @Test
    fun unknownLengthAndEmptyCacheCannotBeSaved() {
        assertFalse(isCacheComplete(-1L, listOf(0L to 1_000L)))
        assertFalse(isCacheComplete(0L, emptyList()))
        assertFalse(isCacheComplete(1_000L, emptyList()))
    }

    @Test
    fun overlappingFragmentsDoNotHideMissingBytes() {
        assertFalse(isCacheComplete(1_000L, listOf(0L to 500L, 250L to 500L)))
        assertTrue(isCacheComplete(1_000L, listOf(0L to 500L, 250L to 750L)))
    }
}
