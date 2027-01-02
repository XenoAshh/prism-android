package com.soundid.saver.service

import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.os.IBinder
import androidx.core.app.NotificationCompat
import com.soundid.saver.MainActivity
import com.soundid.saver.SoundIDApp
import com.soundid.saver.data.AppPreferences
import com.soundid.saver.data.DownloadTask
import com.soundid.saver.engine.DownloadEngine
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch

/**
 * Lightweight Foreground Service that runs downloads reliably in the background
 * with live notification progress so the user can stay inside YouTube/Instagram.
 */
class DownloadService : Service() {
    private val serviceScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        if (intent?.action == ACTION_CANCEL) {
            val id = intent.getStringExtra(EXTRA_TASK_ID)
            if (id != null) DownloadEngine.cancelTask(id)
            return START_NOT_STICKY
        }

        val taskId = intent?.getStringExtra(EXTRA_TASK_ID) ?: return START_NOT_STICKY
        val task = DownloadEngine.tasks.value.firstOrNull { it.id == taskId } ?: return START_NOT_STICKY

        startForeground(taskId.hashCode(), buildNotification(task.title, "Starting download…", 0, taskId))

        serviceScope.launch {
            val settings = AppPreferences(applicationContext).settingsFlow.first()
            val nm = getSystemService(NotificationManager::class.java)
            val result = DownloadEngine.runDownload(applicationContext, task, settings) { pct, label ->
                nm.notify(taskId.hashCode(), buildNotification(task.title, label, (pct * 100).toInt(), taskId))
            }
            val finalMsg = result.fold(
                onSuccess = { "Saved & verified · Tap to play" },
                onFailure = { it.message?.take(90) ?: "Download failed" }
            )
            val openAppIntent = PendingIntent.getActivity(
                this@DownloadService, 0, Intent(this@DownloadService, MainActivity::class.java),
                PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT
            )
            nm.notify(
                taskId.hashCode(),
                NotificationCompat.Builder(this@DownloadService, SoundIDApp.DOWNLOAD_CHANNEL_ID)
                    .setSmallIcon(if (result.isSuccess) android.R.drawable.stat_sys_download_done else android.R.drawable.stat_notify_error)
                    .setContentTitle(task.title)
                    .setContentText(finalMsg)
                    .setContentIntent(openAppIntent)
                    .setAutoCancel(true)
                    .build()
            )
            stopSelf(startId)
        }
        return START_NOT_STICKY
    }

    private fun buildNotification(title: String, text: String, progress: Int, taskId: String) =
        NotificationCompat.Builder(this, SoundIDApp.DOWNLOAD_CHANNEL_ID)
            .setSmallIcon(android.R.drawable.stat_sys_download)
            .setContentTitle(title)
            .setContentText(text)
            .setProgress(100, progress, progress == 0)
            .setOngoing(true)
            .setOnlyAlertOnce(true)
            .setContentIntent(
                PendingIntent.getActivity(
                    this, 0, Intent(this, MainActivity::class.java),
                    PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT
                )
            )
            .addAction(
                android.R.drawable.ic_menu_close_clear_cancel,
                "Cancel",
                PendingIntent.getService(
                    this, taskId.hashCode(),
                    Intent(this, DownloadService::class.java).apply {
                        action = ACTION_CANCEL
                        putExtra(EXTRA_TASK_ID, taskId)
                    },
                    PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT
                )
            )
            .build()

    override fun onDestroy() {
        serviceScope.cancel()
        super.onDestroy()
    }

    companion object {
        const val EXTRA_TASK_ID = "task_id"
        const val ACTION_CANCEL = "com.soundid.saver.ACTION_CANCEL"

        fun start(context: Context, task: DownloadTask, incognito: Boolean) {
            DownloadEngine.enqueue(task, incognito)
            val intent = Intent(context, DownloadService::class.java).apply {
                putExtra(EXTRA_TASK_ID, task.id)
            }
            context.startForegroundService(intent)
        }
    }
}
