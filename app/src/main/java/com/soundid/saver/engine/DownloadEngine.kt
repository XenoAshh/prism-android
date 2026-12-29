package com.soundid.saver.engine

import android.content.Context
import android.media.MediaScannerConnection
import android.net.Uri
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
import okhttp3.Cookie
import okhttp3.CookieJar
import okhttp3.HttpUrl
import okhttp3.OkHttpClient
import okhttp3.Request
import org.json.JSONObject
import java.io.File
import java.io.FileOutputStream
import java.util.concurrent.TimeUnit

/**
 * Universal on-device downloader built on youtubedl-android (yt-dlp + FFmpeg)
 * with an OkHttp BoringSSL direct-stream fallback for sites where yt-dlp lacks
 * curl_cffi browser TLS impersonation.
 */
object DownloadEngine {

    private val _tasks = MutableStateFlow<List<DownloadTask>>(emptyList())
    val tasks = _tasks.asStateFlow()

    private val queueLock = Semaphore(1)

    private const val BROWSER_UA =
        "Mozilla/5.0 (Linux; Android 15; Pixel 8) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/131.0.0.0 Mobile Safari/537.36"

    private val memoryCookies = object : CookieJar {
        private val store = mutableMapOf<String, List<Cookie>>()
        override fun saveFromResponse(url: HttpUrl, cookies: List<Cookie>) {
            store[url.host] = cookies
        }
        override fun loadForRequest(url: HttpUrl): List<Cookie> = store[url.host].orEmpty()
    }

    private val http = OkHttpClient.Builder()
        .dns(YouTubeAudioFetcher.resilientDns)
        .cookieJar(memoryCookies)
        .followRedirects(true)
        .followSslRedirects(true)
        .connectTimeout(15, TimeUnit.SECONDS)
        .readTimeout(30, TimeUnit.SECONDS)
        .build()

    fun defaultQuickOptions(durationSec: Long = 180L): List<FormatOption> {
        val d = durationSec.coerceAtLeast(30L)
        return listOf(
            FormatOption(
                id = "audio_fast",
                label = "Fast",
                subLabel = "Native M4A · zero heat",
                kind = MediaKind.AUDIO,
                ext = "m4a",
                ytDlpSelector = "bestaudio[ext=m4a]/bestaudio/best",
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
                ytDlpSelector = "bv*[height<=360][ext=mp4]+ba[ext=m4a]/b[height<=360][ext=mp4]/b[height<=360]/bv*[height<=360]+ba/best",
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
                ytDlpSelector = "bv*[height<=720][ext=mp4]+ba[ext=m4a]/b[height<=720][ext=mp4]/b[height<=720]/bv*[height<=720]+ba/best",
                maxHeight = 720,
                estimatedBytes = d * 195_000L,
                isFastStreamCopy = true
            )
        )
    }

