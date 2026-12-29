package com.soundid.saver.engine

import android.net.Uri
import java.util.regex.Pattern

object UrlHelper {
    private val URL_REGEX = Pattern.compile("(https?://[\\w\\-._~:/?#\\[\\]@!$&'()*+,;=%]+)")

    /** Extract the first clean HTTP/HTTPS URL from shared text (e.g. YouTube/Instagram share messages). */
    fun extractUrl(raw: String?): String? {
        if (raw.isNullOrBlank()) return null
        val matcher = URL_REGEX.matcher(raw.trim())
        return if (matcher.find()) matcher.group(1)?.trimEnd('.', ',', ')', ']') else null
    }

    /** Strictly allow only YouTube and Instagram URLs for the Music Recognition section. */
    fun isYouTubeUrl(url: String): Boolean {
        val host = runCatching { Uri.parse(url).host?.lowercase().orEmpty() }.getOrDefault("")
        return host == "youtu.be" || host.endsWith("youtube.com") || host.endsWith("youtube-nocookie.com")
    }

    fun isInstagramUrl(url: String): Boolean {
        val host = runCatching { Uri.parse(url).host?.lowercase().orEmpty() }.getOrDefault("")
        return host.endsWith("instagram.com") || host == "instagr.am"
    }

    /** Strictly allow only YouTube URLs for the Music Recognition section. */
    fun isSupportedForMusicId(url: String): Boolean = isYouTubeUrl(url)

    fun platformLabel(url: String): String = when {
        isYouTubeUrl(url) -> "YouTube"
        isInstagramUrl(url) -> "Instagram"
        url.contains("tiktok.com", true) -> "TikTok"
        url.contains("twitter.com", true) || url.contains("x.com", true) -> "X / Twitter"
        url.contains("facebook.com", true) || url.contains("fb.watch", true) -> "Facebook"
        url.contains("reddit.com", true) -> "Reddit"
        url.contains("vimeo.com", true) -> "Vimeo"
        url.contains("soundcloud.com", true) -> "SoundCloud"
        else -> "Web Video"
    }
}
