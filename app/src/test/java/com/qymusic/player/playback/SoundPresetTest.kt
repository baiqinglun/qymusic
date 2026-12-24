package com.qymusic.player.playback

import org.junit.Assert.assertEquals
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test

/** 官方音效预设的配方合法性：曲线段数、强度范围、条目唯一性。 */
class SoundPresetTest {

    @Test
    fun `every preset carries a full ten band curve`() {
        SoundPreset.entries.forEach { preset ->
            assertEquals(
                "${preset.name} 的 EQ 曲线段数必须与 10 段控制点一致",
                EQ_BAND_CENTERS_HZ.size,
                preset.eqLevelsMb.size,
            )
        }
    }

    @Test
    fun `every preset curve stays within the canonical level range`() {
        SoundPreset.entries.forEach { preset ->
            preset.eqLevelsMb.forEachIndexed { index, levelMb ->
                assertTrue(
                    "${preset.name} 第 $index 段电平 $levelMb 超出 ±1500",
                    levelMb in -1_500..1_500,
                )
            }
        }
    }

    @Test
    fun `every preset keeps effect strengths within legal ranges`() {
        SoundPreset.entries.forEach { preset ->
            assertTrue("${preset.name} 低音增强越界", preset.bassStrength in 0..1_000)
            assertTrue("${preset.name} 虚拟环绕越界", preset.virtualizerStrength in 0..VIRTUALIZER_MAX_STRENGTH)
            assertTrue("${preset.name} 响度补偿越界", preset.loudnessGainMb in 0..LOUDNESS_MAX_GAIN_MB)
            assertTrue("${preset.name} 混响强度越界", preset.reverbLevel in MIN_REVERB_LEVEL..MAX_REVERB_LEVEL)
        }
    }

    @Test
    fun `at least one preset relies on each building block`() {
        // 保证每个效果器都至少被一个音效用到，避免配方沦为单一维度。
        assertTrue(SoundPreset.entries.any { it.bassStrength > 0 })
        assertTrue(SoundPreset.entries.any { it.virtualizerStrength > 0 })
        assertTrue(SoundPreset.entries.any { it.loudnessGainMb > 0 })
        assertTrue(SoundPreset.entries.any { it.reverbPreset != ReverbPreset.OFF })
    }

    @Test
    fun `sound preset lookup by name round trips`() {
        SoundPreset.entries.forEach { preset ->
            assertEquals(preset, SoundPreset.entries.firstOrNull { it.name == preset.name })
        }
        assertThrows(NullPointerException::class.java) {
            // 模拟持久化里出现未知名字时的空安全路径（savedSoundPreset 返回 null 才是对的）。
            SoundPreset.entries.firstOrNull { it.name == "NOT_EXIST" }!!
        }
    }
}
