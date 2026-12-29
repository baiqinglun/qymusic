package com.qymusic.player.ui


import android.content.Context
import android.content.Intent
import android.net.Uri
import android.provider.Settings
import androidx.activity.ComponentActivity
import androidx.activity.compose.BackHandler
import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.slideInHorizontally
import androidx.compose.animation.slideOutHorizontally
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.ArrowBack
import androidx.compose.material.icons.rounded.Add
import androidx.compose.material.icons.rounded.Check
import androidx.compose.material.icons.rounded.ChevronRight
import androidx.compose.material.icons.rounded.CloudSync
import androidx.compose.material.icons.rounded.ColorLens
import androidx.compose.material.icons.rounded.DeleteOutline
import androidx.compose.material.icons.rounded.Download
import androidx.compose.material.icons.rounded.Equalizer
import androidx.compose.material.icons.rounded.FolderOpen
import androidx.compose.material.icons.rounded.Info
import androidx.compose.material.icons.rounded.Menu
import androidx.compose.material.icons.rounded.Lyrics
import androidx.compose.material.icons.rounded.Notifications
import androidx.compose.material.icons.rounded.Palette
import androidx.compose.material.icons.rounded.PlayArrow
import androidx.compose.material.icons.rounded.Refresh
import androidx.compose.material.icons.rounded.Speaker
import androidx.compose.material.icons.rounded.SystemUpdate
import androidx.compose.material.icons.rounded.Wallpaper
import androidx.compose.material3.Button
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.FilterChip
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Slider
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.VerticalDivider
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.core.app.NotificationManagerCompat
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import com.qymusic.player.R
import com.qymusic.player.data.AppSettings
import com.qymusic.player.playback.AudioOutputInfo
import com.qymusic.player.data.LaunchScanTiming
import com.qymusic.player.data.LyricAlignment
import com.qymusic.player.data.LyricWordAnimationStyle
import com.qymusic.player.data.MusicFolder
import com.qymusic.player.data.SettingsStore
import com.qymusic.player.data.ThemeColor
import com.qymusic.player.data.ThemeMode
import com.qymusic.player.playback.EqualizerUiState
import com.qymusic.player.playback.ReverbAdvanced
import com.qymusic.player.playback.ReverbPreset
import com.qymusic.player.playback.SoundPreset
import com.qymusic.player.ui.theme.previewColor
import com.qymusic.player.ui.theme.previewContentColor
import kotlin.math.roundToInt

