package com.qymusic.player.ui

import android.Manifest
import android.graphics.Bitmap
import android.content.pm.PackageManager
import android.content.SharedPreferences
import android.media.audiofx.Visualizer
import android.widget.Toast
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.clickable
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.layout.*
import androidx.compose.runtime.*
import androidx.compose.material3.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.graphics.lerp
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.core.content.ContextCompat
import com.qymusic.player.R
import com.qymusic.player.data.CoverStyle
import com.qymusic.player.playback.PlaybackAudioSession
import java.util.concurrent.atomic.AtomicBoolean
import kotlinx.coroutines.flow.MutableStateFlow
import kotlin.math.*

internal enum class SpectrumTarget { COVER, PROGRESS }
internal enum class CoverSpectrumStyle { LINES, DOTS, MIRROR }
internal enum class ProgressSpectrumStyle { BARS, WAVE, DOTS }

internal const val DEFAULT_COVER_COUNT = 144
internal const val MIN_COVER_COUNT = 36
internal const val MAX_COVER_COUNT = 240
internal const val DEFAULT_COVER_THICKNESS_DP = 1.6f
internal const val MIN_COVER_THICKNESS_DP = 0.8f
internal const val MAX_COVER_THICKNESS_DP = 4.0f
internal const val DEFAULT_COVER_BASE_LENGTH_DP = 1.8f
internal const val MIN_COVER_BASE_LENGTH_DP = 0.5f
internal const val MAX_COVER_BASE_LENGTH_DP = 12.0f

internal class SpectrumState(private val prefs: SharedPreferences) {
    var enabled by mutableStateOf(prefs.getBoolean("ring_enabled", false))
        private set
    var progressEnabled by mutableStateOf(prefs.getBoolean("progress_enabled", false))
        private set
    var coverStyle by mutableStateOf(runCatching { CoverSpectrumStyle.valueOf(prefs.getString("cover_style", "LINES") ?: "LINES") }.getOrDefault(CoverSpectrumStyle.LINES))
        private set
    var progressStyle by mutableStateOf(runCatching { ProgressSpectrumStyle.valueOf(prefs.getString("progress_style", "BARS") ?: "BARS") }.getOrDefault(ProgressSpectrumStyle.BARS))
        private set
    var coverCount by mutableIntStateOf(prefs.getInt("cover_count", DEFAULT_COVER_COUNT).coerceIn(MIN_COVER_COUNT, MAX_COVER_COUNT))
        private set
    var coverThicknessDp by mutableFloatStateOf(prefs.getFloat("cover_thickness", DEFAULT_COVER_THICKNESS_DP).coerceIn(MIN_COVER_THICKNESS_DP, MAX_COVER_THICKNESS_DP))
        private set
    var coverBaseLengthDp by mutableFloatStateOf(prefs.getFloat("cover_base_length", DEFAULT_COVER_BASE_LENGTH_DP).coerceIn(MIN_COVER_BASE_LENGTH_DP, MAX_COVER_BASE_LENGTH_DP))
        private set
    var bands by mutableStateOf(FloatArray(48))
    var capturing by mutableStateOf(false)
    fun setEnabled(target: SpectrumTarget, value: Boolean) {
        when (target) {
            SpectrumTarget.COVER -> { enabled = value; prefs.edit().putBoolean("ring_enabled", value).apply() }
            SpectrumTarget.PROGRESS -> { progressEnabled = value; prefs.edit().putBoolean("progress_enabled", value).apply() }
        }
    }
    fun updateCoverStyle(value: CoverSpectrumStyle) { coverStyle = value; prefs.edit().putString("cover_style", value.name).apply() }
    fun updateProgressStyle(value: ProgressSpectrumStyle) { progressStyle = value; prefs.edit().putString("progress_style", value.name).apply() }
    fun updateCoverCount(value: Int) {
        val clamped = value.coerceIn(MIN_COVER_COUNT, MAX_COVER_COUNT)
        coverCount = clamped
        prefs.edit().putInt("cover_count", clamped).apply()
    }
    fun updateCoverThickness(value: Float) {
        val clamped = (value.coerceIn(MIN_COVER_THICKNESS_DP, MAX_COVER_THICKNESS_DP) * 10f).roundToInt() / 10f
        coverThicknessDp = clamped
        prefs.edit().putFloat("cover_thickness", clamped).apply()
    }
    fun updateCoverBaseLength(value: Float) {
        val clamped = (value.coerceIn(MIN_COVER_BASE_LENGTH_DP, MAX_COVER_BASE_LENGTH_DP) * 10f).roundToInt() / 10f
        coverBaseLengthDp = clamped
        prefs.edit().putFloat("cover_base_length", clamped).apply()
    }
    fun resetCoverAppearance() {
        coverCount = DEFAULT_COVER_COUNT
        coverThicknessDp = DEFAULT_COVER_THICKNESS_DP
        coverBaseLengthDp = DEFAULT_COVER_BASE_LENGTH_DP
        prefs.edit()
            .putInt("cover_count", DEFAULT_COVER_COUNT)
            .putFloat("cover_thickness", DEFAULT_COVER_THICKNESS_DP)
            .putFloat("cover_base_length", DEFAULT_COVER_BASE_LENGTH_DP)
            .apply()
    }
}

