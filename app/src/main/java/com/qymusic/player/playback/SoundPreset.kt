package com.qymusic.player.playback

import androidx.annotation.StringRes
import com.qymusic.player.R

/**
 * 官方音效预设：一键组合「10 段 EQ 曲线 + 低音增强 + 虚拟环绕 + 响度补偿 + 环境混响」。
 *
 * 曲线单位与均衡器一致（毫贝，0 = 平直，范围 ±1500），下标对应 [EQ_BAND_CENTERS_HZ]；
 * 手动微调任一参数都会在 [EqualizerController] 里清掉音效选中态，回到自定义。
 */
enum class SoundPreset(
    @StringRes val labelRes: Int,
    @StringRes val descriptionRes: Int,
    val eqLevelsMb: IntArray,
    val bassStrength: Int,
    val virtualizerStrength: Int,
    val loudnessGainMb: Int,
    val reverbPreset: ReverbPreset,
    val reverbLevel: Int,
) {
    /** 中高频通透 + 虚拟环绕：智能均衡环绕的听感。 */
    VOCAL_3D(
        labelRes = R.string.sound_preset_vocal_3d,
        descriptionRes = R.string.sound_preset_vocal_3d_desc,
        eqLevelsMb = intArrayOf(0, 0, 100, 0, 100, 200, 300, 300, 200, 200),
        bassStrength = 250,
        virtualizerStrength = 600,
        loudnessGainMb = 0,
        reverbPreset = ReverbPreset.OFF,
        reverbLevel = DEFAULT_REVERB_LEVEL,
    ),

    /** 在 3D丽音基础上加响度补偿，层次更清晰。 */
    VOCAL_3D_PLUS(
        labelRes = R.string.sound_preset_vocal_3d_plus,
        descriptionRes = R.string.sound_preset_vocal_3d_plus_desc,
        eqLevelsMb = intArrayOf(0, 100, 100, 0, 200, 300, 400, 400, 300, 300),
        bassStrength = 300,
        virtualizerStrength = 800,
        loudnessGainMb = 1_500,
        reverbPreset = ReverbPreset.OFF,
        reverbLevel = DEFAULT_REVERB_LEVEL,
    ),

    /** 低频架式提升 + 满档低音增强，高频略收防糊。 */
    HEAVY_BASS(
        labelRes = R.string.sound_preset_heavy_bass,
        descriptionRes = R.string.sound_preset_heavy_bass_desc,
        eqLevelsMb = intArrayOf(700, 600, 500, 200, 0, -100, -100, 0, 0, 0),
        bassStrength = 1_000,
        virtualizerStrength = 0,
        loudnessGainMb = 0,
        reverbPreset = ReverbPreset.OFF,
        reverbLevel = DEFAULT_REVERB_LEVEL,
    ),

    /** 满档虚拟环绕，两端微升拉开声场。 */
    SURROUND_3D(
        labelRes = R.string.sound_preset_surround_3d,
        descriptionRes = R.string.sound_preset_surround_3d_desc,
        eqLevelsMb = intArrayOf(200, 200, 100, 0, 100, 200, 200, 300, 300, 200),
        bassStrength = 300,
        virtualizerStrength = 1_000,
        loudnessGainMb = 0,
        reverbPreset = ReverbPreset.OFF,
        reverbLevel = DEFAULT_REVERB_LEVEL,
    ),

    /** 环绕叠加轻房间混响，空间感「随你而动」。 */
    SPATIAL(
        labelRes = R.string.sound_preset_spatial,
        descriptionRes = R.string.sound_preset_spatial_desc,
        eqLevelsMb = intArrayOf(100, 100, 100, 0, 100, 200, 200, 200, 100, 100),
        bassStrength = 250,
        virtualizerStrength = 700,
        loudnessGainMb = 0,
        reverbPreset = ReverbPreset.SMALL_ROOM,
        reverbLevel = 40,
    ),

    /** 中厅混响 + 轻环绕，沉浸 Livehouse 现场。 */
    LIVEHOUSE(
        labelRes = R.string.sound_preset_livehouse,
        descriptionRes = R.string.sound_preset_livehouse_desc,
        eqLevelsMb = intArrayOf(200, 200, 100, 0, 100, 200, 200, 100, 100, 0),
        bassStrength = 300,
        virtualizerStrength = 400,
        loudnessGainMb = 0,
        reverbPreset = ReverbPreset.MEDIUM_ROOM,
        reverbLevel = 55,
    ),

    /** 中礼堂混响 + 存在感频段，HiFi 临场。 */
    HIFI_LIVE(
        labelRes = R.string.sound_preset_hifi_live,
        descriptionRes = R.string.sound_preset_hifi_live_desc,
        eqLevelsMb = intArrayOf(100, 200, 200, 100, 100, 200, 200, 200, 100, 100),
        bassStrength = 250,
        virtualizerStrength = 300,
        loudnessGainMb = 0,
        reverbPreset = ReverbPreset.MEDIUM_HALL,
        reverbLevel = 50,
    ),

    /** 大会堂混响拉满临场感，还原演唱会。 */
    CONCERT(
        labelRes = R.string.sound_preset_concert,
        descriptionRes = R.string.sound_preset_concert_desc,
        eqLevelsMb = intArrayOf(100, 200, 200, 100, 100, 100, 100, 100, 100, 0),
        bassStrength = 300,
        virtualizerStrength = 500,
        loudnessGainMb = 0,
        reverbPreset = ReverbPreset.LARGE_HALL,
        reverbLevel = 65,
    ),

    /** 人声频段 500Hz-4kHz 提升 + 板式混响，古风人声贴耳。 */
    VOCAL_CLASSIC(
        labelRes = R.string.sound_preset_vocal_classic,
        descriptionRes = R.string.sound_preset_vocal_classic_desc,
        eqLevelsMb = intArrayOf(0, -100, 0, 100, 300, 400, 300, 200, 0, 0),
        bassStrength = 100,
        virtualizerStrength = 200,
        loudnessGainMb = 0,
        reverbPreset = ReverbPreset.PLATE,
        reverbLevel = 35,
    ),

    /** 笑脸曲线 + 响度补偿，全频音质润色。 */
    FULLBAND_RESTORE(
        labelRes = R.string.sound_preset_fullband_restore,
        descriptionRes = R.string.sound_preset_fullband_restore_desc,
        eqLevelsMb = intArrayOf(300, 300, 200, 100, 100, 100, 200, 200, 200, 100),
        bassStrength = 200,
        virtualizerStrength = 200,
        loudnessGainMb = 2_000,
        reverbPreset = ReverbPreset.OFF,
        reverbLevel = DEFAULT_REVERB_LEVEL,
    ),
    ;
}
