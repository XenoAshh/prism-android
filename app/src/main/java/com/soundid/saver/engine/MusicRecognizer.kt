package com.soundid.saver.engine

import android.content.Context
import android.util.Base64
import com.soundid.saver.data.DetectedTrack
import com.soundid.saver.data.UserSettings
import com.yausername.youtubedl_android.YoutubeDL
import com.yausername.youtubedl_android.YoutubeDLRequest
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.sync.withPermit
import kotlinx.coroutines.withContext
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import org.json.JSONObject
import java.io.File
import java.io.RandomAccessFile
import java.net.URLEncoder
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.util.TimeZone
import java.util.UUID
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicReference
import java.util.regex.Pattern
import kotlin.math.max
import kotlin.math.sqrt
import kotlin.math.tanh

/**
 * YouTube-Only Zero-Key Background Music Recognition Engine (Prism v3.0.0).
 *
 * Audio fetch pipeline (no API keys):
 * 1. NewPipeExtractor v0.27.1 (Rhino JS solves signature/n-param) + OkHttp DoH (1.1.1.1/8.8.8.8)
 * 2. Direct InnerTube clients (ANDROID_VR -> IOS -> ANDROID -> VISIONOS)
 * 3. HLS manifest streaming fallback (manifest.googlevideo.com/...m3u8)
 * 4. yt-dlp fallback (android,tv_samsung,mweb)
 *
 * Audio decode pipeline:
 * 1. NativeAudioDecoder (pure Android SDK MediaExtractor + MediaCodec hardware decoder — ZERO LD_LIBRARY_PATH issues!)
 * 2. Fixed libffmpeg.so fallback with LD_LIBRARY_PATH, SSL_CERT_FILE, Chrome UA & HLS reconnect flags
 *
 * Recognition pipeline:
 * - Up to 14 smart sliding 10-second windows across the video (paced to avoid Shazam HTTP 429)
 * - Mid/Side (L - R) vocal cancellation + 180 Hz rumble filter + tanh RMS normalization (beats loud gunshots & voiceovers!)
 * - Live-tested Shazam constellation fingerprinting (ShazamSignature.kt, GPL-3.0 SongRec port)
 * - Full-video song deduplication with start–end timeline ranges & clean youtu.be/<id>?t=<sec> jump links
 * - Live streaming results + iTunes / Deezer HD album cover enrichment
 */
object MusicRecognizer {

    private val client = OkHttpClient.Builder()
        .dns(YouTubeAudioFetcher.resilientDns)
        .connectTimeout(15, TimeUnit.SECONDS)
        .readTimeout(20, TimeUnit.SECONDS)
        .build()

    private val PALETTE = longArrayOf(
        0xFF22D3EE,
        0xFF38BDF8,
        0xFF2DD4BF,
        0xFF60A5FA,
        0xFFFFD12B,
        0xFF34D399
    )

    private val MUSIC_SECTION_HEADER = Regex(
        "\\b(music|songs?|tracklist|soundtrack|bgm|background\\s+music|audio\\s+credits?|ost|licensed\\s+to\\s+youtube)\\b",
        RegexOption.IGNORE_CASE
    )
    private val NON_MUSIC_CHAPTER = Regex(
        "\\b(retake|site\\s+[abc]|clutch|ace|round|setup|reposition|sound|intro|outro|subscribe|sponsor|gameplay|tips|guide|part\\s+\\d|chapter|highlight|edit|pov|warm\\s*up|tutorial|review|unboxing|settings|sensitivity|crosshair|config|discord|merch|patreon|donate|giveaway|conclusion|summary|finale)\\b",
        RegexOption.IGNORE_CASE
    )
    private val TS_PATTERN = Pattern.compile("^(?:[\\s\\-•*#\\[(]*)((?:\\d{1,2}:)?\\d{1,2}:\\d{2})(?:[\\])\\s\\-–—:|]+)(.{3,110})$")

    private const val SAMPLE_RATE = ShazamSignature.SAMPLE_RATE
    private const val MAX_SCAN_SEC = 600L // 10 minutes max

