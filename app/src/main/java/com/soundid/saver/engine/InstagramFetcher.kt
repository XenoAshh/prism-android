package com.soundid.saver.engine

import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import okhttp3.OkHttpClient
import okhttp3.Request
import org.json.JSONArray
import org.json.JSONObject
import java.util.concurrent.ConcurrentHashMap
import java.util.regex.Pattern

/**
 * Pure-Kotlin Instagram Reel/Post metadata & direct-MP4 resolver (Prism v3.5.0).
 *
 * Layered zero-login pipeline (no API keys, no retired GraphQL doc_ids):
 * 1. `n.zzinstagram.com` (Discordbot/2.0 UA) -> returns @username, caption, HD MP4 with audio
 *    (`eeinstagram.com/videos/<code>/1?audio=1`) + HD JPEG cover (`eeinstagram.com/images/<code>/1`).
 * 2. Official Instagram `/embed/captioned/` (`contextJSON`, `video_url`, `EmbeddedMediaImage`).
 * 3. Instagram page `<script type="application/json" data-sjs>` (`xig_polaris_media.if_not_gated_logged_out`,
 *    `video_versions`, `video_dash_manifest`, `image_versions2.candidates`).
 * 4. `kkinstagram.com/reel/<code>/` direct MP4 mirror fallback (verified via HTTP Range probe).
 *
 * Never caches entries with an empty `videoUrl`, so downloads always retry fresh if preview only got metadata.
 */
object InstagramFetcher {

    data class InstagramMedia(
        val shortcode: String,
        val title: String,
        val uploader: String,
        val thumbnailUrl: String,
        val videoUrl: String,
        val durationSec: Long,
        val backupVideoUrls: List<String> = emptyList()
    )

    private data class CachedEntry(val media: InstagramMedia, val fetchedAtMs: Long)

    private val cache = ConcurrentHashMap<String, CachedEntry>()
    private const val CACHE_TTL_MS = 5 * 60 * 1000L

    private val SHORTCODE_PATTERN = Pattern.compile(
        "instagram\\.com/(?:[A-Za-z0-9_.]+/)?(?:reel|reels|p|tv)/([A-Za-z0-9_-]{5,})"
    )

    private const val DISCORD_UA = "Discordbot/2.0; +https://discordapp.com"
    private const val DESKTOP_UA =
        "Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/131.0.0.0 Safari/537.36"
    private const val MOBILE_UA =
        "Mozilla/5.0 (Linux; Android 15; Pixel 8) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/131.0.0.0 Mobile Safari/537.36"

    fun extractShortcode(url: String): String? {
        val normalized = url.replace("/reels/", "/reel/", ignoreCase = true)
        val m = SHORTCODE_PATTERN.matcher(normalized)
        return if (m.find()) m.group(1) else null
    }

