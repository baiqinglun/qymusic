package com.qymusic.player.ui

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.os.PowerManager
import android.util.Log
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.compositionLocalOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.platform.LocalContext
import androidx.core.content.ContextCompat
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner

/** 页面仍在组合中不代表用户能看到它；锁屏、熄屏、退后台都应停止界面高频工作。 */
internal val LocalPlaybackUiActive = compositionLocalOf { true }

@Composable
internal fun PlaybackUiLifecycle(viewModel: MusicViewModel, content: @Composable () -> Unit) {
    val context = LocalContext.current
    val lifecycle = LocalLifecycleOwner.current.lifecycle
    val powerManager = remember(context) { context.getSystemService(PowerManager::class.java) }
    var resumed by remember(lifecycle) {
        mutableStateOf(lifecycle.currentState.isAtLeast(Lifecycle.State.RESUMED))
    }
    var interactive by remember(context) { mutableStateOf(powerManager?.isInteractive == true) }
    DisposableEffect(context, lifecycle) {
        val observer = LifecycleEventObserver { _, _ ->
            resumed = lifecycle.currentState.isAtLeast(Lifecycle.State.RESUMED)
            interactive = powerManager?.isInteractive == true
        }
        val receiver = object : BroadcastReceiver() {
            override fun onReceive(context: Context?, intent: Intent?) {
                interactive = intent?.action != Intent.ACTION_SCREEN_OFF && powerManager?.isInteractive == true
            }
        }
        lifecycle.addObserver(observer)
        ContextCompat.registerReceiver(
            context,
            receiver,
            IntentFilter().apply {
                addAction(Intent.ACTION_SCREEN_OFF)
                addAction(Intent.ACTION_SCREEN_ON)
                addAction(Intent.ACTION_USER_PRESENT)
            },
            ContextCompat.RECEIVER_NOT_EXPORTED,
        )
        onDispose {
            lifecycle.removeObserver(observer)
            context.unregisterReceiver(receiver)
        }
    }
    val active = resumed && interactive
    DisposableEffect(active, viewModel) {
        Log.i("QYPlaybackLifecycle", "界面活跃=$active，前台=$resumed，屏幕交互=$interactive")
        viewModel.setPlaybackUiActive(active)
        onDispose { viewModel.setPlaybackUiActive(false) }
    }
    CompositionLocalProvider(LocalPlaybackUiActive provides active, content = content)
}