    suspend fun scan(
        context: Context,
        url: String,
        settings: UserSettings,
        onStatus: (String, Float) -> Unit,
        onTracksUpdate: (List<DetectedTrack>) -> Unit = {}
    ): Result<List<DetectedTrack>> = withContext(Dispatchers.IO) {
        if (!UrlHelper.isYouTubeUrl(url)) {
            return@withContext Result.failure(
                IllegalArgumentException("Music ID supports YouTube links only.")
            )
        }

        val scratchDir = File(context.cacheDir, "music_scan_${System.currentTimeMillis()}").apply { mkdirs() }
        try {
            onStatus("Fetching YouTube audio…", 0.08f)
            var downloaded: File? = null
            var hlsUrl: String? = null
            var duration = 0L
            var fetchError: String? = null
            val metaTracks = mutableListOf<DetectedTrack>()

            val nativeRes = YouTubeAudioFetcher.fetchAudio(url, scratchDir)
            downloaded = nativeRes.audioFile
            hlsUrl = nativeRes.hlsUrl
            duration = nativeRes.durationSec
            fetchError = nativeRes.error
            if (nativeRes.description.isNotBlank()) {
                metaTracks.addAll(parseStrictMusicDescription(nativeRes.description, duration, url))
            }

            if (downloaded == null && hlsUrl.isNullOrBlank()) {
                onStatus("Retrying audio fetch…", 0.14f)
                val audioOutTemplate = File(scratchDir, "audio.%(ext)s").absolutePath
                val ytDlpRes = downloadAudioWithMetadata(url, scratchDir, audioOutTemplate)
                downloaded = ytDlpRes.audioFile
                val infoJson = ytDlpRes.infoJson
                val ytErr = ytDlpRes.error
                fetchError = when {
                    fetchError != null && (ytErr == null || "DNS" in ytErr) -> fetchError
                    else -> ytErr ?: fetchError
                }

                if (infoJson != null && infoJson.exists()) {
                    runCatching {
                        val obj = JSONObject(infoJson.readText())
                        if (duration == 0L) duration = obj.optLong("duration", 0L).coerceAtLeast(0L)
                        val explicitTrack = obj.optString("track").trim().takeIf { it.isNotBlank() && it != "null" }.orEmpty()
                        val explicitArtist = obj.optString("artist").trim().takeIf { it.isNotBlank() && it != "null" }.orEmpty()
                        val explicitAlbum = obj.optString("album").trim().takeIf { it.isNotBlank() && it != "null" }.orEmpty()
                        if (explicitTrack.isNotBlank()) {
                            metaTracks.add(
                                buildTrack(
                                    title = explicitTrack,
                                    artist = explicitArtist.ifBlank { "Unknown Artist" },
                                    album = explicitAlbum,
                                    coverUrl = "",
                                    startSec = 0L,
                                    endSec = duration.coerceAtLeast(30L),
                                    confidence = 94,
                                    source = "Audio Tag",
                                    sourceUrl = url,
                                    colorIdx = 0
                                )
                            )
                        }
                        val description = obj.optString("description").orEmpty()
                        metaTracks.addAll(parseStrictMusicDescription(description, duration, url))
                    }
                }
            }

            if (metaTracks.isNotEmpty()) {
                onTracksUpdate(enrichArtwork(metaTracks))
            }

            if (downloaded == null && hlsUrl.isNullOrBlank()) {
                return@withContext if (metaTracks.isNotEmpty()) {
                    Result.success(enrichArtwork(metaTracks))
                } else {
                    val reason = fetchError?.takeIf { it.isNotBlank() }
                        ?: "Could not fetch audio from this YouTube link. Please try again."
                    Result.failure(IllegalStateException(reason))
                }
            }

            onStatus("Decoding audio…", 0.22f)
            val pcmFile = File(scratchDir, "decoded_stereo.pcm")
            var decodeOk = false
            var channels = 2
            var decodeError: String? = null

            // Decoder 1: Pure Android SDK MediaExtractor + MediaCodec (hardware-accelerated, zero LD_LIBRARY_PATH issues!)
            if (downloaded != null) {
                val nativeDec = NativeAudioDecoder.decodeToPcm(
                    inputFile = downloaded,
                    outputPcm = pcmFile,
                    targetSampleRate = SAMPLE_RATE,
                    maxSec = MAX_SCAN_SEC
                )
                if (nativeDec.ok && pcmFile.exists() && pcmFile.length() >= SAMPLE_RATE * 4L) {
                    decodeOk = true
                    channels = nativeDec.channels
                } else {
                    decodeError = nativeDec.error
                    pcmFile.delete()
                }
            }

            // Decoder 2: Fixed libffmpeg.so with REAL youtubedl-android LD_LIBRARY_PATH (handles HLS & exotic codecs!)
            if (!decodeOk) {
                val ffInput = downloaded?.absolutePath ?: hlsUrl
                if (!ffInput.isNullOrBlank()) {
                    val ffRes = decodeWithFfmpeg(context, ffInput, pcmFile, MAX_SCAN_SEC)
                    if (ffRes.ok && pcmFile.exists() && pcmFile.length() >= SAMPLE_RATE * 4L) {
                        decodeOk = true
                        channels = ffRes.channels
                    } else {
                        decodeError = ffRes.error ?: decodeError
                        pcmFile.delete()
                    }
                }
            }

            // Decoder 3: If local file failed both decoders and we have HLS manifest URL, try streaming HLS via FFmpeg
            if (!decodeOk && downloaded != null && !hlsUrl.isNullOrBlank()) {
                val ffRes = decodeWithFfmpeg(context, hlsUrl, pcmFile, MAX_SCAN_SEC)
                if (ffRes.ok && pcmFile.exists() && pcmFile.length() >= SAMPLE_RATE * 4L) {
                    decodeOk = true
                    channels = ffRes.channels
                } else {
                    decodeError = ffRes.error ?: decodeError
                    pcmFile.delete()
                }
            }

            // Final fallback: yt-dlp -> NativeAudioDecoder -> FFmpeg
            if (!decodeOk) {
                val fbTemplate = File(scratchDir, "audio_fb.%(ext)s").absolutePath
                val ytFb = downloadAudioWithMetadata(url, scratchDir, fbTemplate)
                if (ytFb.audioFile != null) {
                    val nd = NativeAudioDecoder.decodeToPcm(ytFb.audioFile, pcmFile, SAMPLE_RATE, MAX_SCAN_SEC)
                    if (nd.ok && pcmFile.exists() && pcmFile.length() >= SAMPLE_RATE * 4L) {
                        decodeOk = true
                        channels = nd.channels
                    } else {
                        val ff = decodeWithFfmpeg(context, ytFb.audioFile.absolutePath, pcmFile, MAX_SCAN_SEC)
                        if (ff.ok && pcmFile.exists() && pcmFile.length() >= SAMPLE_RATE * 4L) {
                            decodeOk = true
                            channels = ff.channels
                        } else {
                            decodeError = ff.error ?: nd.error ?: decodeError
                        }
                    }
                } else if (!ytFb.error.isNullOrBlank() && decodeError == null) {
                    decodeError = ytFb.error
                }
            }

            if (!decodeOk || !pcmFile.exists() || pcmFile.length() < SAMPLE_RATE * 4L) {
                return@withContext if (metaTracks.isNotEmpty()) {
                    Result.success(enrichArtwork(metaTracks))
                } else {
                    val msg = decodeError?.takeIf { it.isNotBlank() }
                        ?: "Could not decode the video's audio stream."
                    Result.failure(IllegalStateException("Decode error: $msg"))
                }
            }

            val bytesPerSec = SAMPLE_RATE * channels * 2L
            val decodedSec = (pcmFile.length() / bytesPerSec).coerceAtLeast(1L)
            val effectiveDur = if (duration > 0L) minOf(duration, decodedSec) else decodedSec

            // Smart evenly-spaced coverage across the whole video (max 14 windows of 10s to avoid Shazam HTTP 429)
            val windowSec = 10L
            val maxWindows = 14
            val starts = if (effectiveDur <= windowSec) {
                listOf(0L)
            } else {
                val count = minOf(maxWindows, ((effectiveDur + windowSec - 1) / windowSec).toInt()).coerceAtLeast(1)
                if (count == 1) {
                    listOf(0L)
                } else {
                    val lastStart = (effectiveDur - windowSec).coerceAtLeast(0L)
                    (0 until count).map { i ->
                        ((lastStart * i) / (count - 1)).coerceIn(0L, lastStart)
                    }.distinct()
                }
            }

            val rawHits = mutableListOf<DetectedTrack>()
            val mutex = Mutex()
            val completedCount = AtomicInteger(0)
            val httpSuccessCount = AtomicInteger(0)
            val rateLimitedCount = AtomicInteger(0)
            val lastErrorMsg = AtomicReference<String?>(null)
            val apiGate = Semaphore(1)
            val lastApiCallMs = java.util.concurrent.atomic.AtomicLong(0L)
            val consecutive429 = AtomicInteger(0)

            suspend fun callShazamPaced(
                samples: ShortArray,
                startSec: Long,
                endSec: Long,
                colorIdx: Int
            ): ShazamResult {
                if (consecutive429.get() >= 2) {
                    return ShazamResult.RateLimited
                }
                val sinceLast = System.currentTimeMillis() - lastApiCallMs.get()
                if (sinceLast < 380L) {
                    delay(380L - sinceLast)
                }
                lastApiCallMs.set(System.currentTimeMillis())
                val first = shazamRecognize(samples, startSec, endSec, url, colorIdx)
                if (first !is ShazamResult.RateLimited) {
                    if (first is ShazamResult.Matched || first is ShazamResult.NoMatch) {
                        consecutive429.set(0)
                    }
                    return first
                }
                // Back off once on HTTP 429 before giving up on this window
                delay(3000L)
                lastApiCallMs.set(System.currentTimeMillis())
                val retry = shazamRecognize(samples, startSec, endSec, url, colorIdx)
                if (retry is ShazamResult.RateLimited) {
                    consecutive429.incrementAndGet()
                } else if (retry is ShazamResult.Matched || retry is ShazamResult.NoMatch) {
                    consecutive429.set(0)
                }
                return retry
            }

            onStatus("Scanning ${starts.size} spots for songs…", 0.28f)

            coroutineScope {
                starts.mapIndexed { idx, startSec ->
                    async(Dispatchers.IO) {
                        val endSec = minOf(effectiveDur, startSec + windowSec)
                        val durSec = (endSec - startSec).coerceAtLeast(4L)
                        val pcm = readPcmWindow(pcmFile, startSec, durSec, channels) ?: run {
                            completedCount.incrementAndGet()
                            return@async
                        }

                        val mono = extractMono(pcm, channels)
                        val side = if (channels >= 2) extractVocalCutSide(pcm) else null
                        val monoNorm = normalizeRms(mono, highPass = false)
                        val sideNorm = side?.let {
                            val sideRms = rms(it)
                            val monoRms = rms(mono).coerceAtLeast(1.0)
                            if (sideRms > 30.0 && sideRms > monoRms * 0.04) {
                                normalizeRms(it, highPass = true)
                            } else null
                        }

                        var hit: DetectedTrack? = null
                        apiGate.withPermit {
                            if (consecutive429.get() < 2) {
                                // Pass 1: normalized mono (catches clean tracks & intros)
                                when (val res1 = callShazamPaced(monoNorm, startSec, endSec, idx)) {
                                    is ShazamResult.Matched -> {
                                        httpSuccessCount.incrementAndGet()
                                        hit = res1.track
                                    }
                                    is ShazamResult.NoMatch -> httpSuccessCount.incrementAndGet()
                                    is ShazamResult.RateLimited -> {
                                        rateLimitedCount.incrementAndGet()
                                        lastErrorMsg.compareAndSet(null, "Rate-limited by Shazam (HTTP 429). Wait 30s and retry.")
                                    }
                                    is ShazamResult.Error -> lastErrorMsg.compareAndSet(null, res1.message)
                                }

                                // Pass 2: aggressive vocal-cut stereo-side (L - R) + 180Hz rumble filter + tanh RMS norm
                                if (hit == null && sideNorm != null && consecutive429.get() == 0) {
                                    when (val res2 = callShazamPaced(sideNorm, startSec, endSec, idx)) {
                                        is ShazamResult.Matched -> {
                                            httpSuccessCount.incrementAndGet()
                                            hit = res2.track
                                        }
                                        is ShazamResult.NoMatch -> httpSuccessCount.incrementAndGet()
                                        is ShazamResult.RateLimited -> {
                                            rateLimitedCount.incrementAndGet()
                                            lastErrorMsg.compareAndSet(null, "Rate-limited by Shazam (HTTP 429). Wait 30s and retry.")
                                        }
                                        is ShazamResult.Error -> lastErrorMsg.compareAndSet(null, res2.message)
                                    }
                                }
                            }
                        }

                        val done = completedCount.incrementAndGet()
                        val pct = 0.28f + 0.66f * (done.toFloat() / starts.size)
                        if (hit != null) {
                            val matched = hit!!
                            val liveList = mutex.withLock {
                                rawHits.add(matched)
                                mergeHits(rawHits)
                            }
                            onTracksUpdate(enrichArtwork(liveList))
                            onStatus("Found ${liveList.size} song(s) · $done/${starts.size} checked", pct)
                        } else {
                            val count = mutex.withLock { mergeHits(rawHits).size }
                            onStatus("Scanning $done/${starts.size} ($count found)…", pct)
                        }
                    }
                }.awaitAll()
            }

            val merged = mergeHits(rawHits)
            val chosen = when {
                merged.isNotEmpty() -> merged
                metaTracks.isNotEmpty() -> metaTracks
                else -> emptyList()
            }

            if (chosen.isEmpty()) {
                val err = when {
                    rateLimitedCount.get() > 0 ->
                        lastErrorMsg.get() ?: "Too many scans right now. Wait 30 seconds and try again."
                    httpSuccessCount.get() == 0 && lastErrorMsg.get() != null ->
                        "Song recognition server error: ${lastErrorMsg.get()}"
                    else ->
                        "No songs matched in Shazam's database. This video may only have voiceover, game SFX, or unreleased/royalty-free music."
                }
                return@withContext Result.failure(IllegalStateException(err))
            }

            onStatus("Loading album covers…", 0.96f)
            val enriched = enrichArtwork(chosen)
            onTracksUpdate(enriched)
            onStatus("Found ${enriched.size} song(s)", 1f)
            Result.success(enriched)
        } catch (e: Throwable) {
            Result.failure(IllegalStateException(cleanYtDlpError(e.message) ?: "Recognition failed"))
        } finally {
            scratchDir.deleteRecursively()
        }
    }