    fun fetch(http: OkHttpClient, url: String, forceRefresh: Boolean = false): InstagramMedia? {
        val code = extractShortcode(url) ?: run {
            val resolved = resolveRedirect(http, url)
            if (resolved != null) extractShortcode(resolved) else null
        } ?: return null

        if (!forceRefresh) {
            cache[code]?.let { cached ->
                if (cached.media.videoUrl.isNotBlank() && System.currentTimeMillis() - cached.fetchedAtMs < CACHE_TTL_MS) {
                    return cached.media
                }
            }
        }

        // Layer 1: Live-verified n.zzinstagram.com (Discordbot/2.0 -> fxig.seria.moe / eeinstagram)
        var best = fetchFromZzInstagram(http, code)

        // Layer 2: Official Instagram /embed/captioned/
        if (best == null || best.videoUrl.isBlank() || best.thumbnailUrl.isBlank()) {
            val fromEmbed = fetchFromEmbed(http, code)
            if (fromEmbed != null) {
                best = if (best != null) mergeMedia(best, fromEmbed) else fromEmbed
            }
        }

        // Layer 3: Instagram `<script type="application/json" data-sjs>` (2026 xig_polaris_media matrix)
        if (best == null || best.videoUrl.isBlank() || best.thumbnailUrl.isBlank()) {
            val fromPage = fetchFromWebPage(http, code)
            if (fromPage != null) {
                best = if (best != null) mergeMedia(best, fromPage) else fromPage
            }
        }

        // Layer 4: Live-probed kkinstagram (Discordbot UA redirects straight to fbcdn.net MP4!)
        // + eeinstagram direct video probe — strictly rejecting JPEG/HTML/redirect-loop responses!
        val candidatePool = linkedSetOf<String>()
        if (best?.videoUrl?.isNotBlank() == true) candidatePool.add(best!!.videoUrl)
        candidatePool.addAll(best?.backupVideoUrls.orEmpty())
        candidatePool.add("https://kkinstagram.com/reel/$code/")
        candidatePool.add("https://eeinstagram.com/videos/$code/1?audio=1")

        val verifiedUrls = mutableListOf<String>()
        for (cand in candidatePool) {
            val resolved = probeDirectVideoUrl(http, cand)
            if (resolved != null && resolved !in verifiedUrls) {
                verifiedUrls.add(resolved)
            }
        }

        if (verifiedUrls.isNotEmpty()) {
            val primary = verifiedUrls.first()
            val backups = verifiedUrls.drop(1)
            val thumb = best?.thumbnailUrl?.takeIf { it.isNotBlank() }
                ?: "https://eeinstagram.com/images/$code/1"
            val title = best?.title?.takeIf { !isGenericTitle(it) } ?: "Instagram Reel ($code)"
            val uploader = best?.uploader.orEmpty()
            best = InstagramMedia(
                shortcode = code,
                title = title,
                uploader = uploader,
                thumbnailUrl = thumb,
                videoUrl = primary,
                durationSec = best?.durationSec ?: 0L,
                backupVideoUrls = backups
            )
        } else if (best != null) {
            // Keep metadata (title/cover) for preview sheet, but clear unverified videoUrl so nothing corrupt gets saved!
            best = best!!.copy(videoUrl = "", backupVideoUrls = emptyList())
        }

        // Never cache a stub with empty videoUrl!
        if (best != null && best.videoUrl.isNotBlank()) {
            cache[code] = CachedEntry(best, System.currentTimeMillis())
        }
        return best
    }

