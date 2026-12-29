package com.soundid.saver.engine

import android.net.Uri
import okhttp3.OkHttpClient
import okhttp3.Request
import org.json.JSONArray
import org.json.JSONObject
import java.util.concurrent.ConcurrentHashMap
import java.util.regex.Pattern

/**
 * Pure-Kotlin Instagram Reel/Post metadata & direct-MP4 resolver (Prism v3.4.0).
 *
 * Uses Instagram's 2026 public endpoints (no login / no API keys / no retired doc_ids!):
 * 1. Page HTML `<script type="application/json" data-sjs>` payload (`xig_polaris_media`, `video_versions`, `image_versions2`)
 * 2. Official embed page `/p/<shortcode>/embed/captioned/` (`video_url`, `display_url`, `EmbeddedMediaImage`, caption)
 * 3. `og:title` / `og:image` / `og:video` meta tags fallback
 *
 * Backed by OkHttp BoringSSL + DoH (`resilientDns`) and caches resolved reels for 5 minutes
 * so tapping Download right after the share popup starts instantaneously!
 */
object InstagramFetcher {

    data class InstagramMedia(
        val shortcode: String,
        val title: String,
        val uploader: String,
        val thumbnailUrl: String,
        val videoUrl: String,
        val durationSec: Long
    )

    private data class CachedEntry(val media: InstagramMedia, val fetchedAtMs: Long)

    private val cache = ConcurrentHashMap<String, CachedEntry>()
    private const val CACHE_TTL_MS = 5 * 60 * 1000L

    private val SHORTCODE_PATTERN = Pattern.compile(
        "instagram\\.com/(?:[A-Za-z0-9_.]+/)?(?:reel|reels|p|tv)/([A-Za-z0-9_-]{5,})"
    )

    private const val DESKTOP_UA =
        "Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/131.0.0.0 Safari/537.36"

    private const val MOBILE_UA =
        "Mozilla/5.0 (Linux; Android 15; Pixel 8) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/131.0.0.0 Mobile Safari/537.36"

    fun extractShortcode(url: String): String? {
        val m = SHORTCODE_PATTERN.matcher(url)
        return if (m.find()) m.group(1) else null
    }