/** 熄屏、锁屏、退后台或暂停时释放采集；回调只保留最新一帧，避免主线程堆积。 */
@Composable
internal fun rememberSpectrumState(playing: Boolean): Pair<SpectrumState, (SpectrumTarget, Boolean) -> Unit> {
    val context = LocalContext.current
    val prefs = remember { context.getSharedPreferences("music_spectrum", 0) }
    val state = remember { SpectrumState(prefs) }
    var permission by remember { mutableStateOf(ContextCompat.checkSelfPermission(context, Manifest.permission.RECORD_AUDIO) == PackageManager.PERMISSION_GRANTED) }
    val uiActive = LocalPlaybackUiActive.current
    val capturedBands = remember { MutableStateFlow(FloatArray(48)) }
    val session by PlaybackAudioSession.id.collectAsState()
    var pendingTarget by remember { mutableStateOf<SpectrumTarget?>(null) }
    val launcher = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { granted ->
        permission = granted
        if (granted) pendingTarget?.let { state.setEnabled(it, true) }
        pendingTarget = null
        if (!granted) Toast.makeText(context, R.string.spectrum_permission_needed, Toast.LENGTH_LONG).show()
    }
    LaunchedEffect(uiActive) {
        if (uiActive) capturedBands.collect { state.bands = it }
    }
    DisposableEffect(session, playing, state.enabled || state.progressEnabled, permission, uiActive) {
        var probe: Visualizer? = null
        val active = AtomicBoolean(true)
        state.bands = FloatArray(48)
        capturedBands.value = FloatArray(48)
        state.capturing = false
        if (uiActive && (state.enabled || state.progressEnabled) && permission && playing && session > 0) {
            try {
                probe = Visualizer(session)
                probe.captureSize = Visualizer.getCaptureSizeRange()[1].coerceAtMost(1024)
                val status = probe.setDataCaptureListener(object : Visualizer.OnDataCaptureListener {
                    override fun onWaveFormDataCapture(v: Visualizer?, data: ByteArray?, rate: Int) = Unit
                    override fun onFftDataCapture(v: Visualizer?, data: ByteArray?, rate: Int) {
                        if (!active.get() || data == null || data.size < 4) return
                        val values = FloatArray(48) { i ->
                            val last = data.size / 2 - 1
                            val start = last.toDouble().pow(i / 48.0).toInt().coerceAtLeast(1)
                            val end = last.toDouble().pow((i + 1) / 48.0).toInt().coerceAtLeast(start + 1).coerceAtMost(data.size / 2)
                            var peak = 0f
                            for (bin in start until end) {
                                val re = data[bin * 2].toFloat()
                                val im = data[bin * 2 + 1].toFloat()
                                peak = max(peak, sqrt(re * re + im * im))
                            }
                            (ln(1f + peak) / ln(129f)).coerceIn(0f, 1f)
                        }
                        if (active.get()) capturedBands.value = values
                    }
                }, Visualizer.getMaxCaptureRate().coerceAtMost(20000), false, true)
                check(status == Visualizer.SUCCESS)
                probe.enabled = true
                state.capturing = true
            } catch (_: Exception) {
                runCatching { probe?.release() }
                probe = null
                Toast.makeText(context, R.string.spectrum_unavailable, Toast.LENGTH_SHORT).show()
            }
        }
        onDispose {
            active.set(false)
            state.capturing = false
            runCatching { probe?.enabled = false }
            runCatching { probe?.release() }
        }
    }
    val toggle: (SpectrumTarget, Boolean) -> Unit = { target, enabled ->
        if (!enabled) {
            state.setEnabled(target, false)
        } else if (ContextCompat.checkSelfPermission(context, Manifest.permission.RECORD_AUDIO) == PackageManager.PERMISSION_GRANTED) {
            permission = true
            state.setEnabled(target, true)
        } else {
            pendingTarget = target
            launcher.launch(Manifest.permission.RECORD_AUDIO)
        }
    }
    return state to toggle
}