    private fun fetchFromZzInstagram(http: OkHttpClient, code: String): InstagramMedia? {
        val urls = listOf(
            "https://n.zzinstagram.com/reel/$code/",
            "https://eeinstagram.com/reel/$code/",
            "https://zzinstagram.com/reel/$code/",
            "https://n.zzinstagram.com/p/$code/"
        )
        var bestTitle = ""
        var bestUploader = ""
        var bestThumb = ""
        val foundVideos = linkedSetOf<String>()

        for (u in urls) {
            val html = runCatching {
                val req = Request.Builder()
                    .url(u)
                    .header("User-Agent", DISCORD_UA)
                    .header("Accept", "text/html,application/xhtml+xml")
                    .build()
                http.newCall(req).execute().use { resp ->
                    if (!resp.isSuccessful) return@use null
                    val ct = resp.header("Content-Type").orEmpty().lowercase()
                    if (!ct.contains("html") && !ct.contains("text")) return@use null
                    resp.body?.string()?.takeIf { it.length > 200 }
                }
            }.getOrNull() ?: continue

            val baseHref = Regex("<base[^>]+href=[\"']([^\"']+)[\"']", RegexOption.IGNORE_CASE)
                .find(html)?.groupValues?.get(1)?.trim().orEmpty()
            val resolveBase = baseHref.ifBlank { u }

            val rawVideoUrl = extractMeta(html, "og:video:secure_url")
                .ifBlank { extractMeta(html, "og:video") }
                .ifBlank { extractMeta(html, "twitter:player:stream") }
            val videoW = extractMeta(html, "og:video:width").toIntOrNull()
                ?: extractMeta(html, "twitter:player:width").toIntOrNull() ?: -1
            val videoH = extractMeta(html, "og:video:height").toIntOrNull()
                ?: extractMeta(html, "twitter:player:height").toIntOrNull() ?: -1

            val rawThumbUrl = extractMeta(html, "og:image")
            val userRaw = extractMeta(html, "twitter:title")
                .ifBlank { extractMeta(html, "og:title") }
            val desc = extractMeta(html, "og:description")
                .ifBlank { extractMeta(html, "twitter:description") }

            val uploader = cleanHtmlText(userRaw).removePrefix("@").trim()
            val caption = cleanHtmlText(desc)
            if (bestUploader.isBlank() && uploader.isNotBlank()) bestUploader = uploader
            if (bestTitle.isBlank() && (caption.isNotBlank() || uploader.isNotBlank())) {
                val t = buildTitle(caption, uploader, code)
                if (!isGenericTitle(t)) bestTitle = t
            }
            if (bestThumb.isBlank() && rawThumbUrl.isNotBlank()) {
                val resolvedThumb = resolveRelativeUrl(resolveBase, cleanUrl(rawThumbUrl))
                if (resolvedThumb.startsWith("http")) bestThumb = resolvedThumb
            }

            if (rawVideoUrl.isNotBlank() && !(videoW == 0 && videoH == 0)) {
                val resolvedVideo = resolveRelativeUrl(resolveBase, cleanUrl(rawVideoUrl))
                if (resolvedVideo.startsWith("http")) foundVideos.add(resolvedVideo)
            }
            if (foundVideos.isNotEmpty() && bestThumb.isNotBlank() && bestTitle.isNotBlank()) break
        }

        if (foundVideos.isEmpty() && bestThumb.isBlank() && bestTitle.isBlank()) return null
        val thumb = bestThumb.ifBlank { "https://eeinstagram.com/images/$code/1" }
        val videos = foundVideos.toList()
        return InstagramMedia(
            shortcode = code,
            title = bestTitle.ifBlank { buildTitle("", bestUploader, code) },
            uploader = bestUploader,
            thumbnailUrl = thumb,
            videoUrl = videos.firstOrNull().orEmpty(),
            durationSec = 0L,
            backupVideoUrls = videos.drop(1)
        )
    }

    private fun resolveRelativeUrl(base: String, target: String): String {
        val cleaned = target.trim()
        if (cleaned.startsWith("http://") || cleaned.startsWith("https://")) return cleaned
        return runCatching {
            val baseUrl = base.toHttpUrlOrNull() ?: return cleaned
            baseUrl.resolve(cleaned)?.toString() ?: cleaned
        }.getOrDefault(cleaned)
    }

    private fun extractMeta(html: String, key: String): String {
        val esc = Regex.escape(key)
        return Regex("<meta[^>]+(?:property|name)=[\"']$esc[\"'][^>]+content=[\"']([^\"']+)[\"']", RegexOption.IGNORE_CASE)
            .find(html)?.groupValues?.get(1)?.trim()
            ?: Regex("<meta[^>]+content=[\"']([^\"']+)[\"'][^>]+(?:property|name)=[\"']$esc[\"']", RegexOption.IGNORE_CASE)
                .find(html)?.groupValues?.get(1)?.trim()
            ?: ""
    }

    /**
     * Probes a candidate URL with a tiny byte range and strictly verifies:
     * - No redirect loop (e.g., fxig.seria.moe 302 Location: &dl=1)
     * - Content-Type is NOT image/*, text/*, html, or json
     * - Actual leading bytes are valid media container magic (e.g., ftyp/EBML), NEVER JPEG/HTML!
     * Returns the final resolved HTTP URL if valid, or null otherwise.
     */
    private fun probeDirectVideoUrl(http: OkHttpClient, url: String): String? {
        if (!url.startsWith("http")) return null
        val uas = if (url.contains("kkinstagram.com", true) || url.contains("zzinstagram.com", true) || url.contains("fxig.seria.moe", true)) {
            listOf(DISCORD_UA, DESKTOP_UA)
        } else {
            listOf(DESKTOP_UA, DISCORD_UA)
        }
        for (ua in uas) {
            val okUrl = runCatching {
                val req = Request.Builder()
                    .url(url)
                    .header("User-Agent", ua)
                    .header("Range", "bytes=0-63")
                    .build()
                http.newCall(req).execute().use { resp ->
                    if (resp.code != 200 && resp.code != 206) return@use null
                    val ct = resp.header("Content-Type").orEmpty()
                    if (MediaValidator.rejectContentType(ct)) return@use null
                    val head = ByteArray(64)
                    val stream = resp.body?.byteStream() ?: return@use null
                    var totalRead = 0
                    while (totalRead < 32) {
                        val n = stream.read(head, totalRead, head.size - totalRead)
                        if (n <= 0) break
                        totalRead += n
                    }
                    if (!MediaValidator.isLikelyMediaMagic(head, totalRead)) return@use null
                    resp.request.url.toString()
                }
            }.getOrNull()
            if (okUrl != null) return okUrl
        }
        return null
    }

