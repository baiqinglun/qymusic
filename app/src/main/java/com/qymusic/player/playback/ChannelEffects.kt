package com.qymusic.player.playback

import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.exp
import kotlin.math.sin

/**
 * 声道效果状态（魔音链 PCM 效果）：声道平衡、立体声展宽、耳机交叉馈送、单声道。
 * 与 [RotationUiState] 同族：纯内存态，进程重启后回到中性。
 */
data class ChannelEffectsState(
    /** -1 左偏 .. +1 右偏，0 = 居中。 */
    val pan: Float = 0f,
    /** 0 声场收拢 .. 2 最大展宽，1 = 原声。 */
    val stereoWidth: Float = 1f,
    /** 0..1 耳机交叉馈送强度，0 = 关闭。 */
    val crossfeedStrength: Float = 0f,
    /** 左右合并成单声道。 */
    val monoEnabled: Boolean = false,
) {
    val isNeutral: Boolean
        get() = pan == 0f && stereoWidth == 1f && crossfeedStrength == 0f && !monoEnabled

    companion object {
        const val MIN_PAN = -1f
        const val MAX_PAN = 1f
        const val DEFAULT_PAN = 0f
        const val MIN_STEREO_WIDTH = 0f
        const val MAX_STEREO_WIDTH = 2f
        const val DEFAULT_STEREO_WIDTH = 1f
        const val MIN_CROSSFEED = 0f
        const val MAX_CROSSFEED = 1f
        const val DEFAULT_CROSSFEED = 0f

        val NEUTRAL = ChannelEffectsState()
    }
}

/** 播放服务和界面共用同一个状态实例。 */
object ChannelEffectsController {
    private val mutableState = MutableStateFlow(ChannelEffectsState.NEUTRAL)
    val stateFlow: StateFlow<ChannelEffectsState> = mutableState.asStateFlow()

    /** 音频线程直接读这里，避免走 Flow 开销。 */
    @Volatile
    var state: ChannelEffectsState = ChannelEffectsState.NEUTRAL
        private set

    fun update(transform: (ChannelEffectsState) -> ChannelEffectsState) {
        val next = transform(state).let(::normalized)
        state = next
        mutableState.value = next
    }

    fun resetToNeutral() = update { ChannelEffectsState.NEUTRAL }

    private fun normalized(state: ChannelEffectsState) = state.copy(
        pan = state.pan.coerceIn(
            ChannelEffectsState.MIN_PAN,
            ChannelEffectsState.MAX_PAN,
        ),
        stereoWidth = state.stereoWidth.coerceIn(
            ChannelEffectsState.MIN_STEREO_WIDTH,
            ChannelEffectsState.MAX_STEREO_WIDTH,
        ),
        crossfeedStrength = state.crossfeedStrength.coerceIn(
            ChannelEffectsState.MIN_CROSSFEED,
            ChannelEffectsState.MAX_CROSSFEED,
        ),
    )
}

/**
 * 声道效果的逐样本 DSP：单声道合并 → 立体声展宽（mid/side）→ 交叉馈送 → 声像。
 * 纯 Kotlin，不碰 Android API，可在 JVM 单测直接验证。
 *
 * 交叉馈送是带状态的（约 0.3ms 延迟线 + 一阶低通），[configure] 在音频格式变化时
 * 重置延迟线；其余参数每帧从 [ChannelEffectsState] 读取，改动即时生效。
 */
class ChannelRenderer {

    private var sampleRate = 0
    private var delayCapacity = 0
    private var delayL = FloatArray(0)
    private var delayR = FloatArray(0)
    private var delayPos = 0
    private var crossLowpassL = 0f
    private var crossLowpassR = 0f
    private var crossLowpassCoeff = 0f

    private var lastPan = Float.NaN
    private var panGainL = 1f
    private var panGainR = 1f

    private val rendered = FloatArray(2)

    /** 音频格式变化时调用：重建延迟线并复位滤波器状态。 */
    fun configure(sampleRate: Int) {
        if (sampleRate <= 0 || sampleRate == this.sampleRate) return
        this.sampleRate = sampleRate
        delayCapacity = (sampleRate * CROSSFEED_DELAY_SECONDS).toInt().coerceAtLeast(1)
        delayL = FloatArray(delayCapacity)
        delayR = FloatArray(delayCapacity)
        delayPos = 0
        crossLowpassL = 0f
        crossLowpassR = 0f
        crossLowpassCoeff = (1.0 - exp(-2.0 * PI * CROSSFEED_CUTOFF_HZ / sampleRate)).toFloat()
        lastPan = Float.NaN
    }

    fun render(state: ChannelEffectsState, left: Float, right: Float, out: FloatArray = rendered) {
        var l = left
        var r = right

        if (state.monoEnabled) {
            l = (l + r) * 0.5f
            r = l
        }

        val width = state.stereoWidth
        if (width != 1f) {
            val mid = (l + r) * 0.5f
            val side = (l - r) * 0.5f * width
            l = mid + side
            r = mid - side
        }

        // 交叉馈送：对方声道经延迟 + 低通后混入，模拟音箱摆位。
        // m=0 时输出恒等，但延迟线照常推进，保证中途开启不吐旧样本。
        if (delayCapacity > 0) {
            val delayedR = delayR[delayPos]
            val delayedL = delayL[delayPos]
            delayL[delayPos] = l
            delayR[delayPos] = r
            delayPos = (delayPos + 1) % delayCapacity
            crossLowpassR += crossLowpassCoeff * (delayedR - crossLowpassR)
            crossLowpassL += crossLowpassCoeff * (delayedL - crossLowpassL)
            val mix = state.crossfeedStrength * CROSSFEED_MAX_MIX
            val fedL = (1f - mix) * l + mix * crossLowpassR
            val fedR = (1f - mix) * r + mix * crossLowpassL
            l = fedL
            r = fedR
        }

        if (state.pan == 0f) {
            // 居中不处理声像，保证中性直通（恒等功率声像会把双声道都压到 √2/2）。
            out[0] = l
            out[1] = r
            return
        }
        if (state.pan != lastPan) {
            val angle = (state.pan + 1f) * (PI.toFloat() / 4f)
            panGainL = cos(angle)
            panGainR = sin(angle)
            lastPan = state.pan
        }
        out[0] = l * panGainL
        out[1] = r * panGainR
        return
    }

    companion object {
        /** 交叉馈送的声道间延迟：约 300µs，对应 30cm 声学路径差。 */
        const val CROSSFEED_DELAY_SECONDS = 0.0003f

        /** 交叉信号低通截止：只让低频绕到另一侧，保持高频定位清晰。 */
        const val CROSSFEED_CUTOFF_HZ = 750.0

        /** 满档交叉馈送时对侧信号的混入比例。 */
        const val CROSSFEED_MAX_MIX = 0.5f
    }
}
