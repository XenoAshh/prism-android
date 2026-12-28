package com.soundid.saver.engine

import android.content.Context
import com.soundid.saver.data.DetectedTrack
import com.soundid.saver.data.UserSettings
import com.yausername.youtubedl_android.YoutubeDL
import com.yausername.youtubedl_android.YoutubeDLRequest
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.MultipartBody
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.asRequestBody
import org.json.JSONObject
import java.io.File
import java.net.URLEncoder
import java.util.Base64
import java.util.concurrent.TimeUnit
import java.util.regex.Pattern
import javax.crypto.Mac
import javax.crypto.spec.SecretKeySpec

/**
 * Upgraded Music Recognition Engine (strictly YouTube & Instagram only):
 * 1. Fingerprints REAL audio extracted locally via yt-dlp + bundled libffmpeg.so (-threads 2).
 *    Priority: ACRCloud -> AudD (user key) -> AudD free "test" mode (up to 4 spaced samples).
 * 2. Strict music-only metadata parser: rejects gameplay/video chapters like "Haven A site retake".
 * 3. Fetches real HD 600x600 album cover art via the free iTunes Search API when missing.
 * 4. Keeps DISTINCT links:
 *    - youtubeSongUrl -> searches the ORIGINAL song on YouTube
 *    - videoTimestampUrl -> jumps to the exact second in the source video
 *    - spotifyUrl -> searches Spotify / Spotify-alternative apps (Echo Music, Spotishit, etc.)
 */
object MusicRecognizer {

    private val client = OkHttpClient.Builder()
        .connectTimeout(20, TimeUnit.SECONDS)
        .readTimeout(25, TimeUnit.SECONDS)
        .build()