    fun allQualityOptions(durationSec: Long = 180L): List<FormatOption> {
        val d = durationSec.coerceAtLeast(30L)
        return listOf(
            FormatOption("audio_fast", "Fast Audio (M4A)", "Best original stream · no re-encode", MediaKind.AUDIO, "m4a", "bestaudio[ext=m4a]/bestaudio/best", estimatedBytes = d * 16_000L, isFastStreamCopy = true),
            FormatOption("audio_mp3_128", "MP3 · 128 kbps", "Smallest MP3", MediaKind.AUDIO, "mp3", "bestaudio/best", audioBitrateK = 128, estimatedBytes = d * 16_000L),
            FormatOption("audio_mp3_192", "MP3 · 192 kbps", "Balanced MP3", MediaKind.AUDIO, "mp3", "bestaudio/best", audioBitrateK = 192, estimatedBytes = d * 24_000L),
            FormatOption("audio_mp3_320", "MP3 · 320 kbps", "Studio quality MP3", MediaKind.AUDIO, "mp3", "bestaudio/best", audioBitrateK = 320, estimatedBytes = d * 40_000L),
            FormatOption("video_144", "144p MP4", "Ultra low data", MediaKind.VIDEO, "mp4", "bv*[height<=144]+ba/b[height<=144]/best", maxHeight = 144, estimatedBytes = d * 25_000L, isFastStreamCopy = true),
            FormatOption("video_240", "240p MP4", "Low data", MediaKind.VIDEO, "mp4", "bv*[height<=240]+ba/b[height<=240]/best", maxHeight = 240, estimatedBytes = d * 42_000L, isFastStreamCopy = true),
            FormatOption("video_360", "360p MP4", "Fast standard", MediaKind.VIDEO, "mp4", "bv*[height<=360]+ba/b[height<=360]/best", maxHeight = 360, estimatedBytes = d * 75_000L, isFastStreamCopy = true),
            FormatOption("video_480", "480p MP4", "SD clear", MediaKind.VIDEO, "mp4", "bv*[height<=480]+ba/b[height<=480]/best", maxHeight = 480, estimatedBytes = d * 120_000L, isFastStreamCopy = true),
            FormatOption("video_720", "720p HD MP4", "Recommended HD", MediaKind.VIDEO, "mp4", "bv*[height<=720]+ba/b[height<=720]/best", maxHeight = 720, estimatedBytes = d * 195_000L, isFastStreamCopy = true),
            FormatOption("video_1080", "1080p Full HD MP4", "Sharp Full HD", MediaKind.VIDEO, "mp4", "bv*[height<=1080]+ba/b[height<=1080]/best", maxHeight = 1080, estimatedBytes = d * 360_000L, isFastStreamCopy = true),
            FormatOption("video_1440", "1440p 2K MP4", "High bitrate 2K", MediaKind.VIDEO, "mp4", "bv*[height<=1440]+ba/b[height<=1440]/best", maxHeight = 1440, estimatedBytes = d * 680_000L, isFastStreamCopy = true),
            FormatOption("video_2160", "2160p 4K MP4", "Maximum resolution", MediaKind.VIDEO, "mp4", "bv*[height<=2160]+ba/b[height<=2160]/best", maxHeight = 2160, estimatedBytes = d * 1_200_000L, isFastStreamCopy = true)
        )
    }

    private val cancelledIds = java.util.concurrent.ConcurrentHashMap.newKeySet<String>()

