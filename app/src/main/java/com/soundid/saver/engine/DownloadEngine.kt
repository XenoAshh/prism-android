package com.soundid.saver.engine

import android.content.Context
import android.media.MediaScannerConnection
import com.soundid.saver.data.DownloadStatus
import com.soundid.saver.data.DownloadTask
import com.soundid.saver.data.FormatOption
import com.soundid.saver.data.MediaKind
import com.soundid.saver.data.MediaPreview
import com.soundid.saver.data.UserSettings
import com.yausername.youtubedl_android.YoutubeDL
import com.yausername.youtubedl_android.YoutubeDLRequest
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit
import kotlinx.coroutines.withContext
import java.io.File

/**
 * High-efficiency on-device downloader built on youtubedl-android (yt-dlp + FFmpeg).
 *
 * Thermal / anti-heating optimizations:
 * 1. "Fast" audio saves native M4A/Opus stream with zero CPU re-encoding.
 * 2. Video remuxes to MP4 via stream copy (--remux-video mp4) instead of transcoding.
 * 3. FFmpeg thread count is capped to 2 threads when Thermal Cool-Down Mode is active.
 * 4. Semaphore caps concurrent downloads (default 1) to prevent SoC heat spikes.
 */
object DownloadEngine {

    private val _tasks = MutableStateFlow<List<DownloadTask>>(emptyList())
    val tasks = _tasks.asStateFlow()

    private val queueLock = Semaphore(1)
    private var maxConcurrentCached = 1

    fun defaultQuickOptions(durationSec: Long = 180L): List<FormatOption> {
        val d = durationSec.coerceAtLeast(30L)
        return listOf(
            FormatOption(
                id = "audio_fast",
                label = "Fast",
                subLabel = "Native M4A · zero heat",
                kind = MediaKind.AUDIO,
                ext = "m4a",
                ytDlpSelector = "bestaudio[ext=m4a]/bestaudio",
                estimatedBytes = d * 16_000L,
                isFastStreamCopy = true
            ),
            FormatOption(
                id = "audio_mp3_192",
                label = "Classic MP3",
                subLabel = "192 kbps universal",
                kind = MediaKind.AUDIO,
                ext = "mp3",
                ytDlpSelector = "bestaudio/best",
                audioBitrateK = 192,
                estimatedBytes = d * 24_000L
            ),
            FormatOption(
                id = "video_360",
                label = "Fast (360p)",
                subLabel = "MP4 · light data",
                kind = MediaKind.VIDEO,
                ext = "mp4",
                ytDlpSelector = "bv*[height<=360][ext=mp4]+ba[ext=m4a]/b[height<=360][ext=mp4]/b[height<=360]/b",
                maxHeight = 360,
                estimatedBytes = d * 75_000L,
                isFastStreamCopy = true
            ),
            FormatOption(
                id = "video_720",
                label = "High quality (720p)",
                subLabel = "MP4 HD · stream copy",
                kind = MediaKind.VIDEO,
                ext = "mp4",
                ytDlpSelector = "bv*[height<=720][ext=mp4]+ba[ext=m4a]/b[height<=720][ext=mp4]/b[height<=720]/b",
                maxHeight = 720,
                estimatedBytes = d * 195_000L,
                isFastStreamCopy = true
            )
        )
    }

