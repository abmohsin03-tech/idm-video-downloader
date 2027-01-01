package com.idmdownloader.app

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

class DownloadService : Service() {

    companion object {
        const val CHANNEL_ID = "streamcatch_downloads"
        const val NOTIF_ID = 1001
        const val ACTION_STOP = "com.idmdownloader.app.ACTION_STOP"

        fun start(context: Context) {
            val intent = Intent(context, DownloadService::class.java)
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                context.startForegroundService(intent)
            } else {
                context.startService(intent)
            }
        }
    }

    private val listener: () -> Unit = {
        updateNotification()
    }

    override fun onCreate() {
        super.onCreate()
        createChannel()
        VideoDownloadManager.addListener(listener)
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        if (intent?.action == ACTION_STOP) {
            stopForeground(STOP_FOREGROUND_REMOVE)
            stopSelf()
            return START_NOT_STICKY
        }

        val notif = buildProgressNotification("Downloading…", "Preparing…", 0, true)
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            startForeground(
                NOTIF_ID,
                notif,
                ServiceInfo.FOREGROUND_SERVICE_TYPE_DATA_SYNC
            )
        } else {
            startForeground(NOTIF_ID, notif)
        }
        updateNotification()
        return START_STICKY
    }

    private fun updateNotification() {
        val all = VideoDownloadManager.downloads
        val active = all.filter { it.status == DownloadStatus.DOWNLOADING }
        val nm = getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager

        if (active.isEmpty()) {
            stopForeground(STOP_FOREGROUND_DETACH)
            val latest = all.firstOrNull()
            val finalNotif = when (latest?.status) {
                DownloadStatus.FAILED -> buildStatusNotification(
                    title = "Download failed",
                    text = latest.fileName,
                    isSuccess = false
                )
                DownloadStatus.COMPLETED -> buildStatusNotification(
                    title = "Download complete",
                    text = latest.fileName,
                    isSuccess = true
                )
                else -> buildStatusNotification(
                    title = "Bravio",
                    text = "No active downloads",
                    isSuccess = true
                )
            }
            nm.notify(NOTIF_ID, finalNotif)
            stopSelf()
            return
        }

        val first = active.first()
        val title = if (active.size == 1) "Downloading…" else "Downloading ${active.size} files…"
        val text = first.statusText.replace("Downloading • ", "")
        nm.notify(NOTIF_ID, buildProgressNotification(title, text, first.progress, first.progress == 0))
    }

    private fun buildOpenPendingIntent(): PendingIntent {
        val openIntent = Intent(this, DownloadsActivity::class.java)
        return PendingIntent.getActivity(
            this,
            0,
            openIntent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )
    }

    private fun buildProgressNotification(
        title: String,
        contentText: String,
        progress: Int,
        indeterminate: Boolean
    ): Notification {
        val cancelIntent = Intent(this, DownloadService::class.java).apply { action = ACTION_STOP }
        val cancelPending = PendingIntent.getService(
            this,
            1,
            cancelIntent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )

        return NotificationCompat.Builder(this, CHANNEL_ID)
            .setSmallIcon(R.drawable.ic_download)
            .setContentTitle(title)
            .setContentText(contentText)
            .setContentIntent(buildOpenPendingIntent())
            .setOnlyAlertOnce(true)
            .setOngoing(true)
            .setProgress(100, progress.coerceIn(0, 100), indeterminate)
            .addAction(0, "Cancel", cancelPending)
            .build()
    }

    private fun buildStatusNotification(
        title: String,
        text: String,
        isSuccess: Boolean
    ): Notification {
        val icon = if (isSuccess) android.R.drawable.stat_sys_download_done else android.R.drawable.stat_notify_error
        return NotificationCompat.Builder(this, CHANNEL_ID)
            .setSmallIcon(icon)
            .setContentTitle(title)
            .setContentText(text)
            .setContentIntent(buildOpenPendingIntent())
            .setAutoCancel(true)
            .setOngoing(false)
            .build()
    }

    private fun createChannel() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            val channel = NotificationChannel(
                CHANNEL_ID,
                "Video Downloads",
                NotificationManager.IMPORTANCE_LOW
            ).apply {
                description = "Shows background video download progress"
            }
            val nm = getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
            nm.createNotificationChannel(channel)
        }
    }

    override fun onDestroy() {
        VideoDownloadManager.removeListener(listener)
        super.onDestroy()
    }

    override fun onBind(intent: Intent?): IBinder? = null
}
