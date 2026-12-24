package com.qymusic.player.playback

import android.content.Context
import android.media.audiofx.BassBoost
import android.media.audiofx.Equalizer
import android.media.audiofx.EnvironmentalReverb
import android.media.audiofx.LoudnessEnhancer
import android.media.audiofx.Virtualizer
import android.util.Log
import androidx.core.content.edit
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

data class EqualizerBand(
    val index: Int,
    val frequencyHz: Int,
    val level: Int,
)

/** 环境混响预设，对应 EnvironmentalReverb 的内置房间参数。 */
enum class ReverbPreset(val presetValue: String?) {
    OFF(null),
    // 这些名称与 EnvironmentalReverb.Settings(String) 内置的房间参数一一对应。
    SMALL_ROOM("smallroom"),
    MEDIUM_ROOM("mediumroom"),
    LARGE_ROOM("largeroom"),
    MEDIUM_HALL("mediumhall"),
    LARGE_HALL("largehall"),
    PLATE("plate"),
    ;

    companion object {
        fun fromValue(value: String?): ReverbPreset =
            entries.firstOrNull { it.presetValue == value } ?: OFF
    }
}

data class EqualizerUiState(
    val available: Boolean = false,
    val enabled: Boolean = false,
    val minLevel: Int = -1_500,
    val maxLevel: Int = 1_500,
    /** 界面固定的 10 段控制点。 */
    val bands: List<EqualizerBand> = emptyList(),
    /** 设备实际频段数，用于说明 10 段曲线是如何下发的。 */
    val nativeBandCount: Int = 0,
    val presets: List<String> = emptyList(),
    val selectedPreset: Int = -1,
    val bassAvailable: Boolean = false,
    val bassStrength: Int = 0,
    val bassMaxStrength: Int = 1_000,
    val virtualizerAvailable: Boolean = false,
    val virtualizerStrength: Int = 0,
    val virtualizerMaxStrength: Int = VIRTUALIZER_MAX_STRENGTH,
    val loudnessAvailable: Boolean = false,
    val loudnessGainMb: Int = 0,
    val loudnessMaxGainMb: Int = LOUDNESS_MAX_GAIN_MB,
    val reverbAvailable: Boolean = false,
    val reverbPreset: ReverbPreset = ReverbPreset.OFF,
    val reverbLevel: Int = DEFAULT_REVERB_LEVEL,
    /** 混响自定义层开关：开启后高级参数覆盖预设烘焙值。 */
    val reverbCustomEnabled: Boolean = false,
    /** 混响高级参数；未启用自定义时为 null（UI 不展示滑条）。 */
    val reverbAdvanced: ReverbAdvanced? = null,
    /** 当前套用的官方音效；null 表示手动自定义。 */
    val selectedSoundPreset: SoundPreset? = null,
)

/**
 * 环境混响的高级参数（自定义层）：混响预设给出整套烘焙值后，这里逐项覆盖。
 * 范围与 [android.media.audiofx.EnvironmentalReverb] 的取值一致。
 */
data class ReverbAdvanced(
    /** 房间电平（毫贝）：空间的整体「大小」。 */
    val roomLevelMb: Int = -6_000,
    /** 房间高频电平（毫贝）：空间的高频「亮度」。 */
    val roomHfLevelMb: Int = -2_000,
    /** 衰减时间（毫秒）：混响尾巴长短，小房间到教堂的关键旋钮。 */
    val decayTimeMs: Int = 1_400,
    /** 高频衰减比（千分比，1000=×1.0）：尾巴「闷」还是「亮」。 */
    val decayHfRatio: Int = 830,
    /** 早期反射电平（毫贝）：「距离感」的主要来源。 */
    val reflectionsLevelMb: Int = -6_000,
    /** 早期反射延迟（毫秒）：直达声与第一次反射的间隔。 */
    val reflectionsDelayMs: Int = 20,
    /** 混响延迟（毫秒）：大空间的回声层次。 */
    val reverbDelayMs: Int = 40,
    /** 扩散度（千分比）：混响「颗粒感」还是「绵密」。 */
    val diffusion: Int = 800,
    /** 密度（千分比）：混响的厚度。 */
    val density: Int = 800,
) {
    companion object {
        const val MIN_LEVEL_MB = -9_600
        const val MAX_LEVEL_MB = 0
        const val MIN_DECAY_TIME_MS = 100
        const val MAX_DECAY_TIME_MS = 20_000
        const val MIN_HF_RATIO = 100
        const val MAX_HF_RATIO = 2_000
        const val MIN_REFLECTIONS_DELAY_MS = 0
        const val MAX_REFLECTIONS_DELAY_MS = 300
        const val MIN_REVERB_DELAY_MS = 0
        const val MAX_REVERB_DELAY_MS = 100
        const val MIN_PERMILLE = 0
        const val MAX_PERMILLE = 1_000
    }
}

/** 混响强度用百分比表示，100% 对应不衰减。 */
const val MIN_REVERB_LEVEL = 0
const val MAX_REVERB_LEVEL = 100
const val DEFAULT_REVERB_LEVEL = 70

/** 虚拟环绕强度按 AudioEffect 的 0..1000 表示。 */
const val VIRTUALIZER_MAX_STRENGTH = 1_000

/** 响度补偿上限 +12dB。 */
const val LOUDNESS_MAX_GAIN_MB = 12_000

