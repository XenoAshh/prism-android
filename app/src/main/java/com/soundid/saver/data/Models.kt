package com.soundid.saver.data

import java.io.File
import java.util.UUID

enum class MediaKind { AUDIO, VIDEO }

data class FormatOption(
    val id: String,
    val label: String,
    val subLabel: String,
    val kind: MediaKind,
    val ext: String,
    val ytDlpSelector: String,
    val audioBitrateK: Int? = null,
    val maxHeight: Int? = null,
    val estimatedBytes: Long = 0L,
    val isFastStreamCopy: Boolean = false
)

data class MediaPreview(
    val url: String,
    val title: String,
    val uploader: String,
    val durationSec: Long,
    val thumbnailUrl: String,
    val description: String = "",
    val quickOptions: List<FormatOption> = emptyList(),
    val allOptions: List<FormatOption> = emptyList()
)

enum class DownloadStatus { QUEUED, RUNNING, COMPLETED, FAILED, CANCELLED }

data class DownloadTask(
    val id: String = UUID.randomUUID().toString().take(8),
    val url: String,
    val title: String,
    val option: FormatOption,
    val thumbnailUrl: String = "",
    val status: DownloadStatus = DownloadStatus.QUEUED,
    val progress: Float = 0f,
    val statusLine: String = "Queued",
    val outputPath: String? = null,
    val error: String? = null,
    val createdAt: Long = System.currentTimeMillis()
)

data class DetectedTrack(
    val title: String,
    val artist: String,
    val album: String = "",
    val coverUrl: String = "",
    val startSec: Long,
    val endSec: Long,
    val confidence: Int,
    val source: String,
    val spotifyUrl: String,
    val youtubeSongUrl: String,      // Opens ORIGINAL song search on YouTube (NOT the video timeline)
    val videoTimestampUrl: String,   // Opens the source video at the exact timestamp
    val appleUrl: String,
    val colorHex: Long,
    val isUnknown: Boolean = false
)

data class MusicAppTarget(
    val packageName: String,
    val label: String
)

data class JunkFileEntry(
    val file: File,
    val displayName: String,
    val subtitle: String,
    val sizeBytes: Long,
    val selected: Boolean = true
)

data class JunkCategory(
    val id: String,
    val title: String,
    val items: List<JunkFileEntry>,
    val expanded: Boolean = false
) {
    val totalBytes: Long get() = items.sumOf { it.sizeBytes }
    val selectedBytes: Long get() = items.filter { it.selected }.sumOf { it.sizeBytes }
    val allSelected: Boolean get() = items.isNotEmpty() && items.all { it.selected }
}

data class SavedMediaItem(
    val file: File,
    val name: String,
    val kind: MediaKind,
    val sizeBytes: Long,
    val durationMs: Long,
    val width: Int,
    val height: Int,
    val mimeType: String,
    val lastModifiedMs: Long,
    val isCorrupt: Boolean
)

enum class VaultStorageMode(val key: String, val label: String) {
    VAULT_ONLY("vault_only", "Vault only (delete original)"),
    HIDE_ON_DEVICE("hide_on_device", "Hide on device (returns when removed)");

    companion object {
        fun fromKey(raw: String?): VaultStorageMode = entries.firstOrNull { it.key == raw } ?: VAULT_ONLY
    }
}

data class VaultEntry(
    val id: String,
    val displayName: String,
    val ext: String,
    val vaultPath: String,
    val originalPath: String,
    val kind: MediaKind,
    val mimeType: String,
    val sizeBytes: Long,
    val durationMs: Long,
    val width: Int,
    val height: Int,
    val movedAtMs: Long,
    val storageMode: VaultStorageMode = VaultStorageMode.VAULT_ONLY
)

fun formatBytes(bytes: Long): String {
    if (bytes <= 0L) return "0 B"
    val kb = 1024.0
    val mb = kb * 1024.0
    val gb = mb * 1024.0
    return when {
        bytes >= gb -> String.format("%.2f GB", bytes / gb)
        bytes >= mb -> String.format("%.1f MB", bytes / mb)
        bytes >= kb -> String.format("%.1f KB", bytes / kb)
        else -> "$bytes B"
    }
}

fun formatDuration(sec: Long): String {
    val s = sec.coerceAtLeast(0)
    val h = s / 3600
    val m = (s % 3600) / 60
    val r = s % 60
    return if (h > 0) String.format("%d:%02d:%02d", h, m, r) else String.format("%02d:%02d", m, r)
}