@Composable
fun SettingsScreen(
    settings: AppSettings,
    folders: List<MusicFolder>,
    equalizerState: EqualizerUiState,
    audioOutput: AudioOutputInfo,
    onBack: () -> Unit,
    onOpenDownloadSettings: () -> Unit = {},
    onOpenS3Sync: () -> Unit = {},
    onOpenDrawer: (() -> Unit)? = null,
    // 播放页浮层打开时返回键要先关播放页，由宿主禁用子分类的返回拦截
    backEnabled: Boolean = true,
    /** 手动检查更新：在设置根页面点“检查更新”。 */
    onCheckUpdate: () -> Unit = {},
    updateChecking: Boolean = false,
    updateCheckMessage: String? = null,
    updateCheckFailed: Boolean = false,
    onAddFolder: () -> Unit,
    onRemoveFolder: (MusicFolder) -> Unit,
    onRescan: () -> Unit,
    onRescanOnLaunchChange: (Boolean) -> Unit,
    onLaunchScanTimingChange: (LaunchScanTiming) -> Unit,
    onThemeModeChange: (ThemeMode) -> Unit,
    onThemeColorChange: (ThemeColor) -> Unit,
    onMusicReactiveBackgroundChange: (Boolean) -> Unit,
    onLyricAlignmentChange: (LyricAlignment) -> Unit,
    onLyricFontScaleChange: (Float) -> Unit,
    onLyricBoldChange: (Boolean) -> Unit,
    onLyricInactiveBlurChange: (Float) -> Unit,
    onLyricCenterStartEndChange: (Boolean) -> Unit,
    onLyricWordAnimationStyleChange: (LyricWordAnimationStyle) -> Unit,
    onAutoPlayOnLaunchChange: (Boolean) -> Unit,
    onPlaybackFadeEnabledChange: (Boolean) -> Unit,
    onEqualizerEnabledChange: (Boolean) -> Unit,
    onEqualizerBandChange: (Int, Int) -> Unit,
    onEqualizerPresetChange: (Int) -> Unit,
    onBassStrengthChange: (Int) -> Unit,
    onVirtualizerStrengthChange: (Int) -> Unit,
    onLoudnessGainChange: (Int) -> Unit,
    onReverbPresetChange: (ReverbPreset) -> Unit,
    onReverbLevelChange: (Int) -> Unit,
    onReverbCustomChange: (Boolean) -> Unit,
    onReverbAdvancedChange: (ReverbAdvanced) -> Unit,
    onSoundPresetChange: (SoundPreset?) -> Unit,
) {
    var categoryName by rememberSaveable { mutableStateOf(SettingsCategory.ROOT.name) }
    val category = SettingsCategory.valueOf(categoryName)

    BackHandler(enabled = backEnabled && category != SettingsCategory.ROOT) {
        categoryName = SettingsCategory.ROOT.name
    }

    Scaffold(
        containerColor = MaterialTheme.colorScheme.background,
    ) { innerPadding ->
        Box(
            modifier = Modifier
                .fillMaxSize()
                .padding(innerPadding),
            contentAlignment = Alignment.TopCenter,
        ) {
            Column(
                modifier = Modifier
                    .fillMaxSize()
                    .widthIn(max = 760.dp),
            ) {
                SettingsTopBar(
                    title = stringResource(category.labelRes),
                    showMenu = category == SettingsCategory.ROOT && onOpenDrawer != null,
                    onBack = {
                        if (category == SettingsCategory.ROOT && onOpenDrawer != null) {
                            onOpenDrawer()
                        } else if (category == SettingsCategory.ROOT) {
                            onBack()
                        } else {
                            categoryName = SettingsCategory.ROOT.name
                        }
                    },
                )
                AnimatedContent(
                    targetState = category,
                    transitionSpec = {
                        if (targetState == SettingsCategory.ROOT) {
                            (
                                slideInHorizontally(tween(PAGE_MS)) { -it / 4 } +
                                    fadeIn(tween(FADE_MS))
                                ) togetherWith (
                                slideOutHorizontally(tween(PAGE_MS)) { it / 4 } +
                                    fadeOut(tween(FADE_MS))
                                )
                        } else {
                            (
                                slideInHorizontally(tween(PAGE_MS)) { it / 4 } +
                                    fadeIn(tween(FADE_MS))
                                ) togetherWith (
                                slideOutHorizontally(tween(PAGE_MS)) { -it / 4 } +
                                    fadeOut(tween(FADE_MS))
                                )
                        }
                    },
                    label = "settings-page",
                    modifier = Modifier.fillMaxSize(),
                ) { page ->
                    if (page == SettingsCategory.ABOUT) {
                        AboutSettingsContent(modifier = Modifier.fillMaxSize())
                    } else {
                        Column(
                            modifier = Modifier
                                .fillMaxSize()
                                .verticalScroll(rememberScrollState())
                                .padding(horizontal = 20.dp, vertical = 8.dp),
                            verticalArrangement = Arrangement.spacedBy(20.dp),
                        ) {
                            when (page) {
                                SettingsCategory.ROOT -> {
                                    SettingsCategoryRow(
                                        title = stringResource(R.string.settings_appearance),
                                        icon = Icons.Rounded.Palette,
                                        onClick = {
                                            categoryName = SettingsCategory.APPEARANCE.name
                                        },
                                    )
                                    SettingsCategoryRow(
                                        title = stringResource(R.string.settings_background),
                                        icon = Icons.Rounded.Wallpaper,
                                        onClick = {
                                            categoryName = SettingsCategory.BACKGROUND.name
                                        },
                                    )
                                    SettingsCategoryRow(
                                        title = stringResource(R.string.settings_scanning),
                                        icon = Icons.Rounded.FolderOpen,
                                        onClick = {
                                            categoryName = SettingsCategory.SCANNING.name
                                        },
                                    )
                                    SettingsCategoryRow(
                                        title = stringResource(R.string.download_settings_open),
                                        icon = Icons.Rounded.Download,
                                        onClick = onOpenDownloadSettings,
                                    )
                                    SettingsCategoryRow(
                                        title = stringResource(R.string.s3_sync_title),
                                        icon = Icons.Rounded.CloudSync,
                                        onClick = onOpenS3Sync,
                                    )
                                    SettingsCategoryRow(
                                        title = stringResource(R.string.lyrics_settings),
                                        icon = Icons.Rounded.Lyrics,
                                        onClick = {
                                            categoryName = SettingsCategory.LYRICS.name
                                        },
                                    )
                                    SettingsCategoryRow(
                                        title = stringResource(R.string.settings_playback),
                                        icon = Icons.Rounded.PlayArrow,
                                        onClick = {
                                            categoryName = SettingsCategory.PLAYBACK.name
                                        },
                                    )
                                    // 通知被关时系统媒体控件（通知栏/锁屏播放器）不会出现，
                                    // 这里常驻一个状态入口，点按跳系统通知设置
                                    MediaControlSettingsRow()
                                    SettingsCategoryRow(
                                        title = stringResource(R.string.settings_sound_effects),
                                        icon = Icons.Rounded.Equalizer,
                                        onClick = {
                                            categoryName = SettingsCategory.EFFECTS.name
                                        },
                                    )
                                    SettingsUpdateRow(
                                        checking = updateChecking,
                                        message = updateCheckMessage,
                                        messageIsError = updateCheckFailed,
                                        onClick = onCheckUpdate,
                                    )
                                    SettingsCategoryRow(
                                        title = stringResource(R.string.about),
                                        icon = Icons.Rounded.Info,
                                        onClick = {
                                            categoryName = SettingsCategory.ABOUT.name
                                        },
                                    )
                                }

                                SettingsCategory.APPEARANCE -> Column(
                                    verticalArrangement = Arrangement.spacedBy(20.dp),
                                ) {
                                    SettingsSection(
                                        title = stringResource(R.string.theme_settings),
                                        icon = Icons.Rounded.Palette,
                                    ) {
                                        ChoiceSegmented(
                                            options = listOf(
                                                ThemeMode.SYSTEM to
                                                    stringResource(R.string.theme_system),
                                                ThemeMode.LIGHT to
                                                    stringResource(R.string.theme_light),
                                                ThemeMode.DARK to
                                                    stringResource(R.string.theme_dark),
                                            ),
                                            selected = settings.themeMode,
                                            onSelected = onThemeModeChange,
                                        )
                                    }
                                    SettingsSection(
                                        title = stringResource(R.string.theme_color),
                                        icon = Icons.Rounded.ColorLens,
                                    ) {
                                        ThemeColorPicker(
                                            selected = settings.themeColor,
                                            onSelected = onThemeColorChange,
                                        )
                                    }
                                }

                                SettingsCategory.BACKGROUND -> SettingsSection(
                                    title = stringResource(R.string.settings_background),
                                    icon = Icons.Rounded.Wallpaper,
                                ) {
                                    Row(
                                        modifier = Modifier
                                            .fillMaxWidth()
                                            .clickable(
                                                role = Role.Switch,
                                                onClick = {
                                                    onMusicReactiveBackgroundChange(
                                                        !settings.musicReactiveBackground,
                                                    )
                                                },
                                            )
                                            .padding(vertical = 8.dp),
                                        verticalAlignment = Alignment.CenterVertically,
                                    ) {
                                        Text(
                                            text = stringResource(
                                                R.string.music_reactive_background,
                                            ),
                                            modifier = Modifier.weight(1f),
                                            style = MaterialTheme.typography.bodyLarge,
                                        )
                                        MorphSwitch(
                                            checked = settings.musicReactiveBackground,
                                            onCheckedChange = onMusicReactiveBackgroundChange,
                                        )
                                    }
                                }

                                SettingsCategory.SCANNING -> SettingsSection(
                                    title = stringResource(R.string.directory_settings),
                                    icon = Icons.Rounded.FolderOpen,
                                ) {
                                    OutlinedButton(
                                        onClick = onAddFolder,
                                        modifier = Modifier.fillMaxWidth(),
                                    ) {
                                        Icon(
                                            imageVector = Icons.Rounded.Add,
                                            contentDescription = null,
                                            modifier = Modifier.size(20.dp),
                                        )
                                        Spacer(modifier = Modifier.size(8.dp))
                                        Text(text = stringResource(R.string.add_folder))
                                    }
                                    OutlinedButton(
                                        onClick = onRescan,
                                        modifier = Modifier.fillMaxWidth(),
                                    ) {
                                        Icon(
                                            imageVector = Icons.Rounded.Refresh,
                                            contentDescription = null,
                                            modifier = Modifier.size(20.dp),
                                        )
                                        Spacer(modifier = Modifier.size(8.dp))
                                        Text(text = stringResource(R.string.rescan))
                                    }
                                    Row(
                                        modifier = Modifier
                                            .fillMaxWidth()
                                            .clickable(
                                                role = Role.Switch,
                                                onClick = {
                                                    onRescanOnLaunchChange(
                                                        !settings.rescanOnLaunch,
                                                    )
                                                },
                                            )
                                            .padding(vertical = 8.dp),
                                        verticalAlignment = Alignment.CenterVertically,
                                    ) {
                                        Text(
                                            text = stringResource(R.string.rescan_on_launch),
                                            modifier = Modifier.weight(1f),
                                            style = MaterialTheme.typography.bodyLarge,
                                        )
                                        MorphSwitch(
                                            checked = settings.rescanOnLaunch,
                                            onCheckedChange = onRescanOnLaunchChange,
                                        )
                                    }
                                    if (settings.rescanOnLaunch) {
                                        ChoiceSegmented(
                                            options = listOf(
                                                LaunchScanTiming.DURING_STARTUP to
                                                    stringResource(
                                                        R.string.rescan_timing_during_startup,
                                                    ),
                                                LaunchScanTiming.AFTER_STARTUP to
                                                    stringResource(
                                                        R.string.rescan_timing_after_startup,
                                                    ),
                                            ),
                                            selected = settings.launchScanTiming,
                                            onSelected = onLaunchScanTimingChange,
                                        )
                                    }
                                    folders.forEach { folder ->
                                        FolderSettingRow(
                                            folder = folder,
                                            onRemove = { onRemoveFolder(folder) },
                                        )
                                    }
                                }

                                SettingsCategory.LYRICS -> SettingsSection(
                                    title = stringResource(R.string.lyrics_settings),
                                    icon = Icons.Rounded.Lyrics,
                                ) {
                                    LyricSettingHeader(
                                        label = stringResource(R.string.lyric_alignment),
                                        value = stringResource(lyricAlignmentLabel(settings.lyricAlignment)),
                                    )
                                    ChoiceSegmented(
                                        options = listOf(
                                            LyricAlignment.LEFT to
                                                stringResource(R.string.lyric_align_left),
                                            LyricAlignment.CENTER to
                                                stringResource(R.string.lyric_align_center),
                                            LyricAlignment.RIGHT to
                                                stringResource(R.string.lyric_align_right),
                                        ),
                                        selected = settings.lyricAlignment,
                                        onSelected = onLyricAlignmentChange,
                                    )
                                    SettingLabeledSlider(
                                        label = stringResource(R.string.lyric_font_size),
                                        value = settings.lyricFontScale,
                                        valueRange = SettingsStore.MIN_LYRIC_FONT_SCALE..
                                            SettingsStore.MAX_LYRIC_FONT_SCALE,
                                        valueFormatter = { value ->
                                            "${(value * 100).roundToInt()}%"
                                        },
                                        onValueChange = onLyricFontScaleChange,
                                    )
                                    Row(
                                        modifier = Modifier
                                            .fillMaxWidth()
                                            .clickable(
                                                role = Role.Switch,
                                                onClick = {
                                                    onLyricBoldChange(!settings.lyricBold)
                                                },
                                            )
                                            .padding(vertical = 8.dp),
                                        verticalAlignment = Alignment.CenterVertically,
                                    ) {
                                        Text(
                                            text = stringResource(R.string.lyric_bold),
                                            modifier = Modifier.weight(1f),
                                            style = MaterialTheme.typography.bodyLarge,
                                        )
                                        MorphSwitch(
                                            checked = settings.lyricBold,
                                            onCheckedChange = onLyricBoldChange,
                                        )
                                    }
                                    SettingLabeledSlider(
                                        label = stringResource(R.string.lyric_blur_inactive),
                                        value = settings.lyricInactiveBlurDp,
                                        valueRange = SettingsStore.MIN_LYRIC_INACTIVE_BLUR_DP..
                                            SettingsStore.MAX_LYRIC_INACTIVE_BLUR_DP,
                                        valueFormatter = { value -> "%.1f dp".format(value) },
                                        onValueChange = onLyricInactiveBlurChange,
                                    )
                                    Row(
                                        modifier = Modifier
                                            .fillMaxWidth()
                                            .clickable(
                                                role = Role.Switch,
                                                onClick = {
                                                    onLyricCenterStartEndChange(
                                                        !settings.lyricCenterStartEnd,
                                                    )
                                                },
                                            )
                                            .padding(vertical = 8.dp),
                                        verticalAlignment = Alignment.CenterVertically,
                                    ) {
                                        Text(
                                            text = stringResource(
                                                R.string.lyric_center_start_end,
                                            ),
                                            modifier = Modifier.weight(1f),
                                            style = MaterialTheme.typography.bodyLarge,
                                        )
                                        MorphSwitch(
                                            checked = settings.lyricCenterStartEnd,
                                            onCheckedChange = onLyricCenterStartEndChange,
                                        )
                                    }
                                    LyricSettingHeader(
                                        label = stringResource(R.string.lyric_word_animation),
                                        value = stringResource(lyricStyleLabel(settings.lyricWordAnimationStyle)),
                                    )
                                    LyricStylePicker(settings.lyricWordAnimationStyle, onLyricWordAnimationStyleChange)
                                }

                                SettingsCategory.PLAYBACK -> SettingsSection(
                                    title = stringResource(R.string.settings_playback),
                                    icon = Icons.Rounded.PlayArrow,
                                ) {
                                    Row(
                                        modifier = Modifier
                                            .fillMaxWidth()
                                            .clickable(
                                                role = Role.Switch,
                                                onClick = {
                                                    onAutoPlayOnLaunchChange(
                                                        !settings.autoPlayOnLaunch,
                                                    )
                                                },
                                            )
                                            .padding(vertical = 8.dp),
                                        verticalAlignment = Alignment.CenterVertically,
                                    ) {
                                        Text(
                                            text = stringResource(R.string.auto_play_on_launch),
                                            modifier = Modifier.weight(1f),
                                            style = MaterialTheme.typography.bodyLarge,
                                        )
                                        MorphSwitch(
                                            checked = settings.autoPlayOnLaunch,
                                            onCheckedChange = onAutoPlayOnLaunchChange,
                                        )
                                    }
                                    Row(
                                        modifier = Modifier
                                            .fillMaxWidth()
                                            .clickable(
                                                role = Role.Switch,
                                                onClick = {
                                                    onPlaybackFadeEnabledChange(
                                                        !settings.playbackFadeEnabled,
                                                    )
                                                },
                                            )
                                            .padding(vertical = 8.dp),
                                        verticalAlignment = Alignment.CenterVertically,
                                    ) {
                                        Text(
                                            text = stringResource(R.string.playback_fade),
                                            modifier = Modifier.weight(1f),
                                            style = MaterialTheme.typography.bodyLarge,
                                        )
                                        MorphSwitch(
                                            checked = settings.playbackFadeEnabled,
                                            onCheckedChange = onPlaybackFadeEnabledChange,
                                        )
                                    }
                                }

                                SettingsCategory.EFFECTS -> {
                                    SettingsSection(
                                        title = stringResource(R.string.equalizer),
                                        icon = Icons.Rounded.Equalizer,
                                    ) {
                                        EqualizerControls(
                                            state = equalizerState,
                                            onEnabledChange = onEqualizerEnabledChange,
                                            onPresetChange = onEqualizerPresetChange,
                                            onBandChange = onEqualizerBandChange,
                                            onBassStrengthChange = onBassStrengthChange,
                                            onVirtualizerStrengthChange =
                                                onVirtualizerStrengthChange,
                                            onLoudnessGainChange = onLoudnessGainChange,
                                            onReverbPresetChange = onReverbPresetChange,
                                            onReverbLevelChange = onReverbLevelChange,
                                            onReverbCustomChange = onReverbCustomChange,
                                            onReverbAdvancedChange = onReverbAdvancedChange,
                                            onSoundPresetChange = onSoundPresetChange,
                                        )
                                    }
                                    SettingsSection(
                                        title = stringResource(R.string.audio_output),
                                        icon = Icons.Rounded.Speaker,
                                    ) {
                                        OutputInfoRow(
                                            label = stringResource(R.string.output_device),
                                            value = audioOutput.deviceNames.joinToString("、")
                                                .ifBlank {
                                                    stringResource(
                                                        R.string.output_device_default,
                                                    )
                                                },
                                        )
                                        OutputInfoRow(
                                            label = stringResource(
                                                R.string.output_native_format,
                                            ),
                                            value = audioOutput.nativeDescription,
                                        )
                                        OutputInfoRow(
                                            label = stringResource(R.string.output_high_res),
                                            value = audioOutput.highResDescription,
                                        )
                                    }
                                }

                                SettingsCategory.ABOUT -> Unit
                            }
                            Spacer(modifier = Modifier.height(24.dp))
                        }
                    }
                }
            }
        }
    }
}