    /**
     * Ultra-fast metadata preview:
     * - YouTube: NewPipeExtractor + DoH (~0.8s, zero Python!) & caches StreamInfo for 0ms download start.
     * - Other sites: Fast OkHttp OpenGraph scrape first (~0.8s), falling back to yt-dlp only if needed.
     */
    suspend fun fetchPreview(url: String): MediaPreview = withContext(Dispatchers.IO) {
        // Fast Path 1: Native YouTube preview (~0.8s, caches streams for instant download!)
        if (UrlHelper.isYouTubeUrl(url)) {
            val ytPreview = YouTubeStreamDownloader.fetchFastPreview(url)
            if (ytPreview != null) return@withContext ytPreview
        }

        // Fast Path 2: Native Instagram preview (data-sjs + embed/captioned, caches MP4 for instant download!)
        if (UrlHelper.isInstagramUrl(url)) {
            val ig = InstagramFetcher.fetch(http, url)
            if (ig != null && (ig.thumbnailUrl.isNotBlank() || !InstagramFetcher.isGenericTitle(ig.title))) {
                return@withContext MediaPreview(
                    url = url,
                    title = ig.title,
                    uploader = ig.uploader.ifBlank { "Instagram" },
                    durationSec = ig.durationSec,
                    thumbnailUrl = ig.thumbnailUrl,
                    description = "",
                    quickOptions = defaultQuickOptions(ig.durationSec.takeIf { it > 0L } ?: 30L),
                    allOptions = allQualityOptions(ig.durationSec.takeIf { it > 0L } ?: 30L)
                )
            }
        }

        // Fast Path 3: OkHttp BoringSSL OpenGraph preview (~0.8s) for other sites
        if (!UrlHelper.isYouTubeUrl(url) && !UrlHelper.isInstagramUrl(url)) {
            val scraped = scrapeDirectMedia(url)
            val realTitle = scraped?.title?.takeUnless { InstagramFetcher.isGenericTitle(it) }.orEmpty()
            if (scraped != null && (scraped.thumbnailUrl.isNotBlank() || realTitle.isNotBlank())) {
                return@withContext MediaPreview(
                    url = url,
                    title = realTitle.ifBlank { "${UrlHelper.platformLabel(url)} Video" },
                    uploader = UrlHelper.platformLabel(url),
                    durationSec = 0L,
                    thumbnailUrl = scraped.thumbnailUrl,
                    description = "",
                    quickOptions = defaultQuickOptions(180L),
                    allOptions = allQualityOptions(180L)
                )
            }
        }

        // Fallback: yt-dlp --dump-single-json (when fast paths returned nothing real)
        val origin = originOf(url)
        val jsonAttempt = runCatching {
            val req = YoutubeDLRequest(url).apply {
                addOption("--dump-single-json")
                addOption("--skip-download")
                addOption("--no-playlist")
                addOption("--no-warnings")
                addOption("--no-check-certificates")
                addOption("--geo-bypass")
                addOption("--force-ipv4")
                addOption("--socket-timeout", "12")
                if (!UrlHelper.isInstagramUrl(url)) {
                    addOption("--user-agent", BROWSER_UA)
                }
                if (origin.isNotBlank()) addOption("--referer", origin)
                addOption("--add-header", "Accept-Language:en-US,en;q=0.9")
                if (UrlHelper.isYouTubeUrl(url)) {
                    addOption("--extractor-args", "youtube:player_client=android_vr,ios,android,web")
                }
            }
            val out = YoutubeDL.getInstance().execute(req).out.trim()
            val startIdx = out.indexOf('{')
            if (startIdx >= 0) JSONObject(out.substring(startIdx)) else null
        }.getOrNull()

        if (jsonAttempt != null) {
            val duration = jsonAttempt.optLong("duration", 0L).coerceAtLeast(0L)
            val title = jsonAttempt.optString("title").takeIf { it.isNotBlank() && it != "null" }
                ?: "${UrlHelper.platformLabel(url)} Video"
            return@withContext MediaPreview(
                url = url,
                title = title,
                uploader = jsonAttempt.optString("uploader").takeIf { it != "null" }.orEmpty(),
                durationSec = duration,
                thumbnailUrl = jsonAttempt.optString("thumbnail").takeIf { it != "null" }.orEmpty(),
                description = jsonAttempt.optString("description").takeIf { it != "null" }.orEmpty(),
                quickOptions = defaultQuickOptions(duration),
                allOptions = allQualityOptions(duration)
            )
        }

        // Always return usable quick options instead of showing scary WARNING text!
        MediaPreview(
            url = url,
            title = "${UrlHelper.platformLabel(url)} Video",
            uploader = UrlHelper.platformLabel(url),
            durationSec = 0L,
            thumbnailUrl = "",
            description = "",
            quickOptions = defaultQuickOptions(180L),
            allOptions = allQualityOptions(180L)
        )
    }

    fun enqueue(task: DownloadTask, incognito: Boolean) {
        if (!incognito) {
            _tasks.update { listOf(task) + it }
        }
    }

    fun cancelTask(taskId: String) {
        cancelledIds.add(taskId)
        runCatching { YoutubeDL.getInstance().destroyProcessById(taskId) }
        updateTask(taskId) { it.copy(status = DownloadStatus.CANCELLED, statusLine = "Cancelled") }
    }

    fun removeTask(taskId: String) {
        cancelledIds.remove(taskId)
        _tasks.update { it.filterNot { t -> t.id == taskId } }
    }