/**
 * 混响的辅助链路状态。[effectId] 为 0 表示不挂混响（实例未创建或不应发声）。
 * EnvironmentalReverb 是 aux 型效果：实例创建后不会自动收声，必须由播放器
 * attachAuxEffect 并设置发送电平，否则湿声通路一直是静音——所有预设听起来都一样。
 */
data class ReverbAuxState(
    val effectId: Int = 0,
    /** 发送电平 0..1，随「混响强度」滑条缩放。 */
    val sendLevel: Float = 0f,
)

class EqualizerController(context: Context) {
    private val preferences = context.applicationContext
        .getSharedPreferences(PREFERENCES_NAME, Context.MODE_PRIVATE)
    private val _state = MutableStateFlow(EqualizerUiState())
    val state: StateFlow<EqualizerUiState> = _state.asStateFlow()

    private val _reverbAux = MutableStateFlow(ReverbAuxState())
    val reverbAux: StateFlow<ReverbAuxState> = _reverbAux.asStateFlow()

    /** 混响瞬态失败重试的调度域（主线程，audiofx 要求）。 */
    private val retryScope = CoroutineScope(SupervisorJob() + Dispatchers.Main)
    private var reverbRetryJob: Job? = null

    private var equalizer: Equalizer? = null
    private var bassBoost: BassBoost? = null
    private var virtualizer: Virtualizer? = null
    private var loudnessEnhancer: LoudnessEnhancer? = null
    private var reverb: EnvironmentalReverb? = null
    private var audioSessionId: Int = 0
    /** 设备实际频段：下标 + 中心频率。 */
    private var deviceBands: List<Pair<Int, Int>> = emptyList()
    private var bandLevelRange: IntRange = -1_500..1_500

    fun attachAudioSession(sessionId: Int) {
        if (sessionId <= 0 || sessionId == audioSessionId) return
        releaseEqualizer()
        audioSessionId = sessionId

        runCatching {
            val effect = Equalizer(0, sessionId)
            val levelRange = effect.bandLevelRange
            val deviceBandList = buildList {
                for (index in 0 until effect.numberOfBands.toInt()) {
                    // getCenterFreq 返回的是毫赫兹，换算成 Hz 再参与曲线插值。
                    add(index to (effect.getCenterFreq(index.toShort()) / 1_000).toInt())
                }
            }
            val minLevel = levelRange[0].toInt()
            val maxLevel = levelRange[1].toInt()
            val savedLevels = preferences.getString(KEY_BAND_LEVELS, null)
                ?.split(',')
                ?.mapNotNull(String::toIntOrNull)
                .orEmpty()
            val canonicalLevels = decodeCanonicalLevels(savedLevels, deviceBandList, minLevel, maxLevel)
            val appliedLevels = applyCanonicalToDevice(
                effect,
                deviceBandList,
                canonicalLevels,
                minLevel,
                maxLevel,
            )
            Log.i(
                LOG_TAG,
                "均衡器就绪：设备频段 ${deviceBandList.size} 个，" +
                    "中心频率 ${deviceBandList.joinToString(",") { it.second.toString() }}Hz，" +
                    "电平范围 $minLevel..$maxLevel，10 段控制点 " +
                    "${canonicalLevels.joinToString(",")}，下发到设备 " +
                    appliedLevels.joinToString(","),
            )
            effect.enabled = preferences.getBoolean(KEY_ENABLED, false)
            val presetCount = effect.numberOfPresets.toInt()
            val presets = buildList {
                for (index in 0 until presetCount) {
                    add(effect.getPresetName(index.toShort()).toString())
                }
            }
            equalizer = effect
            deviceBands = deviceBandList
            bandLevelRange = minLevel..maxLevel
            _state.value = EqualizerUiState(
                available = true,
                enabled = effect.enabled,
                minLevel = minLevel,
                maxLevel = maxLevel,
                bands = canonicalBands(canonicalLevels),
                nativeBandCount = deviceBandList.size,
                presets = presets,
                selectedPreset = preferences.getInt(KEY_PRESET, -1),
                selectedSoundPreset = savedSoundPreset(),
            )
        }.onFailure {
            _state.value = EqualizerUiState(
                enabled = preferences.getBoolean(KEY_ENABLED, false),
            )
        }

        attachAdditionalEffects(sessionId)
    }