    private data class DlOutcome(val audioFile: File?, val infoJson: File?, val error: String?)

    private fun downloadAudioWithMetadata(url: String, scratchDir: File, outTemplate: String): DlOutcome {
        val chromeUa = "Mozilla/5.0 (Linux; Android 15; Pixel 8) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/131.0.0.0 Mobile Safari/537.36"
        val attempts: List<Pair<String, YoutubeDLRequest.() -> Unit>> = listOf(
            "android_tv" to {
                addOption("--no-playlist")
                addOption("--no-warnings")
                addOption("--no-check-certificates")
                addOption("--geo-bypass")
                addOption("--socket-timeout", "20")
                addOption("--retries", "5")
                addOption("--extractor-retries", "5")
                addOption("--user-agent", chromeUa)
                addOption("--write-info-json")
                addOption("--extractor-args", "youtube:player_client=android,tv_samsung,mweb")
                addOption("-f", "bestaudio[ext=m4a][abr<=96]/bestaudio[abr<=96]/bestaudio[ext=m4a]/bestaudio/best")
                addOption("-o", outTemplate)
            },
            "ipv4" to {
                addOption("--force-ipv4")
                addOption("--no-playlist")
                addOption("--no-warnings")
                addOption("--no-check-certificates")
                addOption("--geo-bypass")
                addOption("--socket-timeout", "25")
                addOption("--retries", "5")
                addOption("--extractor-retries", "5")
                addOption("--user-agent", chromeUa)
                addOption("--write-info-json")
                addOption("--extractor-args", "youtube:player_client=android_vr,ios,android,web")
                addOption("-f", "ba/b")
                addOption("-o", outTemplate)
            },
            "ipv6" to {
                addOption("--force-ipv6")
                addOption("--no-playlist")
                addOption("--no-warnings")
                addOption("--no-check-certificates")
                addOption("--geo-bypass")
                addOption("--socket-timeout", "25")
                addOption("--retries", "4")
                addOption("--extractor-retries", "4")
                addOption("--user-agent", chromeUa)
                addOption("-f", "bestaudio/best")
                addOption("-o", outTemplate)
            }
        )

        var lastErr: String? = null
        for ((idx, pair) in attempts.withIndex()) {
            val (_, configure) = pair
            if (idx > 0) {
                runCatching {
                    java.net.InetAddress.getAllByName("www.youtube.com")
                    java.net.InetAddress.getAllByName("youtubei.googleapis.com")
                }
                scratchDir.listFiles()?.filter { it.extension.lowercase() in setOf("part", "ytdl", "tmp") }?.forEach { it.delete() }
                runCatching { Thread.sleep(800L) }
            }

            runCatching {
                val req = YoutubeDLRequest(url)
                req.configure()
                YoutubeDL.getInstance().execute(req)
            }.onFailure { err ->
                lastErr = cleanYtDlpError(err.message)
            }

            val files = scratchDir.listFiles().orEmpty()
            val infoJson = files.firstOrNull { it.isFile && it.name.endsWith(".info.json") }
            val audio = files.firstOrNull {
                it.isFile && it.length() > 2048L &&
                    !it.name.endsWith(".info.json") &&
                    it.extension.lowercase() !in setOf("part", "ytdl", "tmp")
            }
            if (audio != null) return DlOutcome(audio, infoJson, null)
        }
        val infoFallback = scratchDir.listFiles()?.firstOrNull { it.isFile && it.name.endsWith(".info.json") }
        val friendlyErr = if (lastErr != null && ("Errno 7" in lastErr!! || "No address associated" in lastErr!! || "Temporary failure in name resolution" in lastErr!!)) {
            "Couldn't reach YouTube DNS on this network. Check internet or retry."
        } else lastErr
        return DlOutcome(null, infoFallback, friendlyErr)
    }

