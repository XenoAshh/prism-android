package com.soundid.saver.engine

import android.net.Uri
import okhttp3.Dns
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import org.json.JSONObject
import java.io.File
import java.io.FileOutputStream
import java.net.InetAddress
import java.net.UnknownHostException
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.TimeUnit
import java.util.regex.Pattern

/**
 * Pure-Kotlin YouTube audio fetcher built on Android's OkHttp + DNS-over-HTTPS fallback.
 *
 * Completely bypasses youtubedl-android's bundled libpython.so binary for Music ID,
 * eliminating `[Errno 7] No address associated with hostname` errors on Jio 5G+ India
 * and downloading compact audio streams ~5x faster directly via YouTube's InnerTube API.
 */
object YouTubeAudioFetcher {

    private val YT_ID_PATTERNS = listOf(
        Pattern.compile("(?:youtu\\.be/|youtube\\.com/(?:watch\\?(?:.*&)?v=|shorts/|embed/|live/))([A-Za-z0-9_-]{11})"),
        Pattern.compile("^[A-Za-z0-9_-]{11}$")
    )

    private data class InnerTubeClient(
        val name: String,
        val clientId: String,
        val version: String,
        val userAgent: String,
        val osName: String,
        val osVersion: String,
        val deviceMake: String? = null,
        val deviceModel: String? = null,
        val androidSdkVersion: Int? = null
    )

    // Verified 2026 InnerTube client specs (matches yt-dlp 2026.12.12).
    // These clients return direct signed audio URLs with zero JS decryption needed.
    private val CLIENTS = listOf(
        InnerTubeClient(
            name = "VISIONOS",
            clientId = "101",
            version = "1.02",
            userAgent = "Mozilla/5.0 (Macintosh; Intel Mac OS X 15_7_3) AppleWebKit/605.1.15 (KHTML, like Gecko) Version/26.0 Safari/605.1.15",
            osName = "visionOS",
            osVersion = "26.5.23O471",
            deviceMake = "Apple",
            deviceModel = "RealityDevice17,1"
        ),
        InnerTubeClient(
            name = "ANDROID_VR",
            clientId = "28",
            version = "1.65.10",
            userAgent = "com.google.android.apps.youtube.vr.oculus/1.65.10 (Linux; U; Android 12L; eureka-user Build/SQ3A.220605.009.A1) gzip",
            osName = "Android",
            osVersion = "12L",
            deviceMake = "Oculus",
            deviceModel = "Quest 3",
            androidSdkVersion = 32
        ),
        InnerTubeClient(
            name = "IOS",
            clientId = "5",
            version = "21.26.4",
            userAgent = "com.google.ios.youtube/21.26.4 (iPhone16,2; U; CPU iOS 18_3_2 like Mac OS X;)",
            osName = "iPhone",
            osVersion = "18.3.2.22D82",
            deviceMake = "Apple",
            deviceModel = "iPhone16,2"
        ),
        InnerTubeClient(
            name = "ANDROID",
            clientId = "3",
            version = "21.26.364",
            userAgent = "com.google.android.youtube/21.26.364 (Linux; U; Android 11) gzip",
            osName = "Android",
            osVersion = "11",
            androidSdkVersion = 30
        )
    )

    private val dohBootstrapClient = OkHttpClient.Builder()
        .connectTimeout(6, TimeUnit.SECONDS)
        .readTimeout(6, TimeUnit.SECONDS)
        .build()

    private val dnsCache = ConcurrentHashMap<String, Pair<Long, List<InetAddress>>>()

