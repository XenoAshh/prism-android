package com.soundid.saver

import android.content.Intent
import android.graphics.Color as AndroidColor
import android.os.Bundle
import android.widget.Toast
import androidx.activity.ComponentActivity
import androidx.activity.SystemBarStyle
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import com.soundid.saver.data.AppPreferences
import com.soundid.saver.data.DownloadTask
import com.soundid.saver.data.MediaPreview
import com.soundid.saver.engine.DownloadEngine
import com.soundid.saver.engine.UrlHelper
import com.soundid.saver.service.DownloadService
import com.soundid.saver.ui.DownloadSheetContent
import com.soundid.saver.ui.SoundIDTheme
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull

/**
 * Translucent Share-Sheet Overlay Activity.
 * When the user taps Share -> Prism inside YouTube, Instagram, Chrome, TikTok, etc.,
 * this pops the Snaptube-style dark bottom sheet right over the active app.
 */
class ShareActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge(
            statusBarStyle = SystemBarStyle.dark(AndroidColor.TRANSPARENT),
            navigationBarStyle = SystemBarStyle.dark(AndroidColor.TRANSPARENT)
        )

        val sharedText = intent?.getStringExtra(Intent.EXTRA_TEXT)
        val url = UrlHelper.extractUrl(sharedText)
        if (url == null) {
            Toast.makeText(this, "No valid video link found", Toast.LENGTH_SHORT).show()
            finish()
            return
        }

        setContent {
            val scope = rememberCoroutineScope()
            val app = application as SoundIDApp
            var preview by remember {
                mutableStateOf(
                    MediaPreview(
                        url = url,
                        title = "Fetching video formats…",
                        uploader = UrlHelper.platformLabel(url),
                        durationSec = 0,
                        thumbnailUrl = "",
                        quickOptions = DownloadEngine.defaultQuickOptions(),
                        allOptions = DownloadEngine.allQualityOptions()
                    )
                )
            }
            var loading by remember { mutableStateOf(true) }
            var error by remember { mutableStateOf<String?>(null) }

            LaunchedEffect(url) {
                // YouTube & Instagram use native OkHttp/NewPipe — don't block on Python/yt-dlp startup!
                if (!UrlHelper.isYouTubeUrl(url) && !UrlHelper.isInstagramUrl(url)) {
                    withTimeoutOrNull(2_500L) {
                        app.engineReady.first { it }
                    }
                }
                runCatching { DownloadEngine.fetchPreview(url) }
                    .onSuccess { preview = it }
                    .onFailure { error = it.message?.take(120) ?: "Using quick formats" }
                loading = false
            }

            val prefs = remember { AppPreferences(this@ShareActivity) }
            val settings by prefs.settingsFlow.collectAsState(initial = com.soundid.saver.data.UserSettings())

            SoundIDTheme(themeMode = settings.themeMode) {
                Box(
                    modifier = Modifier
                        .fillMaxSize()
                        .clickable(
                            interactionSource = remember { MutableInteractionSource() },
                            indication = null
                        ) { finish() },
                    contentAlignment = Alignment.BottomCenter
                ) {
                    Box(modifier = Modifier.clickable(enabled = false) {}) {
                        DownloadSheetContent(
                            preview = preview,
                            loading = loading,
                            errorText = error,
                            onDownload = { opt ->
                                scope.launch {
                                    val s = AppPreferences(this@ShareActivity).settingsFlow.first()
                                    val task = DownloadTask(
                                        url = url,
                                        title = preview.title.ifBlank { "Video" },
                                        option = opt,
                                        thumbnailUrl = preview.thumbnailUrl
                                    )
                                    DownloadService.start(this@ShareActivity, task, s.incognitoMode)
                                    Toast.makeText(this@ShareActivity, "Downloading ${opt.label}…", Toast.LENGTH_SHORT).show()
                                    finish()
                                }
                            },
                            onFindSongs = {
                                startActivity(
                                    Intent(this@ShareActivity, MainActivity::class.java).apply {
                                        putExtra(MainActivity.EXTRA_MUSIC_URL, url)
                                    }
                                )
                                finish()
                            },
                            onDismiss = { finish() }
                        )
                    }
                }
            }
        }
    }
}