    private data class DecodeInfo(val ok: Boolean, val channels: Int, val error: String? = null)

    /**
     * Runs libffmpeg.so with the EXACT LD_LIBRARY_PATH used by youtubedl-android
     * (python/usr/lib : ffmpeg/usr/lib : aria2c/usr/lib : nativeLibraryDir).
     */
    private fun decodeWithFfmpeg(
        context: Context,
        inputSpec: String,
        outputPcm: File,
        maxSec: Long
    ): DecodeInfo {
        val nativeDir = context.applicationInfo.nativeLibraryDir
        val ffmpegBin = File(nativeDir, "libffmpeg.so")
        if (!ffmpegBin.exists()) {
            return DecodeInfo(false, 0, "FFmpeg binary missing")
        }

        val packages = File(context.noBackupFilesDir, "youtubedl-android/packages")
        val ldPath = listOf(
            File(packages, "python/usr/lib").absolutePath,
            File(packages, "ffmpeg/usr/lib").absolutePath,
            File(packages, "aria2c/usr/lib").absolutePath,
            nativeDir
        ).joinToString(":")
        val certPem = File(packages, "python/usr/etc/tls/cert.pem")
        val isHttp = inputSpec.startsWith("http://", true) || inputSpec.startsWith("https://", true)
        val chromeUa = "Mozilla/5.0 (Linux; Android 15; Pixel 8) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/131.0.0.0 Mobile Safari/537.36"

        var lastErr: String? = null
        for (ch in intArrayOf(2, 1)) {
            val res = runCatching {
                val cmd = mutableListOf(
                    ffmpegBin.absolutePath,
                    "-y", "-threads", "0"
                )
                if (isHttp) {
                    cmd.addAll(
                        listOf(
                            "-user_agent", chromeUa,
                            "-headers", "Referer: https://www.youtube.com/\r\nOrigin: https://www.youtube.com\r\n",
                            "-reconnect", "1",
                            "-reconnect_streamed", "1",
                            "-reconnect_delay_max", "2"
                        )
                    )
                }
                cmd.addAll(
                    listOf(
                        "-t", "$maxSec",
                        "-i", inputSpec,
                        "-vn", "-ac", "$ch", "-ar", "$SAMPLE_RATE",
                        "-f", "s16le", "-acodec", "pcm_s16le",
                        outputPcm.absolutePath
                    )
                )
                val pb = ProcessBuilder(cmd).redirectErrorStream(true)
                val env = pb.environment()
                env["LD_LIBRARY_PATH"] = ldPath
                if (certPem.exists()) {
                    env["SSL_CERT_FILE"] = certPem.absolutePath
                }
                val p = pb.start()
                val log = p.inputStream.bufferedReader().readText()
                val code = p.waitFor()
                if (code == 0 && outputPcm.exists() && outputPcm.length() > SAMPLE_RATE * ch * 2L) {
                    DecodeInfo(true, ch, null)
                } else {
                    val lastLine = log.lines().map { it.trim() }.lastOrNull { it.isNotEmpty() }
                    DecodeInfo(false, 0, lastLine?.take(120) ?: "FFmpeg exit $code")
                }
            }.getOrElse { e ->
                DecodeInfo(false, 0, e.message?.take(120) ?: "FFmpeg launch error")
            }
            if (res.ok) return res
            lastErr = res.error
        }
        return DecodeInfo(false, 0, lastErr)
    }