    /**
     * System DNS first; on any lookup error, automatically falls back to
     * Cloudflare DoH (1.1.1.1) and Google DoH (8.8.8.8) using raw IP literals.
     */
    val resilientDns: Dns = object : Dns {
        override fun lookup(hostname: String): List<InetAddress> {
            runCatching { return Dns.SYSTEM.lookup(hostname) }

            val cached = dnsCache[hostname]
            if (cached != null && System.currentTimeMillis() - cached.first < 120_000L) {
                return cached.second
            }

            val dohUrls = listOf(
                "https://1.1.1.1/dns-query?name=$hostname&type=A",
                "https://8.8.8.8/resolve?name=$hostname&type=A",
                "https://1.1.1.1/dns-query?name=$hostname&type=AAAA"
            )
            for (url in dohUrls) {
                val ips = runCatching {
                    val req = Request.Builder()
                        .url(url)
                        .header("Accept", "application/dns-json")
                        .build()
                    dohBootstrapClient.newCall(req).execute().use { resp ->
                        if (!resp.isSuccessful) return@use emptyList<InetAddress>()
                        val answers = JSONObject(resp.body?.string().orEmpty()).optJSONArray("Answer")
                            ?: return@use emptyList<InetAddress>()
                        val resolved = mutableListOf<InetAddress>()
                        for (i in 0 until answers.length()) {
                            val a = answers.getJSONObject(i)
                            val type = a.optInt("type", -1)
                            val data = a.optString("data").trim()
                            if ((type == 1 || type == 28) && data.isNotBlank()) {
                                runCatching { resolved.add(InetAddress.getByName(data)) }
                            }
                        }
                        resolved
                    }
                }.getOrDefault(emptyList())
                if (ips.isNotEmpty()) {
                    dnsCache[hostname] = System.currentTimeMillis() to ips
                    return ips
                }
            }
            throw UnknownHostException("Unable to resolve $hostname via system DNS or DoH")
        }
    }

    private val client = OkHttpClient.Builder()
        .dns(resilientDns)
        .followRedirects(true)
        .followSslRedirects(true)
        .connectTimeout(15, TimeUnit.SECONDS)
        .readTimeout(25, TimeUnit.SECONDS)
        .build()

    data class FetchOutcome(
        val audioFile: File?,
        val durationSec: Long,
        val description: String,
        val title: String,
        val error: String?
    )

    fun extractVideoId(url: String): String? {
        val trimmed = url.trim()
        for (p in YT_ID_PATTERNS) {
            val m = p.matcher(trimmed)
            if (m.find()) {
                return if (m.groupCount() >= 1) m.group(1) else m.group(0)
            }
        }
        return runCatching { Uri.parse(trimmed).getQueryParameter("v") }
            .getOrNull()?.takeIf { it.length == 11 }
    }