    private fun resolveRedirect(http: OkHttpClient, url: String): String? = runCatching {
        val req = Request.Builder()
            .url(url)
            .header("User-Agent", DESKTOP_UA)
            .build()
        http.newCall(req).execute().use { resp ->
            resp.request.url.toString()
        }
    }.getOrNull()

    private fun fetchFromEmbed(http: OkHttpClient, code: String): InstagramMedia? {
        val endpoints = listOf(
            "https://www.instagram.com/reel/$code/embed/captioned/",
            "https://www.instagram.com/p/$code/embed/captioned/"
        )
        for (ep in endpoints) {
            val html = getHtml(http, ep, DESKTOP_UA, "https://www.instagram.com/") ?: continue
            val parsed = parseEmbedHtml(code, html)
            if (parsed != null && (parsed.videoUrl.isNotBlank() || parsed.thumbnailUrl.isNotBlank())) {
                return parsed
            }
        }
        return null
    }

    private fun fetchFromWebPage(http: OkHttpClient, code: String): InstagramMedia? {
        val urls = listOf(
            "https://www.instagram.com/reel/$code/",
            "https://www.instagram.com/p/$code/"
        )
        for (u in urls) {
            val html = getHtml(http, u, DESKTOP_UA, "https://www.instagram.com/")
                ?: getHtml(http, u, MOBILE_UA, "https://www.instagram.com/")
                ?: continue
            val parsed = parseWebPageHtml(code, html)
            if (parsed != null && (parsed.videoUrl.isNotBlank() || parsed.thumbnailUrl.isNotBlank() || !isGenericTitle(parsed.title))) {
                return parsed
            }
        }
        return null
    }

    private fun getHtml(http: OkHttpClient, url: String, ua: String, referer: String): String? {
        return runCatching {
            val req = Request.Builder()
                .url(url)
                .header("User-Agent", ua)
                .header("Accept", "text/html,application/xhtml+xml,application/xml;q=0.9,*/*;q=0.8")
                .header("Accept-Language", "en-US,en;q=0.9")
                .header("Sec-Fetch-Dest", "document")
                .header("Sec-Fetch-Mode", "navigate")
                .header("Sec-Fetch-Site", "none")
                .header("Referer", referer)
                .build()
            http.newCall(req).execute().use { resp ->
                if (!resp.isSuccessful) return null
                resp.body?.string()?.takeIf { it.length > 500 }
            }
        }.getOrNull()
    }

