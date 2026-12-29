package com.qymusic.player.ui

import android.widget.Toast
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
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.ArrowBack
import androidx.compose.material.icons.rounded.Cancel
import androidx.compose.material.icons.rounded.CloudDownload
import androidx.compose.material.icons.rounded.CloudSync
import androidx.compose.material.icons.rounded.CloudUpload
import androidx.compose.material.icons.rounded.DeleteOutline
import androidx.compose.material.icons.rounded.Menu
import androidx.compose.material.icons.rounded.Storage
import androidx.compose.material.icons.rounded.Visibility
import androidx.compose.material.icons.rounded.VisibilityOff
import androidx.compose.material.icons.rounded.WarningAmber
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.input.VisualTransformation
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.qymusic.player.R
import com.qymusic.player.data.S3DownloadProgress
import com.qymusic.player.s3.S3Config
import com.qymusic.player.s3.S3SyncUiState
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

@Composable
fun S3SyncScreen(
    config: S3Config,
    syncState: S3SyncUiState,
    activeDownloads: Map<String, S3DownloadProgress>,
    onBack: () -> Unit,
    onOpenDrawer: (() -> Unit)? = null,
    onSaveConfig: (S3Config) -> Unit,
    onTestConnection: (S3Config) -> Unit,
    onSyncMetadataNow: () -> Unit,
    onUploadPendingAudio: () -> Unit,
    onDownloadAllMissingAudio: () -> Unit,
    onCancelBulkOperations: () -> Unit,
    onCancelSingleDownload: (String) -> Unit,
    onClearLocalS3Audio: () -> Unit,
) {
    val context = LocalContext.current

    var endpoint by remember { mutableStateOf(config.endpoint) }
    var region by remember { mutableStateOf(config.region) }
    var bucket by remember { mutableStateOf(config.bucket) }
    var prefix by remember { mutableStateOf(config.prefix) }
    var accessKeyId by remember { mutableStateOf(config.accessKeyId) }
    var secretAccessKey by remember { mutableStateOf(config.secretAccessKey) }
    var pathStyle by remember { mutableStateOf(config.pathStyle) }
    var secretVisible by remember { mutableStateOf(false) }
    var showClearConfirm by remember { mutableStateOf(false) }

    LaunchedEffect(config) {
        if (endpoint.isEmpty() && config.endpoint.isNotEmpty()) endpoint = config.endpoint
        if (bucket.isEmpty() && config.bucket.isNotEmpty()) bucket = config.bucket
        if (accessKeyId.isEmpty() && config.accessKeyId.isNotEmpty()) accessKeyId = config.accessKeyId
        if (secretAccessKey.isEmpty() && config.secretAccessKey.isNotEmpty()) secretAccessKey = config.secretAccessKey
    }

    fun draftConfig(): S3Config = config.copy(
        endpoint = endpoint.trim(),
        region = region.trim().ifBlank { "us-east-1" },
        bucket = bucket.trim(),
        prefix = prefix.trim(),
        accessKeyId = accessKeyId.trim(),
        secretAccessKey = secretAccessKey,
        pathStyle = pathStyle,
    )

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
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 8.dp, vertical = 6.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    IconButton(onClick = onOpenDrawer ?: onBack) {
                        Icon(
                            imageVector = if (onOpenDrawer != null) {
                                Icons.Rounded.Menu
                            } else {
                                Icons.AutoMirrored.Rounded.ArrowBack
                            },
                            contentDescription = stringResource(R.string.back),
                        )
                    }
                    Text(
                        text = stringResource(R.string.s3_sync_title),
                        style = MaterialTheme.typography.titleLarge,
                        fontWeight = FontWeight.SemiBold,
                        modifier = Modifier.weight(1f),
                    )
                }

                Column(
                    modifier = Modifier
                        .fillMaxSize()
                        .verticalScroll(rememberScrollState())
                        .padding(horizontal = 20.dp, vertical = 8.dp),
                    verticalArrangement = Arrangement.spacedBy(16.dp),
                ) {
                    // 1. 连接配置卡片
                    S3SectionCard(
                        title = stringResource(R.string.s3_sync_connection_section),
                        icon = Icons.Rounded.CloudSync,
                    ) {
                        OutlinedTextField(
                            value = endpoint,
                            onValueChange = { endpoint = it },
                            label = { Text(stringResource(R.string.s3_sync_endpoint)) },
                            placeholder = { Text(stringResource(R.string.s3_sync_endpoint_hint)) },
                            singleLine = true,
                            modifier = Modifier.fillMaxWidth(),
                        )
                        if (endpoint.trim().lowercase().startsWith("http://")) {
                            Surface(
                                color = MaterialTheme.colorScheme.tertiaryContainer.copy(alpha = 0.6f),
                                shape = RoundedCornerShape(10.dp),
                            ) {
                                Row(
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .padding(10.dp),
                                    verticalAlignment = Alignment.CenterVertically,
                                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                                ) {
                                    Icon(
                                        imageVector = Icons.Rounded.WarningAmber,
                                        contentDescription = null,
                                        tint = MaterialTheme.colorScheme.onTertiaryContainer,
                                        modifier = Modifier.size(18.dp),
                                    )
                                    Text(
                                        text = stringResource(R.string.s3_sync_http_warning),
                                        style = MaterialTheme.typography.bodySmall,
                                        color = MaterialTheme.colorScheme.onTertiaryContainer,
                                    )
                                }
                            }
                        }
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.spacedBy(10.dp),
                        ) {
                            OutlinedTextField(
                                value = bucket,
                                onValueChange = { bucket = it },
                                label = { Text(stringResource(R.string.s3_sync_bucket)) },
                                singleLine = true,
                                modifier = Modifier.weight(1.2f),
                            )
                            OutlinedTextField(
                                value = region,
                                onValueChange = { region = it },
                                label = { Text(stringResource(R.string.s3_sync_region)) },
                                singleLine = true,
                                modifier = Modifier.weight(1f),
                            )
                        }
                        OutlinedTextField(
                            value = prefix,
                            onValueChange = { prefix = it },
                            label = { Text(stringResource(R.string.s3_sync_prefix)) },
                            singleLine = true,
                            modifier = Modifier.fillMaxWidth(),
                        )
                        OutlinedTextField(
                            value = accessKeyId,
                            onValueChange = { accessKeyId = it },
                            label = { Text(stringResource(R.string.s3_sync_access_key)) },
                            singleLine = true,
                            modifier = Modifier.fillMaxWidth(),
                        )
                        OutlinedTextField(
                            value = secretAccessKey,
                            onValueChange = { secretAccessKey = it },
                            label = { Text(stringResource(R.string.s3_sync_secret_key)) },
                            singleLine = true,
                            visualTransformation = if (secretVisible) {
                                VisualTransformation.None
                            } else {
                                PasswordVisualTransformation()
                            },
                            keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Password),
                            trailingIcon = {
                                IconButton(onClick = { secretVisible = !secretVisible }) {
                                    Icon(
                                        imageVector = if (secretVisible) {
                                            Icons.Rounded.VisibilityOff
                                        } else {
                                            Icons.Rounded.Visibility
                                        },
                                        contentDescription = null,
                                    )
                                }
                            },
                            modifier = Modifier.fillMaxWidth(),
                        )
                        S3SwitchRow(
                            title = stringResource(R.string.s3_sync_path_style),
                            summary = stringResource(R.string.s3_sync_path_style_summary),
                            checked = pathStyle,
                            onCheckedChange = { pathStyle = it },
                        )
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.spacedBy(10.dp),
                        ) {
                            Button(
                                onClick = {
                                    val updated = draftConfig()
                                    onSaveConfig(updated)
                                    Toast.makeText(
                                        context,
                                        context.getString(R.string.s3_sync_config_saved),
                                        Toast.LENGTH_SHORT,
                                    ).show()
                                },
                                modifier = Modifier.weight(1f),
                            ) {
                                Text(stringResource(R.string.s3_sync_save_config))
                            }
                            OutlinedButton(
                                onClick = {
                                    val updated = draftConfig()
                                    onSaveConfig(updated)
                                    onTestConnection(updated)
                                },
                                enabled = !syncState.testingConnection,
                                modifier = Modifier.weight(1f),
                            ) {
                                if (syncState.testingConnection) {
                                    CircularProgressIndicator(
                                        modifier = Modifier.size(16.dp),
                                        strokeWidth = 2.dp,
                                    )
                                    Spacer(modifier = Modifier.width(6.dp))
                                    Text(stringResource(R.string.s3_sync_testing))
                                } else {
                                    Text(stringResource(R.string.s3_sync_test_connection))
                                }
                            }
                        }
                        syncState.testResultMessage?.let { msg ->
                            Text(
                                text = msg,
                                style = MaterialTheme.typography.bodySmall,
                                color = if (syncState.testResultError) {
                                    MaterialTheme.colorScheme.error
                                } else {
                                    MaterialTheme.colorScheme.primary
                                },
                            )
                        }
                    }

                    // 2. 元数据同步卡片
                    S3SectionCard(
                        title = stringResource(R.string.s3_sync_metadata_section),
                        icon = Icons.Rounded.CloudSync,
                    ) {
                        S3SwitchRow(
                            title = stringResource(R.string.s3_sync_metadata_enable),
                            summary = stringResource(R.string.s3_sync_metadata_summary),
                            checked = config.metadataSyncEnabled,
                            onCheckedChange = { enabled ->
                                onSaveConfig(draftConfig().copy(metadataSyncEnabled = enabled))
                            },
                        )
                        if (syncState.hashingProgress.running && syncState.hashingProgress.total > 0) {
                            Text(
                                text = stringResource(
                                    R.string.s3_sync_hashing_progress,
                                    syncState.hashingProgress.completed,
                                    syncState.hashingProgress.total,
                                ),
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                            LinearProgressIndicator(
                                progress = {
                                    syncState.hashingProgress.completed.toFloat() /
                                        syncState.hashingProgress.total.coerceAtLeast(1).toFloat()
                                },
                                modifier = Modifier.fillMaxWidth(),
                            )
                        }
                        val lastTimeText = if (syncState.lastSyncAtMs > 0L) {
                            stringResource(R.string.s3_sync_last_time, formatSyncTime(syncState.lastSyncAtMs))
                        } else {
                            stringResource(R.string.s3_sync_never)
                        }
                        Text(
                            text = lastTimeText,
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                        syncState.lastSyncSummary?.takeIf { it.isNotBlank() }?.let { summary ->
                            Text(
                                text = summary,
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.primary,
                            )
                        }
                        syncState.lastError?.takeIf { it.isNotBlank() }?.let { err ->
                            Text(
                                text = err,
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.error,
                            )
                        }
                        Button(
                            onClick = {
                                onSaveConfig(draftConfig())
                                onSyncMetadataNow()
                            },
                            enabled = !syncState.syncingMetadata && config.metadataSyncEnabled,
                            modifier = Modifier.fillMaxWidth(),
                        ) {
                            if (syncState.syncingMetadata) {
                                CircularProgressIndicator(
                                    modifier = Modifier.size(16.dp),
                                    strokeWidth = 2.dp,
                                    color = MaterialTheme.colorScheme.onPrimary,
                                )
                                Spacer(modifier = Modifier.width(8.dp))
                                Text(stringResource(R.string.s3_sync_running))
                            } else {
                                Text(stringResource(R.string.s3_sync_now))
                            }
                        }
                    }

                    // 3. 歌曲音频独立同步通道卡片
                    S3SectionCard(
                        title = stringResource(R.string.s3_sync_audio_section),
                        icon = Icons.Rounded.CloudUpload,
                    ) {
                        S3SwitchRow(
                            title = stringResource(R.string.s3_sync_wifi_only),
                            summary = stringResource(R.string.s3_sync_wifi_only_summary),
                            checked = config.wifiOnlyAudioSync,
                            onCheckedChange = { enabled ->
                                onSaveConfig(draftConfig().copy(wifiOnlyAudioSync = enabled))
                            },
                        )
                        HorizontalDivider()
                        S3SwitchRow(
                            title = stringResource(R.string.s3_sync_auto_upload),
                            summary = stringResource(R.string.s3_sync_auto_upload_summary),
                            checked = config.autoUploadAudio,
                            onCheckedChange = { enabled ->
                                onSaveConfig(draftConfig().copy(autoUploadAudio = enabled))
                            },
                        )
                        if (syncState.uploadingAudio) {
                            Text(
                                text = stringResource(
                                    R.string.s3_sync_upload_progress,
                                    syncState.uploadCompleted,
                                    syncState.uploadTotal,
                                    syncState.currentUploadTitle.orEmpty(),
                                ),
                                style = MaterialTheme.typography.bodySmall,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                            )
                            if (syncState.uploadTotal > 0) {
                                LinearProgressIndicator(
                                    progress = {
                                        syncState.uploadCompleted.toFloat() /
                                            syncState.uploadTotal.coerceAtLeast(1).toFloat()
                                    },
                                    modifier = Modifier.fillMaxWidth(),
                                )
                            } else {
                                LinearProgressIndicator(modifier = Modifier.fillMaxWidth())
                            }
                            OutlinedButton(
                                onClick = onCancelBulkOperations,
                                modifier = Modifier.fillMaxWidth(),
                            ) {
                                Text(stringResource(R.string.cancel))
                            }
                        } else {
                            OutlinedButton(
                                onClick = {
                                    onSaveConfig(draftConfig())
                                    onUploadPendingAudio()
                                },
                                modifier = Modifier.fillMaxWidth(),
                            ) {
                                Icon(
                                    imageVector = Icons.Rounded.CloudUpload,
                                    contentDescription = null,
                                    modifier = Modifier.size(18.dp),
                                )
                                Spacer(modifier = Modifier.width(8.dp))
                                Text(
                                    stringResource(
                                        R.string.s3_sync_upload_pending,
                                        syncState.pendingAudioUploadCount,
                                    ),
                                )
                            }
                        }

                        HorizontalDivider()
                        S3SwitchRow(
                            title = stringResource(R.string.s3_sync_auto_download),
                            summary = stringResource(R.string.s3_sync_auto_download_summary),
                            checked = config.autoDownloadAudio,
                            onCheckedChange = { enabled ->
                                onSaveConfig(draftConfig().copy(autoDownloadAudio = enabled))
                            },
                        )
                        OutlinedButton(
                            onClick = {
                                onSaveConfig(draftConfig())
                                onDownloadAllMissingAudio()
                            },
                            enabled = !syncState.downloadingAudio && syncState.cloudOnlyTrackCount > 0,
                            modifier = Modifier.fillMaxWidth(),
                        ) {
                            Icon(
                                imageVector = Icons.Rounded.CloudDownload,
                                contentDescription = null,
                                modifier = Modifier.size(18.dp),
                            )
                            Spacer(modifier = Modifier.width(8.dp))
                            Text(
                                stringResource(
                                    R.string.s3_sync_download_all_missing,
                                    syncState.cloudOnlyTrackCount,
                                ),
                            )
                        }
                        if (activeDownloads.isNotEmpty()) {
                            activeDownloads.values.forEach { dl ->
                                Row(
                                    modifier = Modifier.fillMaxWidth(),
                                    verticalAlignment = Alignment.CenterVertically,
                                    horizontalArrangement = Arrangement.SpaceBetween,
                                ) {
                                    Text(
                                        text = dl.errorMessage ?: (
                                            dl.percent?.let { p ->
                                                "${dl.audioHash.take(10)}… · $p%"
                                            } ?: "${dl.audioHash.take(10)}… · 下载中"
                                            ),
                                        style = MaterialTheme.typography.bodySmall,
                                        color = if (dl.errorMessage != null) {
                                            MaterialTheme.colorScheme.error
                                        } else {
                                            MaterialTheme.colorScheme.primary
                                        },
                                        modifier = Modifier.weight(1f),
                                        maxLines = 1,
                                        overflow = TextOverflow.Ellipsis,
                                    )
                                    IconButton(
                                        onClick = { onCancelSingleDownload(dl.audioHash) },
                                        modifier = Modifier.size(32.dp),
                                    ) {
                                        Icon(
                                            imageVector = Icons.Rounded.Cancel,
                                            contentDescription = stringResource(R.string.cancel),
                                            modifier = Modifier.size(18.dp),
                                        )
                                    }
                                }
                            }
                        }
                    }

                    // 4. 本机 S3 存储管理卡片
                    S3SectionCard(
                        title = stringResource(R.string.s3_sync_storage_section),
                        icon = Icons.Rounded.Storage,
                    ) {
                        Text(
                            text = stringResource(
                                R.string.s3_sync_storage_summary,
                                syncState.totalCloudTrackCount,
                                syncState.downloadedS3TrackCount,
                                syncState.cloudOnlyTrackCount,
                                formatStorageBytes(syncState.localS3StorageBytes),
                            ),
                            style = MaterialTheme.typography.bodyMedium,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                        OutlinedButton(
                            onClick = { showClearConfirm = true },
                            enabled = syncState.localS3StorageBytes > 0L || syncState.downloadedS3TrackCount > 0,
                            modifier = Modifier.fillMaxWidth(),
                        ) {
                            Icon(
                                imageVector = Icons.Rounded.DeleteOutline,
                                contentDescription = null,
                                modifier = Modifier.size(18.dp),
                            )
                            Spacer(modifier = Modifier.width(8.dp))
                            Text(stringResource(R.string.s3_sync_clear_local_audio))
                        }
                    }

                    Spacer(modifier = Modifier.height(24.dp))
                }
            }
        }
    }

    if (showClearConfirm) {
        AlertDialog(
            onDismissRequest = { showClearConfirm = false },
            title = { Text(stringResource(R.string.s3_sync_clear_local_confirm_title)) },
            text = { Text(stringResource(R.string.s3_sync_clear_local_confirm_message)) },
            confirmButton = {
                TextButton(
                    onClick = {
                        showClearConfirm = false
                        onClearLocalS3Audio()
                    },
                ) {
                    Text(
                        text = stringResource(R.string.confirm),
                        color = MaterialTheme.colorScheme.error,
                    )
                }
            },
            dismissButton = {
                TextButton(onClick = { showClearConfirm = false }) {
                    Text(stringResource(R.string.cancel))
                }
            },
        )
    }
}

