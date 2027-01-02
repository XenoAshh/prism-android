package com.soundid.saver.engine

import android.annotation.SuppressLint
import android.content.Context
import android.net.Uri
import android.webkit.CookieManager
import android.webkit.WebResourceRequest
import android.webkit.WebResourceResponse
import android.webkit.WebSettings
import android.webkit.WebView
import android.webkit.WebViewClient
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.delay
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import java.util.Locale
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicLong

/**
 * Headless on-device WebView media sniffer (same pattern used by open-source Android
 * downloaders such as Pull and 1DM).
 *
 * Uses Android's real Chromium engine, JS runtime, device IP, and session cookies to
 * discover real .m3u8 / .mp4 / .mpd streams on JavaScript-heavy websites when OkHttp/yt-dlp
 * cannot parse the HTML directly.
 */
object WebViewMediaSniffer {

    data class SniffedMedia(
        val url: String,
        val headers: Map<String, String>,
        val isHls: Boolean,
        val score: Int
    )

    private val JUNK_PATTERNS = listOf(
        ".ts", ".m4s", ".jpg", ".jpeg", ".png", ".webp", ".gif", ".svg", ".ico",
        ".css", ".js", ".woff", ".woff2", ".ttf", ".vtt", ".srt",
        "favicon", "doubleclick", "googlesyndication", "google-analytics",
        "adsystem", "adservice", "telemetry", "analytics", "pixel", "beacon",
        "sprite", "storyboard", "thumbnail", "poster", "/static/", "rsrc.php"
    )

    private val VIDEO_EXT_REGEX = Regex("\\.(mp4|m3u8|mpd|webm|mov)(?:[/?#&]|$)", RegexOption.IGNORE_CASE)
    private val VIDEO_QUERY_REGEX = Regex("(mime=video|video%2Fmp4|video/mp4|playlist\\.m3u8|master\\.m3u8|\\.m3u8)", RegexOption.IGNORE_CASE)