    private fun readPcmWindow(pcmFile: File, startSec: Long, durSec: Long, channels: Int): ShortArray? {
        return runCatching {
            val frameBytes = channels * 2L
            val startByte = startSec * SAMPLE_RATE * frameBytes
            val wantBytes = (durSec * SAMPLE_RATE * frameBytes).toInt()
            RandomAccessFile(pcmFile, "r").use { raf ->
                if (startByte >= raf.length()) return null
                raf.seek(startByte)
                val toRead = minOf(wantBytes.toLong(), raf.length() - startByte).toInt()
                val aligned = toRead - (toRead % (channels * 2))
                if (aligned < SAMPLE_RATE * channels * 2 * 3) return null
                val buf = ByteArray(aligned)
                raf.readFully(buf)
                val shorts = ShortArray(aligned / 2)
                ByteBuffer.wrap(buf).order(ByteOrder.LITTLE_ENDIAN).asShortBuffer().get(shorts)
                shorts
            }
        }.getOrNull()
    }

    private fun extractMono(pcm: ShortArray, channels: Int): ShortArray {
        if (channels == 1) return pcm
        val frames = pcm.size / channels
        val out = ShortArray(frames)
        for (i in 0 until frames) {
            val l = pcm[i * channels].toInt()
            val r = pcm[i * channels + 1].toInt()
            out[i] = ((l + r) shr 1).toShort()
        }
        return out
    }