    /** 低音增强、虚拟环绕、响度补偿与环境混响：任何一个不可用都不影响均衡器本身。 */
    private fun attachAdditionalEffects(sessionId: Int) {
        // 总开关关闭时附加效果一律旁路：恢复实例但保持禁用，与 UI 状态一致。
        val masterEnabled = preferences.getBoolean(KEY_ENABLED, false)
        val bassMaxStrength = BASS_MAX_STRENGTH
        var bassAvailable = false
        runCatching {
            val effect = BassBoost(0, sessionId)
            val strength = preferences.getInt(KEY_BASS_STRENGTH, 0)
                .coerceIn(0, bassMaxStrength)
            effect.setStrength(strength.toShort())
            effect.enabled = masterEnabled && strength > 0
            bassBoost = effect
            bassAvailable = true
        }.onFailure { logEffectFailure("低音增强", it) }

        var virtualizerAvailable = false
        runCatching {
            val effect = Virtualizer(0, sessionId)
            val strength = preferences.getInt(KEY_VIRTUALIZER_STRENGTH, 0)
                .coerceIn(0, VIRTUALIZER_MAX_STRENGTH)
            effect.setStrength(strength.toShort())
            effect.enabled = masterEnabled && strength > 0
            virtualizer = effect
            virtualizerAvailable = true
        }.onFailure { logEffectFailure("虚拟环绕", it) }

        var loudnessAvailable = false
        runCatching {
            val effect = LoudnessEnhancer(sessionId)
            val gain = preferences.getInt(KEY_LOUDNESS_GAIN, 0)
                .coerceIn(0, LOUDNESS_MAX_GAIN_MB)
            effect.setTargetGain(gain)
            effect.enabled = masterEnabled && gain > 0
            loudnessEnhancer = effect
            loudnessAvailable = true
        }.onFailure { logEffectFailure("响度补偿", it) }

        var reverbAvailable = attachReverb(sessionId)
        if (!reverbAvailable) scheduleReverbRetry(sessionId, attempt = 1)

        if (reverbAvailable && reverbCustomEnabled()) {
            // 自定义层套在预设之上：失败只影响覆盖值，不能把混响本体拖成不可用。
            runCatching {
                reverb?.let { effect -> applyReverbAdvancedTo(effect, readReverbAdvanced(effect)) }
                reverb?.let { effect -> effect.enabled = true }
            }.onFailure { logEffectFailure("混响自定义层", it) }
        }

        Log.i(
            LOG_TAG,
            "附加音效可用性：低音增强=$bassAvailable，虚拟环绕=$virtualizerAvailable，" +
                "响度补偿=$loudnessAvailable，环境混响=$reverbAvailable",
        )

        _state.value = _state.value.copy(
            bassAvailable = bassAvailable,
            bassStrength = preferences.getInt(KEY_BASS_STRENGTH, 0).coerceIn(0, bassMaxStrength),
            bassMaxStrength = bassMaxStrength,
            virtualizerAvailable = virtualizerAvailable,
            virtualizerStrength = preferences.getInt(KEY_VIRTUALIZER_STRENGTH, 0)
                .coerceIn(0, VIRTUALIZER_MAX_STRENGTH),
            virtualizerMaxStrength = VIRTUALIZER_MAX_STRENGTH,
            loudnessAvailable = loudnessAvailable,
            loudnessGainMb = preferences.getInt(KEY_LOUDNESS_GAIN, 0)
                .coerceIn(0, LOUDNESS_MAX_GAIN_MB),
            loudnessMaxGainMb = LOUDNESS_MAX_GAIN_MB,
            reverbAvailable = reverbAvailable,
            reverbPreset = ReverbPreset.fromValue(preferences.getString(KEY_REVERB_PRESET, null)),
            reverbLevel = preferences.getInt(KEY_REVERB_LEVEL, DEFAULT_REVERB_LEVEL)
                .coerceIn(MIN_REVERB_LEVEL, MAX_REVERB_LEVEL),
            reverbCustomEnabled = reverbCustomEnabled(),
            reverbAdvanced = readReverbAdvancedOrNull(),
            selectedSoundPreset = savedSoundPreset(),
        )
        updateReverbAux()
    }

    private fun applyReverbPreset(effect: EnvironmentalReverb, preset: ReverbPreset) {
        val value = preset.presetValue ?: return
        effect.setProperties(EnvironmentalReverb.Settings(value))
    }

    private fun reverbLevelInMillibels(percent: Int): Int =
        -9_600 + percent.coerceIn(MIN_REVERB_LEVEL, MAX_REVERB_LEVEL) * 96

    private fun canonicalBands(levels: IntArray): List<EqualizerBand> =
        EQ_BAND_CENTERS_HZ.mapIndexed { index, frequencyHz ->
            EqualizerBand(
                index = index,
                frequencyHz = frequencyHz,
                level = levels.getOrElse(index) { 0 },
            )
        }

    /**
     * 把存档换算成 10 段控制点。
     * 兼容旧的「按设备频段保存」的数据：先还原成设备曲线，再采样到 10 段。
     */
    private fun decodeCanonicalLevels(
        saved: List<Int>,
        deviceBandList: List<Pair<Int, Int>>,
        minLevel: Int,
        maxLevel: Int,
    ): IntArray = when {
        saved.size == EQ_BAND_CENTERS_HZ.size ->
            IntArray(EQ_BAND_CENTERS_HZ.size) { saved[it].coerceIn(minLevel, maxLevel) }

        saved.size == deviceBandList.size && deviceBandList.isNotEmpty() -> {
            val centers = deviceBandList.map { it.second }.toIntArray()
            val levels = IntArray(deviceBandList.size) { saved[it].coerceIn(minLevel, maxLevel) }
            IntArray(EQ_BAND_CENTERS_HZ.size) { index ->
                sampleBandLevel(centers, levels, EQ_BAND_CENTERS_HZ[index])
                    .coerceIn(minLevel, maxLevel)
            }
        }

        else -> IntArray(EQ_BAND_CENTERS_HZ.size)
    }

