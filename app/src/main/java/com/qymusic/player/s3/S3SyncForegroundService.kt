package com.qymusic.player.s3

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.os.Build
import android.os.IBinder
import androidx.core.app.NotificationCompat
import com.qymusic.player.MainActivity
import com.qymusic.player.R

/**
 * S3 批量音频上传/下载时的 `dataSync` 前台保活服务（适配 Android 14+ FGS 类型校验与可取消通知）。
 */
class S3SyncForegroundService : Service() {

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        when (intent?.action) {
            ACTION_CANCEL -> {
                onCancelCallback?.invoke()
                stopForegroundCompat()
                stopSelf()
                return START_NOT_STICKY
            }
            ACTION_STOP -> {
                stopForegroundCompat()
                stopSelf()
                return START_NOT_STICKY
            }
            else -> {
                val title = intent?.getStringExtra(EXTRA_TITLE) ?: getString(R.string.s3_sync_title)
                val message = intent?.getStringExtra(EXTRA_MESSAGE) ?: getString(R.string.s3_sync_running)
                val progress = intent?.getIntExtra(EXTRA_PROGRESS, -1) ?: -1
                val max = intent?.getIntExtra(EXTRA_MAX, 0) ?: 0
                startForegroundCompat(buildNotification(title, message, progress, max))
            }
        }
        return START_NOT_STICKY
    }

    override fun onBind(intent: Intent?): IBinder? = null

    private fun startForegroundCompat(notification: Notification) {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            startForeground(
                NOTIFICATION_ID,
                notification,
                ServiceInfo.FOREGROUND_SERVICE_TYPE_DATA_SYNC,
            )
        } else {
            startForeground(NOTIFICATION_ID, notification)
        }
    }

    private fun stopForegroundCompat() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.N) {
            stopForeground(STOP_FOREGROUND_REMOVE)
        } else {
            @Suppress("DEPRECATION")
            stopForeground(true)
        }
    }

    private fun buildNotification(
        title: String,
        message: String,
        progress: Int,
        max: Int,
    ): Notification {
        ensureChannel()
        val openIntent = PendingIntent.getActivity(
            this,
            0,
            Intent(this, MainActivity::class.java),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
        )
        val cancelIntent = PendingIntent.getService(
            this,
            1,
            Intent(this, S3SyncForegroundService::class.java).setAction(ACTION_CANCEL),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
        )
        val builder = NotificationCompat.Builder(this, CHANNEL_ID)
            .setSmallIcon(R.mipmap.ic_launcher)
            .setContentTitle(title)
            .setContentText(message)
            .setOngoing(true)
            .setOnlyAlertOnce(true)
            .setContentIntent(openIntent)
            .addAction(0, getString(R.string.cancel), cancelIntent)

        if (max > 0 && progress >= 0) {
            builder.setProgress(max, progress.coerceAtMost(max), false)
        } else {
            builder.setProgress(0, 0, true)
        }
        return builder.build()
    }

    private fun ensureChannel() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            val mgr = getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
            if (mgr.getNotificationChannel(CHANNEL_ID) == null) {
                mgr.createNotificationChannel(
                    NotificationChannel(
                        CHANNEL_ID,
                        getString(R.string.s3_sync_title),
                        NotificationManager.IMPORTANCE_LOW,
                    ),
                )
            }
        }
    }

    companion object {
        private const val CHANNEL_ID = "qy_s3_data_sync"
        private const val NOTIFICATION_ID = 4108
        private const val ACTION_START_OR_UPDATE = "com.qymusic.player.s3.ACTION_UPDATE"
        private const val ACTION_STOP = "com.qymusic.player.s3.ACTION_STOP"
        private const val ACTION_CANCEL = "com.qymusic.player.s3.ACTION_CANCEL"
        private const val EXTRA_TITLE = "title"
        private const val EXTRA_MESSAGE = "message"
        private const val EXTRA_PROGRESS = "progress"
        private const val EXTRA_MAX = "max"

        @Volatile
        var onCancelCallback: (() -> Unit)? = null

        fun updateProgress(
            context: Context,
            title: String,
            message: String,
            progress: Int = -1,
            max: Int = 0,
        ) {
            val intent = Intent(context.applicationContext, S3SyncForegroundService::class.java)
                .setAction(ACTION_START_OR_UPDATE)
                .putExtra(EXTRA_TITLE, title)
                .putExtra(EXTRA_MESSAGE, message)
                .putExtra(EXTRA_PROGRESS, progress)
                .putExtra(EXTRA_MAX, max)
            runCatching {
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                    context.applicationContext.startForegroundService(intent)
                } else {
                    context.applicationContext.startService(intent)
                }
            }
        }

        fun stop(context: Context) {
            val intent = Intent(context.applicationContext, S3SyncForegroundService::class.java)
                .setAction(ACTION_STOP)
            runCatching { context.applicationContext.startService(intent) }
        }
    }
}