    /** Mid/Side vocal attenuation: L - R strips center-panned speech while keeping stereo BGM. */
    private fun extractVocalCutSide(stereoPcm: ShortArray): ShortArray {
        val frames = stereoPcm.size / 2
        val out = ShortArray(frames)
        for (i in 0 until frames) {
            val diff = stereoPcm[i * 2].toInt() - stereoPcm[i * 2 + 1].toInt()
            out[i] = (diff / 2).coerceIn(-32768, 32767).toShort()
        }
        return out
    }

    private fun rms(samples: ShortArray): Double {
        if (samples.isEmpty()) return 0.0
        var sum = 0.0
        val step = max(1, samples.size / 4000)
        var count = 0
        var i = 0
        while (i < samples.size) {
            val v = samples[i].toDouble()
            sum += v * v
            count++
            i += step
        }
        return sqrt(sum / count.coerceAtLeast(1))
    }

    /**
     * Optional 180 Hz high-pass filter + RMS-targeted tanh soft-limiter normalization.
     * Prevents loud gunshots/shouts from crushing quiet background music gain!
     */
    private fun normalizeRms(samples: ShortArray, highPass: Boolean): ShortArray {
        val tmp = FloatArray(samples.size)
        var sqSum = 0.0
        if (highPass) {
            val alpha = 0.93f
            var prevX = 0f
            var prevY = 0f
            for (i in samples.indices) {
                val x = samples[i].toFloat()
                val y = alpha * (prevY + x - prevX)
                prevX = x
                prevY = y
                tmp[i] = y
                sqSum += (y * y).toDouble()
            }
        } else {
            for (i in samples.indices) {
                val v = samples[i].toFloat()
                tmp[i] = v
                sqSum += (v * v).toDouble()
            }
        }

        val curRms = sqrt(sqSum / max(1, samples.size))
        val gain = (4500.0 / max(1.0, curRms)).coerceIn(1.0, 30.0)
        val out = ShortArray(samples.size)
        for (i in samples.indices) {
            val scaled = (tmp[i] * gain) / 32000.0
            out[i] = (32000.0 * tanh(scaled)).toInt().coerceIn(-32768, 32767).toShort()
        }
        return out
    }

    private sealed interface ShazamResult {
        data class Matched(val track: DetectedTrack) : ShazamResult
        data object NoMatch : ShazamResult
        data object RateLimited : ShazamResult
        data class Error(val message: String) : ShazamResult
    }

    private fun shazamRecognize(
        samples: ShortArray,
        startSec: Long,
        endSec: Long,
        sourceUrl: String,
        colorIdx: Int
    ): ShazamResult {
        return try {
            if (samples.size < SAMPLE_RATE * 3) return ShazamResult.NoMatch
            val signature = ShazamSignature.from(samples)
            val encodedSig = Base64.encodeToString(signature.encode(), Base64.NO_WRAP)
            val dataUri = ShazamSignature.DATA_URI_PREFIX + encodedSig
            val nowInt = System.currentTimeMillis().toInt()
            val sampleMs = samples.size * 1000L / SAMPLE_RATE

            val payload = JSONObject().apply {
                put("geolocation", JSONObject().apply {
                    put("altitude", 300)
                    put("latitude", 28.6139)
                    put("longitude", 77.2090)
                })
                put("signature", JSONObject().apply {
                    put("samplems", sampleMs)
                    put("timestamp", nowInt)
                    put("uri", dataUri)
                })
                put("timestamp", nowInt)
                put("timezone", TimeZone.getDefault().id)
            }

            val endpoint = "https://amp.shazam.com/discovery/v5/en/US/android/-/tag/" +
                "${UUID.randomUUID().toString().uppercase()}/${UUID.randomUUID()}" +
                "?sync=true&webv3=true&sampling=true&connected=&shazamapiversion=v3&sharehub=true&video=v3"

            val req = Request.Builder()
                .url(endpoint)
                .header("Content-Language", "en_US")
                .header("User-Agent", System.getProperty("http.agent") ?: "Dalvik/2.1.0 (Linux; U; Android 15; Pixel 8 Build/AP3A)")
                .post(payload.toString().toRequestBody("application/json".toMediaType()))
                .build()

            client.newCall(req).execute().use { resp ->
                if (resp.code == 429) return ShazamResult.RateLimited
                if (!resp.isSuccessful) return ShazamResult.Error("HTTP ${resp.code}")

                val bodyStr = resp.body?.string().orEmpty()
                if (bodyStr.isBlank()) return ShazamResult.NoMatch
                val root = JSONObject(bodyStr)
                val matches = root.optJSONArray("matches")
                val track = root.optJSONObject("track") ?: return ShazamResult.NoMatch
                if (matches == null || matches.length() == 0) return ShazamResult.NoMatch

                val title = track.optString("title").trim().ifEmpty { "Unknown Song" }
                val artist = track.optString("subtitle").trim().ifEmpty { "Unknown Artist" }
                val images = track.optJSONObject("images")
                val cover = images?.optString("coverarthq")?.takeIf { it.isNotBlank() }
                    ?: images?.optString("coverart").orEmpty()

                var album = ""
                val sections = track.optJSONArray("sections")
                if (sections != null) {
                    for (i in 0 until sections.length()) {
                        val meta = sections.getJSONObject(i).optJSONArray("metadata") ?: continue
                        for (j in 0 until meta.length()) {
                            val m = meta.getJSONObject(j)
                            if (m.optString("title").equals("Album", ignoreCase = true)) {
                                album = m.optString("text").trim()
                                break
                            }
                        }
                    }
                }

                ShazamResult.Matched(
                    buildTrack(
                        title = title,
                        artist = artist,
                        album = album,
                        coverUrl = cover,
                        startSec = startSec,
                        endSec = endSec,
                        confidence = 95,
                        source = "Shazam Match",
                        sourceUrl = sourceUrl,
                        colorIdx = colorIdx
                    )
                )
            }
        } catch (e: java.io.IOException) {
            ShazamResult.Error("Network error (${e.message?.take(40) ?: "offline"})")
        } catch (e: Throwable) {
            ShazamResult.Error(e.message?.take(60) ?: "Parse error")
        }
    }