    /** 把 10 段曲线按对数频率插值下发到设备实际频段。 */
    private fun applyCanonicalToDevice(
        effect: Equalizer,
        deviceBandList: List<Pair<Int, Int>>,
        levels: IntArray,
        minLevel: Int,
        maxLevel: Int,
    ): List<Int> =
        deviceBandList.map { (index, centerHz) ->
            val level = sampleBandLevel(EQ_BAND_CENTERS_HZ, levels, centerHz)
                .coerceIn(minLevel, maxLevel)
            runCatching { effect.setBandLevel(index.toShort(), level.toShort()) }
            level
        }

    private fun applyCanonicalToDevice(bands: List<EqualizerBand>) {
        val effect = equalizer ?: return
        val levels = IntArray(bands.size) { bands[it].level }
        applyCanonicalToDevice(
            effect = effect,
            deviceBandList = deviceBands,
            levels = levels,
            minLevel = bandLevelRange.first,
            maxLevel = bandLevelRange.last,
        )
    }

    /** 读取设备频段当前电平，采样回 10 段控制点（用于套用系统预设后同步界面）。 */
    private fun canonicalLevelsFromDevice(effect: Equalizer): IntArray {
        if (deviceBands.isEmpty()) return IntArray(EQ_BAND_CENTERS_HZ.size)
        val centers = deviceBands.map { it.second }.toIntArray()
        val levels = IntArray(deviceBands.size) { index ->
            runCatching { effect.getBandLevel(deviceBands[index].first.toShort()).toInt() }
                .getOrDefault(0)
        }
        return IntArray(EQ_BAND_CENTERS_HZ.size) { index ->
            sampleBandLevel(centers, levels, EQ_BAND_CENTERS_HZ[index])
        }
    }

    private fun persistCanonicalLevels(bands: List<EqualizerBand>) {
        preferences.edit {
            putString(KEY_BAND_LEVELS, bands.joinToString(",") { it.level.toString() })
        }
    }

    /**
     * 均衡器总开关，管的是整套会话级效果（EQ + 低音 + 环绕 + 响度 + 混响）。
     * 关闭 = 全部旁路（参数值留在 prefs）；打开 = 按持久化值恢复。
     */
    fun setEnabled(enabled: Boolean) {
        preferences.edit { putBoolean(KEY_ENABLED, enabled) }
        runCatching { equalizer?.enabled = enabled }
        if (enabled) {
            restoreAdditionalEffects()
        } else {
            bypassAdditionalEffects()
        }
        _state.value = _state.value.copy(enabled = enabled)
        updateReverbAux()
    }

    /** 总开关关闭：四个附加效果全部旁路，但不碰持久化参数。 */
    private fun bypassAdditionalEffects() {
        runCatching { bassBoost?.enabled = false }
        runCatching { virtualizer?.enabled = false }
        runCatching { loudnessEnhancer?.enabled = false }
        runCatching { reverb?.enabled = false }
    }

    /** 总开关打开：按当前持久化值恢复四个附加效果。 */
    private fun restoreAdditionalEffects() {
        writeBassStrength(preferences.getInt(KEY_BASS_STRENGTH, 0))
        writeVirtualizerStrength(preferences.getInt(KEY_VIRTUALIZER_STRENGTH, 0))
        writeLoudnessGain(preferences.getInt(KEY_LOUDNESS_GAIN, 0))
        writeReverbPreset(ReverbPreset.fromValue(preferences.getString(KEY_REVERB_PRESET, null)))
        writeReverbLevel(preferences.getInt(KEY_REVERB_LEVEL, DEFAULT_REVERB_LEVEL))
    }

    fun setBandLevel(bandIndex: Int, level: Int) {
        val current = _state.value
        if (bandIndex !in current.bands.indices) return
        val normalized = level.coerceIn(current.minLevel, current.maxLevel)
        val updatedBands = current.bands.map { band ->
            if (band.index == bandIndex) band.copy(level = normalized) else band
        }
        // 10 段控制点插值下发到设备实际频段。手动拖推子 = 在当前音效上微调，
        // 不清音效选中（点「关闭」才会整套重置）。
        applyCanonicalToDevice(updatedBands)
        persistCanonicalLevels(updatedBands)
        preferences.edit { putInt(KEY_PRESET, -1) }
        _state.value = current.copy(
            bands = updatedBands,
            selectedPreset = -1,
        )
    }

    fun setPreset(presetIndex: Int) {
        val current = _state.value
        if (presetIndex !in current.presets.indices) return
        runCatching {
            equalizer?.usePreset(presetIndex.toShort())
        }
        preferences.edit { putInt(KEY_PRESET, presetIndex) }

        val effect = equalizer
        val updatedBands = if (effect == null) {
            current.bands
        } else {
            canonicalBands(canonicalLevelsFromDevice(effect))
        }
        persistCanonicalLevels(updatedBands)
        _state.value = current.copy(
            bands = updatedBands,
            selectedPreset = presetIndex,
        )
    }

    fun setBassStrength(strength: Int) {
        writeBassStrength(strength)
    }

    fun setVirtualizerStrength(strength: Int) {
        writeVirtualizerStrength(strength)
    }

    fun setLoudnessGain(gainMb: Int) {
        writeLoudnessGain(gainMb)
    }

    fun setReverbPreset(preset: ReverbPreset) {
        writeReverbPreset(preset)
        updateReverbAux()
    }

    fun setReverbLevel(level: Int) {
        writeReverbLevel(level)
        updateReverbAux()
    }