    fun allQualityOptions(durationSec: Long = 180L): List<FormatOption> {
        val d = durationSec.coerceAtLeast(30L)
        return listOf(
            // Audio qualities
            FormatOption("audio_fast", "Fast Audio (M4A)", "Best original stream · no re-encode", MediaKind.AUDIO, "m4a", "bestaudio[ext=m4a]/bestaudio", estimatedBytes = d * 16_000L, isFastStreamCopy = true),
            FormatOption("audio_mp3_128", "MP3 · 128 kbps", "Smallest MP3", MediaKind.AUDIO, "mp3", "bestaudio/best", audioBitrateK = 128, estimatedBytes = d * 16_000L),
            FormatOption("audio_mp3_192", "MP3 · 192 kbps", "Balanced MP3", MediaKind.AUDIO, "mp3", "bestaudio/best", audioBitrateK = 192, estimatedBytes = d * 24_000L),
            FormatOption("audio_mp3_320", "MP3 · 320 kbps", "Studio quality MP3", MediaKind.AUDIO, "mp3", "bestaudio/best", audioBitrateK = 320, estimatedBytes = d * 40_000L),
            // Video qualities (all MP4)
            FormatOption("video_144", "144p MP4", "Ultra low data", MediaKind.VIDEO, "mp4", "bv*[height<=144][ext=mp4]+ba[ext=m4a]/b[height<=144]/b", maxHeight = 144, estimatedBytes = d * 25_000L, isFastStreamCopy = true),
            FormatOption("video_240", "240p MP4", "Low data", MediaKind.VIDEO, "mp4", "bv*[height<=240][ext=mp4]+ba[ext=m4a]/b[height<=240]/b", maxHeight = 240, estimatedBytes = d * 42_000L, isFastStreamCopy = true),
            FormatOption("video_360", "360p MP4", "Fast standard", MediaKind.VIDEO, "mp4", "bv*[height<=360][ext=mp4]+ba[ext=m4a]/b[height<=360]/b", maxHeight = 360, estimatedBytes = d * 75_000L, isFastStreamCopy = true),
            FormatOption("video_480", "480p MP4", "SD clear", MediaKind.VIDEO, "mp4", "bv*[height<=480][ext=mp4]+ba[ext=m4a]/b[height<=480]/b", maxHeight = 480, estimatedBytes = d * 120_000L, isFastStreamCopy = true),
            FormatOption("video_720", "720p HD MP4", "Recommended HD", MediaKind.VIDEO, "mp4", "bv*[height<=720][ext=mp4]+ba[ext=m4a]/b[height<=720]/b", maxHeight = 720, estimatedBytes = d * 195_000L, isFastStreamCopy = true),
            FormatOption("video_1080", "1080p Full HD MP4", "Sharp Full HD", MediaKind.VIDEO, "mp4", "bv*[height<=1080][ext=mp4]+ba[ext=m4a]/b[height<=1080]/b", maxHeight = 1080, estimatedBytes = d * 360_000L, isFastStreamCopy = true),
            FormatOption("video_1440", "1440p 2K MP4", "High bitrate 2K", MediaKind.VIDEO, "mp4", "bv*[height<=1440][ext=mp4]+ba[ext=m4a]/b[height<=1440]/b", maxHeight = 1440, estimatedBytes = d * 680_000L, isFastStreamCopy = true),
            FormatOption("video_2160", "2160p 4K MP4", "Maximum resolution", MediaKind.VIDEO, "mp4", "bv*[height<=2160][ext=mp4]+ba[ext=m4a]/b[height<=2160]/b", maxHeight = 2160, estimatedBytes = d * 1_200_000L, isFastStreamCopy = true)
        )
    }

    suspend fun fetchPreview(url: String): MediaPreview = withContext(Dispatchers.IO) {
        val info = YoutubeDL.getInstance().getInfo(url)
        val duration = info.duration.toLong().coerceAtLeast(0L)
        val safeTitle = info.title?.takeIf { it.isNotBlank() } ?: UrlHelper.platformLabel(url) + " Video"
        val quick = defaultQuickOptions(duration)
        val all = allQualityOptions(duration)
        MediaPreview(
            url = url,
            title = safeTitle,
            uploader = info.uploader.orEmpty(),
            durationSec = duration,
            thumbnailUrl = info.thumbnail.orEmpty(),
            description = info.description.orEmpty(),
            quickOptions = quick,
            allOptions = all
        )
    }

    fun enqueue(task: DownloadTask, incognito: Boolean) {
        if (!incognito) {
            _tasks.update { listOf(task) + it }
        }
    }

    fun cancelTask(taskId: String) {
        runCatching { YoutubeDL.getInstance().destroyProcessById(taskId) }
        updateTask(taskId) { it.copy(status = DownloadStatus.CANCELLED, statusLine = "Cancelled") }
    }

    fun removeTask(taskId: String) {
        _tasks.update { it.filterNot { t -> t.id == taskId } }
    }

