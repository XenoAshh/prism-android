package com.soundid.saver.engine

import android.content.Context
import android.graphics.Bitmap
import android.media.MediaMetadataRetriever
import com.soundid.saver.data.MediaKind
import com.soundid.saver.data.SavedMediaItem
import java.io.File
import java.io.FileInputStream
import java.util.Locale

/**
 * Strict media integrity checker & metadata inspector for Prism v3.6.0.
 *
 * Prevents corrupt 0:00 gallery files (such as Instagram mirrors returning JPEG/HTML
 * under HTTP 200/206 or truncated streams) from ever being reported as "Saved".
 */
object MediaValidator {

    data class ValidationResult(
        val ok: Boolean,
        val durationMs: Long = 0L,
        val hasVideo: Boolean = false,
        val hasAudio: Boolean = false,
        val width: Int = 0,
        val height: Int = 0,
        val reason: String = ""
    )

    private val SUPPORTED_VIDEO_EXTS = setOf("mp4", "mkv", "webm", "mov", "m4v", "3gp")
    private val SUPPORTED_AUDIO_EXTS = setOf("mp3", "m4a", "aac", "ogg", "opus", "flac", "wav")

    fun rejectContentType(contentType: String?): Boolean {
        val ct = contentType?.lowercase(Locale.US)?.trim().orEmpty()
        if (ct.isEmpty()) return false
        return ct.startsWith("image/") ||
            ct.contains("text/html") ||
            ct.contains("text/plain") ||
            ct.contains("text/xml") ||
            ct.contains("application/json") ||
            ct.contains("application/xhtml")
    }

    fun isHtmlOrImageMagic(head: ByteArray, len: Int): Boolean {
        if (len < 4) return true
        val b0 = head[0].toInt() and 0xFF
        val b1 = head[1].toInt() and 0xFF
        val b2 = head[2].toInt() and 0xFF
        val b3 = head[3].toInt() and 0xFF

        // JPEG (FF D8 FF)
        if (b0 == 0xFF && b1 == 0xD8 && b2 == 0xFF) return true
        // PNG (89 50 4E 47)
        if (b0 == 0x89 && b1 == 0x50 && b2 == 0x4E && b3 == 0x47) return true
        // GIF8
        if (b0 == 0x47 && b1 == 0x49 && b2 == 0x46 && b3 == 0x38) return true
        // WebP (RIFF....WEBP)
        if (len >= 12 &&
            b0 == 0x52 && b1 == 0x49 && b2 == 0x46 && b3 == 0x46 &&
            head[8] == 'W'.code.toByte() && head[9] == 'E'.code.toByte() &&
            head[10] == 'B'.code.toByte() && head[11] == 'P'.code.toByte()
        ) return true

        // Text / HTML / JSON responses (skip leading whitespace/BOM)
        var i = 0
        while (i < len && (head[i] == ' '.code.toByte() || head[i] == '\n'.code.toByte() ||
                head[i] == '\r'.code.toByte() || head[i] == '\t'.code.toByte())
        ) i++
        if (i < len) {
            val prefix = String(head, i, (len - i).coerceAtMost(16), Charsets.ISO_8859_1).lowercase(Locale.US)
            if (prefix.startsWith("<!doc") ||
                prefix.startsWith("<html") ||
                prefix.startsWith("<?xml") ||
                prefix.startsWith("<head") ||
                prefix.startsWith("<script") ||
                prefix.startsWith("{") ||
                prefix.startsWith("[") ||
                prefix.startsWith("#extm3u")
            ) return true
        }
        return false
    }

    fun isLikelyMediaMagic(head: ByteArray, len: Int): Boolean {
        if (len < 4 || isHtmlOrImageMagic(head, len)) return false
        val b0 = head[0].toInt() and 0xFF
        val b1 = head[1].toInt() and 0xFF
        val b2 = head[2].toInt() and 0xFF
        val b3 = head[3].toInt() and 0xFF

        // MP4 / M4A / MOV box at bytes 4..7
        if (len >= 8) {
            val box = String(head, 4, 4, Charsets.ISO_8859_1)
            if (box == "ftyp" || box == "moov" || box == "wide" || box == "mdat" || box == "free" || box == "styp") {
                return true
            }
        }
        // WebM / Matroska EBML header (1A 45 DF A3)
        if (b0 == 0x1A && b1 == 0x45 && b2 == 0xDF && b3 == 0xA3) return true
        // MP3 ID3 tag
        if (b0 == 'I'.code && b1 == 'D'.code && b2 == '3'.code) return true
        // MPEG Audio frame sync (MP3 / ADTS AAC)
        if (b0 == 0xFF && (b1 and 0xE0) == 0xE0) return true
        // Ogg / Opus
        if (b0 == 'O'.code && b1 == 'g'.code && b2 == 'g'.code && b3 == 'S'.code) return true
        // FLAC
        if (b0 == 'f'.code && b1 == 'L'.code && b2 == 'a'.code && b3 == 'C'.code) return true
        // WAV (RIFF....WAVE)
        if (len >= 12 &&
            b0 == 0x52 && b1 == 0x49 && b2 == 0x46 && b3 == 0x46 &&
            head[8] == 'W'.code.toByte() && head[9] == 'A'.code.toByte() &&
            head[10] == 'V'.code.toByte() && head[11] == 'E'.code.toByte()
        ) return true
        // MPEG-TS sync byte
        if (b0 == 0x47 && (len < 189 || (head[188].toInt() and 0xFF) == 0x47)) return true

        return false
    }

