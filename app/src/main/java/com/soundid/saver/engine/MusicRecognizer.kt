package com.soundid.saver.engine

import android.content.Context
import android.util.Base64
import com.soundid.saver.data.DetectedTrack
import com.soundid.saver.data.UserSettings
import com.yausername.youtubedl_android.YoutubeDL
import com.yausername.youtubedl_android.YoutubeDLRequest
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import org.json.JSONObject
import java.io.File
import java.net.URLEncoder
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.util.TimeZone
import java.util.UUID
import java.util.concurrent.TimeUnit
import java.util.regex.Pattern

/**
 * Online Zero-Key Music Recognition Engine (strictly YouTube & Instagram only).
 *
 * Uses pure-Kotlin Shazam-compatible constellation audio fingerprinting (ShazamSignature.kt,
 * ported from SongRec GPL-3.0 via TubeFy) so users get REAL song title, artist, album,
 * HD album cover, and exact timeline timestamps with ZERO API keys required!
 *
 * Extra accuracy boost for background music under commentary/gameplay:
 * - If a normal 11s chunk returns no match, automatically retries with stereo center-channel
 *   vocal attenuation (stereotools=mlev=0.28:slev=1.35) to pull background music forward.
 * - Falls back to strict music-only description credits + free iTunes HD artwork lookup.
 */
object MusicRecognizer {

    private val client = OkHttpClient.Builder()
        .connectTimeout(18, TimeUnit.SECONDS)
        .readTimeout(22, TimeUnit.SECONDS)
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