    private fun enrichArtwork(tracks: List<DetectedTrack>): List<DetectedTrack> {
        return tracks.map { trk ->
            if (trk.coverUrl.isBlank() && !trk.isUnknown) {
                val art = fetchItunesArtwork(trk.title, trk.artist) ?: fetchDeezerArtwork(trk.title, trk.artist)
                if (art != null) {
                    trk.copy(
                        coverUrl = art.first,
                        album = trk.album.ifBlank { art.second },
                        appleUrl = art.third.ifBlank { trk.appleUrl }
                    )
                } else trk
            } else trk
        }
    }

    private fun fetchDeezerArtwork(title: String, artist: String): Triple<String, String, String>? {
        return runCatching {
            val q = if (artist.startsWith("Unknown", true)) title else "$title $artist"
            val enc = URLEncoder.encode(q, "UTF-8")
            val req = Request.Builder()
                .url("https://api.deezer.com/search?q=$enc&limit=1")
                .build()
            client.newCall(req).execute().use { resp ->
                if (!resp.isSuccessful) return null
                val arr = JSONObject(resp.body?.string().orEmpty()).optJSONArray("data") ?: return null
                if (arr.length() == 0) return null
                val item = arr.getJSONObject(0)
                val albumObj = item.optJSONObject("album")
                val cover = albumObj?.optString("cover_xl")?.takeIf { it.isNotBlank() }
                    ?: albumObj?.optString("cover_big").orEmpty()
                val album = albumObj?.optString("title").orEmpty()
                if (cover.isNotBlank()) Triple(cover, album, "") else null
            }
        }.getOrNull()
    }

    private fun parseStrictMusicDescription(description: String, duration: Long, sourceUrl: String): List<DetectedTrack> {
        if (description.isBlank()) return emptyList()
        val lines = description.lines().map { it.trim() }.filter { it.isNotEmpty() }
        val results = mutableListOf<DetectedTrack>()
        var inMusicSection = false

        for (line in lines) {
            val low = line.lowercase()
            if (MUSIC_SECTION_HEADER.containsMatchIn(line) && line.length <= 65 && !TS_PATTERN.matcher(line).find()) {
                inMusicSection = true
                val afterColon = line.substringAfter(":", "").trim()
                if (afterColon.length >= 4 && !NON_MUSIC_CHAPTER.containsMatchIn(afterColon)) {
                    parseSongPair(afterColon)?.let { (artist, title) ->
                        results.add(buildTrack(title, artist, "", "", 0L, duration.coerceAtLeast(30L), 84, "Music Credit", sourceUrl, results.size))
                    }
                }
                continue
            }

            val hasMusicMarker = line.startsWith("♪") || line.startsWith("🎵") || line.startsWith("🎶") ||
                low.startsWith("song:") || low.startsWith("track:") || low.startsWith("music:") || low.startsWith("bgm:")

            if (inMusicSection || hasMusicMarker) {
                val cleaned = line
                    .removePrefix("♪").removePrefix("🎵").removePrefix("🎶")
                    .replace(Regex("^(song|track|music|bgm)\\s*:\\s*", RegexOption.IGNORE_CASE), "")
                    .trim()
                if (inMusicSection && (cleaned.startsWith("http") || cleaned.startsWith("Follow") || cleaned.startsWith("Social") || cleaned.startsWith("PC Specs") || cleaned.startsWith("Gear"))) {
                    inMusicSection = false
                    continue
                }
                if (NON_MUSIC_CHAPTER.containsMatchIn(cleaned)) continue

                val m = TS_PATTERN.matcher(cleaned)
                if (m.find()) {
                    val sec = parseTs(m.group(1).orEmpty())
                    val label = m.group(2).orEmpty().trim(' ', '-', '–', ':', '|')
                    if (label.length >= 3 && !NON_MUSIC_CHAPTER.containsMatchIn(label)) {
                        val (artist, title) = parseSongPair(label) ?: ("Unknown Artist" to label)
                        results.add(buildTrack(title, artist, "", "", sec, sec + 45L, 84, "Music Credit", sourceUrl, results.size))
                    }
                } else if (cleaned.length in 4..90) {
                    parseSongPair(cleaned)?.let { (artist, title) ->
                        results.add(buildTrack(title, artist, "", "", 0L, duration.coerceAtLeast(30L), 80, "Music Credit", sourceUrl, results.size))
                    }
                }
            }
        }
        return results.distinctBy { "${it.title.lowercase()}|${it.artist.lowercase()}" }.take(12)
    }