    fun probeFileHeader(file: File): Pair<ByteArray, Int> {
        val buf = ByteArray(32)
        val n = runCatching {
            FileInputStream(file).use { it.read(buf) }
        }.getOrDefault(0)
        return buf to n.coerceAtLeast(0)
    }

    fun validateFile(file: File, expectedKind: MediaKind? = null): ValidationResult {
        if (!file.exists() || !file.isFile) {
            return ValidationResult(ok = false, reason = "File missing")
        }
        val size = file.length()
        if (size < 4096L) {
            return ValidationResult(ok = false, reason = "File too small ($size bytes)")
        }

        val (head, n) = probeFileHeader(file)
        if (isHtmlOrImageMagic(head, n)) {
            return ValidationResult(ok = false, reason = "Server returned an image or webpage instead of media")
        }
        if (!isLikelyMediaMagic(head, n)) {
            return ValidationResult(ok = false, reason = "Unrecognized or corrupt media header")
        }

        val mmr = MediaMetadataRetriever()
        return try {
            mmr.setDataSource(file.absolutePath)
            val durationMs = mmr.extractMetadata(MediaMetadataRetriever.METADATA_KEY_DURATION)?.toLongOrNull() ?: 0L
            val hasVideo = mmr.extractMetadata(MediaMetadataRetriever.METADATA_KEY_HAS_VIDEO).equals("yes", ignoreCase = true)
            val hasAudio = mmr.extractMetadata(MediaMetadataRetriever.METADATA_KEY_HAS_AUDIO).equals("yes", ignoreCase = true)
            val width = mmr.extractMetadata(MediaMetadataRetriever.METADATA_KEY_VIDEO_WIDTH)?.toIntOrNull() ?: 0
            val height = mmr.extractMetadata(MediaMetadataRetriever.METADATA_KEY_VIDEO_HEIGHT)?.toIntOrNull() ?: 0

            val ext = file.extension.lowercase(Locale.US)
            val validDuration = durationMs > 0L
            val kindOk = when (expectedKind) {
                MediaKind.VIDEO -> hasVideo || (width > 0 && height > 0)
                MediaKind.AUDIO -> hasAudio || (!hasVideo && validDuration)
                null -> hasVideo || hasAudio || validDuration
            }
            if (!validDuration) {
                ValidationResult(
                    ok = false,
                    durationMs = durationMs,
                    hasVideo = hasVideo,
                    hasAudio = hasAudio,
                    width = width,
                    height = height,
                    reason = "Media has 0:00 duration (missing index/moov atom)"
                )
            } else if (!kindOk) {
                ValidationResult(
                    ok = false,
                    durationMs = durationMs,
                    hasVideo = hasVideo,
                    hasAudio = hasAudio,
                    width = width,
                    height = height,
                    reason = if (expectedKind == MediaKind.VIDEO) "File contains no video track ($ext)" else "File contains no audio track ($ext)"
                )
            } else {
                ValidationResult(
                    ok = true,
                    durationMs = durationMs,
                    hasVideo = hasVideo,
                    hasAudio = hasAudio,
                    width = width,
                    height = height
                )
            }
        } catch (e: Exception) {
            ValidationResult(ok = false, reason = "Decoder rejected file: ${e.message?.take(60) ?: "invalid container"}")
        } finally {
            runCatching { mmr.release() }
        }
    }

    /**
     * Attempts a lossless faststart remux (`-c copy -movflags +faststart`) when a downloaded MP4/M4A
     * has a valid stream header but fails MediaMetadataRetriever (e.g., fragmented/broken moov).
     */
    fun repairFaststartIfNeeded(context: Context, file: File, expectedKind: MediaKind? = null): ValidationResult {
        val initial = validateFile(file, expectedKind)
        if (initial.ok) return initial

        val ext = file.extension.lowercase(Locale.US)
        if (ext !in setOf("mp4", "m4a", "mov", "mkv", "webm")) return initial

        val (head, n) = probeFileHeader(file)
        if (isHtmlOrImageMagic(head, n)) return initial

        val tmpOut = File(context.cacheDir, "repair_${System.currentTimeMillis()}.$ext")
        val args = mutableListOf("-y", "-i", file.absolutePath, "-c", "copy")
        if (ext in setOf("mp4", "m4a", "mov")) {
            args += listOf("-movflags", "+faststart")
        }
        args += tmpOut.absolutePath

        val ok = YouTubeStreamDownloader.runFfmpeg(context, args, tmpOut)
        if (!ok) {
            tmpOut.delete()
            return initial
        }
        val recheck = validateFile(tmpOut, expectedKind)
        if (recheck.ok) {
            runCatching {
                tmpOut.copyTo(file, overwrite = true)
            }
            tmpOut.delete()
            return validateFile(file, expectedKind)
        }
        tmpOut.delete()
        return initial
    }

