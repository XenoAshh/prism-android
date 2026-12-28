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
 * Music Recognition Engine — strictly YouTube & Instagram links only.
 * 1. Parses YouTube description & metadata tracklists for free.
 * 2. Extracts audio locally with yt-dlp and slices 15s overlapping chunks using FFmpeg (-threads 2).
 * 3. Sends small audio fingerprints to ACRCloud or AudD (configured in Settings).
 * 4. Merges consecutive duplicate matches into clean timestamp ranges and deletes temp chunks.
 */
object MusicRecognizer {

    private val client = OkHttpClient.Builder()
        .connectTimeout(20, TimeUnit.SECONDS)
        .readTimeout(25, TimeUnit.SECONDS)
        .build()

    private val PALETTE = longArrayOf(
        0xFFFFD12B,
        0xFF5EA8FF,
        0xFF2FD6B8,
        0xFFFF7A45,
        0xFFA29BFE,
        0xFFFF5F87
    )

    private val TS_PATTERN = Pattern.compile("^(?:[\\s\\-•*#\\[(]*)((?:\\d{1,2}:)?\\d{1,2}:\\d{2})(?:[\\])\\s\\-–—:|]+)(.{3,100})$")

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
            onStatus("Fetching video info…", 0.12f)
            val info = YoutubeDL.getInstance().getInfo(url)
            val duration = info.duration.toLong().coerceAtLeast(0L)
            val metaTracks = parseDescriptionTracks(info.description.orEmpty(), duration, url)

            val hasAcr = settings.acrHost.isNotBlank() && settings.acrAccessKey.isNotBlank() && settings.acrAccessSecret.isNotBlank()
            val hasAudD = settings.auddApiKey.isNotBlank()

            if (!hasAcr && !hasAudD) {
                // Free metadata-only path when user hasn't entered API keys yet
                return@withContext if (metaTracks.isNotEmpty()) {
                    onStatus("Found ${metaTracks.size} track(s) from description", 1f)
                    Result.success(metaTracks)
                } else {
                    Result.failure(
                        IllegalStateException("Add an ACRCloud or AudD API key in Settings → Music ID APIs to fingerprint background music.")
                    )
                }
            }

            onStatus("Extracting audio stream…", 0.30f)
            val audioFile = File(scratchDir, "source.m4a")
            val dlReq = YoutubeDLRequest(url).apply {
                addOption("--no-playlist")
                addOption("-f", "bestaudio[ext=m4a]/bestaudio")
                addOption("-o", audioFile.absolutePath)
            }
            YoutubeDL.getInstance().execute(dlReq)
            val downloaded = scratchDir.listFiles()?.firstOrNull { it.isFile && it.length() > 1000 }
                ?: return@withContext Result.success(metaTracks)

            val scanDur = if (duration > 0) minOf(duration, 600L) else 60L
            val chunkSec = 15L
            val stepSec = 12L
            val rawHits = mutableListOf<DetectedTrack>()