    private fun parseSongPair(raw: String): Pair<String, String>? {
        val cleaned = raw.replace(Regex("\\s*\\(https?://[^)]+\\)"), "").trim()
        return when {
            " - " in cleaned -> {
                val p = cleaned.split(" - ", limit = 2)
                if (p[0].isNotBlank() && p[1].isNotBlank()) p[0].trim() to p[1].trim() else null
            }
            " – " in cleaned -> {
                val p = cleaned.split(" – ", limit = 2)
                if (p[0].isNotBlank() && p[1].isNotBlank()) p[0].trim() to p[1].trim() else null
            }
            " by " in cleaned.lowercase() -> {
                val p = cleaned.split(Regex("\\s+by\\s+", RegexOption.IGNORE_CASE), limit = 2)
                if (p.size == 2 && p[0].isNotBlank() && p[1].isNotBlank()) p[1].trim() to p[0].trim() else null
            }
            else -> null
        }
    }

    private fun fetchItunesArtwork(title: String, artist: String): Triple<String, String, String>? {
        return runCatching {
            val q = if (artist.startsWith("Unknown", true)) title else "$title $artist"
            val enc = URLEncoder.encode(q, "UTF-8")
            val req = Request.Builder()
                .url("https://itunes.apple.com/search?term=$enc&entity=song&limit=1")
                .build()
            client.newCall(req).execute().use { resp ->
                if (!resp.isSuccessful) return null
                val arr = JSONObject(resp.body?.string().orEmpty()).optJSONArray("results") ?: return null
                if (arr.length() == 0) return null
                val item = arr.getJSONObject(0)
                val art100 = item.optString("artworkUrl100").trim()
                val art600 = if (art100.isNotBlank()) art100.replace("100x100", "600x600") else ""
                val album = item.optString("collectionName").trim()
                val trackUrl = item.optString("trackViewUrl").trim()
                if (art600.isNotBlank()) Triple(art600, album, trackUrl) else null
            }
        }.getOrNull()
    }

    /**
     * Full-video deduplication: merges identical (title, artist) hits anywhere in the video
     * into one crisp card showing the full earliest-start → latest-end timeline range.
     */
    private fun mergeHits(hits: List<DetectedTrack>): List<DetectedTrack> {
        val bySong = linkedMapOf<String, DetectedTrack>()
        hits.sortedBy { it.startSec }.forEach { h ->
            val key = "${h.title.lowercase().trim()}|${h.artist.lowercase().trim()}"
            val existing = bySong[key]
            if (existing != null) {
                val earliest = if (h.startSec < existing.startSec) h else existing
                bySong[key] = existing.copy(
                    startSec = minOf(existing.startSec, h.startSec),
                    endSec = maxOf(existing.endSec, h.endSec),
                    confidence = maxOf(existing.confidence, h.confidence),
                    coverUrl = existing.coverUrl.ifBlank { h.coverUrl },
                    album = existing.album.ifBlank { h.album },
                    videoTimestampUrl = earliest.videoTimestampUrl,
                    appleUrl = existing.appleUrl.ifBlank { h.appleUrl }
                )
            } else {
                bySong[key] = h
            }
        }
        return bySong.values
            .sortedBy { it.startSec }
            .mapIndexed { idx, track -> track.copy(colorHex = PALETTE[idx % PALETTE.size]) }
    }

    private fun buildTrack(
        title: String,
        artist: String,
        album: String,
        coverUrl: String,
        startSec: Long,
        endSec: Long,
        confidence: Int,
        source: String,
        sourceUrl: String,
        colorIdx: Int
    ): DetectedTrack {
        val safeTitle = title.ifBlank { "Unknown Song" }
        val safeArtist = artist.ifBlank { "Unknown Artist" }
        val isUnknown = safeTitle.equals("Unknown Song", true)
        val qText = if (safeArtist.startsWith("Unknown", true)) safeTitle else "$safeTitle $safeArtist"
        val q = URLEncoder.encode(qText, "UTF-8")

        val youtubeSongUrl = "https://www.youtube.com/results?search_query=$q"
        val videoId = YouTubeAudioFetcher.extractVideoId(sourceUrl)
        val videoTimestampUrl = if (!videoId.isNullOrBlank()) {
            "https://youtu.be/$videoId?t=$startSec"
        } else {
            val sep = if ("?" in sourceUrl) "&" else "?"
            "${sourceUrl}${sep}t=${startSec}"
        }

        return DetectedTrack(
            title = safeTitle,
            artist = safeArtist,
            album = album,
            coverUrl = coverUrl,
            startSec = startSec,
            endSec = endSec,
            confidence = confidence,
            source = source,
            spotifyUrl = "https://open.spotify.com/search/$q",
            youtubeSongUrl = youtubeSongUrl,
            videoTimestampUrl = videoTimestampUrl,
            appleUrl = "https://music.apple.com/search?term=$q",
            colorHex = PALETTE[colorIdx % PALETTE.size],
            isUnknown = isUnknown
        )
    }

    private fun cleanYtDlpError(raw: String?): String? {
        if (raw.isNullOrBlank()) return null
        val errLine = raw.lines()
            .map { it.trim() }
            .filter { it.isNotEmpty() && !it.startsWith("WARNING:", ignoreCase = true) }
            .lastOrNull { it.startsWith("ERROR:", ignoreCase = true) }
            ?: raw.lines().map { it.trim() }.lastOrNull { it.isNotEmpty() && !it.startsWith("WARNING:", ignoreCase = true) }
        return errLine?.removePrefix("ERROR:")?.trim()?.take(160)
    }

    private fun parseTs(ts: String): Long {
        val parts = ts.split(":").mapNotNull { it.toLongOrNull() }
        return when (parts.size) {
            2 -> parts[0] * 60 + parts[1]
            3 -> parts[0] * 3600 + parts[1] * 60 + parts[2]
            else -> 0L
        }
    }
}
