package com.soundid.saver.engine

import android.net.Uri
import okhttp3.Dns
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import org.json.JSONObject
import org.schabi.newpipe.extractor.NewPipe
import org.schabi.newpipe.extractor.ServiceList
import org.schabi.newpipe.extractor.downloader.Downloader
import org.schabi.newpipe.extractor.downloader.Request as NpRequest
import org.schabi.newpipe.extractor.downloader.Response as NpResponse
import org.schabi.newpipe.extractor.exceptions.ReCaptchaException
import org.schabi.newpipe.extractor.stream.StreamInfo
import java.io.File
import java.io.FileOutputStream
import java.net.InetAddress
import java.net.UnknownHostException
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.TimeUnit
import java.util.regex.Pattern

/**
 * Pure-Kotlin YouTube audio fetcher for Music ID (zero API keys, zero Python).
 *
 * Layer 1: NewPipeExtractor v0.27.2 (Rhino JS solves YouTube's signature & `n`-parameter natively,
 *          same engine powering NewPipe, TubeFy & LibreTube) backed by OkHttp + DoH (1.1.1.1 / 8.8.8.8).
 * Layer 2: Direct InnerTube clients (ANDROID_VR, IOS, ANDROID, VISIONOS) — reordered to avoid
 *          the late-2026 VISIONOS 403 regression (yt-dlp#18323).
 * Layer 3: HLS manifest URL fallback (`manifest.googlevideo.com/...m3u8`), which bypasses
 *          HTTP 403 errors on direct adaptive googlevideo URLs when passed to libffmpeg.so.
 */
object YouTubeAudioFetcher {

    private val YT_ID_PATTERNS = listOf(
        Pattern.compile("(?:youtu\\.be/|youtube\\.com/(?:watch\\?(?:.*&)?v=|shorts/|embed/|live/))([A-Za-z0-9_-]{11})"),
        Pattern.compile("^[A-Za-z0-9_-]{11}$")
    )

    internal const val WEB_UA =
        "Mozilla/5.0 (Windows NT 10.0; Win64; x64; rv:133.0) Gecko/20100101 Firefox/133.0"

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

