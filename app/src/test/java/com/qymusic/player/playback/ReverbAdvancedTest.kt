package com.qymusic.player.playback

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/** 混响高级参数的默认值必须落在 EnvironmentalReverb 的合法范围内。 */
class ReverbAdvancedTest {

    @Test
    fun `defaults stay within environmental reverb ranges`() {
        val advanced = ReverbAdvanced()
        assertTrue(advanced.roomLevelMb in ReverbAdvanced.MIN_LEVEL_MB..ReverbAdvanced.MAX_LEVEL_MB)
        assertTrue(advanced.roomHfLevelMb in ReverbAdvanced.MIN_LEVEL_MB..ReverbAdvanced.MAX_LEVEL_MB)
        assertTrue(
            advanced.decayTimeMs in ReverbAdvanced.MIN_DECAY_TIME_MS..ReverbAdvanced.MAX_DECAY_TIME_MS,
        )
        assertTrue(advanced.decayHfRatio in ReverbAdvanced.MIN_HF_RATIO..ReverbAdvanced.MAX_HF_RATIO)
        assertTrue(
            advanced.reflectionsLevelMb in ReverbAdvanced.MIN_LEVEL_MB..ReverbAdvanced.MAX_LEVEL_MB,
        )
        assertTrue(
            advanced.reflectionsDelayMs in
                ReverbAdvanced.MIN_REFLECTIONS_DELAY_MS..ReverbAdvanced.MAX_REFLECTIONS_DELAY_MS,
        )
        assertTrue(
            advanced.reverbDelayMs in ReverbAdvanced.MIN_REVERB_DELAY_MS..ReverbAdvanced.MAX_REVERB_DELAY_MS,
        )
        assertTrue(advanced.diffusion in ReverbAdvanced.MIN_PERMILLE..ReverbAdvanced.MAX_PERMILLE)
        assertTrue(advanced.density in ReverbAdvanced.MIN_PERMILLE..ReverbAdvanced.MAX_PERMILLE)
    }

    @Test
    fun `channel effects neutral state is truly neutral`() {
        assertEquals(
            ChannelEffectsState.NEUTRAL,
            ChannelEffectsState(
                pan = ChannelEffectsState.DEFAULT_PAN,
                stereoWidth = ChannelEffectsState.DEFAULT_STEREO_WIDTH,
                crossfeedStrength = ChannelEffectsState.DEFAULT_CROSSFEED,
                monoEnabled = false,
            ),
        )
        assertTrue(ChannelEffectsState.NEUTRAL.isNeutral)
        assertTrue(
            ChannelEffectsState.NEUTRAL.copy(monoEnabled = true).let { !it.isNeutral },
        )
    }
}