private enum class SettingsCategory(val labelRes: Int) {
    ROOT(R.string.settings),
    APPEARANCE(R.string.settings_appearance),
    BACKGROUND(R.string.settings_background),
    SCANNING(R.string.settings_scanning),
    LYRICS(R.string.lyrics_settings),
    PLAYBACK(R.string.settings_playback),
    EFFECTS(R.string.settings_sound_effects),
    ABOUT(R.string.about),
}

private const val PAGE_MS = 260
private const val FADE_MS = 180
private const val THEME_COLOR_COLUMNS = 3

@Composable
private fun SettingsCategoryRow(
    title: String,
    icon: ImageVector,
    onClick: () -> Unit,
) {    Surface(
        modifier = Modifier
            .fillMaxWidth()
            .clickable(role = Role.Button, onClick = onClick),
        color = MaterialTheme.colorScheme.surface,
        shape = RoundedCornerShape(8.dp),
    ) {
        Row(
            modifier = Modifier.padding(horizontal = 16.dp, vertical = 16.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Icon(
                imageVector = icon,
                contentDescription = null,
                modifier = Modifier.size(22.dp),
                tint = MaterialTheme.colorScheme.primary,
            )
            Text(
                text = title,
                modifier = Modifier
                    .weight(1f)
                    .padding(horizontal = 14.dp),
                style = MaterialTheme.typography.titleMedium,
            )
            Icon(
                imageVector = Icons.Rounded.ChevronRight,
                contentDescription = null,
                tint = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
    }
}

@Composable
private fun SettingsUpdateRow(
    checking: Boolean,
    message: String?,
    messageIsError: Boolean,
    onClick: () -> Unit,
) {
    val context = LocalContext.current
    val versionName = remember(context) {
        runCatching {
            context.packageManager.getPackageInfo(context.packageName, 0).versionName
        }.getOrNull().orEmpty()
    }
    Surface(
        modifier = Modifier
            .fillMaxWidth()
            .clickable(
                enabled = !checking,
                role = Role.Button,
                onClick = onClick,
            ),
        color = MaterialTheme.colorScheme.surface,
        shape = RoundedCornerShape(8.dp),
    ) {
        Row(
            modifier = Modifier.padding(horizontal = 16.dp, vertical = 16.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Icon(
                imageVector = Icons.Rounded.SystemUpdate,
                contentDescription = null,
                modifier = Modifier.size(22.dp),
                tint = MaterialTheme.colorScheme.primary,
            )
            Column(
                modifier = Modifier
                    .weight(1f)
                    .padding(horizontal = 14.dp),
            ) {
                Text(
                    text = stringResource(R.string.settings_check_update),
                    style = MaterialTheme.typography.titleMedium,
                )
                Text(
                    text = message ?: stringResource(
                        R.string.settings_check_update_version,
                        versionName,
                    ),
                    style = MaterialTheme.typography.labelSmall,
                    color = when {
                        message == null -> MaterialTheme.colorScheme.onSurfaceVariant
                        messageIsError -> MaterialTheme.colorScheme.error
                        else -> MaterialTheme.colorScheme.primary
                    },
                )
            }
            if (checking) {
                CircularProgressIndicator(
                    modifier = Modifier.size(20.dp),
                    strokeWidth = 2.dp,
                )
            }
        }
    }
}

@Composable
private fun MediaControlSettingsRow() {
    val context = LocalContext.current
    var notificationsEnabled by remember {
        mutableStateOf(readNotificationsEnabled(context))
    }
    // 用户从系统设置页改完权限返回时刷新状态
    DisposableEffect(Unit) {
        val activity = context as? ComponentActivity
        val observer = LifecycleEventObserver { _, event ->
            if (event == Lifecycle.Event.ON_RESUME) {
                notificationsEnabled = readNotificationsEnabled(context)
            }
        }
        activity?.lifecycle?.addObserver(observer)
        onDispose { activity?.lifecycle?.removeObserver(observer) }
    }
    Surface(
        modifier = Modifier
            .fillMaxWidth()
            .clickable(role = Role.Button) {
                // 13+ 运行时权限被拒过一次后系统不再弹窗，只能引导到系统设置；
                // ACTION_APP_NOTIFICATION_SETTINGS 需要 API 26，低版本退回应用详情页
                runCatching {
                    context.startActivity(
                        Intent(Settings.ACTION_APP_NOTIFICATION_SETTINGS)
                            .putExtra(Settings.EXTRA_APP_PACKAGE, context.packageName)
                            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK),
                    )
                }.onFailure {
                    context.startActivity(
                        Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS)
                            .setData(Uri.fromParts("package", context.packageName, null))
                            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK),
                    )
                }
            },
        color = MaterialTheme.colorScheme.surface,
        shape = RoundedCornerShape(8.dp),
    ) {
        Row(
            modifier = Modifier.padding(horizontal = 16.dp, vertical = 16.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Icon(
                imageVector = Icons.Rounded.Notifications,
                contentDescription = null,
                modifier = Modifier.size(22.dp),
                tint = if (notificationsEnabled) {
                    MaterialTheme.colorScheme.primary
                } else {
                    MaterialTheme.colorScheme.error
                },
            )
            Column(
                modifier = Modifier
                    .weight(1f)
                    .padding(horizontal = 14.dp),
            ) {
                Text(
                    text = stringResource(R.string.settings_media_controls),
                    style = MaterialTheme.typography.titleMedium,
                )
                Text(
                    text = stringResource(
                        if (notificationsEnabled) {
                            R.string.settings_media_controls_on
                        } else {
                            R.string.settings_media_controls_off
                        },
                    ),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
            Icon(
                imageVector = Icons.Rounded.ChevronRight,
                contentDescription = null,
                tint = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
    }
}

private fun readNotificationsEnabled(context: Context): Boolean =
    NotificationManagerCompat.from(context).areNotificationsEnabled()

@Composable
private fun SettingsTopBar(
    title: String,
    showMenu: Boolean = false,
    onBack: () -> Unit,
) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .height(64.dp)
            .padding(horizontal = 8.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        IconButton(onClick = onBack) {
            Icon(
                imageVector = if (showMenu) Icons.Rounded.Menu else Icons.AutoMirrored.Rounded.ArrowBack,
                contentDescription = stringResource(if (showMenu) R.string.navigation_menu else R.string.back),
            )
        }
        Text(
            text = title,
            style = MaterialTheme.typography.titleLarge,
            fontWeight = FontWeight.SemiBold,
        )
    }
}

@Composable
private fun OutputInfoRow(
    label: String,
    value: String,
) {
    Row(
        modifier = Modifier.fillMaxWidth(),
        verticalAlignment = Alignment.Top,
    ) {
        Text(
            text = label,
            modifier = Modifier.weight(1f),
            style = MaterialTheme.typography.bodyMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
        Text(
            text = value,
            modifier = Modifier.weight(1.8f),
            style = MaterialTheme.typography.bodyMedium,
            textAlign = TextAlign.End,
        )
    }
}

@Composable
private fun ThemeColorPicker(
    selected: ThemeColor,
    onSelected: (ThemeColor) -> Unit,
) {
    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
        ThemeColor.entries.chunked(THEME_COLOR_COLUMNS).forEach { colors ->
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                colors.forEach { color ->
                    val isSelected = color == selected
                    Column(
                        modifier = Modifier
                            .weight(1f)
                            .clip(RoundedCornerShape(12.dp))
                            .selectable(
                                selected = isSelected,
                                role = Role.RadioButton,
                                onClick = { onSelected(color) },
                            )
                            .background(
                                if (isSelected) {
                                    MaterialTheme.colorScheme.primary.copy(alpha = 0.12f)
                                } else {
                                    Color.Transparent
                                },
                            )
                            .padding(horizontal = 6.dp, vertical = 10.dp),
                        horizontalAlignment = Alignment.CenterHorizontally,
                    ) {
                        Box(
                            modifier = Modifier
                                .size(38.dp)
                                .clip(CircleShape)
                                .background(color.previewColor()),
                            contentAlignment = Alignment.Center,
                        ) {
                            if (isSelected) {
                                Icon(
                                    imageVector = Icons.Rounded.Check,
                                    contentDescription = null,
                                    modifier = Modifier.size(22.dp),
                                    tint = color.previewContentColor(),
                                )
                            }
                        }
                        Spacer(modifier = Modifier.height(6.dp))
                        Text(
                            text = color.displayName(),
                            style = MaterialTheme.typography.labelMedium,
                            fontWeight = if (isSelected) {
                                FontWeight.SemiBold
                            } else {
                                FontWeight.Normal
                            },
                            color = if (isSelected) {
                                MaterialTheme.colorScheme.primary
                            } else {
                                MaterialTheme.colorScheme.onSurfaceVariant
                            },
                            textAlign = TextAlign.Center,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                        )
                    }
                }
                repeat(THEME_COLOR_COLUMNS - colors.size) {
                    Spacer(modifier = Modifier.weight(1f))
                }
            }
        }
    }
}

@Composable
private fun ThemeColor.displayName(): String = stringResource(
    when (this) {
        ThemeColor.MINT -> R.string.theme_color_mint
        ThemeColor.BLUE -> R.string.theme_color_blue
        ThemeColor.PURPLE -> R.string.theme_color_purple
        ThemeColor.AMBER -> R.string.theme_color_amber
        ThemeColor.CORAL -> R.string.theme_color_coral
        ThemeColor.ROSE -> R.string.theme_color_rose
    },
)

@Composable
private fun SettingsSection(
    title: String,
    icon: ImageVector,
    content: @Composable () -> Unit,
) {
    Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Icon(
                imageVector = icon,
                contentDescription = null,
                modifier = Modifier.size(20.dp),
                tint = MaterialTheme.colorScheme.primary,
            )
            Text(
                text = title,
                modifier = Modifier.padding(start = 8.dp),
                style = MaterialTheme.typography.titleMedium,
                fontWeight = FontWeight.SemiBold,
            )
        }
        Surface(
            color = MaterialTheme.colorScheme.surface,
            shape = RoundedCornerShape(8.dp),
        ) {
            Column(
                modifier = Modifier.padding(12.dp),
                verticalArrangement = Arrangement.spacedBy(10.dp),
                content = { content() },
            )
        }
    }
}

@Composable
private fun FolderSettingRow(
    folder: MusicFolder,
    onRemove: () -> Unit,
) {
    Row(
        modifier = Modifier.fillMaxWidth(),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Column(modifier = Modifier.weight(1f)) {
            Text(
                text = folder.name,
                style = MaterialTheme.typography.bodyLarge,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
            Text(
                text = folder.uri.toString(),
                style = MaterialTheme.typography.labelMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
        }
        IconButton(onClick = onRemove) {
            Icon(
                imageVector = Icons.Rounded.DeleteOutline,
                contentDescription = stringResource(R.string.remove_folder),
            )
        }
    }
}

@Composable
private fun <T> ChoiceSegmented(
    options: List<Pair<T, String>>,
    selected: T,
    onSelected: (T) -> Unit,
) {
    Surface(
        color = MaterialTheme.colorScheme.surfaceVariant,
        shape = RoundedCornerShape(8.dp),
    ) {
        Row(modifier = Modifier.fillMaxWidth().padding(4.dp)) {
            options.forEach { (value, label) ->
                val isSelected = value == selected
                Box(
                    modifier = Modifier
                        .weight(1f)
                        .clickable(
                            role = Role.RadioButton,
                            onClick = { onSelected(value) },
                        )
                        .padding(vertical = 9.dp),
                    contentAlignment = Alignment.Center,
                ) {
                    Text(
                        text = label,
                        style = MaterialTheme.typography.labelLarge,
                        color = if (isSelected) {
                            MaterialTheme.colorScheme.primary
                        } else {
                            MaterialTheme.colorScheme.onSurfaceVariant
                        },
                        fontWeight = if (isSelected) FontWeight.SemiBold else FontWeight.Normal,
                    )
                }
                if (value != options.last().first) {
                    VerticalDivider(
                        modifier = Modifier
                            .height(24.dp)
                            .align(Alignment.CenterVertically),
                        color = MaterialTheme.colorScheme.outline.copy(alpha = 0.25f),
                    )
                }
            }
        }
    }
}

@Composable
private fun SettingLabeledSlider(
    label: String,
    value: Float,
    valueRange: ClosedFloatingPointRange<Float>,
    valueFormatter: (Float) -> String = { it.toInt().toString() },
    onValueChange: (Float) -> Unit,
) {
    Column {
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween,
        ) {
            Text(
                text = label,
                style = MaterialTheme.typography.bodyMedium,
            )
            Text(
                text = valueFormatter(value),
                style = MaterialTheme.typography.labelMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
        Slider(
            value = value.coerceIn(valueRange.start, valueRange.endInclusive),
            onValueChange = onValueChange,
            valueRange = valueRange,
        )
    }
}