    fun fetch(http: OkHttpClient, url: String, forceRefresh: Boolean = false): InstagramMedia? {
        // Resolve instagr.am or share short links first if shortcode isn't directly visible
        val code = extractShortcode(url) ?: run {
            val resolved = resolveRedirect(http, url)
            if (resolved != null) extractShortcode(resolved) else null
        } ?: return null

        if (!forceRefresh) {
            cache[code]?.let { cached ->
                if (System.currentTimeMillis() - cached.fetchedAtMs < CACHE_TTL_MS) {
                    return cached.media
                }
            }
        }

        // Strategy 1: Embed captioned page (fast, clean, public on residential/mobile IPs!)
        val fromEmbed = fetchFromEmbed(http, code)
        if (fromEmbed != null && (fromEmbed.videoUrl.isNotBlank() || fromEmbed.thumbnailUrl.isNotBlank())) {
            val merged = if (fromEmbed.videoUrl.isBlank()) {
                val fromPage = fetchFromWebPage(http, code)
                if (fromPage != null) mergeMedia(fromEmbed, fromPage) else fromEmbed
            } else fromEmbed
            cache[code] = CachedEntry(merged, System.currentTimeMillis())
            return merged
        }

        // Strategy 2: Full web page `<script type="application/json" data-sjs>` JSON payload
        val fromPage = fetchFromWebPage(http, code)
        if (fromPage != null && (fromPage.videoUrl.isNotBlank() || fromPage.thumbnailUrl.isNotBlank() || !isGenericTitle(fromPage.title))) {
            cache[code] = CachedEntry(fromPage, System.currentTimeMillis())
            return fromPage
        }

        return fromEmbed ?: fromPage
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

        // 1. Embedded JSON `contextJSON` inside embed/captioned HTML (goldmine on mobile IPs!)
        val ctxMatch = Regex("contextJSON\"\\s*:\\s*\"(.*?)\"\\s*[,}]").find(html)
        if (ctxMatch != null) {
            runCatching {
                val rawJson = decodeJsonString(ctxMatch.groupValues[1])
                val root = JSONObject(rawJson)
                val ctx = root.optJSONObject("context") ?: root
                val media = ctx.optJSONObject("media") ?: ctx.optJSONObject("shortcode_media")
                if (media != null) {
                    videoUrl = media.optString("video_url").ifBlank { findBestVideoVersion(media) }
                    thumbUrl = media.optString("display_url").ifBlank { findBestImageVersion(media) }
                    durationSec = media.optDouble("video_duration", 0.0).toLong().coerceAtLeast(0L)
                    uploader = media.optJSONObject("owner")?.optString("username").orEmpty()
                    caption = extractCaption(media)
                }
            }
        }

        // 2. HTML fallback tags inside embed/captioned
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

        // 1. Parse `<script type="application/json" data-sjs>` blocks (Instagram's 2026 primary delivery!)
        val sjsRegex = Regex("<script[^>]+type=[\"']application/json[\"'][^>]*>(.*?)</script>", setOf(RegexOption.IGNORE_CASE, RegexOption.DOT_MATCHES_ALL))
        for (match in sjsRegex.findAll(html)) {
            val jsonText = match.groupValues[1]
            if (!jsonText.contains("video_versions") && !jsonText.contains("video_url") && !jsonText.contains("xig_polaris_media") && !jsonText.contains("xdt_api__v1__media")) {
                continue
            }
            runCatching {
                val root = JSONObject(jsonText)
                val found = findMediaObjectRecursive(root)
                if (found != null) {
                    if (videoUrl.isBlank()) videoUrl = found.optString("video_url").ifBlank { findBestVideoVersion(found) }
                    if (thumbUrl.isBlank()) thumbUrl = found.optString("display_url").ifBlank { findBestImageVersion(found) }
                    if (durationSec == 0L) durationSec = found.optDouble("video_duration", 0.0).toLong().coerceAtLeast(0L)
                    if (uploader.isBlank()) {
                        uploader = found.optJSONObject("user")?.optString("username").orEmpty()
                            .ifBlank { found.optJSONObject("owner")?.optString("username").orEmpty() }
                    }
                    if (caption.isBlank()) caption = extractCaption(found)
                }
            }
            if (videoUrl.isNotBlank() && thumbUrl.isNotBlank() && caption.isNotBlank()) break
        }

        // 2. Meta tags fallback (`og:image`, `og:title`, `og:video`)
        val unescaped = html.replace("\\/", "/").replace("\\u0026", "&").replace("&amp;", "&")
        if (videoUrl.isBlank()) {
            videoUrl = Regex("<meta[^>]+property=[\"']og:video(?::secure_url|:url)?[\"'][^>]+content=[\"'](https?://[^\"']+)[\"']", RegexOption.IGNORE_CASE)
                .find(unescaped)?.groupValues?.get(1).orEmpty()
                .ifBlank {
                    Regex("\"video_url\"\\s*:\\s*\"(https?://[^\"]+)\"").find(unescaped)?.groupValues?.get(1).orEmpty()
                }
        }
        if (thumbUrl.isBlank()) {
            thumbUrl = Regex("<meta[^>]+property=[\"']og:image[\"'][^>]+content=[\"'](https?://[^\"']+)[\"']", RegexOption.IGNORE_CASE)
                .find(unescaped)?.groupValues?.get(1).orEmpty()
        }
        if (caption.isBlank()) {
            val ogTitle = Regex("<meta[^>]+property=[\"']og:title[\"'][^>]+content=[\"']([^\"']+)[\"']", RegexOption.IGNORE_CASE)
                .find(html)?.groupValues?.get(1).orEmpty()
            val decoded = cleanHtmlText(ogTitle)
            if (!isGenericTitle(decoded)) caption = decoded
        }

        val title = buildTitle(caption, uploader, code)
        if (videoUrl.isBlank() && thumbUrl.isBlank() && isGenericTitle(title)) return null
        return InstagramMedia(code, title, uploader, cleanUrl(thumbUrl), cleanUrl(videoUrl), durationSec)
    }

    private fun findMediaObjectRecursive(node: Any?, depth: Int = 0): JSONObject? {
        if (node == null || depth > 14) return null
        when (node) {
            is JSONObject -> {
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
        return ""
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
        return InstagramMedia(
            shortcode = a.shortcode,
            title = if (!isGenericTitle(a.title) && !a.title.startsWith("Instagram Reel (")) a.title else b.title,
            uploader = a.uploader.ifBlank { b.uploader },
            thumbnailUrl = a.thumbnailUrl.ifBlank { b.thumbnailUrl },
            videoUrl = a.videoUrl.ifBlank { b.videoUrl },
            durationSec = if (a.durationSec > 0L) a.durationSec else b.durationSec
        )
    }

    private fun decodeJsonString(escaped: String): String {
        return JSONObject("{\"s\":\"$escaped\"}").optString("s", escaped)
    }

    private fun cleanUrl(url: String): String {
        return url.replace("\\/", "/").replace("\\u0026", "&").replace("&amp;", "&").trim()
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