    suspend fun runDownload(
        context: Context,
        task: DownloadTask,
        settings: UserSettings,
        onProgress: (Float, String) -> Unit
    ): Result<File> = withContext(Dispatchers.IO) {
        queueLock.withPermit {
            cancelledIds.remove(task.id)
            val outDir = JunkCleaner.downloadDir()
            val tmpDir = File(context.cacheDir, "ytdlp_tmp").apply { mkdirs() }
            val origin = originOf(task.url)
            val ffmpegThreads = if (settings.thermalCooldown) "2" else "4"
            val before = outDir.listFiles()?.map { it.absolutePath }?.toSet().orEmpty()

            updateTask(task.id) { it.copy(status = DownloadStatus.RUNNING, progress = 0f, statusLine = "Starting…") }

            // Fast Path: Native 4-worker parallel YouTube downloader (DoH + NewPipe, zero 403s, zero -1%!)
            if (UrlHelper.isYouTubeUrl(task.url)) {
                val nativeRes = YouTubeStreamDownloader.download(
                    context = context,
                    task = task,
                    settings = settings,
                    outDir = outDir,
                    cancelled = { task.id in cancelledIds },
                    onProgress = { pct, label ->
                        if (task.id !in cancelledIds) {
                            updateTask(task.id) { it.copy(progress = pct.coerceIn(0f, 1f), statusLine = label) }
                            onProgress(pct.coerceIn(0f, 1f), label)
                        }
                    }
                )
                if (nativeRes.isSuccess) {
                    val savedFile = nativeRes.getOrThrow()
                    MediaScannerConnection.scanFile(context, arrayOf(savedFile.absolutePath), null, null)
                    updateTask(task.id) {
                        it.copy(
                            status = DownloadStatus.COMPLETED,
                            progress = 1f,
                            statusLine = "Saved to Downloads/SoundID",
                            outputPath = savedFile.absolutePath
                        )
                    }
                    return@withContext Result.success(savedFile)
                }
                if (task.id in cancelledIds) {
                    return@withContext Result.failure(IllegalStateException("Cancelled"))
                }
                updateTask(task.id) { it.copy(progress = 0f, statusLine = "Trying backup engine…") }
            }

            // Fast Path: Native Instagram Reel/Post downloader (live-verified mirrors + data-sjs, zero login!)
            if (UrlHelper.isInstagramUrl(task.url)) {
                val ig = InstagramFetcher.fetch(http, task.url)
                if (ig != null) {
                    val candidates = (listOf(ig.videoUrl) + ig.backupVideoUrls)
                        .filter { it.startsWith("http") }
                        .distinct()
                    for (candUrl in candidates) {
                        if (task.id in cancelledIds) break
                        val ref = if (candUrl.contains("instagram.com", true) || candUrl.contains("cdninstagram", true) || candUrl.contains("fbcdn", true)) {
                            if (candUrl.contains("zzinstagram", true) || candUrl.contains("eeinstagram", true) || candUrl.contains("kkinstagram", true)) ""
                            else "https://www.instagram.com/"
                        } else ""
                        val directOut = downloadDirectMedia(
                            context = context,
                            task = task,
                            mediaUrl = candUrl,
                            scrapedTitle = ig.title,
                            referer = ref,
                            outDir = outDir,
                            onProgress = onProgress
                        )
                        if (directOut != null) {
                            if (settings.autoDeleteTemp) tmpDir.deleteRecursively()
                            MediaScannerConnection.scanFile(context, arrayOf(directOut.absolutePath), null, null)
                            updateTask(task.id) {
                                it.copy(
                                    status = DownloadStatus.COMPLETED,
                                    progress = 1f,
                                    statusLine = "Saved to Downloads/SoundID",
                                    outputPath = directOut.absolutePath
                                )
                            }
                            return@withContext Result.success(directOut)
                        }
                    }
                }
                if (task.id in cancelledIds) {
                    return@withContext Result.failure(IllegalStateException("Cancelled"))
                }
                updateTask(task.id) { it.copy(progress = 0f, statusLine = "Trying backup engine…") }
            }

            val attempts: List<Pair<String, YoutubeDLRequest.() -> Unit>> = listOf(
                // Attempt 1: chosen format selector with anti-403 YouTube client & fast multi-fragment flags
                "standard" to {
                    addBaseOptions(outDir, tmpDir, origin, ffmpegThreads, settings)
                    if (UrlHelper.isYouTubeUrl(task.url)) {
                        addOption("--extractor-args", "youtube:player_client=android_vr,ios,android,web")
                    }
                    applyFormatOptions(task, settings, strictRemux = true)
                },
                // Attempt 2: relaxed format + alternate clients
                "relaxed" to {
                    addBaseOptions(outDir, tmpDir, origin, ffmpegThreads, settings)
                    if (UrlHelper.isYouTubeUrl(task.url)) {
                        addOption("--extractor-args", "youtube:player_client=ios,android,tv_samsung,mweb")
                    }
                    if (task.option.kind == MediaKind.AUDIO) {
                        addOption("-f", "bestaudio/best")
                        if (task.option.ext == "mp3") {
                            addOption("-x")
                            addOption("--audio-format", "mp3")
                            addOption("--audio-quality", "${task.option.audioBitrateK ?: 192}K")
                        }
                    } else {
                        val h = task.option.maxHeight
                        addOption("-f", if (h != null) "best[height<=$h]/best" else "best")
                    }
                }
            )

            var lastErr: String? = null
            for ((_, builder) in attempts) {
                if (task.id in cancelledIds) {
                    return@withContext Result.failure(IllegalStateException("Cancelled"))
                }
                val ok = runCatching {
                    val req = YoutubeDLRequest(task.url)
                    req.builder()
                    YoutubeDL.getInstance().execute(req, processId = task.id) { progress, etaSeconds, _ ->
                        if (progress < 0f) {
                            updateTask(task.id) { it.copy(progress = 0f, statusLine = "Starting…") }
                            onProgress(0f, "Starting…")
                        } else {
                            val pct = (progress / 100f).coerceIn(0f, 1f)
                            val label = if (etaSeconds > 0) "${progress.toInt()}% · ETA ${etaSeconds}s" else "${progress.toInt()}%"
                            updateTask(task.id) { it.copy(progress = pct, statusLine = label) }
                            onProgress(pct, label)
                        }
                    }
                }.onFailure { e ->
                    lastErr = cleanError(e.message)
                }.isSuccess

                if (ok) {
                    val savedFile = findNewFile(outDir, before)
                    if (savedFile != null) {
                        if (settings.autoDeleteTemp) tmpDir.deleteRecursively()
                        MediaScannerConnection.scanFile(context, arrayOf(savedFile.absolutePath), null, null)
                        updateTask(task.id) {
                            it.copy(
                                status = DownloadStatus.COMPLETED,
                                progress = 1f,
                                statusLine = "Saved to Downloads/SoundID",
                                outputPath = savedFile.absolutePath
                            )
                        }
                        return@withContext Result.success(savedFile)
                    }
                }
            }

            // Attempt 3: Direct OkHttp BoringSSL stream extraction (works on sites blocked by yt-dlp impersonation!)
            if (!UrlHelper.isYouTubeUrl(task.url)) {
                updateTask(task.id) { it.copy(statusLine = "Trying direct stream…") }
                val scraped = scrapeDirectMedia(task.url)
                val directUrl = scraped?.mediaUrl
                if (!directUrl.isNullOrBlank()) {
                    val directOut = downloadDirectMedia(context, task, directUrl, scraped.title, origin, outDir, onProgress)
                    if (directOut != null) {
                        if (settings.autoDeleteTemp) tmpDir.deleteRecursively()
                        MediaScannerConnection.scanFile(context, arrayOf(directOut.absolutePath), null, null)
                        updateTask(task.id) {
                            it.copy(
                                status = DownloadStatus.COMPLETED,
                                progress = 1f,
                                statusLine = "Saved to Downloads/SoundID",
                                outputPath = directOut.absolutePath
                            )
                        }
                        return@withContext Result.success(directOut)
                    }
                }
            }

            val finalMsg = lastErr?.take(140) ?: "Could not extract a downloadable video stream from this page"
            updateTask(task.id) {
                it.copy(
                    status = if (it.status == DownloadStatus.CANCELLED) DownloadStatus.CANCELLED else DownloadStatus.FAILED,
                    statusLine = finalMsg,
                    error = finalMsg
                )
            }
            Result.failure(IllegalStateException(finalMsg))
        }
    }