    private fun parseEmbedHtml(code: String, html: String): InstagramMedia? {
        val unescaped = html
            .replace("\\/", "/")
            .replace("\\u0026", "&")
            .replace("\\u003C", "<")
            .replace("\\u003E", ">")
            .replace("&amp;", "&")

        var videoUrl = ""
        var thumbUrl = ""
        var uploader = ""
        var caption = ""
        var durationSec = 0L

        val ctxMatch = Regex("contextJSON\"\\s*:\\s*\"(.*?)\"\\s*[,}]").find(html)
        if (ctxMatch != null) {
            runCatching {
                val rawJson = decodeJsonString(ctxMatch.groupValues[1])
                val root = JSONObject(rawJson)
                val ctx = root.optJSONObject("context") ?: root
                val media = ctx.optJSONObject("media") ?: ctx.optJSONObject("shortcode_media")
                if (media != null) {
                    videoUrl = media.optString("video_url").ifBlank { findBestVideoVersion(media) }
                    thumbUrl = extractThumbChain(media)
                    durationSec = parseDurationSec(media)
                    uploader = media.optJSONObject("owner")?.optString("username").orEmpty()
                        .ifBlank { media.optJSONObject("user")?.optString("username").orEmpty() }
                    caption = extractCaption(media)
                }
            }
        }

        if (videoUrl.isBlank()) {
            videoUrl = Regex("\"video_url\"\\s*:\\s*\"(https?://[^\"]+)\"").find(unescaped)?.groupValues?.get(1).orEmpty()
                .ifBlank {
                    Regex("https?://[^\"'\\s<>\\\\]+\\.mp4(?:\\?[^\"'\\s<>\\\\]*)?", RegexOption.IGNORE_CASE)
                        .findAll(unescaped).map { it.value }
                        .firstOrNull { !it.contains("static.", true) && !it.contains("rsrc.php", true) }
                        .orEmpty()
                }
        }
        if (thumbUrl.isBlank()) {
            thumbUrl = Regex("<img[^>]+class=[\"'][^\"']*EmbeddedMediaImage[^\"']*[\"'][^>]+src=[\"'](https?://[^\"']+)[\"']", RegexOption.IGNORE_CASE)
                .find(unescaped)?.groupValues?.get(1)
                ?: Regex("\"display_url\"\\s*:\\s*\"(https?://[^\"]+)\"").find(unescaped)?.groupValues?.get(1)
                ?: ""
        }
        if (uploader.isBlank()) {
            uploader = Regex("<a[^>]+class=[\"'][^\"']*Username[^\"']*[\"'][^>]*>([^<]+)</a>", RegexOption.IGNORE_CASE)
                .find(html)?.groupValues?.get(1)?.trim()
                ?: Regex("class=[\"']CaptionUsername[\"'][^>]*>([^<]+)<", RegexOption.IGNORE_CASE)
                    .find(html)?.groupValues?.get(1)?.trim()
                ?: ""
        }
        if (caption.isBlank()) {
            val rawCap = Regex("<div[^>]+class=[\"'][^\"']*Caption[^\"']*[\"'][^>]*>(.*?)</div>", setOf(RegexOption.IGNORE_CASE, RegexOption.DOT_MATCHES_ALL))
                .find(html)?.groupValues?.get(1).orEmpty()
            caption = cleanHtmlText(rawCap)
        }

        val title = buildTitle(caption, uploader, code)
        if (videoUrl.isBlank() && thumbUrl.isBlank() && isGenericTitle(title)) return null
        return InstagramMedia(code, title, uploader, cleanUrl(thumbUrl), cleanUrl(videoUrl), durationSec)
    }