    /**
     * 一键套用官方音效：把预定义配方（10 段曲线 + 低音/环绕/响度/混响）写入各会话级效果，
     * 不走公开 setter（它们代表手动微调，会清掉音效选中态），最后再标记选中。
     */
    fun applySoundPreset(preset: SoundPreset) {
        val current = _state.value
        val minLevel = if (current.available) current.minLevel else bandLevelRange.first
        val maxLevel = if (current.available) current.maxLevel else bandLevelRange.last
        val levels = IntArray(preset.eqLevelsMb.size) { index ->
            preset.eqLevelsMb[index].coerceIn(minLevel, maxLevel)
        }
        val updatedBands = canonicalBands(levels)
        val effect = equalizer
        if (effect != null) {
            applyCanonicalToDevice(
                effect = effect,
                deviceBandList = deviceBands,
                levels = levels,
                minLevel = minLevel,
                maxLevel = maxLevel,
            )
        }
        persistCanonicalLevels(updatedBands)
        writeBassStrength(preset.bassStrength)
        writeVirtualizerStrength(preset.virtualizerStrength)
        writeLoudnessGain(preset.loudnessGainMb)
        writeReverbPreset(preset.reverbPreset)
        writeReverbLevel(preset.reverbLevel)
        preferences.edit {
            putInt(KEY_PRESET, -1)
            putString(KEY_SOUND_PRESET, preset.name)
        }
        _state.value = current.copy(
            bands = updatedBands,
            selectedPreset = -1,
            bassStrength = preset.bassStrength.coerceIn(0, current.bassMaxStrength),
            virtualizerStrength = preset.virtualizerStrength.coerceIn(0, current.virtualizerMaxStrength),
            loudnessGainMb = preset.loudnessGainMb.coerceIn(0, current.loudnessMaxGainMb),
            reverbPreset = preset.reverbPreset,
            reverbLevel = preset.reverbLevel.coerceIn(MIN_REVERB_LEVEL, MAX_REVERB_LEVEL),
            selectedSoundPreset = preset,
        )
        updateReverbAux()
    }

    /**
     * 点「关闭」音效：整套重置到中性（EQ 拉平、低音/环绕/响度清零、混响关），
     * 回到原声。手动微调过当前音效的情况也一样整体清掉——「关闭」必须是真关闭。
     */
    fun applySoundPresetSelectedOff() {
        val flatLevels = IntArray(EQ_BAND_CENTERS_HZ.size)
        val bands = canonicalBands(flatLevels)
        val effect = equalizer
        if (effect != null) {
            applyCanonicalToDevice(
                effect = effect,
                deviceBandList = deviceBands,
                levels = flatLevels,
                minLevel = bandLevelRange.first,
                maxLevel = bandLevelRange.last,
            )
        }
        persistCanonicalLevels(bands)
        writeBassStrength(0)
        writeVirtualizerStrength(0)
        writeLoudnessGain(0)
        writeReverbPreset(ReverbPreset.OFF)
        preferences.edit {
            putInt(KEY_PRESET, -1)
            remove(KEY_SOUND_PRESET)
        }
        _state.value = _state.value.copy(
            bands = bands,
            selectedPreset = -1,
            selectedSoundPreset = null,
        )
        updateReverbAux()
    }

    private fun savedSoundPreset(): SoundPreset? =
        preferences.getString(KEY_SOUND_PRESET, null)
            ?.let { name -> SoundPreset.entries.firstOrNull { it.name == name } }

    private fun writeBassStrength(strength: Int) {
        val normalized = strength.coerceIn(0, _state.value.bassMaxStrength)
        runCatching {
            bassBoost?.let { effect ->
                effect.setStrength(normalized.toShort())
                effect.enabled = normalized > 0
            }
        }
        preferences.edit { putInt(KEY_BASS_STRENGTH, normalized) }
        _state.value = _state.value.copy(bassStrength = normalized)
    }

    private fun writeVirtualizerStrength(strength: Int) {
        val normalized = strength.coerceIn(0, _state.value.virtualizerMaxStrength)
        runCatching {
            virtualizer?.let { effect ->
                effect.setStrength(normalized.toShort())
                effect.enabled = normalized > 0
            }
        }
        preferences.edit { putInt(KEY_VIRTUALIZER_STRENGTH, normalized) }
        _state.value = _state.value.copy(virtualizerStrength = normalized)
    }

    private fun writeLoudnessGain(gainMb: Int) {
        val normalized = gainMb.coerceIn(0, _state.value.loudnessMaxGainMb)
        runCatching {
            loudnessEnhancer?.let { effect ->
                effect.setTargetGain(normalized)
                effect.enabled = normalized > 0
            }
        }
        preferences.edit { putInt(KEY_LOUDNESS_GAIN, normalized) }
        _state.value = _state.value.copy(loudnessGainMb = normalized)
    }

    private fun writeReverbPreset(preset: ReverbPreset) {
        runCatching {
            reverb?.let { effect ->
                applyReverbPreset(effect, preset)
                effect.reverbLevel = reverbLevelInMillibels(_state.value.reverbLevel).toShort()
                effect.enabled = preset != ReverbPreset.OFF || reverbCustomEnabled()
            }
        }.onFailure { logEffectFailure("混响预设套用", it) }
        if (reverbCustomEnabled()) {
            runCatching {
                reverb?.let { effect -> applyReverbAdvancedTo(effect, readReverbAdvanced(effect)) }
            }.onFailure { logEffectFailure("混响自定义层", it) }
        }
        preferences.edit { putString(KEY_REVERB_PRESET, preset.presetValue) }
        _state.value = _state.value.copy(reverbPreset = preset)
    }