    private fun YoutubeDLRequest.addBaseOptions(
        outDir: File,
        tmpDir: File,
        origin: String,
        ffmpegThreads: String,
        settings: UserSettings
    ) {
        addOption("-o", "${outDir.absolutePath}/%(title).80s [%(id)s].%(ext)s")
        addOption("--no-mtime")
        addOption("--no-warnings")
        addOption("--no-check-certificates")
        addOption("--geo-bypass")
        addOption("--force-ipv4")
        addOption("--socket-timeout", "15")
        addOption("--concurrent-fragments", "8")
        addOption("--http-chunk-size", "10M")
        addOption("--buffer-size", "16K")
        addOption("--retries", "4")
        addOption("--fragment-retries", "4")
        addOption("--file-access-retries", "4")
        if (!origin.contains("instagram.com", ignoreCase = true)) {
            addOption("--user-agent", BROWSER_UA)
        }
        if (origin.isNotBlank()) addOption("--referer", origin)
        addOption("--add-header", "Accept-Language:en-US,en;q=0.9")
        addOption("-P", "temp:${tmpDir.absolutePath}")
        addOption("--postprocessor-args", "ffmpeg:-threads $ffmpegThreads")
        if (!settings.downloadPlaylist) addOption("--no-playlist")
    }

    private fun YoutubeDLRequest.applyFormatOptions(
        task: DownloadTask,
        settings: UserSettings,
        strictRemux: Boolean
    ) {
        if (task.option.kind == MediaKind.AUDIO) {
            addOption("-f", task.option.ytDlpSelector)
            if (task.option.ext == "mp3") {
                addOption("-x")
                addOption("--audio-format", "mp3")
                addOption("--audio-quality", "${task.option.audioBitrateK ?: 192}K")
            } else if (!task.option.isFastStreamCopy) {
                addOption("-x")
                addOption("--audio-format", "m4a")
            }
            if (settings.embedMetadata) {
                addOption("--embed-metadata")
                addOption("--embed-thumbnail")
            }
        } else {
            addOption("-f", task.option.ytDlpSelector)
            if (strictRemux) {
                addOption("--remux-video", "mp4")
                addOption("--merge-output-format", "mp4")
            }
            if (settings.embedMetadata) {
                addOption("--embed-metadata")
            }
        }
    }