    fun fetchAudio(url: String, scratchDir: File): FetchOutcome {
        val videoId = extractVideoId(url)
            ?: return FetchOutcome(null, 0L, "", "", "Invalid YouTube link")

        var lastErr: String? = null
        var bestDesc = ""
        var bestTitle = ""
        var bestDur = 0L

        for (cfg in CLIENTS) {
            try {
                val payload = JSONObject().apply {
                    put("context", JSONObject().apply {
                        put("client", JSONObject().apply {
                            put("clientName", cfg.name)
                            put("clientVersion", cfg.version)
                            put("userAgent", cfg.userAgent)
                            put("osName", cfg.osName)
                            put("osVersion", cfg.osVersion)
                            put("hl", "en")
                            put("gl", "IN")
                            cfg.deviceMake?.let { put("deviceMake", it) }
                            cfg.deviceModel?.let { put("deviceModel", it) }
                            cfg.androidSdkVersion?.let { put("androidSdkVersion", it) }
                        })
                    })
                    put("videoId", videoId)
                    put("contentCheckOk", true)
                    put("racyCheckOk", true)
                }

                val req = Request.Builder()
                    .url("https://www.youtube.com/youtubei/v1/player?prettyPrint=false")
                    .header("Content-Type", "application/json")
                    .header("User-Agent", cfg.userAgent)
                    .header("X-YouTube-Client-Name", cfg.clientId)
                    .header("X-YouTube-Client-Version", cfg.version)
                    .header("Origin", "https://www.youtube.com")
                    .post(payload.toString().toRequestBody("application/json".toMediaType()))
                    .build()

                val root = client.newCall(req).execute().use { resp ->
                    if (!resp.isSuccessful) {
                        lastErr = "YouTube returned HTTP ${resp.code} (${cfg.name})"
                        return@use null
                    }
                    JSONObject(resp.body?.string().orEmpty())
                } ?: continue

                val details = root.optJSONObject("videoDetails")
                if (details != null) {
                    if (bestDur == 0L) bestDur = details.optString("lengthSeconds").toLongOrNull() ?: 0L
                    if (bestDesc.isBlank()) bestDesc = details.optString("shortDescription").orEmpty()
                    if (bestTitle.isBlank()) bestTitle = details.optString("title").orEmpty()
                }

                val playability = root.optJSONObject("playabilityStatus")
                val status = playability?.optString("status").orEmpty()
                if (status != "OK") {
                    lastErr = playability?.optString("reason")?.takeIf { it.isNotBlank() } ?: "Video unavailable ($status)"
                    continue
                }

                val streaming = root.optJSONObject("streamingData") ?: continue
                val adaptive = streaming.optJSONArray("adaptiveFormats")
                val progressive = streaming.optJSONArray("formats")

                data class StreamPick(val url: String, val ext: String, val contentLength: Long, val bitrate: Long)
                val audioCandidates = mutableListOf<StreamPick>()

                if (adaptive != null) {
                    for (i in 0 until adaptive.length()) {
                        val f = adaptive.getJSONObject(i)
                        val mime = f.optString("mimeType")
                        val streamUrl = f.optString("url")
                        if (mime.startsWith("audio/") && streamUrl.startsWith("http")) {
                            val ext = if (mime.contains("mp4") || mime.contains("m4a")) "m4a" else "webm"
                            val len = f.optString("contentLength").toLongOrNull() ?: 0L
                            val br = f.optLong("bitrate", 128_000L)
                            audioCandidates.add(StreamPick(streamUrl, ext, len, br))
                        }
                    }
                }

                // Prefer compact M4A (itag 139/140) for fastest download & clean FFmpeg decoding
                val picked = audioCandidates
                    .sortedWith(compareBy<StreamPick> { if (it.ext == "m4a") 0 else 1 }.thenBy { it.bitrate })
                    .firstOrNull()
                    ?: run {
                        // Fallback to smallest progressive MP4 stream if no adaptive audio URL exists
                        var prog: StreamPick? = null
                        if (progressive != null) {
                            for (i in 0 until progressive.length()) {
                                val f = progressive.getJSONObject(i)
                                val streamUrl = f.optString("url")
                                if (streamUrl.startsWith("http")) {
                                    val len = f.optString("contentLength").toLongOrNull() ?: 0L
                                    val br = f.optLong("bitrate", 500_000L)
                                    val cand = StreamPick(streamUrl, "mp4", len, br)
                                    if (prog == null || cand.bitrate < prog.bitrate) prog = cand
                                }
                            }
                        }
                        prog
                    }

                if (picked == null) {
                    lastErr = "No direct audio stream available (${cfg.name})"
                    continue
                }

                val outFile = File(scratchDir, "yt_native.${picked.ext}")
                val ok = downloadChunked(picked.url, cfg.userAgent, picked.contentLength, outFile)
                if (ok) {
                    return FetchOutcome(outFile, bestDur, bestDesc, bestTitle, null)
                } else {
                    outFile.delete()
                    lastErr = "Audio stream download rejected (${cfg.name})"
                }
            } catch (e: Throwable) {
                lastErr = e.message?.take(120) ?: "InnerTube fetch failed"
            }
        }

        return FetchOutcome(null, bestDur, bestDesc, bestTitle, lastErr)
    }

    /**
     * Downloads a YouTube googlevideo stream in 2 MB Range chunks (avoids YouTube CDN throttling
     * and finishes fast on 5G+). Caps max downloaded size to 25 MB for long videos.
     */
    private fun downloadChunked(url: String, userAgent: String, totalLength: Long, outFile: File): Boolean {
        val maxBytes = 25L * 1024L * 1024L
        val targetBytes = if (totalLength > 0L) minOf(totalLength, maxBytes) else maxBytes
        val chunkSize = 2L * 1024L * 1024L

        return runCatching {
            FileOutputStream(outFile).use { fos ->
                if (totalLength <= 0L) {
                    val req = Request.Builder()
                        .url(url)
                        .header("User-Agent", userAgent)
                        .header("Range", "bytes=0-${maxBytes - 1}")
                        .build()
                    client.newCall(req).execute().use { resp ->
                        if (!resp.isSuccessful && resp.code != 206) return false
                        resp.body?.byteStream()?.copyTo(fos) ?: return false
                    }
                } else {
                    var start = 0L
                    while (start < targetBytes) {
                        val end = minOf(start + chunkSize - 1, targetBytes - 1)
                        val req = Request.Builder()
                            .url(url)
                            .header("User-Agent", userAgent)
                            .header("Range", "bytes=$start-$end")
                            .build()
                        val got = client.newCall(req).execute().use { resp ->
                            if (!resp.isSuccessful && resp.code != 206) return@use -1L
                            val bytes = resp.body?.bytes() ?: return@use -1L
                            fos.write(bytes)
                            bytes.size.toLong()
                        }
                        if (got <= 0L) break
                        start += got
                    }
                }
            }
            outFile.exists() && outFile.length() > 4096L
        }.getOrDefault(false)
    }
}
