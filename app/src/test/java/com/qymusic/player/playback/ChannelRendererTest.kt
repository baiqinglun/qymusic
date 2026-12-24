package com.qymusic.player.playback

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test

/** 声道效果 DSP 的纯 JVM 验证：单声道/展宽/声像是无状态的，交叉馈送带延迟线。 */
class ChannelRendererTest {

    private val renderer = ChannelRenderer()
    private val out = FloatArray(2)

    @Before
    fun setUp() {
        renderer.configure(48_000)
    }

    @Test
    fun `neutral state passes samples through untouched`() {
        renderer.render(ChannelEffectsState.NEUTRAL, 0.25f, -0.5f, out)
        assertEquals(0.25f, out[0], 1e-6f)
        assertEquals(-0.5f, out[1], 1e-6f)
    }

    @Test
    fun `mono merges both channels to their average`() {
        renderer.render(
            ChannelEffectsState.NEUTRAL.copy(monoEnabled = true),
            0.8f,
            0.2f,
            out,
        )
        assertEquals(0.5f, out[0], 1e-6f)
        assertEquals(0.5f, out[1], 1e-6f)
    }

    @Test
    fun `full stereo width doubles the side component`() {
        // L=1, R=-1：mid=0，side=1；宽度 2 → 输出 (2, -2)。
        renderer.render(
            ChannelEffectsState.NEUTRAL.copy(stereoWidth = 2f),
            1f,
            -1f,
            out,
        )
        assertEquals(2f, out[0], 1e-4f)
        assertEquals(-2f, out[1], 1e-4f)
    }

    @Test
    fun `zero width collapses the stereo image`() {
        renderer.render(
            ChannelEffectsState.NEUTRAL.copy(stereoWidth = 0f),
            0.9f,
            0.1f,
            out,
        )
        assertEquals(0.5f, out[0], 1e-6f)
        assertEquals(0.5f, out[1], 1e-6f)
    }

    @Test
    fun `pan moves energy to the opposite side`() {
        renderer.render(
            ChannelEffectsState.NEUTRAL.copy(pan = 1f),
            1f,
            1f,
            out,
        )
        assertEquals(0f, out[0], 0.01f)
        assertEquals(1f, out[1], 0.01f)

        renderer.render(
            ChannelEffectsState.NEUTRAL.copy(pan = -1f),
            1f,
            1f,
            out,
        )
        assertEquals(1f, out[0], 0.01f)
        assertEquals(0f, out[1], 0.01f)
    }

    @Test
    fun `crossfeed attenuates the first sample then converges on steady input`() {
        val state = ChannelEffectsState.NEUTRAL.copy(crossfeedStrength = 1f)
        val mix = ChannelRenderer.CROSSFEED_MAX_MIX
        // 首个样本：对侧延迟线还是 0，只剩直达声衰减后的部分。
        renderer.render(state, 1f, 1f, out)
        assertEquals(1f - mix, out[0], 0.01f)
        assertEquals(1f - mix, out[1], 0.01f)

        // 持续输入后延迟线 + 低通都收敛到 1，输出回到满幅。
        repeat(4_800) { renderer.render(state, 1f, 1f, out) }
        assertTrue("稳态输出应接近 1，实际 ${out[0]}", out[0] > 0.98f)
        assertTrue("稳态输出应接近 1，实际 ${out[1]}", out[1] > 0.98f)
    }

    @Test
    fun `crossfeed brings the delayed opposite channel into the other ear`() {
        // 左声道送脉冲，右声道静音：延迟 300µs（14.4 个样本 @48k）后右输出应出现响应。
        val state = ChannelEffectsState.NEUTRAL.copy(crossfeedStrength = 1f)
        val delaySamples = (48_000 * ChannelRenderer.CROSSFEED_DELAY_SECONDS).toInt()
        var peakRight = 0f
        repeat(delaySamples * 2 + 16) { index ->
            renderer.render(state, if (index == 0) 1f else 0f, 0f, out)
            if (index > delaySamples) peakRight = maxOf(peakRight, out[1])
        }
        assertTrue("右声道应收到左声道的延迟串音，实际峰值 $peakRight", peakRight > 0.03f)
    }
}