/** 为方形封面预留对角线空间，避免频谱覆盖封面与点击区域。 */
internal fun spectrumCoverSize(size: Dp, style: CoverStyle, enabled: Boolean): Dp =
    if (!enabled) size else size * if (style == CoverStyle.SQUARE) 0.54f else 0.74f

/** 从封面提取占比和饱和度兼顾的色相；灰度封面保持中性。 */
internal fun spectrumColors(artwork: Bitmap?, background: Bitmap): List<Color> {
    val backgroundLuminance = background.averageCoverColor().luminance()
    val hueWeights = FloatArray(36)
    var chromaWeight = 0f
    if (artwork != null && !artwork.isRecycled) {
        val stepX = (artwork.width / 32).coerceAtLeast(1)
        val stepY = (artwork.height / 32).coerceAtLeast(1)
        val hsv = FloatArray(3)
        for (y in stepY / 2 until artwork.height step stepY) {
            for (x in stepX / 2 until artwork.width step stepX) {
                val pixel = artwork.getPixel(x, y)
                if ((pixel ushr 24) < 128) continue
                android.graphics.Color.colorToHSV(pixel, hsv)
                if (hsv[1] < .12f || hsv[2] < .12f) continue
                val weight = hsv[1] * sqrt(hsv[2])
                hueWeights[(hsv[0] / 10f).toInt().coerceIn(0, 35)] += weight
                chromaWeight += weight
            }
        }
    }
    val dominant = hueWeights.indices.maxByOrNull { i ->
        hueWeights[(i + 35) % 36] + hueWeights[i] + hueWeights[(i + 1) % 36]
    } ?: 0
    val neutral = chromaWeight < 2f
    val hue = dominant * 10f + 5f
    val target = if (backgroundLuminance > .18f) Color.Black else Color.White
    fun visible(color: Color): Color {
        var result = color
        repeat(12) {
            val light = max(result.luminance(), backgroundLuminance)
            val dark = min(result.luminance(), backgroundLuminance)
            if ((light + .05f) / (dark + .05f) < 3f) result = lerp(result, target, .18f)
        }
        return result
    }
    return List(144) { i ->
        val shift = 24f * sin(2f * PI.toFloat() * i / 144f)
        val base = if (neutral) Color(.82f, .82f, .82f) else Color.hsv((hue + shift + 360f) % 360f, .72f, .96f)
        visible(base)
    }
}

/** 对频谱各频段做帧率无关的上升/回落阻尼平滑，避免原始 FFT 抖动导致跳动过快。 */
internal fun smoothSpectrumBands(
    current: FloatArray,
    target: FloatArray,
    dtSeconds: Float,
    attackSpeed: Float = 5.5f,
    decaySpeed: Float = 2.4f
): FloatArray {
    val dt = dtSeconds.coerceIn(0f, 0.1f)
    val attackAlpha = 1f - exp(-attackSpeed * dt)
    val decayAlpha = 1f - exp(-decaySpeed * dt)
    return FloatArray(current.size) { i ->
        val goal = target.getOrElse(i) { 0f }.coerceIn(0f, 1f)
        val prev = current[i]
        val alpha = if (goal >= prev) attackAlpha else decayAlpha
        (prev + (goal - prev) * alpha).coerceIn(0f, 1f)
    }
}