    /**
     * 开关混响自定义层。开启时从当前效果实例的烘焙值播种滑条初值（效果未挂时用默认值），
     * 关闭时移除持久化并重新套用混响预设，把烘焙值还原。
     */
    fun setReverbCustomEnabled(enabled: Boolean) {
        if (enabled) {
            val seed = readReverbAdvanced(reverb)
            preferences.edit {
                putBoolean(KEY_REVERB_CUSTOM, true)
                putInt(KEY_REVERB_ROOM_LEVEL, seed.roomLevelMb)
                putInt(KEY_REVERB_ROOM_HF, seed.roomHfLevelMb)
                putInt(KEY_REVERB_DECAY, seed.decayTimeMs)
                putInt(KEY_REVERB_DECAY_HF, seed.decayHfRatio)
                putInt(KEY_REVERB_REFL_LEVEL, seed.reflectionsLevelMb)
                putInt(KEY_REVERB_REFL_DELAY, seed.reflectionsDelayMs)
                putInt(KEY_REVERB_DELAY, seed.reverbDelayMs)
                putInt(KEY_REVERB_DIFFUSION, seed.diffusion)
                putInt(KEY_REVERB_DENSITY, seed.density)
            }
            runCatching {
                reverb?.let { effect ->
                    applyReverbAdvancedTo(effect, seed)
                    effect.enabled = true
                }
            }
            _state.value = _state.value.copy(
                reverbCustomEnabled = true,
                reverbAdvanced = seed,
            )
            updateReverbAux()
        } else {
            forgetReverbAdvanced()
            runCatching {
                reverb?.let { effect ->
                    val preset = ReverbPreset.fromValue(
                        preferences.getString(KEY_REVERB_PRESET, null),
                    )
                    applyReverbPreset(effect, preset)
                    effect.reverbLevel = reverbLevelInMillibels(_state.value.reverbLevel).toShort()
                    effect.enabled = preset != ReverbPreset.OFF
                }
            }
            _state.value = _state.value.copy(
                reverbCustomEnabled = false,
                reverbAdvanced = null,
            )
            updateReverbAux()
        }
    }

    /** 更新混响高级参数（整对象写入，UI 改任一滑条后传回完整副本）。 */
    fun setReverbAdvanced(advanced: ReverbAdvanced) {
        val normalized = advanced.normalized()
        preferences.edit {
            putBoolean(KEY_REVERB_CUSTOM, true)
            putInt(KEY_REVERB_ROOM_LEVEL, normalized.roomLevelMb)
            putInt(KEY_REVERB_ROOM_HF, normalized.roomHfLevelMb)
            putInt(KEY_REVERB_DECAY, normalized.decayTimeMs)
            putInt(KEY_REVERB_DECAY_HF, normalized.decayHfRatio)
            putInt(KEY_REVERB_REFL_LEVEL, normalized.reflectionsLevelMb)
            putInt(KEY_REVERB_REFL_DELAY, normalized.reflectionsDelayMs)
            putInt(KEY_REVERB_DELAY, normalized.reverbDelayMs)
            putInt(KEY_REVERB_DIFFUSION, normalized.diffusion)
            putInt(KEY_REVERB_DENSITY, normalized.density)
        }
        runCatching {
            reverb?.let { effect -> applyReverbAdvancedTo(effect, normalized) }
        }
        _state.value = _state.value.copy(
            reverbCustomEnabled = true,
            reverbAdvanced = normalized,
        )
    }

    private fun ReverbAdvanced.normalized() = copy(
        roomLevelMb = roomLevelMb.coerceIn(ReverbAdvanced.MIN_LEVEL_MB, ReverbAdvanced.MAX_LEVEL_MB),
        roomHfLevelMb = roomHfLevelMb.coerceIn(
            ReverbAdvanced.MIN_LEVEL_MB,
            ReverbAdvanced.MAX_LEVEL_MB,
        ),
        decayTimeMs = decayTimeMs.coerceIn(
            ReverbAdvanced.MIN_DECAY_TIME_MS,
            ReverbAdvanced.MAX_DECAY_TIME_MS,
        ),
        decayHfRatio = decayHfRatio.coerceIn(ReverbAdvanced.MIN_HF_RATIO, ReverbAdvanced.MAX_HF_RATIO),
        reflectionsLevelMb = reflectionsLevelMb.coerceIn(
            ReverbAdvanced.MIN_LEVEL_MB,
            ReverbAdvanced.MAX_LEVEL_MB,
        ),
        reflectionsDelayMs = reflectionsDelayMs.coerceIn(
            ReverbAdvanced.MIN_REFLECTIONS_DELAY_MS,
            ReverbAdvanced.MAX_REFLECTIONS_DELAY_MS,
        ),
        reverbDelayMs = reverbDelayMs.coerceIn(
            ReverbAdvanced.MIN_REVERB_DELAY_MS,
            ReverbAdvanced.MAX_REVERB_DELAY_MS,
        ),
        diffusion = diffusion.coerceIn(ReverbAdvanced.MIN_PERMILLE, ReverbAdvanced.MAX_PERMILLE),
        density = density.coerceIn(ReverbAdvanced.MIN_PERMILLE, ReverbAdvanced.MAX_PERMILLE),
    )