@Composable
private fun S3SectionCard(
    title: String,
    icon: androidx.compose.ui.graphics.vector.ImageVector,
    content: @Composable () -> Unit,
) {
    Card(
        modifier = Modifier.fillMaxWidth(),
        shape = RoundedCornerShape(16.dp),
        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface),
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                Icon(
                    imageVector = icon,
                    contentDescription = null,
                    tint = MaterialTheme.colorScheme.primary,
                    modifier = Modifier.size(20.dp),
                )
                Text(
                    text = title,
                    style = MaterialTheme.typography.titleMedium,
                    fontWeight = FontWeight.SemiBold,
                )
            }
            content()
        }
    }
}

@Composable
private fun S3SwitchRow(
    title: String,
    summary: String,
    checked: Boolean,
    onCheckedChange: (Boolean) -> Unit,
) {
    Row(
        modifier = Modifier.fillMaxWidth(),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Column(modifier = Modifier.weight(1f).padding(end = 12.dp)) {
            Text(text = title, style = MaterialTheme.typography.bodyLarge)
            Text(
                text = summary,
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
        Switch(checked = checked, onCheckedChange = onCheckedChange)
    }
}

private fun formatSyncTime(timestampMs: Long): String {
    val sdf = SimpleDateFormat("yyyy-MM-dd HH:mm:ss", Locale.getDefault())
    return sdf.format(Date(timestampMs))
}

private fun formatStorageBytes(bytes: Long): String {
    if (bytes < 1024L) return "$bytes B"
    val kb = bytes / 1024.0
    if (kb < 1024.0) return String.format(Locale.US, "%.1f KB", kb)
    val mb = kb / 1024.0
    if (mb < 1024.0) return String.format(Locale.US, "%.1f MB", mb)
    return String.format(Locale.US, "%.2f GB", mb / 1024.0)
}