    fun mimeTypeFor(file: File): String = when (file.extension.lowercase(Locale.US)) {
        "mp4", "m4v" -> "video/mp4"
        "mkv" -> "video/x-matroska"
        "webm" -> "video/webm"
        "mov" -> "video/quicktime"
        "3gp" -> "video/3gpp"
        "mp3" -> "audio/mpeg"
        "m4a" -> "audio/mp4"
        "aac" -> "audio/aac"
        "ogg", "opus" -> "audio/ogg"
        "flac" -> "audio/flac"
        "wav" -> "audio/wav"
        else -> "application/octet-stream"
    }

    fun isMediaFile(file: File): Boolean {
        if (!file.isFile) return false
        val ext = file.extension.lowercase(Locale.US)
        return ext in SUPPORTED_VIDEO_EXTS || ext in SUPPORTED_AUDIO_EXTS
    }

    fun inspectSavedFile(file: File): SavedMediaItem {
        val ext = file.extension.lowercase(Locale.US)
        val kind = if (ext in SUPPORTED_AUDIO_EXTS) MediaKind.AUDIO else MediaKind.VIDEO
        val check = validateFile(file, kind)
        return SavedMediaItem(
            file = file,
            name = file.nameWithoutExtension,
            kind = kind,
            sizeBytes = file.length(),
            durationMs = check.durationMs,
            width = check.width,
            height = check.height,
            mimeType = mimeTypeFor(file),
            lastModifiedMs = file.lastModified(),
            isCorrupt = !check.ok
        )
    }

    fun extractThumbnail(file: File, maxWidth: Int = 280): Bitmap? {
        if (!file.exists() || file.length() < 4096L) return null
        val ext = file.extension.lowercase(Locale.US)
        if (ext in SUPPORTED_AUDIO_EXTS) return null
        val mmr = MediaMetadataRetriever()
        return try {
            mmr.setDataSource(file.absolutePath)
            val durationMs = mmr.extractMetadata(MediaMetadataRetriever.METADATA_KEY_DURATION)?.toLongOrNull() ?: 0L
            val candidates = if (durationMs > 3000L) {
                listOf((durationMs * 150L), (durationMs * 350L), 1_000_000L)
            } else if (durationMs > 800L) {
                listOf(durationMs * 500L, 0L)
            } else {
                listOf(0L)
            }
            var chosen: Bitmap? = null
            for (timeUs in candidates) {
                val frame = mmr.getFrameAtTime(timeUs, MediaMetadataRetriever.OPTION_CLOSEST_SYNC) ?: continue
                if (chosen == null) chosen = frame
                if (!isMostlyBlack(frame)) {
                    if (chosen !== frame) chosen.recycle()
                    chosen = frame
                    break
                } else if (chosen !== frame) {
                    frame.recycle()
                }
            }
            val finalFrame = chosen ?: return null
            if (finalFrame.width > maxWidth && finalFrame.width > 0) {
                val ratio = maxWidth.toFloat() / finalFrame.width.toFloat()
                val h = (finalFrame.height * ratio).toInt().coerceAtLeast(1)
                val scaled = Bitmap.createScaledBitmap(finalFrame, maxWidth, h, true)
                if (scaled != finalFrame) finalFrame.recycle()
                scaled
            } else {
                finalFrame
            }
        } catch (_: Exception) {
            null
        } finally {
            runCatching { mmr.release() }
        }
    }

    private fun isMostlyBlack(bmp: Bitmap): Boolean {
        val w = bmp.width
        val h = bmp.height
        if (w < 8 || h < 8) return false
        var bright = 0
        var total = 0
        val stepX = (w / 8).coerceAtLeast(1)
        val stepY = (h / 8).coerceAtLeast(1)
        var y = stepY / 2
        while (y < h) {
            var x = stepX / 2
            while (x < w) {
                val c = bmp.getPixel(x, y)
                val lum = ((c shr 16) and 0xFF) * 3 + ((c shr 8) and 0xFF) * 6 + (c and 0xFF)
                if (lum > 180) bright++
                total++
                x += stepX
            }
            y += stepY
        }
        return total > 0 && bright.toFloat() / total.toFloat() < 0.12f
    }
}