    suspend fun runDownload(
        context: Context,
        task: DownloadTask,
        settings: UserSettings,
        onProgress: (Float, String) -> Unit
    ): Result<File> = withContext(Dispatchers.IO) {
        maxConcurrentCached = settings.maxConcurrent.coerceIn(1, 2)
        queueLock.withPermit {
            try {
                updateTask(task.id) { it.copy(status = DownloadStatus.RUNNING, statusLine = "Preparing…") }
                val outDir = JunkCleaner.downloadDir()
                val req = YoutubeDLRequest(task.url)

                // Safe filename template + optional playlist handling (Seal/YTDLnis standard)
                req.addOption("-o", "${outDir.absolutePath}/%(title).80s [%(id)s].%(ext)s")
                req.addOption("--no-mtime")
                if (!settings.downloadPlaylist) {
                    req.addOption("--no-playlist")
                }

                // Limit FFmpeg CPU threads when Cool-Down Mode is on -> dramatically less phone heat
                val ffmpegThreads = if (settings.thermalCooldown) "2" else "4"
                req.addOption("--postprocessor-args", "ffmpeg:-threads $ffmpegThreads")

                if (task.option.kind == MediaKind.AUDIO) {
                    req.addOption("-f", task.option.ytDlpSelector)
                    if (task.option.ext == "mp3") {
                        req.addOption("-x")
                        req.addOption("--audio-format", "mp3")
                        req.addOption("--audio-quality", "${task.option.audioBitrateK ?: 192}K")
                    } else if (!task.option.isFastStreamCopy) {
                        req.addOption("-x")
                        req.addOption("--audio-format", "m4a")
                    }
                    if (settings.embedMetadata) {
                        req.addOption("--embed-metadata")
                        req.addOption("--embed-thumbnail")
                    }
                } else {
                    req.addOption("-f", task.option.ytDlpSelector)
                    // Remux via stream copy (no expensive H.264 re-encoding!)
                    req.addOption("--remux-video", "mp4")
                    req.addOption("--merge-output-format", "mp4")
                    if (settings.embedMetadata) {
                        req.addOption("--embed-metadata")
                    }
                    if (settings.embedSubtitles) {
                        req.addOption("--write-auto-subs")
                        req.addOption("--embed-subs")
                        req.addOption("--sub-langs", "en.*")
                    }
                }

                // Use cache dir for temp files so Junk Cleaner can always sweep leftovers
                val tmpDir = File(context.cacheDir, "ytdlp_tmp").apply { mkdirs() }
                req.addOption("-P", "temp:${tmpDir.absolutePath}")

                val before = outDir.listFiles()?.map { it.absolutePath }?.toSet().orEmpty()
                YoutubeDL.getInstance().execute(req, processId = task.id) { progress, etaSeconds, _ ->
                    val pct = (progress / 100f).coerceIn(0f, 1f)
                    val label = if (etaSeconds > 0) "${progress.toInt()}% · ETA ${etaSeconds}s" else "${progress.toInt()}%"
                    updateTask(task.id) { it.copy(progress = pct, statusLine = label) }
                    onProgress(pct, label)
                }

                // Clean scratch temp folder automatically if enabled
                if (settings.autoDeleteTemp) {
                    tmpDir.deleteRecursively()
                }

                val savedFile = outDir.listFiles()
                    ?.filter { it.isFile && it.absolutePath !in before && it.extension.lowercase() !in setOf("part", "ytdl", "tmp") }
                    ?.maxByOrNull { it.lastModified() }
                    ?: outDir.listFiles()?.filter { it.isFile }?.maxByOrNull { it.lastModified() }
                    ?: outDir

                // Trigger Android MediaStore scan so file immediately appears in Gallery / Music app
                MediaScannerConnection.scanFile(context, arrayOf(savedFile.absolutePath), null, null)

                updateTask(task.id) {
                    it.copy(
                        status = DownloadStatus.COMPLETED,
                        progress = 1f,
                        statusLine = "Saved to Downloads/SoundID",
                        outputPath = savedFile.absolutePath
                    )
                }
                Result.success(savedFile)
            } catch (e: Throwable) {
                val msg = e.message?.take(140) ?: "Download failed"
                updateTask(task.id) {
                    it.copy(
                        status = if (it.status == DownloadStatus.CANCELLED) DownloadStatus.CANCELLED else DownloadStatus.FAILED,
                        statusLine = msg,
                        error = msg
                    )
                }
                Result.failure(e)
            }
        }
    }

    suspend fun updateEngine(context: Context): Result<String> = withContext(Dispatchers.IO) {
        runCatching {
            val status = YoutubeDL.getInstance().updateYoutubeDL(context, YoutubeDL.UpdateChannel._STABLE)
            status?.name ?: "UP_TO_DATE"
        }
    }

    private fun updateTask(id: String, transform: (DownloadTask) -> DownloadTask) {
        _tasks.update { list -> list.map { if (it.id == id) transform(it) else it } }
    }
}