    /** 把自定义层逐项写进效果实例（覆盖预设烘焙值）。 */
    /** 效果创建/套用失败只降级不炸链，但要留日志便于定位「某天突然不可用」。 */
    private fun logEffectFailure(what: String, error: Throwable) {
        Log.w(LOG_TAG, "$what 创建/套用失败：${error.javaClass.simpleName}: ${error.message}")
    }

    /**
     * 创建并初始化混响实例（幂等）：套预设、强度、可选的自定义层。
     * 部分设备/输出路由（蓝牙切换、效果槽占用）下创建会瞬态失败，返回 false。
     */
    private fun attachReverb(sessionId: Int): Boolean {
        val masterEnabled = preferences.getBoolean(KEY_ENABLED, false)
        return runCatching {
            val effect = EnvironmentalReverb(0, sessionId)
            val preset = ReverbPreset.fromValue(preferences.getString(KEY_REVERB_PRESET, null))
            applyReverbPreset(effect, preset)
            effect.reverbLevel = reverbLevelInMillibels(
                preferences.getInt(KEY_REVERB_LEVEL, DEFAULT_REVERB_LEVEL),
            ).toShort()
            effect.enabled = masterEnabled && (preset != ReverbPreset.OFF || reverbCustomEnabled())
            if (reverbCustomEnabled()) {
                applyReverbAdvancedTo(effect, readReverbAdvanced(effect))
            }
            reverb = effect
        }.onFailure { logEffectFailure("环境混响", it) }.isSuccess
    }

    /**
     * 混响瞬态失败重试：指数退避（2s/4s/6s…），会话变化或已成功即作废。
     * 失败一次就放弃会让混响区整块消失直到下一次音频会话重建。
     */
    private fun scheduleReverbRetry(sessionId: Int, attempt: Int) {
        if (attempt > MAX_REVERB_ATTACH_RETRIES) {
            Log.w(LOG_TAG, "环境混响重试 ${MAX_REVERB_ATTACH_RETRIES} 次仍失败，本轮放弃")
            return
        }
        reverbRetryJob?.cancel()
        reverbRetryJob = retryScope.launch {
            delay(attempt * 2_000L)
            if (audioSessionId != sessionId || reverb != null) return@launch
            if (attachReverb(sessionId)) {
                Log.i(LOG_TAG, "环境混响第 $attempt 次重试成功")
                _state.value = _state.value.copy(reverbAvailable = true)
                updateReverbAux()
            } else {
                scheduleReverbRetry(sessionId, attempt + 1)
            }
        }
    }

    /**
     * 重算混响湿声链路：总开关开 + 混响可用 + （预设非关 或 自定义层开）才发声，
     * 发送电平随「混响强度」百分比缩放。播放服务收集这个状态汇给 ExoPlayer。
     */
    private fun updateReverbAux() {
        val state = _state.value
        val effectId = runCatching { reverb?.id }.getOrNull() ?: 0
        val shouldSend = state.enabled && state.reverbAvailable &&
            (state.reverbPreset != ReverbPreset.OFF || state.reverbCustomEnabled)
        _reverbAux.value = ReverbAuxState(
            effectId = if (shouldSend) effectId else 0,
            sendLevel = if (shouldSend) state.reverbLevel / MAX_REVERB_LEVEL.toFloat() else 0f,
        )
    }

    private fun applyReverbAdvancedTo(effect: EnvironmentalReverb, advanced: ReverbAdvanced) {
        val settings = effect.properties
        // Settings 字段类型混用 Short/Int（decayTime 与两个 delay 是 Int），按实际类型写。
        settings.roomLevel = advanced.roomLevelMb.toShort()
        settings.roomHFLevel = advanced.roomHfLevelMb.toShort()
        settings.decayTime = advanced.decayTimeMs
        settings.decayHFRatio = advanced.decayHfRatio.toShort()
        settings.reflectionsLevel = advanced.reflectionsLevelMb.toShort()
        settings.reflectionsDelay = advanced.reflectionsDelayMs
        settings.reverbDelay = advanced.reverbDelayMs
        settings.diffusion = advanced.diffusion.toShort()
        settings.density = advanced.density.toShort()
        effect.properties = settings
    }

    private fun reverbCustomEnabled(): Boolean =
        preferences.getBoolean(KEY_REVERB_CUSTOM, false)

    /** 已开启自定义时从 prefs 还原；未开启返回 null（UI 不展示）。 */
    private fun readReverbAdvancedOrNull(): ReverbAdvanced? =
        if (reverbCustomEnabled()) readReverbAdvanced(reverb) else null

