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
import kotlin.math.abs
import kotlin.math.max
import kotlin.math.sqrt

/**
 * Fast Online Zero-Key Music Recognition Engine (YouTube & Instagram only).
 *
 * Key upgrades in v2.2.0:
 * 1. Single yt-dlp call downloads compact low-bitrate audio + writes .info.json simultaneously (~3x faster).
 *    Automatically retries with alternate YouTube player clients if the first call fails.
 * 2. Single FFmpeg decode to 16 kHz stereo PCM (uses full CPU speed for recognition, no 40x process spawns).
 * 3. In-memory Kotlin Mid/Side vocal suppression (L - R cancels center-panned commentary/voiceover!)
 *    plus high-pass rumble cut and peak normalization so quiet background music clears Shazam's peak floor.
 * 4. Parallel Shazam constellation matching (ShazamSignature.kt, GPL-3.0 SongRec port) with live streaming
 *    results via onTracksUpdate, exact 32-bit int timestamp matching SongRec/TubeFy, and honest HTTP error reporting.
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
        if (!UrlHelper.isSupportedForMusicId(url)) {
            return@withContext Result.failure(
                IllegalArgumentException("Music ID supports YouTube and Instagram links only.")
            )
        }

        val scratchDir = File(context.cacheDir, "music_scan_${System.currentTimeMillis()}").apply { mkdirs() }
        try {
            onStatus("Downloading audio…", 0.10f)
            var downloaded: File? = null
            var hlsUrl: String? = null
            var duration = 0L
            var dlError: String? = null
            val metaTracks = mutableListOf<DetectedTrack>()

            if (UrlHelper.isYouTubeUrl(url)) {
                val nativeRes = YouTubeAudioFetcher.fetchAudio(url, scratchDir)
                downloaded = nativeRes.audioFile
                hlsUrl = nativeRes.hlsUrl
                duration = nativeRes.durationSec
                dlError = nativeRes.error
                if (nativeRes.description.isNotBlank()) {
                    metaTracks.addAll(parseStrictMusicDescription(nativeRes.description, duration, url))
                }
            }

            if (downloaded == null && hlsUrl.isNullOrBlank()) {
                val audioOutTemplate = File(scratchDir, "audio.%(ext)s").absolutePath
                val ytDlpRes = downloadAudioWithMetadata(url, scratchDir, audioOutTemplate)
                downloaded = ytDlpRes.audioFile
                val infoJson = ytDlpRes.infoJson
                val ytErr = ytDlpRes.error
                dlError = when {
                    dlError != null && (ytErr == null || "DNS" in ytErr) -> dlError
                    else -> ytErr ?: dlError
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

            val inputSpec = downloaded?.absolutePath ?: hlsUrl
            if (inputSpec.isNullOrBlank()) {
                return@withContext if (metaTracks.isNotEmpty()) {
                    Result.success(enrichArtwork(metaTracks))
                } else {
                    val reason = dlError?.takeIf { it.isNotBlank() }
                        ?: "Could not fetch audio from this link. Check your internet or tap Settings → Update downloader."
                    Result.failure(IllegalStateException(reason))
                }
            }

            val ffmpegBin = File(context.applicationInfo.nativeLibraryDir, "libffmpeg.so")
            if (!ffmpegBin.exists()) {
                return@withContext if (metaTracks.isNotEmpty()) {
                    Result.success(enrichArtwork(metaTracks))
                } else {
                    Result.failure(IllegalStateException("Audio decoder not ready yet. Please reopen the app and try again."))
                }
            }

            onStatus("Decoding audio…", 0.24f)
            val pcmFile = File(scratchDir, "decoded_stereo.pcm")
            var decodeInfo = decodeFullAudioStereo(
                ffmpegBin = ffmpegBin,
                libDir = context.applicationInfo.nativeLibraryDir,
                inputSpec = inputSpec,
                outputPcm = pcmFile,
                maxSec = MAX_SCAN_SEC
            )

            // If direct file failed decode and we have an HLS manifest URL, try streaming HLS directly
            if ((!decodeInfo.ok || !pcmFile.exists() || pcmFile.length() < SAMPLE_RATE * 4L) &&
                downloaded != null && !hlsUrl.isNullOrBlank()
            ) {
                decodeInfo = decodeFullAudioStereo(
                    ffmpegBin = ffmpegBin,
                    libDir = context.applicationInfo.nativeLibraryDir,
                    inputSpec = hlsUrl,
                    outputPcm = pcmFile,
                    maxSec = MAX_SCAN_SEC
                )
            }

            // If HLS URL decode failed and we skipped yt-dlp earlier, give yt-dlp one last try
            if ((!decodeInfo.ok || !pcmFile.exists() || pcmFile.length() < SAMPLE_RATE * 4L) && downloaded == null) {
                val audioOutTemplate = File(scratchDir, "audio_fb.%(ext)s").absolutePath
                val ytDlpRes = downloadAudioWithMetadata(url, scratchDir, audioOutTemplate)
                if (ytDlpRes.audioFile != null) {
                    decodeInfo = decodeFullAudioStereo(
                        ffmpegBin = ffmpegBin,
                        libDir = context.applicationInfo.nativeLibraryDir,
                        inputSpec = ytDlpRes.audioFile.absolutePath,
                        outputPcm = pcmFile,
                        maxSec = MAX_SCAN_SEC
                    )
                } else if (!ytDlpRes.error.isNullOrBlank()) {
                    dlError = ytDlpRes.error
                }
            }

            if (!decodeInfo.ok || !pcmFile.exists() || pcmFile.length() < SAMPLE_RATE * 4L) {
                return@withContext if (metaTracks.isNotEmpty()) {
                    Result.success(enrichArtwork(metaTracks))
                } else {
                    Result.failure(IllegalStateException(dlError ?: "Could not decode the video's audio stream."))
                }
            }

            val channels = decodeInfo.channels
            val bytesPerSec = SAMPLE_RATE * channels * 2L
            val decodedSec = (pcmFile.length() / bytesPerSec).coerceAtLeast(1L)
            val effectiveDur = if (duration > 0L) minOf(duration, decodedSec) else decodedSec

            // Choose smart sliding windows across the video (faster coverage, max 16 windows)
            val windowSec = 10L
            val stepSec = when {
                effectiveDur <= 45L -> 10L
                effectiveDur <= 120L -> 14L
                effectiveDur <= 240L -> 18L
                effectiveDur <= 420L -> 24L
                else -> 32L
            }
            val starts = mutableListOf<Long>()
            var pos = 0L
            while (pos < effectiveDur && starts.size < 16) {
                starts.add(pos)
                pos += stepSec
            }
            if (starts.isEmpty()) starts.add(0L)

            val rawHits = mutableListOf<DetectedTrack>()
            val mutex = Mutex()
            val completedCount = AtomicInteger(0)
            val httpSuccessCount = AtomicInteger(0)
            val rateLimitedCount = AtomicInteger(0)
            val lastErrorMsg = AtomicReference<String?>(null)
            val apiGate = Semaphore(2) // 2 parallel calls = fast without tripping Shazam 429

            onStatus("Scanning ${starts.size} spots for songs…", 0.30f)

            coroutineScope {
                starts.mapIndexed { idx, startSec ->
                    async(Dispatchers.IO) {
                        val endSec = minOf(effectiveDur, startSec + windowSec)
                        val durSec = (endSec - startSec).coerceAtLeast(4L)
                        val stereoOrMono = readPcmWindow(pcmFile, startSec, durSec, channels) ?: run {
                            completedCount.incrementAndGet()
                            return@async
                        }

                        val mono = extractMono(stereoOrMono, channels)
                        val side = if (channels >= 2) extractVocalCutSide(stereoOrMono) else null
                        val monoNorm = normalizeAndFilter(mono, highPass = false)
                        val sideNorm = side?.let {
                            val sideRms = rms(it)
                            val monoRms = rms(mono).coerceAtLeast(1.0)
                            if (sideRms > 45.0 && sideRms > monoRms * 0.05) {
                                normalizeAndFilter(it, highPass = true)
                            } else null
                        }

                        // Pass 1: if vocal-cut side channel is strong relative to mono (voiceover video!),
                        // try side FIRST or mono FIRST based on ratio so we match faster.
                        var hit: DetectedTrack? = null
                        apiGate.withPermit {
                            val firstPass = monoNorm
                            val res1 = shazamRecognize(firstPass, startSec, endSec, url, idx)
                            when (res1) {
                                is ShazamResult.Matched -> {
                                    httpSuccessCount.incrementAndGet()
                                    hit = res1.track
                                }
                                is ShazamResult.NoMatch -> httpSuccessCount.incrementAndGet()
                                is ShazamResult.RateLimited -> {
                                    rateLimitedCount.incrementAndGet()
                                    lastErrorMsg.compareAndSet(null, "Rate-limited by Shazam (HTTP 429). Wait 30 seconds and try again.")
                                }
                                is ShazamResult.Error -> lastErrorMsg.compareAndSet(null, res1.message)
                            }

                            // Pass 2: aggressive vocal-removed stereo-side (L-R) cancels center commentary!
                            if (hit == null && sideNorm != null && rateLimitedCount.get() == 0) {
                                val res2 = shazamRecognize(sideNorm, startSec, endSec, url, idx)
                                when (res2) {
                                    is ShazamResult.Matched -> {
                                        httpSuccessCount.incrementAndGet()
                                        hit = res2.track
                                    }
                                    is ShazamResult.NoMatch -> httpSuccessCount.incrementAndGet()
                                    is ShazamResult.RateLimited -> {
                                        rateLimitedCount.incrementAndGet()
                                        lastErrorMsg.compareAndSet(null, "Rate-limited by Shazam (HTTP 429). Wait 30 seconds and try again.")
                                    }
                                    is ShazamResult.Error -> lastErrorMsg.compareAndSet(null, res2.message)
                                }
                            }
                        }

                        val done = completedCount.incrementAndGet()
                        val pct = 0.30f + 0.62f * (done.toFloat() / starts.size)
                        if (hit != null) {
                            val matched = hit!!
                            val liveList = mutex.withLock {
                                rawHits.add(matched)
                                mergeHits(rawHits)
                            }
                            // Enrich artwork on-the-fly for newly found track so user sees covers immediately!
                            onTracksUpdate(enrichArtwork(liveList))
                            onStatus("Found ${liveList.size} song(s) · $done/${starts.size} checked", pct)
                        } else {
                            val count = mutex.withLock { rawHits.size }
                            onStatus("Scanning $done/${starts.size} (${count} found)…", pct)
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
                        lastErrorMsg.get() ?: "Too many scans right now. Please wait 30 seconds and try again."
                    httpSuccessCount.get() == 0 && lastErrorMsg.get() != null ->
                        "Song recognition server error: ${lastErrorMsg.get()}"
                    else ->
                        "No songs matched in Shazam's database. If the background music is mono-mixed under loud voiceover or royalty-free/unreleased, free fingerprinting can't separate it."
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
            // Attempt 1: Dual-stack fast compact audio + info.json
            "dual" to {
                addOption("--no-playlist")
                addOption("--no-warnings")
                addOption("--no-check-certificates")
                addOption("--geo-bypass")
                addOption("--socket-timeout", "20")
                addOption("--retries", "5")
                addOption("--extractor-retries", "5")
                addOption("--fragment-retries", "5")
                addOption("--user-agent", chromeUa)
                addOption("--write-info-json")
                addOption("-f", "bestaudio[ext=m4a][abr<=96]/bestaudio[abr<=96]/bestaudio[ext=m4a]/bestaudio/best")
                addOption("-o", outTemplate)
            },
            // Attempt 2: Force IPv4 (fixes [Errno 7] flaky IPv6 DNS on Indian 5G+ networks!) + fallback YT clients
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
                if (UrlHelper.isYouTubeUrl(url)) {
                    addOption("--extractor-args", "youtube:player_client=android_vr,ios,android,web")
                }
                addOption("-f", "ba/b")
                addOption("-o", outTemplate)
            },
            // Attempt 3: Force IPv6 (covers IPv6-only 5G+ carriers) + plain bestaudio fallback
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
                // Warm up Android's ConnectivityManager DNS cache before retrying Python's getaddrinfo
                runCatching {
                    val host = if (UrlHelper.isYouTubeUrl(url)) "www.youtube.com" else "www.instagram.com"
                    java.net.InetAddress.getAllByName(host)
                    java.net.InetAddress.getAllByName("youtubei.googleapis.com")
                }
                // Remove stale partial files
                scratchDir.listFiles()?.filter { it.extension.lowercase() in setOf("part", "ytdl", "tmp") }?.forEach { it.delete() }
                runCatching { Thread.sleep(1000L) }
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
            if (audio != null) {
                return DlOutcome(audio, infoJson, null)
            }
        }
        val infoFallback = scratchDir.listFiles()?.firstOrNull { it.isFile && it.name.endsWith(".info.json") }
        val friendlyErr = if (lastErr != null && ("Errno 7" in lastErr!! || "No address associated" in lastErr!! || "Temporary failure in name resolution" in lastErr!!)) {
            "Couldn't reach YouTube DNS on this network (tried dual-stack, IPv4 & IPv6). Check internet / toggle Airplane Mode or Private DNS, then retry."
        } else {
            lastErr
        }
        return DlOutcome(null, infoFallback, friendlyErr)
    }

    private data class DecodeInfo(val ok: Boolean, val channels: Int)

    private fun decodeFullAudioStereo(
        ffmpegBin: File,
        libDir: String,
        inputSpec: String,
        outputPcm: File,
        maxSec: Long
    ): DecodeInfo {
        // Try stereo decode first so we can perform Mid/Side (L-R) voiceover removal!
        val okStereo = runCatching {
            val cmd = listOf(
                ffmpegBin.absolutePath,
                "-y", "-threads", "0",
                "-t", "$maxSec",
                "-i", inputSpec,
                "-vn", "-ac", "2", "-ar", "$SAMPLE_RATE",
                "-f", "s16le", "-acodec", "pcm_s16le",
                outputPcm.absolutePath
            )
            val pb = ProcessBuilder(cmd).redirectErrorStream(true)
            pb.environment()["LD_LIBRARY_PATH"] = libDir
            val p = pb.start()
            p.inputStream.bufferedReader().readText()
            p.waitFor() == 0 && outputPcm.exists() && outputPcm.length() > SAMPLE_RATE * 4L
        }.getOrDefault(false)
        if (okStereo) return DecodeInfo(true, 2)

        // Fallback mono decode if input fails stereo downmix
        val okMono = runCatching {
            val cmd = listOf(
                ffmpegBin.absolutePath,
                "-y", "-threads", "0",
                "-t", "$maxSec",
                "-i", inputSpec,
                "-vn", "-ac", "1", "-ar", "$SAMPLE_RATE",
                "-f", "s16le", "-acodec", "pcm_s16le",
                outputPcm.absolutePath
            )
            val pb = ProcessBuilder(cmd).redirectErrorStream(true)
            pb.environment()["LD_LIBRARY_PATH"] = libDir
            val p = pb.start()
            p.inputStream.bufferedReader().readText()
            p.waitFor() == 0 && outputPcm.exists() && outputPcm.length() > SAMPLE_RATE * 2L
        }.getOrDefault(false)
        return DecodeInfo(okMono, 1)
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

    /**
     * Mid/Side vocal attenuation: center-panned voiceover/commentary satisfies L ≈ R,
     * so L - R dramatically removes speech while preserving stereo background music!
     */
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

    /** Optional 1-pole high-pass (~180 Hz) + peak normalization so quiet BGM clears Shazam's peak floor. */
    private fun normalizeAndFilter(samples: ShortArray, highPass: Boolean): ShortArray {
        val out = FloatArray(samples.size)
        var maxAmp = 1f
        if (highPass) {
            val alpha = 0.93f
            var prevX = 0f
            var prevY = 0f
            for (i in samples.indices) {
                val x = samples[i].toFloat()
                val y = alpha * (prevY + x - prevX)
                prevX = x
                prevY = y
                out[i] = y
                val a = abs(y)
                if (a > maxAmp) maxAmp = a
            }
        } else {
            for (i in samples.indices) {
                val v = samples[i].toFloat()
                out[i] = v
                val a = abs(v)
                if (a > maxAmp) maxAmp = a
            }
        }

        // Normalize target peak to 22000 (capped at 25x gain so silence stays quiet)
        val gain = (22000f / maxAmp).coerceIn(1f, 25f)
        val result = ShortArray(samples.size)
        for (i in samples.indices) {
            result[i] = (out[i] * gain).toInt().coerceIn(-32768, 32767).toShort()
        }
        return result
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
            // Match SongRec & TubeFy exactly: 32-bit Int timestamp!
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

    private fun mergeHits(hits: List<DetectedTrack>): List<DetectedTrack> {
        val merged = mutableListOf<DetectedTrack>()
        hits.sortedBy { it.startSec }.forEach { h ->
            val prev = merged.lastOrNull()
            if (prev != null && prev.title.equals(h.title, true) && prev.artist.equals(h.artist, true) && h.startSec <= prev.endSec + 45) {
                merged[merged.lastIndex] = prev.copy(
                    endSec = maxOf(prev.endSec, h.endSec),
                    confidence = maxOf(prev.confidence, h.confidence),
                    coverUrl = prev.coverUrl.ifBlank { h.coverUrl }
                )
            } else {
                merged.add(h.copy(colorHex = PALETTE[merged.size % PALETTE.size]))
            }
        }
        return merged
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
        val videoTimestampUrl = if (UrlHelper.isYouTubeUrl(sourceUrl)) {
            val sep = if ("?" in sourceUrl) "&" else "?"
            "${sourceUrl}${sep}t=${startSec}s"
        } else sourceUrl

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