internal fun coverSpectrumColorIndex(index: Int, count: Int, paletteSize: Int): Int {
    if (paletteSize <= 1 || count <= 1) return 0
    return (index * (paletteSize - 1) / (count - 1)).coerceIn(0, paletteSize - 1)
}

internal fun coverSpectrumBandIndex(index: Int, count: Int, bandCount: Int): Int {
    if (bandCount <= 1 || count <= 1) return 0
    val half = (count / 2).coerceAtLeast(1)
    val mirrorIndex = if (index < half) index else count - 1 - index
    return (mirrorIndex * bandCount / half).coerceIn(0, bandCount - 1)
}

@Composable
internal fun CoverSpectrum(state: SpectrumState, size: Dp, artwork: Bitmap?, background: Bitmap) {
    if (!state.enabled) return
    val colors = remember(artwork, background) { spectrumColors(artwork, background) }
    var smoothedBands by remember { mutableStateOf(FloatArray(state.bands.size)) }
    val latestBands by rememberUpdatedState(state.bands)
    val uiActive = LocalPlaybackUiActive.current
    LaunchedEffect(uiActive, state.capturing) {
        if (!uiActive || !state.capturing) {
            smoothedBands = FloatArray(state.bands.size)
            return@LaunchedEffect
        }
        var lastNanos = 0L
        while (true) {
            withFrameNanos { frameNanos ->
                val dt = if (lastNanos == 0L) 1f / 60f else (frameNanos - lastNanos) / 1_000_000_000f
                lastNanos = frameNanos
                smoothedBands = smoothSpectrumBands(smoothedBands, latestBands, dt)
            }
        }
    }
    Canvas(Modifier.size(size)) {
        val values = smoothedBands
        val center = Offset(this.size.width / 2f, this.size.height / 2f)
        val radius = this.size.minDimension * .405f
        val maxLength = this.size.minDimension * .085f
        val count = state.coverCount
        val baseLengthPx = state.coverBaseLengthDp.dp.toPx()
        val strokeWidthPx = state.coverThicknessDp.dp.toPx()
        repeat(count) { i ->
            val angle = 2f * PI.toFloat() * i / count - PI.toFloat() / 2f
            val band = coverSpectrumBandIndex(i, count, values.size)
            val length = baseLengthPx + values[band] * maxLength
            val color = colors[coverSpectrumColorIndex(i, count, colors.size)]
            val dx = cos(angle)
            val dy = sin(angle)
            val start = Offset(center.x + dx * radius, center.y + dy * radius)
            val end = Offset(center.x + dx * (radius + length), center.y + dy * (radius + length))
            when (state.coverStyle) {
                CoverSpectrumStyle.LINES -> drawLine(color, start, end, strokeWidth = strokeWidthPx)
                CoverSpectrumStyle.DOTS -> {
                    drawCircle(color.copy(alpha = .5f), radius = strokeWidthPx * 0.625f, center = start)
                    drawCircle(color, radius = strokeWidthPx * 1.125f, center = end)
                }
                CoverSpectrumStyle.MIRROR -> {
                    val inner = Offset(center.x + dx * (radius - length * .55f), center.y + dy * (radius - length * .55f))
                    drawLine(color, inner, end, strokeWidth = strokeWidthPx)
                }
            }
        }
    }
}