    private fun parseWebPageHtml(code: String, html: String): InstagramMedia? {
        var videoUrl = ""
        var thumbUrl = ""
        var uploader = ""
        var caption = ""
        var durationSec = 0L

        // Parse `<script type="application/json" data-sjs>` blocks (2026 xig_polaris_media.if_not_gated_logged_out!)
        val sjsRegex = Regex("<script[^>]+type=[\"']application/json[\"'][^>]*>(.*?)</script>", setOf(RegexOption.IGNORE_CASE, RegexOption.DOT_MATCHES_ALL))
        for (match in sjsRegex.findAll(html)) {
            val jsonText = match.groupValues[1]
            if (!jsonText.contains("video_versions") && !jsonText.contains("video_url") &&
                !jsonText.contains("xig_polaris_media") && !jsonText.contains("xdt_api__v1__media") &&
                !jsonText.contains("if_not_gated_logged_out")
            ) {
                continue
            }
            runCatching {
                val root = JSONObject(jsonText)
                val found = findMediaObjectRecursive(root)
                if (found != null) {
                    val m = found.optJSONObject("if_not_gated_logged_out") ?: found
                    if (videoUrl.isBlank()) videoUrl = m.optString("video_url").ifBlank { findBestVideoVersion(m) }
                    if (thumbUrl.isBlank()) thumbUrl = extractThumbChain(m)
                    if (durationSec == 0L) durationSec = parseDurationSec(m)
                    if (uploader.isBlank()) {
                        uploader = m.optJSONObject("user")?.optString("username").orEmpty()
                            .ifBlank { m.optJSONObject("owner")?.optString("username").orEmpty() }
                    }
                    if (caption.isBlank()) caption = extractCaption(m)
                }
            }
            if (videoUrl.isNotBlank() && thumbUrl.isNotBlank() && caption.isNotBlank()) break
        }

        val unescaped = html.replace("\\/", "/").replace("\\u0026", "&").replace("&amp;", "&")
        if (videoUrl.isBlank()) {
            videoUrl = extractMeta(unescaped, "og:video:secure_url")
                .ifBlank { extractMeta(unescaped, "og:video") }
                .ifBlank {
                    Regex("\"video_url\"\\s*:\\s*\"(https?://[^\"]+)\"").find(unescaped)?.groupValues?.get(1).orEmpty()
                }
        }
        if (thumbUrl.isBlank()) {
            thumbUrl = extractMeta(unescaped, "og:image")
        }
        if (caption.isBlank()) {
            val decoded = cleanHtmlText(extractMeta(html, "og:title"))
            if (!isGenericTitle(decoded)) caption = decoded
        }

        val title = buildTitle(caption, uploader, code)
        if (videoUrl.isBlank() && thumbUrl.isBlank() && isGenericTitle(title)) return null
        return InstagramMedia(code, title, uploader, cleanUrl(thumbUrl), cleanUrl(videoUrl), durationSec)
    }

    private fun findMediaObjectRecursive(node: Any?, depth: Int = 0): JSONObject? {
        if (node == null || depth > 24) return null
        when (node) {
            is JSONObject -> {
                if (node.has("if_not_gated_logged_out")) {
                    val inner = node.optJSONObject("if_not_gated_logged_out")
                    if (inner != null && (inner.has("video_versions") || inner.has("video_url") || inner.has("image_versions2"))) {
                        return inner
                    }
                }
                if (node.has("xig_polaris_media")) {
                    val xp = node.optJSONObject("xig_polaris_media")
                    if (xp != null) {
                        val inner = xp.optJSONObject("if_not_gated_logged_out") ?: xp
                        if (inner.has("video_versions") || inner.has("video_url") || inner.has("image_versions2")) {
                            return inner
                        }
                    }
                }
                if (node.has("video_versions") || node.has("video_url")) return node
                if (node.has("image_versions2") && (node.has("caption") || node.has("pk") || node.has("code"))) return node
                val keys = node.keys()
                while (keys.hasNext()) {
                    val k = keys.next()
                    val res = findMediaObjectRecursive(node.opt(k), depth + 1)
                    if (res != null) return res
                }
            }
            is JSONArray -> {
                for (i in 0 until minOf(node.length(), 40)) {
                    val res = findMediaObjectRecursive(node.opt(i), depth + 1)
                    if (res != null) return res
                }
            }
        }
        return null
    }

    private fun extractThumbChain(media: JSONObject): String {
        return media.optString("display_url").takeIf { it.startsWith("http") }
            ?: media.optString("display_uri").takeIf { it.startsWith("http") }
            ?: media.optString("thumbnail_src").takeIf { it.startsWith("http") }
            ?: media.optString("display_src").takeIf { it.startsWith("http") }
            ?: findBestImageVersion(media)
    }

    private fun parseDurationSec(media: JSONObject): Long {
        val vd = media.optDouble("video_duration", 0.0)
        if (vd > 0.0) return vd.toLong()
        val dash = media.optString("video_dash_manifest")
        val m = Regex("mediaPresentationDuration=\"PT(?:(\\d+)M)?([\\d.]+)S\"").find(dash)
        if (m != null) {
            val mins = m.groupValues[1].toLongOrNull() ?: 0L
            val secs = m.groupValues[2].toDoubleOrNull()?.toLong() ?: 0L
            return mins * 60L + secs
        }
        return 0L
    }

