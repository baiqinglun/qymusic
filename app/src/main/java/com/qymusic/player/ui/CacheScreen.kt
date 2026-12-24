package com.qymusic.player.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material.icons.rounded.Delete
import androidx.compose.material.icons.rounded.DeleteOutline
import androidx.compose.material.icons.rounded.Download
import androidx.compose.material.icons.rounded.Menu
import androidx.compose.material.icons.rounded.MusicNote
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Checkbox
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.foundation.lazy.rememberLazyListState
import com.qymusic.player.R
import com.qymusic.player.data.PreviewCacheEntry
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive

/** 试听缓存页：列出试听过的歌曲缓存，支持单条删除 / 下载、多选批量操作与一键清空。 */
@Composable
fun CacheScreen(
    viewModel: MusicViewModel,
    downloadViewModel: MusicDownloadViewModel,
    destinationTreeUri: String?,
    onOpenDrawer: () -> Unit,
) {
    val items by viewModel.previewCacheItems.collectAsState()
    val downloadState by downloadViewModel.state.collectAsState()
    val snackbarHostState = remember { SnackbarHostState() }
    val uiActive = LocalPlaybackUiActive.current
    // 页面可见时持续统计，缓存写入、下载后清理都能及时反映到列表。
    LaunchedEffect(uiActive) {
        if (!uiActive) return@LaunchedEffect
        downloadViewModel.ensureSourceLoaded()
        while (isActive) {
            viewModel.refreshPreviewCacheItems().join()
            delay(1_000L)
        }
    }
    LaunchedEffect(downloadState.notice) {
        val notice = downloadState.notice ?: return@LaunchedEffect
        snackbarHostState.showSnackbar(notice)
        downloadViewModel.dismissNotice()
    }
    val selectedUrls = remember { mutableStateMapOf<String, Boolean>() }
    var showClearConfirm by remember { mutableStateOf(false) }
    var showDeleteConfirm by remember { mutableStateOf(false) }
    var downloadEntries by remember { mutableStateOf<List<PreviewCacheEntry>>(emptyList()) }

    val selectedCount = selectedUrls.count { it.value }
    val totalBytes = items.sumOf { it.cachedBytes }
    val selectionBytes = items
        .filter { selectedUrls[it.entry.url] == true }
        .sumOf { it.cachedBytes }

    val downloadEntry: (PreviewCacheEntry) -> Unit = { entry ->
        downloadEntries = listOf(entry)
    }

    Scaffold(
        containerColor = MaterialTheme.colorScheme.background,
        snackbarHost = { SnackbarHost(hostState = snackbarHostState) },
        topBar = {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .statusBarsPadding()
                    .height(64.dp)
                    .padding(horizontal = 8.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                IconButton(onClick = onOpenDrawer) {
                    Icon(
                        imageVector = Icons.Rounded.Menu,
                        contentDescription = stringResource(R.string.navigation_menu),
                    )
                }
                Column(modifier = Modifier.weight(1f)) {
                    Text(
                        text = stringResource(R.string.cache_page_title),
                        style = MaterialTheme.typography.titleLarge,
                        fontWeight = FontWeight.SemiBold,
                    )
                    Text(
                        text = if (items.isEmpty()) {
                            stringResource(R.string.cache_empty)
                        } else {
                            stringResource(
                                R.string.cache_summary,
                                items.size,
                                formatCacheBytes(totalBytes),
                            )
                        },
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
                TextButton(onClick = { showClearConfirm = true }, enabled = items.isNotEmpty()) {
                    Text(text = stringResource(R.string.cache_clear_all))
                }
            }
        },
        bottomBar = {
            if (selectedCount > 0) {
                Surface(color = MaterialTheme.colorScheme.surface, shadowElevation = 8.dp) {
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .navigationBarsPadding()
                            .padding(horizontal = 16.dp, vertical = 10.dp),
                        horizontalArrangement = Arrangement.spacedBy(12.dp),
                    ) {
                        Button(
                            onClick = {
                                downloadEntries = items.filter { selectedUrls[it.entry.url] == true }
                                    .map { it.entry }
                            },
                            modifier = Modifier.weight(1f),
                        ) {
                            Text(text = stringResource(R.string.cache_download_selected, selectedCount))
                        }
                        OutlinedButton(
                            onClick = { showDeleteConfirm = true },
                            modifier = Modifier.weight(1f),
                            colors = ButtonDefaults.outlinedButtonColors(
                                contentColor = MaterialTheme.colorScheme.error,
                            ),
                        ) {
                            Text(text = stringResource(R.string.cache_delete_selected, selectedCount))
                        }
                    }
                }
            }
        },
    ) { innerPadding ->
        if (items.isEmpty()) {
            Column(
                modifier = Modifier
                    .fillMaxSize()
                    .padding(innerPadding),
                verticalArrangement = Arrangement.Center,
                horizontalAlignment = Alignment.CenterHorizontally,
            ) {
                Text(
                    text = stringResource(R.string.cache_empty),
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
            return@Scaffold
        }
        LazyColumn(
            modifier = Modifier
                .fillMaxSize()
                .padding(innerPadding),
            contentPadding = androidx.compose.foundation.layout.PaddingValues(
                horizontal = 16.dp,
                vertical = 8.dp,
            ),
        ) {
            items(items, key = { it.entry.url }) { item ->
                val entry = item.entry
                val selected = selectedUrls[entry.url] == true
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .clip(RoundedCornerShape(10.dp))
                        .clickable { selectedUrls[entry.url] = !(selectedUrls[entry.url] ?: false) }
                        .padding(horizontal = 8.dp, vertical = 10.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Box(
                        modifier = Modifier
                            .size(40.dp)
                            .clip(CircleShape)
                            .background(MaterialTheme.colorScheme.surfaceVariant),
                        contentAlignment = Alignment.Center,
                    ) {
                        Icon(
                            imageVector = Icons.Rounded.MusicNote,
                            contentDescription = null,
                            tint = MaterialTheme.colorScheme.primary,
                            modifier = Modifier.size(20.dp),
                        )
                    }
                    Column(
                        modifier = Modifier
                            .weight(1f)
                            .padding(horizontal = 12.dp),
                    ) {
                        Text(
                            text = entry.title,
                            style = MaterialTheme.typography.bodyLarge,
                            maxLines = 1,
                            overflow = androidx.compose.ui.text.style.TextOverflow.Ellipsis,
                        )
                        Text(
                            text = listOf(
                                entry.artist,
                            ).filter { it.isNotBlank() }.joinToString(" · "),
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            maxLines = 1,
                        )
                    }
                    Text(
                        text = formatCacheBytes(item.cachedBytes),
                        style = MaterialTheme.typography.labelMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                    Spacer(modifier = Modifier.width(10.dp))
                    IconButton(onClick = { downloadEntry(entry) }) {
                        Icon(
                            imageVector = Icons.Rounded.Download,
                            contentDescription = stringResource(R.string.download),
                            tint = MaterialTheme.colorScheme.primary,
                        )
                    }
                    IconButton(onClick = {
                        viewModel.removePreviewCacheItem(entry)
                        selectedUrls.remove(entry.url)
                    }) {
                        Icon(
                            imageVector = Icons.Rounded.Close,
                            contentDescription = stringResource(R.string.cache_delete),
                            tint = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                }
            }
        }
    }

    downloadEntries.firstOrNull()?.let { entry ->
        val song = remember(entry) { entry.toSong() }
        val cached = items.filter { it.entry.sourceKey == entry.sourceKey && it.entry.songId == entry.songId }
            .map { it.entry.quality }
        DownloadQualityDialog(
            song = song,
            qualities = downloadViewModel.qualitiesForSong(song, cached),
            sizes = downloadState.qualitySizes,
            cachedQualities = downloadState.cachedQualities,
            onQuerySizes = { downloadViewModel.queryQualitySizes(song, it) },
            onSelect = { quality ->
                downloadViewModel.download(song, destinationTreeUri, quality)
                selectedUrls.remove(entry.url)
                downloadEntries = downloadEntries.drop(1)
            },
            onDismiss = { downloadEntries = emptyList() },
        )
    }

    if (showClearConfirm) {
        AlertDialog(
            onDismissRequest = { showClearConfirm = false },
            title = { Text(text = stringResource(R.string.cache_confirm_clear_title)) },
            text = { Text(text = stringResource(R.string.cache_confirm_clear_message)) },
            confirmButton = {
                TextButton(
                    onClick = {
                        showClearConfirm = false
                        viewModel.clearPreviewCacheItems()
                        selectedUrls.clear()
                    },
                ) { Text(text = stringResource(R.string.confirm)) }
            },
            dismissButton = {
                TextButton(onClick = { showClearConfirm = false }) {
                    Text(text = stringResource(R.string.cancel))
                }
            },
        )
    }
    if (showDeleteConfirm) {
        AlertDialog(
            onDismissRequest = { showDeleteConfirm = false },
            title = { Text(text = stringResource(R.string.cache_confirm_delete_title)) },
            text = {
                Text(
                    text = stringResource(
                        R.string.cache_confirm_delete_message,
                        selectedCount,
                    ),
                )
            },
            confirmButton = {
                TextButton(
                    onClick = {
                        showDeleteConfirm = false
                        items.filter { selectedUrls[it.entry.url] == true }
                            .forEach { viewModel.removePreviewCacheItem(it.entry) }
                        selectedUrls.clear()
                    },
                ) { Text(text = stringResource(R.string.confirm)) }
            },
            dismissButton = {
                TextButton(onClick = { showDeleteConfirm = false }) {
                    Text(text = stringResource(R.string.cancel))
                }
            },
        )
    }
}

private fun formatCacheBytes(bytes: Long): String = when {
    bytes >= 1L shl 20 -> String.format(java.util.Locale.US, "%.1f MB", bytes / 1048576.0)
    bytes >= 1L shl 10 -> String.format(java.util.Locale.US, "%.0f KB", bytes / 1024.0)
    else -> "${bytes}B"
}