    // ANDROID_VR / IOS / ANDROID first; VISIONOS last due to late-2026 HTTP 403 regression (yt-dlp#18323)
    private val CLIENTS = listOf(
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
        ),
        InnerTubeClient(
            name = "VISIONOS",
            clientId = "101",
            version = "1.02",
            userAgent = "Mozilla/5.0 (Macintosh; Intel Mac OS X 15_7_3) AppleWebKit/605.1.15 (KHTML, like Gecko) Version/26.0 Safari/605.1.15",
            osName = "visionOS",
            osVersion = "26.5.23O471",
            deviceMake = "Apple",
            deviceModel = "RealityDevice17,1"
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

    internal val client = OkHttpClient.Builder()
        .dns(resilientDns)
        .followRedirects(true)
        .followSslRedirects(true)
        .connectTimeout(15, TimeUnit.SECONDS)
        .readTimeout(25, TimeUnit.SECONDS)
        .build()

    @Volatile
    private var newPipeInitialized = false

    internal fun ensureNewPipe() {
        if (newPipeInitialized) return
        synchronized(this) {
            if (newPipeInitialized) return
            val downloader = object : Downloader() {
                override fun execute(request: NpRequest): NpResponse {
                    val body = request.dataToSend()?.toRequestBody()
                    val builder = Request.Builder()
                        .method(request.httpMethod(), body)
                        .url(request.url())
                        .header("User-Agent", WEB_UA)
                    request.headers().forEach { (name, values) ->
                        when {
                            values.size > 1 -> {
                                builder.removeHeader(name)
                                values.forEach { builder.addHeader(name, it) }
                            }
                            values.size == 1 -> builder.header(name, values[0])
                        }
                    }
                    client.newCall(builder.build()).execute().use { resp ->
                        if (resp.code == 429) {
                            throw ReCaptchaException("reCaptcha Challenge requested", request.url())
                        }
                        return NpResponse(
                            resp.code,
                            resp.message,
                            resp.headers.toMultimap(),
                            resp.body?.string(),
                            resp.request.url.toString()
                        )
                    }
                }
            }
            NewPipe.init(downloader)
            newPipeInitialized = true
        }
    }

    data class FetchOutcome(
        val audioFile: File?,
        val hlsUrl: String? = null,
        val durationSec: Long = 0L,
        val description: String = "",
        val title: String = "",
        val error: String? = null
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
            ?: return FetchOutcome(audioFile = null, error = "Invalid YouTube link")
        val watchUrl = "https://www.youtube.com/watch?v=$videoId"

        var lastErr: String? = null
        var bestDesc = ""
        var bestTitle = ""
        var bestDur = 0L
        var fallbackHls: String? = null

        // Layer 1: NewPipeExtractor v0.27.2 (solves JS signature & `n` challenge via Rhino!)
        runCatching {
            ensureNewPipe()
            val info = StreamInfo.getInfo(ServiceList.YouTube, watchUrl)
            if (bestDur == 0L) bestDur = info.duration.coerceAtLeast(0L)
            if (bestTitle.isBlank()) bestTitle = info.name.orEmpty()
            if (bestDesc.isBlank()) bestDesc = info.description?.content().orEmpty()
            if (fallbackHls.isNullOrBlank()) {
                fallbackHls = info.hlsUrl?.takeIf { it.startsWith("http") }
            }

            // Pick smallest audio stream (prefer M4A, then WebM/Opus) for fastest download
            val audioStreams = info.audioStreams
                .filter { !it.content.isNullOrBlank() && it.content.startsWith("http") }
                .sortedWith(
                    compareBy<org.schabi.newpipe.extractor.stream.AudioStream> {
                        if (it.format?.name?.contains("M4A", true) == true) 0 else 1
                    }.thenBy { it.averageBitrate.takeIf { br -> br > 0 } ?: 128 }
                )

            for (stream in audioStreams.take(3)) {
                val ext = if (stream.format?.suffix?.isNotBlank() == true) stream.format!!.suffix else "m4a"
                val outFile = File(scratchDir, "yt_newpipe.$ext")
                val ok = downloadChunked(stream.content, WEB_UA, 0L, outFile)
                if (ok) {
                    return FetchOutcome(outFile, fallbackHls, bestDur, bestDesc, bestTitle, null)
                }
                outFile.delete()
            }

            // Fallback to smallest progressive MP4 stream from NewPipe
            val prog = info.videoStreams
                .filter { !it.content.isNullOrBlank() && it.content.startsWith("http") }
                .minByOrNull { it.height.takeIf { h -> h > 0 } ?: 720 }
            if (prog != null) {
                val outFile = File(scratchDir, "yt_newpipe.mp4")
                if (downloadChunked(prog.content, WEB_UA, 0L, outFile)) {
                    return FetchOutcome(outFile, fallbackHls, bestDur, bestDesc, bestTitle, null)
                }
                outFile.delete()
            }

            if (!fallbackHls.isNullOrBlank()) {
                return FetchOutcome(null, fallbackHls, bestDur, bestDesc, bestTitle, null)
            }
        }.onFailure { e ->
            lastErr = e.message?.take(120) ?: "NewPipe extraction failed"
        }

        // Layer 2: Direct InnerTube clients (ANDROID_VR -> IOS -> ANDROID -> VISIONOS)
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
                val hls = streaming.optString("hlsManifestUrl").takeIf { it.startsWith("http") }
                if (fallbackHls.isNullOrBlank() && hls != null) fallbackHls = hls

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

                val picked = audioCandidates
                    .sortedWith(compareBy<StreamPick> { if (it.ext == "m4a") 0 else 1 }.thenBy { it.bitrate })
                    .firstOrNull()
                    ?: run {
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

                if (picked != null) {
                    val outFile = File(scratchDir, "yt_native.${picked.ext}")
                    if (downloadChunked(picked.url, cfg.userAgent, picked.contentLength, outFile)) {
                        return FetchOutcome(outFile, fallbackHls, bestDur, bestDesc, bestTitle, null)
                    }
                    outFile.delete()
                }
            } catch (e: Throwable) {
                lastErr = e.message?.take(120) ?: "InnerTube fetch failed"
            }
        }

        // Layer 3: If direct audio URLs all returned 403, return HLS manifest URL so libffmpeg.so streams it!
        return FetchOutcome(null, fallbackHls, bestDur, bestDesc, bestTitle, lastErr)
    }

