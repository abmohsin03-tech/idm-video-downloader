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
        const val ACTION_UPDATE = "com.idmdownloader.app.ACTION_UPDATE"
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

        val notif = buildNotification("Preparing download…", 0, true)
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
        val active = VideoDownloadManager.downloads.filter { it.status == DownloadStatus.DOWNLOADING }
        val nm = getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager

        if (active.isEmpty()) {
            stopForeground(STOP_FOREGROUND_DETACH)
            nm.notify(NOTIF_ID, buildNotification("Downloads complete", 100, false))
            stopSelf()
            return
        }

        val first = active.first()
        val title = if (active.size == 1) first.fileName else "Downloading ${active.size} videos…"
        val text = first.statusText
        nm.notify(NOTIF_ID, buildNotification(text, first.progress, false, title))
    }

    private fun buildNotification(
        contentText: String,
        progress: Int,
        indeterminate: Boolean,
        title: String = "StreamCatch Downloader"
    ): Notification {
        val openIntent = Intent(this, DownloadsActivity::class.java)
        val pendingIntent = PendingIntent.getActivity(
            this,
            0,
            openIntent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )

        val builder = NotificationCompat.Builder(this, CHANNEL_ID)
            .setSmallIcon(R.drawable.ic_download)
            .setContentTitle(title)
            .setContentText(contentText)
            .setContentIntent(pendingIntent)
            .setOnlyAlertOnce(true)
            .setOngoing(progress < 100)

        if (progress < 100) {
            builder.setProgress(100, progress.coerceIn(0, 100), indeterminate)
        } else {
            builder.setProgress(0, 0, false).setAutoCancel(true)
        }

        return builder.build()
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