    private fun findBestVideoVersion(media: JSONObject): String {
        val arr = media.optJSONArray("video_versions") ?: return ""
        var bestUrl = ""
        var bestPixels = -1
        for (i in 0 until arr.length()) {
            val item = arr.optJSONObject(i) ?: continue
            val u = item.optString("url")
            if (u.startsWith("http")) {
                val pixels = item.optInt("width", 0) * item.optInt("height", 0)
                if (pixels >= bestPixels) {
                    bestPixels = pixels
                    bestUrl = u
                }
            }
        }
        return bestUrl
    }

    private fun findBestImageVersion(media: JSONObject): String {
        val cands = media.optJSONObject("image_versions2")?.optJSONArray("candidates") ?: return ""
        var bestUrl = ""
        var bestPixels = -1
        for (i in 0 until cands.length()) {
            val item = cands.optJSONObject(i) ?: continue
            val u = item.optString("url")
            if (u.startsWith("http")) {
                val pixels = item.optInt("width", 0) * item.optInt("height", 0)
                if (pixels >= bestPixels) {
                    bestPixels = pixels
                    bestUrl = u
                }
            }
        }
        return bestUrl
    }

    private fun extractCaption(media: JSONObject): String {
        val capObj = media.optJSONObject("caption")
        if (capObj != null) {
            val t = capObj.optString("text").trim()
            if (t.isNotBlank()) return t
        }
        val edges = media.optJSONObject("edge_media_to_caption")?.optJSONArray("edges")
        if (edges != null && edges.length() > 0) {
            val t = edges.optJSONObject(0)?.optJSONObject("node")?.optString("text")?.trim().orEmpty()
            if (t.isNotBlank()) return t
        }
        return media.optString("accessibility_caption").trim()
    }

    private fun buildTitle(caption: String, uploader: String, code: String): String {
        val cleanCap = caption.replace(Regex("\\s+"), " ").trim()
        return when {
            cleanCap.isNotBlank() && !isGenericTitle(cleanCap) -> cleanCap.take(90)
            uploader.isNotBlank() -> "@${uploader.removePrefix("@")} Reel"
            else -> "Instagram Reel ($code)"
        }
    }

    private fun mergeMedia(a: InstagramMedia, b: InstagramMedia): InstagramMedia {
        val useATitle = !isGenericTitle(a.title) && !a.title.startsWith("Instagram Reel (")
        return InstagramMedia(
            shortcode = a.shortcode,
            title = if (useATitle) a.title else b.title,
            uploader = a.uploader.ifBlank { b.uploader },
            thumbnailUrl = a.thumbnailUrl.ifBlank { b.thumbnailUrl },
            videoUrl = a.videoUrl.ifBlank { b.videoUrl },
            durationSec = if (a.durationSec > 0L) a.durationSec else b.durationSec,
            backupVideoUrls = (a.backupVideoUrls + b.backupVideoUrls).distinct()
        )
    }

    private fun decodeJsonString(escaped: String): String {
        return JSONObject("{\"s\":\"$escaped\"}").optString("s", escaped)
    }

    private fun cleanUrl(url: String): String {
        return url
            .replace("\\/", "/")
            .replace("\\u0026", "&")
            .replace("\\u0025", "%")
            .replace("&amp;", "&")
            .trim()
    }

    private fun cleanHtmlText(raw: String): String {
        return raw
            .replace(Regex("<[^>]+>"), " ")
            .replace("&amp;", "&")
            .replace("&#039;", "'")
            .replace("&#x27;", "'")
            .replace("&quot;", "\"")
            .replace("&lt;", "<")
            .replace("&gt;", ">")
            .replace(Regex("View all \\d+ comments.*", RegexOption.IGNORE_CASE), "")
            .replace(Regex("\\s+"), " ")
            .trim()
    }

    fun isGenericTitle(title: String?): Boolean {
        val t = title?.trim()?.lowercase().orEmpty()
        if (t.length < 3) return true
        return t in setOf(
            "instagram", "instagram video", "instagram reel", "tiktok", "tiktok video",
            "x", "twitter", "facebook", "reddit", "login", "sign in", "log in",
            "just a moment...", "just a moment", "attention required!", "web video"
        ) || t.startsWith("log in") || t.startsWith("sign in") || t.startsWith("welcome back")
    }
}