    suspend fun scan(
        context: Context,
        url: String,
        settings: UserSettings,
        onStatus: (String, Float) -> Unit
    ): Result<List<DetectedTrack>> = withContext(Dispatchers.IO) {
        if (!UrlHelper.isSupportedForMusicId(url)) {
            return@withContext Result.failure(
                IllegalArgumentException("Music ID supports YouTube and Instagram links only.")
            )
        }

        val scratchDir = File(context.cacheDir, "music_scan_${System.currentTimeMillis()}").apply { mkdirs() }
        try {
            onStatus("Reading video info…", 0.08f)
            val info = YoutubeDL.getInstance().getInfo(url)
            val duration = info.duration.toLong().coerceAtLeast(0L)

            // Parse strict music-only metadata (raw JSON for track/artist/album)
            val metaTracks = mutableListOf<DetectedTrack>()
            runCatching {
                val jsonReq = YoutubeDLRequest(url).apply {
                    addOption("--no-playlist")
                    addOption("--skip-download")
                    addOption("--dump-single-json")
                }
                val rawOut = YoutubeDL.getInstance().execute(jsonReq).out
                if (rawOut.isNotBlank()) {
                    val obj = JSONObject(rawOut.trim())
                    val explicitTrack = obj.optString("track").trim().takeIf { it != "null" }.orEmpty()
                    val explicitArtist = obj.optString("artist").trim().takeIf { it != "null" }.orEmpty()
                    val explicitAlbum = obj.optString("album").trim().takeIf { it != "null" }.orEmpty()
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
                }
            }
            metaTracks.addAll(parseStrictMusicDescription(info.description.orEmpty(), duration, url))

            onStatus("Downloading audio track…", 0.18f)
            val audioFile = File(scratchDir, "source.m4a")
            val dlReq = YoutubeDLRequest(url).apply {
                addOption("--no-playlist")
                addOption("-f", "bestaudio[ext=m4a]/bestaudio/best")
                addOption("-o", audioFile.absolutePath)
            }
            runCatching { YoutubeDL.getInstance().execute(dlReq) }
            val downloaded = scratchDir.listFiles()?.firstOrNull { it.isFile && it.length() > 1500 }
                ?: if (metaTracks.isNotEmpty()) {
                    return@withContext Result.success(enrichArtwork(metaTracks))
                } else {
                    return@withContext Result.failure(
                        IllegalStateException("Could not download audio from this video. Please try another public YouTube or Instagram link.")
                    )
                }

            val ffmpegBin = File(context.applicationInfo.nativeLibraryDir, "libffmpeg.so")
            if (!ffmpegBin.exists()) {
                return@withContext if (metaTracks.isNotEmpty()) {
                    Result.success(enrichArtwork(metaTracks))
                } else {
                    Result.failure(IllegalStateException("Audio decoder not ready yet. Please reopen the app and try again."))
                }
            }

            // Scan across the video with 11-second windows (ideal length for Shazam constellation signature)
            val scanDur = if (duration > 0) minOf(duration, 720L) else 90L
            val windowSec = 11L
            val stepSec = when {
                scanDur <= 60L -> 12L
                scanDur <= 180L -> 18L
                scanDur <= 360L -> 24L
                else -> 32L
            }
            val starts = mutableListOf<Long>()
            var pos = 0L
            while (pos < scanDur && starts.size < 20) {
                starts.add(pos)
                pos += stepSec
            }
            if (starts.isEmpty()) starts.add(0L)

            val rawHits = mutableListOf<DetectedTrack>()
            val env = context.applicationInfo.nativeLibraryDir

            starts.forEachIndexed { idx, startSec ->
                val endSec = minOf(scanDur, startSec + windowSec)
                val pct = 0.24f + 0.62f * ((idx + 1).toFloat() / starts.size)
                onStatus("Identifying ${formatSec(startSec)}–${formatSec(endSec)} (${rawHits.size} found)…", pct)

                val pcmFile = File(scratchDir, "chunk_$idx.pcm")
                // Pass 1: clean mono 16 kHz PCM
                val ok1 = runFfmpegPcm(ffmpegBin, env, downloaded, pcmFile, startSec, (endSec - startSec).coerceAtLeast(5), boostBgm = false)
                var hit: DetectedTrack? = if (ok1) shazamRecognizePcm(pcmFile, startSec, endSec, url, idx) else null
                pcmFile.delete()

                // Pass 2: if no hit on pass 1, attenuate center-panned speech to isolate background music!
                if (hit == null && (endSec - startSec) >= 6) {
                    val pcmBgm = File(scratchDir, "chunk_bgm_$idx.pcm")
                    val ok2 = runFfmpegPcm(ffmpegBin, env, downloaded, pcmBgm, startSec, (endSec - startSec).coerceAtLeast(5), boostBgm = true)
                    if (ok2) hit = shazamRecognizePcm(pcmBgm, startSec, endSec, url, idx)
                    pcmBgm.delete()
                }

                if (hit != null) {
                    rawHits.add(hit)
                }

                // Gentle spacing so Shazam stays happy and phone stays cool
                if (idx < starts.lastIndex) {
                    Thread.sleep(280L)
                }
            }

            onStatus("Loading album covers…", 0.92f)
            val merged = mergeHits(rawHits)
            val chosen = when {
                merged.isNotEmpty() -> merged
                metaTracks.isNotEmpty() -> metaTracks
                else -> emptyList()
            }

            if (chosen.isEmpty()) {
                return@withContext Result.failure(
                    IllegalStateException("No background songs detected in this video — it may only contain voiceover or original game audio.")
                )
            }

            val enriched = enrichArtwork(chosen)
            onStatus("Found ${enriched.size} song(s)", 1f)
            Result.success(enriched)
        } catch (e: Throwable) {
            Result.failure(e)
        } finally {
            scratchDir.deleteRecursively()
        }
    }

