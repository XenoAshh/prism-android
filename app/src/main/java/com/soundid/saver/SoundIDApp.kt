package com.soundid.saver

import android.app.Application
import android.app.NotificationChannel
import android.app.NotificationManager
import android.os.Build
import com.yausername.ffmpeg.FFmpeg
import com.yausername.youtubedl_android.YoutubeDL
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import java.io.File

class SoundIDApp : Application() {
    val appScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

    private val _engineReady = MutableStateFlow(false)
    val engineReady = _engineReady.asStateFlow()

    override fun onCreate() {
        super.onCreate()
        installCrashGuard()
        createNotificationChannel()
        // Initialize yt-dlp + FFmpeg safely off the main thread for instant 120Hz launch
        appScope.launch {
            runCatching {
                YoutubeDL.getInstance().init(this@SoundIDApp)
                FFmpeg.getInstance().init(this@SoundIDApp)
                _engineReady.value = true
            }
        }
    }

    private fun installCrashGuard() {
        val defaultHandler = Thread.getDefaultUncaughtExceptionHandler()
        Thread.setDefaultUncaughtExceptionHandler { thread, throwable ->
            runCatching {
                val trace = buildString {
                    appendLine("SoundID v${BuildConfig.VERSION_NAME} (${Build.MANUFACTURER} ${Build.MODEL}, Android ${Build.VERSION.RELEASE})")
                    appendLine("Thread: ${thread.name}")
                    appendLine()
                    appendLine(throwable.stackTraceToString().take(4000))
                }
                File(cacheDir, CRASH_LOG_FILE).writeText(trace)
            }
            defaultHandler?.uncaughtException(thread, throwable)
        }
    }

    private fun createNotificationChannel() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            runCatching {
                val channel = NotificationChannel(
                    DOWNLOAD_CHANNEL_ID,
                    "Downloads",
                    NotificationManager.IMPORTANCE_LOW
                ).apply {
                    description = "Shows background video and audio download progress"
                    setShowBadge(false)
                }
                getSystemService(NotificationManager::class.java)?.createNotificationChannel(channel)
            }
        }
    }

    companion object {
        const val DOWNLOAD_CHANNEL_ID = "soundid_downloads"
        const val CRASH_LOG_FILE = "last_crash.txt"
    }
}