    private data class ScrapedMedia(val title: String, val thumbnailUrl: String, val mediaUrl: String?)

    /**
     * Fetches a webpage using Android's OkHttp (BoringSSL TLS) with Chrome headers and extracts
     * direct MP4 / M3U8 video streams from HTML tags, OpenGraph meta, or embedded JSON players.
     */
    private fun scrapeDirectMedia(pageUrl: String): ScrapedMedia? {
        return runCatching {
            val origin = originOf(pageUrl)
            val req = Request.Builder()
                .url(pageUrl)
                .header("User-Agent", BROWSER_UA)
                .header("Accept", "text/html,application/xhtml+xml,application/xml;q=0.9,*/*;q=0.8")
                .header("Accept-Language", "en-US,en;q=0.9")
                .apply { if (origin.isNotBlank()) header("Referer", origin) }
                .build()

            http.newCall(req).execute().use { resp ->
                if (!resp.isSuccessful) return null
                val html = resp.body?.string().orEmpty()
                if (html.length < 100) return null

                val unescaped = html.replace("\\/", "/")
                val title = Regex("<meta[^>]+property=[\"']og:title[\"'][^>]+content=[\"']([^\"']+)[\"']", RegexOption.IGNORE_CASE)
                    .find(html)?.groupValues?.get(1)
                    ?: Regex("<title[^>]*>([^<]+)</title>", RegexOption.IGNORE_CASE)
                        .find(html)?.groupValues?.get(1)?.trim().orEmpty()

                val thumb = Regex("<meta[^>]+property=[\"']og:image[\"'][^>]+content=[\"']([^\"']+)[\"']", RegexOption.IGNORE_CASE)
                    .find(html)?.groupValues?.get(1).orEmpty()

                val candidates = listOfNotNull(
                    Regex("<meta[^>]+property=[\"']og:video(?::secure_url|:url)?[\"'][^>]+content=[\"'](https?://[^\"']+)[\"']", RegexOption.IGNORE_CASE)
                        .find(html)?.groupValues?.get(1),
                    Regex("\"contentUrl\"\\s*:\\s*\"(https?://[^\"]+)\"").find(unescaped)?.groupValues?.get(1),
                    Regex("\"videoUrl\"\\s*:\\s*\"(https?://[^\"]+)\"").find(unescaped)?.groupValues?.get(1),
                    Regex("<(?:video|source)[^>]+src=[\"'](https?://[^\"']+\\.(?:mp4|m3u8)[^\"']*)[\"']", RegexOption.IGNORE_CASE)
                        .find(html)?.groupValues?.get(1),
                    // Pick highest-quality mp4/m3u8 URL embedded in page scripts
                    Regex("https?://[^\"'\\s<>\\\\]+\\.mp4(?:\\?[^\"'\\s<>\\\\]*)?", RegexOption.IGNORE_CASE)
                        .findAll(unescaped).map { it.value }
                        .firstOrNull { !it.contains("preview", true) && !it.contains("thumb", true) },
                    Regex("https?://[^\"'\\s<>\\\\]+\\.m3u8(?:\\?[^\"'\\s<>\\\\]*)?", RegexOption.IGNORE_CASE)
                        .find(unescaped)?.value
                )

                val cleanTitle = title.replace("&amp;", "&").replace("&#039;", "'").replace("&quot;", "\"").trim()
                val mediaUrl = candidates.firstOrNull { it.startsWith("http") }
                ScrapedMedia(cleanTitle, thumb, mediaUrl)
            }
        }.getOrNull()
    }