    /** 自定义参数：优先 prefs，缺项时从效果实例当前值（预设烘焙值）播种。 */
    private fun readReverbAdvanced(effect: EnvironmentalReverb?): ReverbAdvanced {
        if (!preferences.contains(KEY_REVERB_ROOM_LEVEL) && effect != null) {
            runCatching {
                val baked = effect.properties
                return ReverbAdvanced(
                    roomLevelMb = baked.roomLevel.toInt(),
                    roomHfLevelMb = baked.roomHFLevel.toInt(),
                    decayTimeMs = baked.decayTime.toInt(),
                    decayHfRatio = baked.decayHFRatio.toInt(),
                    reflectionsLevelMb = baked.reflectionsLevel.toInt(),
                    reflectionsDelayMs = baked.reflectionsDelay.toInt(),
                    reverbDelayMs = baked.reverbDelay.toInt(),
                    diffusion = baked.diffusion.toInt(),
                    density = baked.density.toInt(),
                )
            }
        }
        return ReverbAdvanced(
            roomLevelMb = preferences.getInt(KEY_REVERB_ROOM_LEVEL, -6_000),
            roomHfLevelMb = preferences.getInt(KEY_REVERB_ROOM_HF, -2_000),
            decayTimeMs = preferences.getInt(KEY_REVERB_DECAY, 1_400),
            decayHfRatio = preferences.getInt(KEY_REVERB_DECAY_HF, 830),
            reflectionsLevelMb = preferences.getInt(KEY_REVERB_REFL_LEVEL, -6_000),
            reflectionsDelayMs = preferences.getInt(KEY_REVERB_REFL_DELAY, 20),
            reverbDelayMs = preferences.getInt(KEY_REVERB_DELAY, 40),
            diffusion = preferences.getInt(KEY_REVERB_DIFFUSION, 800),
            density = preferences.getInt(KEY_REVERB_DENSITY, 800),
        ).normalized()
    }

    private fun forgetReverbAdvanced() {
        preferences.edit {
            remove(KEY_REVERB_CUSTOM)
            remove(KEY_REVERB_ROOM_LEVEL)
            remove(KEY_REVERB_ROOM_HF)
            remove(KEY_REVERB_DECAY)
            remove(KEY_REVERB_DECAY_HF)
            remove(KEY_REVERB_REFL_LEVEL)
            remove(KEY_REVERB_REFL_DELAY)
            remove(KEY_REVERB_DELAY)
            remove(KEY_REVERB_DIFFUSION)
            remove(KEY_REVERB_DENSITY)
        }
    }

    private fun writeReverbLevel(level: Int) {
        val normalized = level.coerceIn(MIN_REVERB_LEVEL, MAX_REVERB_LEVEL)
        runCatching {
            reverb?.reverbLevel = reverbLevelInMillibels(normalized).toShort()
        }
        preferences.edit { putInt(KEY_REVERB_LEVEL, normalized) }
        _state.value = _state.value.copy(reverbLevel = normalized)
    }

    fun release() {
        releaseEqualizer()
        audioSessionId = 0
        _state.value = _state.value.copy(available = false)
        _reverbAux.value = ReverbAuxState()
    }

    private fun releaseEqualizer() {
        reverbRetryJob?.cancel()
        reverbRetryJob = null
        runCatching {
            equalizer?.enabled = false
            equalizer?.release()
        }
        runCatching {
            bassBoost?.enabled = false
            bassBoost?.release()
        }
        runCatching {
            virtualizer?.enabled = false
            virtualizer?.release()
        }
        runCatching {
            loudnessEnhancer?.enabled = false
            loudnessEnhancer?.release()
        }
        runCatching {
            reverb?.enabled = false
            reverb?.release()
        }
        equalizer = null
        bassBoost = null
        virtualizer = null
        loudnessEnhancer = null
        reverb = null
        deviceBands = emptyList()
    }

    private companion object {
        const val LOG_TAG = "QYMusicEqualizer"
        const val PREFERENCES_NAME = "qy_music_equalizer"
        const val KEY_ENABLED = "enabled"
        const val KEY_BAND_LEVELS = "band_levels"
        const val KEY_PRESET = "preset"
        const val KEY_BASS_STRENGTH = "bass_strength"
        const val KEY_VIRTUALIZER_STRENGTH = "virtualizer_strength"
        const val KEY_LOUDNESS_GAIN = "loudness_gain"
        const val KEY_REVERB_PRESET = "reverb_preset"
        const val KEY_REVERB_LEVEL = "reverb_level"
        const val KEY_SOUND_PRESET = "sound_preset"
        const val KEY_REVERB_CUSTOM = "reverb_custom"
        const val KEY_REVERB_ROOM_LEVEL = "reverb_room_level"
        const val KEY_REVERB_ROOM_HF = "reverb_room_hf"
        const val KEY_REVERB_DECAY = "reverb_decay"
        const val KEY_REVERB_DECAY_HF = "reverb_decay_hf"
        const val KEY_REVERB_REFL_LEVEL = "reverb_refl_level"
        const val KEY_REVERB_REFL_DELAY = "reverb_refl_delay"
        const val KEY_REVERB_DELAY = "reverb_delay"
        const val KEY_REVERB_DIFFUSION = "reverb_diffusion"
        const val KEY_REVERB_DENSITY = "reverb_density"
        const val BASS_MAX_STRENGTH = 1_000

        /** 混响创建失败的重试次数上限（间隔 2s×attempt 递增）。 */
        const val MAX_REVERB_ATTACH_RETRIES = 5
    }
}

object EqualizerControllerProvider {
    @Volatile
    private var instance: EqualizerController? = null

    fun get(context: Context): EqualizerController =
        instance ?: synchronized(this) {
            instance ?: EqualizerController(context.applicationContext).also {
                instance = it
            }
        }
}