@Composable
internal fun SpectrumSettings(state: SpectrumState, onEnabledChange: (SpectrumTarget, Boolean) -> Unit) {
    @Composable fun ToggleRow(label: String, checked: Boolean, target: SpectrumTarget) {
        Row(Modifier.fillMaxWidth().heightIn(min = 56.dp), verticalAlignment = Alignment.CenterVertically) {
            Text(label, modifier = Modifier.weight(1f), color = Color.White, style = MaterialTheme.typography.titleMedium)
            Switch(checked = checked, onCheckedChange = { onEnabledChange(target, it) })
        }
    }
    @Composable fun Option(label: String, selected: Boolean, onClick: () -> Unit) {
        Row(Modifier.fillMaxWidth().heightIn(min = 48.dp).selectable(selected = selected, role = Role.RadioButton, onClick = onClick), verticalAlignment = Alignment.CenterVertically) {
            RadioButton(selected = selected, onClick = null)
            Spacer(Modifier.width(8.dp))
            Text(label, color = Color.White, style = MaterialTheme.typography.bodyMedium)
        }
    }
    @Composable fun SliderRow(
        label: String,
        valueText: String,
        value: Float,
        range: ClosedFloatingPointRange<Float>,
        onValueChange: (Float) -> Unit,
    ) {
        Column(Modifier.fillMaxWidth().padding(vertical = 4.dp)) {
            Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                Text(label, modifier = Modifier.weight(1f), color = Color.White, style = MaterialTheme.typography.bodyMedium)
                Text(valueText, color = Color.White.copy(alpha = .75f), style = MaterialTheme.typography.bodySmall)
            }
            Slider(value = value, onValueChange = onValueChange, valueRange = range)
        }
    }
    Column(Modifier.fillMaxWidth()) {
        ToggleRow(stringResource(R.string.spectrum_cover), state.enabled, SpectrumTarget.COVER)
        CoverSpectrumStyle.entries.forEach { style ->
            val label = when (style) {
                CoverSpectrumStyle.LINES -> R.string.spectrum_style_radial
                CoverSpectrumStyle.DOTS -> R.string.spectrum_style_dots
                CoverSpectrumStyle.MIRROR -> R.string.spectrum_style_mirror
            }
            Option(stringResource(label), style == state.coverStyle) { state.updateCoverStyle(style) }
        }
        SliderRow(
            label = stringResource(R.string.spectrum_cover_count),
            valueText = stringResource(R.string.spectrum_cover_count_value, state.coverCount),
            value = state.coverCount.toFloat(),
            range = MIN_COVER_COUNT.toFloat()..MAX_COVER_COUNT.toFloat(),
            onValueChange = { state.updateCoverCount(it.roundToInt()) },
        )
        SliderRow(
            label = stringResource(R.string.spectrum_cover_thickness),
            valueText = stringResource(R.string.spectrum_dp_value, state.coverThicknessDp),
            value = state.coverThicknessDp,
            range = MIN_COVER_THICKNESS_DP..MAX_COVER_THICKNESS_DP,
            onValueChange = state::updateCoverThickness,
        )
        SliderRow(
            label = stringResource(R.string.spectrum_cover_base_length),
            valueText = stringResource(R.string.spectrum_dp_value, state.coverBaseLengthDp),
            value = state.coverBaseLengthDp,
            range = MIN_COVER_BASE_LENGTH_DP..MAX_COVER_BASE_LENGTH_DP,
            onValueChange = state::updateCoverBaseLength,
        )
        Box(Modifier.fillMaxWidth(), contentAlignment = Alignment.CenterEnd) {
            TextButton(onClick = state::resetCoverAppearance) {
                Text(stringResource(R.string.spectrum_reset_default))
            }
        }
        HorizontalDivider(color = Color.White.copy(alpha = .2f))
        ToggleRow(stringResource(R.string.spectrum_progress), state.progressEnabled, SpectrumTarget.PROGRESS)
        ProgressSpectrumStyle.entries.forEach { style ->
            val label = when (style) {
                ProgressSpectrumStyle.BARS -> R.string.spectrum_style_bars
                ProgressSpectrumStyle.WAVE -> R.string.spectrum_style_wave
                ProgressSpectrumStyle.DOTS -> R.string.spectrum_style_dots
            }
            Option(stringResource(label), style == state.progressStyle) { state.updateProgressStyle(style) }
        }
    }
}