    private fun downloadDirectMedia(
        context: Context,
        task: DownloadTask,
        mediaUrl: String,
        scrapedTitle: String,
        referer: String,
        outDir: File,
        onProgress: (Float, String) -> Unit
    ): File? {
        val safeName = (scrapedTitle.ifBlank { task.title }.ifBlank { "video_${System.currentTimeMillis()}" })
            .replace(Regex("[\\\\/:*?\"<>|]"), "_")
            .take(70)
        val ext = if (task.option.kind == MediaKind.AUDIO) {
            if (task.option.ext == "mp3") "mp3" else "m4a"
        } else "mp4"
        val outFile = File(outDir, "$safeName.$ext")

        // Use fixed libffmpeg.so (real LD_LIBRARY_PATH + SSL_CERT_FILE + reconnect) for HLS/audio!
        if (mediaUrl.contains(".m3u8", true) || task.option.kind == MediaKind.AUDIO) {
            val args = mutableListOf(
                "-y",
                "-user_agent", BROWSER_UA,
                "-reconnect", "1",
                "-reconnect_streamed", "1",
                "-reconnect_delay_max", "2"
            )
            if (referer.isNotBlank()) args += listOf("-headers", "Referer: $referer\r\n")
            args += listOf("-i", mediaUrl)
            if (task.option.kind == MediaKind.AUDIO) {
                args += listOf("-vn")
                if (ext == "mp3") args += listOf("-c:a", "libmp3lame", "-b:a", "${task.option.audioBitrateK ?: 192}k")
                else args += listOf("-c:a", "copy")
            } else {
                args += listOf("-c", "copy", "-bsf:a", "aac_adtstoasc")
            }
            args += outFile.absolutePath
            return if (YouTubeStreamDownloader.runFfmpeg(context, args, outFile)) outFile else null
        }

        // Fast direct OkHttp MP4 download with live progress & speed
        return runCatching {
            val req = Request.Builder()
                .url(mediaUrl)
                .header("User-Agent", BROWSER_UA)
                .apply { if (referer.isNotBlank()) header("Referer", referer) }
                .build()
            val startMs = System.currentTimeMillis()
            http.newCall(req).execute().use { resp ->
                if (!resp.isSuccessful) return null
                val body = resp.body ?: return null
                val total = body.contentLength()
                var written = 0L
                var lastReportMs = 0L
                body.byteStream().use { input ->
                    FileOutputStream(outFile).use { output ->
                        val buf = ByteArray(64 * 1024)
                        while (true) {
                            if (task.id in cancelledIds) return null
                            val n = input.read(buf)
                            if (n < 0) break
                            output.write(buf, 0, n)
                            written += n
                            val now = System.currentTimeMillis()
                            if (total > 0L && now - lastReportMs >= 180L) {
                                lastReportMs = now
                                val pct = ((written * 100L) / total).toInt().coerceIn(0, 100)
                                val elapsedSec = ((now - startMs).coerceAtLeast(150L)) / 1000.0
                                val mbps = (written / elapsedSec) / (1024.0 * 1024.0)
                                val label = if (mbps >= 1.0) "$pct% · %.1f MB/s".format(mbps) else "$pct%"
                                updateTask(task.id) { it.copy(progress = pct / 100f, statusLine = label) }
                                onProgress(pct / 100f, label)
                            }
                        }
                    }
                }
                if (outFile.exists() && outFile.length() > 8192L) outFile else null
            }
        }.getOrNull()
    }