    private fun runFfmpegPcm(
        ffmpegBin: File,
        libDir: String,
        input: File,
        outputPcm: File,
        startSec: Long,
        durSec: Long,
        boostBgm: Boolean
    ): Boolean {
        val cmd = mutableListOf(
            ffmpegBin.absolutePath,
            "-y", "-threads", "2",
            "-ss", "$startSec",
            "-t", "$durSec",
            "-i", input.absolutePath,
            "-vn"
        )
        if (boostBgm) {
            // Stereo mid/side reduction lowers voiceover & lifts background music stems
            cmd += listOf("-af", "stereotools=mlev=0.28:slev=1.35,highpass=f=85,lowpass=f=11000")
        } else {
            cmd += listOf("-af", "highpass=f=60,lowpass=f=12000")
        }
        cmd += listOf("-ac", "1", "-ar", "${ShazamSignature.SAMPLE_RATE}", "-f", "s16le", "-acodec", "pcm_s16le", outputPcm.absolutePath)

        return runCatching {
            val pb = ProcessBuilder(cmd).redirectErrorStream(true)
            pb.environment()["LD_LIBRARY_PATH"] = libDir
            val p = pb.start()
            p.inputStream.bufferedReader().readText()
            p.waitFor() == 0 && outputPcm.exists() && outputPcm.length() > 32_000L
        }.getOrDefault(false)
    }

    private fun shazamRecognizePcm(
        pcmFile: File,
        startSec: Long,
        endSec: Long,
        sourceUrl: String,
        colorIdx: Int
    ): DetectedTrack? {
        return runCatching {
            val bytes = pcmFile.readBytes()
            val sampleCount = bytes.size / 2
            if (sampleCount < ShazamSignature.SAMPLE_RATE * 3) return null
            val samples = ShortArray(sampleCount)
            ByteBuffer.wrap(bytes).order(ByteOrder.LITTLE_ENDIAN).asShortBuffer().get(samples)

            val signature = ShazamSignature.from(samples)
            val encodedSig = Base64.encodeToString(signature.encode(), Base64.NO_WRAP)
            val dataUri = ShazamSignature.DATA_URI_PREFIX + encodedSig
            val nowMs = System.currentTimeMillis()
            val sampleMs = samples.size * 1000L / ShazamSignature.SAMPLE_RATE

            val payload = JSONObject().apply {
                put("geolocation", JSONObject().apply {
                    put("altitude", 300)
                    put("latitude", 28.6139)
                    put("longitude", 77.2090)
                })
                put("signature", JSONObject().apply {
                    put("samplems", sampleMs)
                    put("timestamp", nowMs)
                    put("uri", dataUri)
                })
                put("timestamp", nowMs)
                put("timezone", TimeZone.getDefault().id)
            }

            val endpoint = "https://amp.shazam.com/discovery/v5/en/US/android/-/tag/" +
                "${UUID.randomUUID().toString().uppercase()}/${UUID.randomUUID()}" +
                "?sync=true&webv3=true&sampling=true&connected=&shazamapiversion=v3&sharehub=true&video=v3"

            val req = Request.Builder()
                .url(endpoint)
                .header("Content-Language", "en_US")
                .header("User-Agent", System.getProperty("http.agent") ?: "SoundID/2.1 Android")
                .post(payload.toString().toRequestBody("application/json".toMediaType()))
                .build()

            client.newCall(req).execute().use { resp ->
                if (!resp.isSuccessful) return null
                val root = JSONObject(resp.body?.string().orEmpty())
                val matches = root.optJSONArray("matches")
                val track = root.optJSONObject("track") ?: return null
                if (matches == null || matches.length() == 0) return null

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
            }
        }.getOrNull()
    }

    private fun enrichArtwork(tracks: List<DetectedTrack>): List<DetectedTrack> {
        return tracks.map { trk ->
            if (trk.coverUrl.isBlank() && !trk.isUnknown) {
                val art = fetchItunesArtwork(trk.title, trk.artist)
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
            if (prev != null && prev.title.equals(h.title, true) && prev.artist.equals(h.artist, true) && h.startSec <= prev.endSec + 36) {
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

    private fun parseTs(ts: String): Long {
        val parts = ts.split(":").mapNotNull { it.toLongOrNull() }
        return when (parts.size) {
            2 -> parts[0] * 60 + parts[1]
            3 -> parts[0] * 3600 + parts[1] * 60 + parts[2]
            else -> 0L
        }
    }

    private fun formatSec(sec: Long): String = String.format("%d:%02d", sec / 60, sec % 60)
}