            var t = 0L
            var idx = 0
            val maxChunks = 16
            while (t < scanDur && idx < maxChunks) {
                val end = minOf(scanDur, t + chunkSec)
                val pct = 0.40f + 0.50f * (idx.toFloat() / maxChunks.toFloat())
                onStatus("Scanning ${formatSec(t)}–${formatSec(end)}…", pct)

                val chunkFile = File(scratchDir, "chunk_$idx.mp3")
                // Invoke bundled ffmpeg binary directly with -threads 2 to avoid phone heating
                val ffmpegBin = File(context.applicationInfo.nativeLibraryDir, "libffmpeg.so")
                if (ffmpegBin.exists()) {
                    val cmd = listOf(
                        ffmpegBin.absolutePath,
                        "-y", "-threads", "2",
                        "-ss", "$t", "-t", "${(end - t).coerceAtLeast(4)}",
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
                    val hit = if (hasAcr) {
                        recognizeAcrCloud(chunkFile, settings, t, end, url)
                    } else null
                    val finalHit = hit ?: if (hasAudD) recognizeAudD(chunkFile, settings.auddApiKey, t, end, url) else null
                    if (finalHit != null) rawHits.add(finalHit)
                    chunkFile.delete()
                }
                t += stepSec
                idx++
            }

            onStatus("Merging timestamps…", 0.95f)
            val merged = mergeHits(rawHits)
            val finalTracks = if (merged.isNotEmpty()) merged else metaTracks
            onStatus("Done · ${finalTracks.size} track(s)", 1f)
            Result.success(finalTracks)
        } catch (e: Throwable) {
            Result.failure(e)
        } finally {
            // Always clean scratch audio right away to save storage and stay lightweight
            scratchDir.deleteRecursively()
        }
    }

    private fun parseDescriptionTracks(description: String, duration: Long, sourceUrl: String): List<DetectedTrack> {
        val lines = mutableListOf<Pair<Long, String>>()
        for (raw in description.lineSequence()) {
            val m = TS_PATTERN.matcher(raw.trim())
            if (!m.find()) continue
            val sec = parseTs(m.group(1).orEmpty())
            val label = m.group(2).orEmpty().trim(' ', '-', '–', ':', '|')
            val low = label.lowercase()
            if (label.length < 3 || low in setOf("intro", "outro", "subscribe", "sponsor", "conclusion")) continue
            lines.add(sec to label)
        }
        if (lines.size < 2 && lines.none { it.second.contains(" - ") }) return emptyList()

        val sorted = lines.distinctBy { it.first }.sortedBy { it.first }
        return sorted.mapIndexed { idx, (sec, lbl) ->
            val (artist, title) = if (" - " in lbl) {
                val parts = lbl.split(" - ", limit = 2)
                parts[0].trim() to parts[1].trim()
            } else {
                "Description Tracklist" to lbl
            }
            val end = if (idx + 1 < sorted.size) sorted[idx + 1].first else maxOf(sec + 30, duration)
            buildTrack(title, artist, "", sec, end, 82, "YouTube Description", sourceUrl, idx)
        }
    }

    private fun recognizeAudD(chunk: File, apiKey: String, startSec: Long, endSec: Long, sourceUrl: String): DetectedTrack? {
        return runCatching {
            val body = MultipartBody.Builder()
                .setType(MultipartBody.FORM)
                .addFormDataPart("api_token", apiKey)
                .addFormDataPart("file", chunk.name, chunk.asRequestBody("audio/mpeg".toMediaType()))
                .build()
            val req = Request.Builder().url("https://api.audd.io/").post(body).build()
            client.newCall(req).execute().use { resp ->
                val res = JSONObject(resp.body?.string().orEmpty()).optJSONObject("result") ?: return null
                val title = res.optString("title").trim()
                if (title.isEmpty()) return null
                val artist = res.optString("artist").trim().ifEmpty { "Unknown Artist" }
                val album = res.optString("album").trim()
                buildTrack(title, artist, album, startSec, endSec, 90, "AudD", sourceUrl, startSec.toInt())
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
                val title = top.optString("title").trim()
                if (title.isEmpty()) return null
                val artistsArr = top.optJSONArray("artists")
                val artist = if (artistsArr != null && artistsArr.length() > 0) {
                    (0 until artistsArr.length()).joinToString(", ") { artistsArr.getJSONObject(it).optString("name") }
                } else "Unknown Artist"
                val album = top.optJSONObject("album")?.optString("name").orEmpty()
                val score = top.optInt("score", 86).coerceIn(40, 99)
                buildTrack(title, artist, album, startSec, endSec, score, "ACRCloud", sourceUrl, startSec.toInt())
            }
        }.getOrNull()
    }

    private fun mergeHits(hits: List<DetectedTrack>): List<DetectedTrack> {
        val merged = mutableListOf<DetectedTrack>()
        hits.sortedBy { it.startSec }.forEach { h ->
            val prev = merged.lastOrNull()
            if (prev != null && prev.title.equals(h.title, true) && prev.artist.equals(h.artist, true) && h.startSec <= prev.endSec + 12) {
                merged[merged.lastIndex] = prev.copy(
                    endSec = maxOf(prev.endSec, h.endSec),
                    confidence = maxOf(prev.confidence, h.confidence)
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
        startSec: Long,
        endSec: Long,
        confidence: Int,
        source: String,
        sourceUrl: String,
        colorIdx: Int
    ): DetectedTrack {
        val q = URLEncoder.encode("$title $artist", "UTF-8")
        val ytJump = if (UrlHelper.isYouTubeUrl(sourceUrl)) {
            val sep = if ("?" in sourceUrl) "&" else "?"
            "${sourceUrl}${sep}t=${startSec}s"
        } else "https://www.youtube.com/results?search_query=$q"
        return DetectedTrack(
            title = title,
            artist = artist,
            album = album,
            startSec = startSec,
            endSec = endSec,
            confidence = confidence,
            source = source,
            spotifyUrl = "https://open.spotify.com/search/$q",
            youtubeUrl = ytJump,
            appleUrl = "https://music.apple.com/search?term=$q",
            colorHex = PALETTE[colorIdx % PALETTE.size]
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