    /**
     * Downloads a YouTube googlevideo stream cleanly (handles both HTTP 206 Range chunks and HTTP 200 full body),
     * validates real audio container magic bytes so HTML/error pages are rejected immediately,
     * and caps downloaded size to 25 MB for very long videos.
     */
    private fun downloadChunked(url: String, userAgent: String, totalLength: Long, outFile: File): Boolean {
        val maxBytes = 25L * 1024L * 1024L
        val chunkSize = 2L * 1024L * 1024L

        val ok = runCatching {
            FileOutputStream(outFile).use { fos ->
                var start = 0L
                var knownTotal = if (totalLength > 0L) minOf(totalLength, maxBytes) else maxBytes

                while (start < knownTotal && start < maxBytes) {
                    val end = minOf(start + chunkSize - 1, knownTotal - 1, maxBytes - 1)
                    val req = Request.Builder()
                        .url(url)
                        .header("User-Agent", userAgent)
                        .header("Range", "bytes=$start-$end")
                        .build()

                    val outcome = client.newCall(req).execute().use { resp ->
                        when (resp.code) {
                            416 -> Pair(-2L, true) // exact EOF
                            200 -> {
                                // Server ignored Range and returned the full body -> copy once & STOP!
                                val body = resp.body ?: return@use Pair(-1L, true)
                                val written = copyCapped(body.byteStream(), fos, maxBytes - start)
                                Pair(written, true)
                            }
                            206 -> {
                                val cr = resp.header("Content-Range").orEmpty()
                                val slashIdx = cr.lastIndexOf('/')
                                if (slashIdx >= 0) {
                                    cr.substring(slashIdx + 1).trim().toLongOrNull()?.let { tot ->
                                        if (tot > 0L) knownTotal = minOf(tot, maxBytes)
                                    }
                                }
                                val body = resp.body ?: return@use Pair(-1L, true)
                                val written = copyCapped(body.byteStream(), fos, maxBytes - start)
                                Pair(written, false)
                            }
                            else -> Pair(-1L, true)
                        }
                    }

                    val got = outcome.first
                    val stopNow = outcome.second
                    if (got == -2L) break
                    if (got < 0L) return@runCatching false
                    if (got == 0L) break
                    start += got
                    if (stopNow || (totalLength <= 0L && got < chunkSize && knownTotal == maxBytes)) break
                }
            }
            isValidAudioContainer(outFile)
        }.getOrDefault(false)

        if (ok) return true

        // Fallback: single plain GET (no Range header) in case CDN rejects Range requests
        outFile.delete()
        return runCatching {
            val req = Request.Builder()
                .url(url)
                .header("User-Agent", userAgent)
                .build()
            client.newCall(req).execute().use { resp ->
                if (!resp.isSuccessful) return@runCatching false
                val body = resp.body ?: return@runCatching false
                FileOutputStream(outFile).use { fos ->
                    copyCapped(body.byteStream(), fos, maxBytes)
                }
            }
            isValidAudioContainer(outFile)
        }.getOrDefault(false)
    }

    private fun copyCapped(input: java.io.InputStream, output: FileOutputStream, cap: Long): Long {
        val buf = ByteArray(16 * 1024)
        var total = 0L
        while (total < cap) {
            val want = minOf(buf.size.toLong(), cap - total).toInt()
            val n = input.read(buf, 0, want)
            if (n < 0) break
            output.write(buf, 0, n)
            total += n
        }
        return total
    }

    /** Rejects HTML error pages or empty/corrupt downloads before decoding. */
    private fun isValidAudioContainer(file: File): Boolean {
        if (!file.exists() || file.length() < 4096L) return false
        return runCatching {
            val head = ByteArray(32)
            val read = file.inputStream().use { it.read(head) }
            if (read < 12) return false
            val text = String(head, 0, read, Charsets.ISO_8859_1)
            // MP4 / M4A ("ftyp")
            if (text.contains("ftyp")) return true
            // WebM / Matroska (EBML header 1A 45 DF A3)
            if (head[0] == 0x1A.toByte() && head[1] == 0x45.toByte() && head[2] == 0xDF.toByte() && head[3] == 0xA3.toByte()) return true
            // Ogg ("OggS")
            if (text.startsWith("OggS")) return true
            // MP3 ("ID3" or MPEG frame sync 0xFF 0xE0+)
            if (text.startsWith("ID3")) return true
            if ((head[0].toInt() and 0xFF) == 0xFF && (head[1].toInt() and 0xE0) == 0xE0) return true
            // Reject obvious HTML/JSON error responses
            val trimmed = text.trimStart().lowercase()
            !(trimmed.startsWith("<") || trimmed.startsWith("{"))
        }.getOrDefault(false)
    }
}