    private val PALETTE = longArrayOf(
        0xFF22D3EE, // Aquatic cyan
        0xFF38BDF8, // Sky aqua
        0xFF2DD4BF, // Deep sea teal
        0xFF60A5FA, // Ocean blue
        0xFF818CF8, // Twilight indigo
        0xFF34D399  // Bioluminescent mint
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
            onStatus("Reading video metadata…", 0.10f)
            val info = YoutubeDL.getInstance().getInfo(url)
            val duration = info.duration.toLong().coerceAtLeast(0L)

            // Fetch raw JSON for track/artist/album tags (not mapped on VideoInfo)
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
                                source = "Video Audio Tag",
                                sourceUrl = url,
                                colorIdx = 0
                            )
                        )
                    }
                }
            }
            metaTracks.addAll(parseStrictMusicDescription(info.description.orEmpty(), duration, url))

            val hasAcr = settings.acrHost.isNotBlank() && settings.acrAccessKey.isNotBlank() && settings.acrAccessSecret.isNotBlank()
            val hasAudD = settings.auddApiKey.isNotBlank()

            onStatus("Extracting audio stream…", 0.24f)
            val audioFile = File(scratchDir, "source.m4a")
            val dlReq = YoutubeDLRequest(url).apply {
                addOption("--no-playlist")
                addOption("-f", "bestaudio[ext=m4a]/bestaudio")
                addOption("-o", audioFile.absolutePath)
            }
            runCatching { YoutubeDL.getInstance().execute(dlReq) }
            val downloaded = scratchDir.listFiles()?.firstOrNull { it.isFile && it.length() > 1000 }

            val rawHits = mutableListOf<DetectedTrack>()
            if (downloaded != null) {
                val scanDur = if (duration > 0) minOf(duration, 600L) else 60L
                val chunkSec = 15L
                // If user has their own API key, scan thoroughly; otherwise sample 4 key windows with AudD free "test" mode
                val sampleStarts = if (hasAcr || hasAudD) {
                    val list = mutableListOf<Long>()
                    var t = 0L
                    while (t < scanDur && list.size < 16) {
                        list.add(t)
                        t += 12L
                    }
                    list
                } else {
                    if (scanDur <= 35L) listOf(0L)
                    else listOf(
                        (scanDur * 0.10).toLong(),
                        (scanDur * 0.35).toLong(),
                        (scanDur * 0.62).toLong(),
                        (scanDur * 0.85).toLong()
                    ).distinct()
                }

                sampleStarts.forEachIndexed { idx, t ->
                    val end = minOf(scanDur, t + chunkSec)
                    val pct = 0.36f + 0.46f * ((idx + 1).toFloat() / sampleStarts.size.coerceAtLeast(1))
                    onStatus("Listening ${formatSec(t)}–${formatSec(end)}…", pct)

                    val chunkFile = File(scratchDir, "chunk_$idx.mp3")
                    val ffmpegBin = File(context.applicationInfo.nativeLibraryDir, "libffmpeg.so")
                    if (ffmpegBin.exists()) {
                        val cmd = listOf(
                            ffmpegBin.absolutePath,
                            "-y", "-threads", "2",
                            "-ss", "$t", "-t", "${(end - t).coerceAtLeast(5)}",
                            "-i", downloaded.absolutePath,
                            "-ac", "1", "-ar", "44100", "-b:a", "64k",
                            chunkFile.absolutePath
                        )
                        runCatching {
                            val pb = ProcessBuilder(cmd).redirectErrorStream(true)
                            pb.environment()["LD_LIBRARY_PATH"] = context.applicationInfo.nativeLibraryDir
                            pb.start().waitFor()
                        }
                    } else {
                        downloaded.copyTo(chunkFile, overwrite = true)
                    }

                    if (chunkFile.exists() && chunkFile.length() > 500) {
                        var hit: DetectedTrack? = null
                        if (hasAcr) {
                            hit = recognizeAcrCloud(chunkFile, settings, t, end, url)
                        }
                        if (hit == null && hasAudD) {
                            hit = recognizeAudD(chunkFile, settings.auddApiKey, t, end, url, "AudD")
                        }
                        if (hit == null && !hasAcr && !hasAudD) {
                            hit = recognizeAudD(chunkFile, "test", t, end, url, "Audio Match")
                        }
                        if (hit != null) rawHits.add(hit)
                        chunkFile.delete()
                    }
                }
            }

            onStatus("Fetching album covers…", 0.90f)
            val merged = mergeHits(rawHits)
            val chosen = when {
                merged.isNotEmpty() -> merged
                metaTracks.isNotEmpty() -> metaTracks
                else -> emptyList()
            }

            // Enrich every track missing artwork using free iTunes Search API (zero API key needed!)
            val enriched = chosen.map { trk ->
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

            if (enriched.isEmpty()) {
                return@withContext Result.failure(
                    IllegalStateException(
                        if (!hasAcr && !hasAudD)
                            "No song matched via free scan. Add a free ACRCloud or AudD API key in Settings → Music ID APIs for deeper background music detection."
                        else
                            "No commercial song matched in this video's audio."
                    )
                )
            }

            onStatus("Found ${enriched.size} song(s)", 1f)
            Result.success(enriched)
        } catch (e: Throwable) {
            Result.failure(e)
        } finally {
            scratchDir.deleteRecursively()
        }
    }

    /**
     * Strict music-only description parser.
     * Rejects video/gameplay chapters (like "Haven A site retake") and only keeps genuine music credits.
     */
    private fun parseStrictMusicDescription(description: String, duration: Long, sourceUrl: String): List<DetectedTrack> {
        if (description.isBlank()) return emptyList()
        val lines = description.lines().map { it.trim() }.filter { it.isNotEmpty() }
        val results = mutableListOf<DetectedTrack>()
        var inMusicSection = false

        for (line in lines) {
            val low = line.lowercase()
            if (MUSIC_SECTION_HEADER.containsMatchIn(line) && line.length <= 65 && !TS_PATTERN.matcher(line).find()) {
                inMusicSection = true
                // Handle inline single-line credit like "Music: Artist - Song Title"
                val afterColon = line.substringAfter(":", "").trim()
                if (afterColon.length >= 4 && !NON_MUSIC_CHAPTER.containsMatchIn(afterColon)) {
                    parseSongPair(afterColon)?.let { (artist, title) ->
                        results.add(buildTrack(title, artist, "", "", 0L, duration.coerceAtLeast(30L), 84, "Music Credit", sourceUrl, results.size))
                    }
                }
                continue
            }

            // Explicit music emoji or prefix on a line
            val hasMusicMarker = line.startsWith("♪") || line.startsWith("🎵") || line.startsWith("🎶") ||
                low.startsWith("song:") || low.startsWith("track:") || low.startsWith("music:") || low.startsWith("bgm:")

            if (inMusicSection || hasMusicMarker) {
                val cleaned = line
                    .removePrefix("♪").removePrefix("🎵").removePrefix("🎶")
                    .replace(Regex("^(song|track|music|bgm)\\s*:\\s*", RegexOption.IGNORE_CASE), "")
                    .trim()

                // Stop music section on unrelated divider/link headings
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
                    val pair = parseSongPair(cleaned)
                    if (pair != null) {
                        results.add(buildTrack(pair.second, pair.first, "", "", 0L, duration.coerceAtLeast(30L), 80, "Music Credit", sourceUrl, results.size))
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

    private fun recognizeAudD(
        chunk: File,
        apiKey: String,
        startSec: Long,
        endSec: Long,
        sourceUrl: String,
        sourceLabel: String
    ): DetectedTrack? {
        return runCatching {
            val body = MultipartBody.Builder()
                .setType(MultipartBody.FORM)
                .addFormDataPart("api_token", apiKey)
                .addFormDataPart("return", "apple_music,spotify")
                .addFormDataPart("file", chunk.name, chunk.asRequestBody("audio/mpeg".toMediaType()))
                .build()
            val req = Request.Builder().url("https://api.audd.io/").post(body).build()
            client.newCall(req).execute().use { resp ->
                val res = JSONObject(resp.body?.string().orEmpty()).optJSONObject("result") ?: return null
                val title = res.optString("title").trim().ifEmpty { "Unknown Song" }
                val artist = res.optString("artist").trim().ifEmpty { "Unknown Artist" }
                val album = res.optString("album").trim()
                val spotifyImg = res.optJSONObject("spotify")
                    ?.optJSONObject("album")
                    ?.optJSONArray("images")
                    ?.optJSONObject(0)
                    ?.optString("url").orEmpty()
                val appleImg = res.optJSONObject("apple_music")
                    ?.optJSONObject("artwork")
                    ?.optString("url")
                    ?.replace("{w}", "600")
                    ?.replace("{h}", "600").orEmpty()
                val cover = spotifyImg.ifBlank { appleImg }
                val spUrl = res.optJSONObject("spotify")
                    ?.optJSONObject("external_urls")
                    ?.optString("spotify").orEmpty()
                val apUrl = res.optJSONObject("apple_music")?.optString("url").orEmpty()
                buildTrack(
                    title = title,
                    artist = artist,
                    album = album,
                    coverUrl = cover,
                    startSec = startSec,
                    endSec = endSec,
                    confidence = 92,
                    source = sourceLabel,
                    sourceUrl = sourceUrl,
                    colorIdx = startSec.toInt(),
                    overrideSpotify = spUrl,
                    overrideApple = apUrl
                )
            }
        }.getOrNull()
    }

    private fun recognizeAcrCloud(chunk: File, s: UserSettings, startSec: Long, endSec: Long, sourceUrl: String): DetectedTrack? {
        return runCatching {
            val host = s.acrHost.removePrefix("https://").removePrefix("http://").trimEnd('/')
            val timestamp = (System.currentTimeMillis() / 1000L).toString()
            val stringToSign = "POST\n/v1/identify\n${s.acrAccessKey}\naudio\n1\n$timestamp"
            val mac = Mac.getInstance("HmacSHA1")
            mac.init(SecretKeySpec(s.acrAccessSecret.toByteArray(Charsets.US_ASCII), "HmacSHA1"))
            val signature = Base64.getEncoder().encodeToString(mac.doFinal(stringToSign.toByteArray(Charsets.US_ASCII)))

            val body = MultipartBody.Builder()
                .setType(MultipartBody.FORM)
                .addFormDataPart("access_key", s.acrAccessKey)
                .addFormDataPart("sample_bytes", chunk.length().toString())
                .addFormDataPart("timestamp", timestamp)
                .addFormDataPart("signature", signature)
                .addFormDataPart("data_type", "audio")
                .addFormDataPart("signature_version", "1")
                .addFormDataPart("sample", chunk.name, chunk.asRequestBody("audio/mpeg".toMediaType()))
                .build()
            val req = Request.Builder().url("https://$host/v1/identify").post(body).build()
            client.newCall(req).execute().use { resp ->
                val music = JSONObject(resp.body?.string().orEmpty())
                    .optJSONObject("metadata")?.optJSONArray("music") ?: return null
                if (music.length() == 0) return null
                val top = music.getJSONObject(0)
                val title = top.optString("title").trim().ifEmpty { "Unknown Song" }
                val artistsArr = top.optJSONArray("artists")
                val artist = if (artistsArr != null && artistsArr.length() > 0) {
                    (0 until artistsArr.length()).joinToString(", ") { artistsArr.getJSONObject(it).optString("name") }
                } else "Unknown Artist"
                val album = top.optJSONObject("album")?.optString("name").orEmpty()
                val score = top.optInt("score", 88).coerceIn(40, 99)
                buildTrack(title, artist, album, "", startSec, endSec, score, "ACRCloud", sourceUrl, startSec.toInt())
            }
        }.getOrNull()
    }

    private fun mergeHits(hits: List<DetectedTrack>): List<DetectedTrack> {
        val merged = mutableListOf<DetectedTrack>()
        hits.sortedBy { it.startSec }.forEach { h ->
            val prev = merged.lastOrNull()
            if (prev != null && prev.title.equals(h.title, true) && prev.artist.equals(h.artist, true) && h.startSec <= prev.endSec + 18) {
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
        colorIdx: Int,
        overrideSpotify: String = "",
        overrideApple: String = ""
    ): DetectedTrack {
        val safeTitle = title.ifBlank { "Unknown Song" }
        val safeArtist = artist.ifBlank { "Unknown Artist" }
        val isUnknown = safeTitle.equals("Unknown Song", true)
        val qText = if (safeArtist.startsWith("Unknown", true)) safeTitle else "$safeTitle $safeArtist"
        val q = URLEncoder.encode(qText, "UTF-8")

        // DISTINCT URLs as requested:
        // YT button -> ORIGINAL song on YouTube
        val youtubeSongUrl = "https://www.youtube.com/results?search_query=$q"
        // Timeline pill -> EXACT start timestamp in source video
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
            spotifyUrl = overrideSpotify.ifBlank { "https://open.spotify.com/search/$q" },
            youtubeSongUrl = youtubeSongUrl,
            videoTimestampUrl = videoTimestampUrl,
            appleUrl = overrideApple.ifBlank { "https://music.apple.com/search?term=$q" },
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