    private fun findNewFile(outDir: File, before: Set<String>): File? {
        return outDir.listFiles()
            ?.filter { it.isFile && it.absolutePath !in before && it.extension.lowercase() !in setOf("part", "ytdl", "tmp") }
            ?.maxByOrNull { it.lastModified() }
            ?: outDir.listFiles()?.filter { it.isFile && it.extension.lowercase() !in setOf("part", "ytdl", "tmp") }?.maxByOrNull { it.lastModified() }
    }

    private fun originOf(url: String): String = runCatching {
        val u = Uri.parse(url)
        if (!u.scheme.isNullOrBlank() && !u.host.isNullOrBlank()) "${u.scheme}://${u.host}/" else ""
    }.getOrDefault("")

    private fun cleanError(raw: String?): String? {
        if (raw.isNullOrBlank()) return null
        val lines = raw.lines().map { it.trim() }.filter { it.isNotEmpty() && !it.startsWith("WARNING:", ignoreCase = true) }
        val errIdx = lines.indexOfLast { it.startsWith("ERROR:", ignoreCase = true) }
        val err = if (errIdx >= 0) {
            val base = lines[errIdx].removePrefix("ERROR:").trim()
            if (base.endsWith(":") && errIdx + 1 < lines.size) "$base ${lines[errIdx + 1]}" else base
        } else {
            lines.lastOrNull()
        }
        val cleaned = err?.trim().orEmpty()
        if (cleaned.contains("[Instagram]", ignoreCase = true) && (cleaned.endsWith(":") || cleaned.contains("login", true) || cleaned.contains("rate-limit", true) || cleaned.contains("empty media", true))) {
            return "Instagram blocked this Reel (login-gated, private, or rate-limited). Try again shortly or update downloader."
        }
        return cleaned.takeIf { it.isNotBlank() }?.take(160)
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