    @SuppressLint("SetJavaScriptEnabled")
    suspend fun sniff(
        context: Context,
        pageUrl: String,
        timeoutMs: Long = 16_000L
    ): List<SniffedMedia> {
        val found = CopyOnWriteArrayList<SniffedMedia>()
        val seen = java.util.concurrent.ConcurrentHashMap.newKeySet<String>()
        val firstHitAt = AtomicLong(0L)
        val finished = AtomicBoolean(false)
        val doneSignal = CompletableDeferred<Unit>()

        val origin = runCatching {
            val u = Uri.parse(pageUrl)
            if (!u.scheme.isNullOrBlank() && !u.host.isNullOrBlank()) "${u.scheme}://${u.host}/" else ""
        }.getOrDefault("")

        var webView: WebView? = null
        try {
            withContext(Dispatchers.Main) {
                val wv = WebView(context.applicationContext)
                webView = wv

                val cm = CookieManager.getInstance()
                cm.setAcceptCookie(true)
                runCatching { cm.setAcceptThirdPartyCookies(wv, true) }

                val settings = wv.settings
                settings.javaScriptEnabled = true
                settings.domStorageEnabled = true
                settings.databaseEnabled = true
                settings.mediaPlaybackRequiresUserGesture = false
                settings.mixedContentMode = WebSettings.MIXED_CONTENT_ALWAYS_ALLOW
                settings.cacheMode = WebSettings.LOAD_DEFAULT
                settings.javaScriptCanOpenWindowsAutomatically = false
                settings.setSupportMultipleWindows(false)
                val defaultUa = settings.userAgentString.orEmpty()

                fun recordCandidate(rawUrl: String, reqHeaders: Map<String, String>? = null, bonus: Int = 0) {
                    val url = rawUrl.trim()
                    if (!url.startsWith("http", ignoreCase = true)) return
                    if (url.startsWith("blob:", ignoreCase = true)) return
                    val low = url.lowercase(Locale.US)
                    if (JUNK_PATTERNS.any { low.contains(it) }) return
                    if (!VIDEO_EXT_REGEX.containsMatchIn(low) && !VIDEO_QUERY_REGEX.containsMatchIn(low)) return
                    if (!seen.add(url)) return

                    val isHls = low.contains(".m3u8") || low.contains(".mpd")
                    var score = bonus
                    if (low.contains(".mp4")) score += 50
                    if (low.contains(".m3u8")) score += 45
                    if (low.contains("master")) score += 15
                    if (low.contains("1080")) score += 20
                    if (low.contains("720")) score += 14
                    if (low.contains("hd") || low.contains("high")) score += 8
                    if (low.contains("preview") || low.contains("trailer") || low.contains("sample")) score -= 25

                    val cookies = runCatching {
                        cm.getCookie(url).orEmpty().ifBlank { cm.getCookie(pageUrl).orEmpty() }
                    }.getOrDefault("")

                    val headers = linkedMapOf<String, String>()
                    val ua = reqHeaders?.get("User-Agent")?.takeIf { it.isNotBlank() } ?: defaultUa
                    if (ua.isNotBlank()) headers["User-Agent"] = ua
                    val ref = reqHeaders?.get("Referer")?.takeIf { it.isNotBlank() } ?: origin
                    if (ref.isNotBlank() && !low.contains("cdninstagram.com") && !low.contains("fbcdn.net")) {
                        headers["Referer"] = ref
                    }
                    if (origin.isNotBlank() && !low.contains("cdninstagram.com") && !low.contains("fbcdn.net")) {
                        headers["Origin"] = origin.trimEnd('/')
                    }
                    if (cookies.isNotBlank()) headers["Cookie"] = cookies

                    found.add(SniffedMedia(url = url, headers = headers, isHls = isHls, score = score))
                    firstHitAt.compareAndSet(0L, System.currentTimeMillis())
                }

                wv.webViewClient = object : WebViewClient() {
                    override fun shouldInterceptRequest(
                        view: WebView?,
                        request: WebResourceRequest?
                    ): WebResourceResponse? {
                        val u = request?.url?.toString().orEmpty()
                        if (u.isNotBlank()) {
                            recordCandidate(u, request?.requestHeaders)
                        }
                        return null
                    }

                    override fun onPageFinished(view: WebView?, url: String?) {
                        super.onPageFinished(view, url)
                        // Probe DOM video tags, performance resource entries & silently nudge lazy players
                        val probeJs = """
                            (function() {
                              var out = [];
                              try {
                                document.querySelectorAll('meta[property="og:video"],meta[property="og:video:secure_url"],meta[name="twitter:player:stream"]').forEach(function(m){
                                  if (m.content) out.push(m.content);
                                });
                                document.querySelectorAll('video, source').forEach(function(el){
                                  if (el.currentSrc) out.push(el.currentSrc);
                                  if (el.src) out.push(el.src);
                                  var ds = el.getAttribute('data-src');
                                  if (ds) out.push(ds);
                                  if (el.tagName === 'VIDEO') {
                                    try { el.muted = true; el.play().catch(function(){}); } catch(e){}
                                  }
                                });
                                if (window.performance && performance.getEntriesByType) {
                                  performance.getEntriesByType('resource').forEach(function(r){
                                    if (r.name && /\.(mp4|m3u8|mpd|webm)/i.test(r.name)) out.push(r.name);
                                  });
                                }
                              } catch(e){}
                              return JSON.stringify(out);
                            })();
                        """.trimIndent()
                        view?.evaluateJavascript(probeJs) { jsonStr ->
                            runCatching {
                                if (!jsonStr.isNullOrBlank() && jsonStr != "null") {
                                    val unquoted = org.json.JSONArray("[$jsonStr]").optString(0)
                                    val arr = org.json.JSONArray(unquoted)
                                    for (i in 0 until arr.length()) {
                                        val raw = arr.optString(i)
                                        if (raw.startsWith("http")) {
                                            recordCandidate(raw, bonus = 10)
                                        }
                                    }
                                }
                            }
                        }
                    }
                }

                // Give Chromium a virtual mobile viewport so responsive JS players initialize
                wv.layout(0, 0, 1080, 1920)
                wv.onResume()
                wv.resumeTimers()
                wv.loadUrl(pageUrl)
            }

            // Wait up to timeoutMs, stopping ~2.4s after the first hit so higher-res variants can arrive
            withTimeoutOrNull(timeoutMs) {
                while (!finished.get()) {
                    val hit = firstHitAt.get()
                    if (hit > 0L && System.currentTimeMillis() - hit >= 2_400L) {
                        doneSignal.complete(Unit)
                        break
                    }
                    delay(250L)
                }
            }
        } catch (_: Exception) {
            // Gracefully return whatever was collected before error
        } finally {
            finished.set(true)
            withContext(NonCancellable + Dispatchers.Main) {
                runCatching {
                    webView?.stopLoading()
                    webView?.loadUrl("about:blank")
                    webView?.clearHistory()
                    webView?.removeAllViews()
                    webView?.destroy()
                }
                webView = null
            }
        }

        return found.sortedByDescending { it.score }
    }
}
