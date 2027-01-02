package com.soundid.saver.engine

import android.content.Context
import android.media.MediaScannerConnection
import android.provider.MediaStore
import com.soundid.saver.data.MediaKind
import com.soundid.saver.data.SavedMediaItem
import com.soundid.saver.data.VaultEntry
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.security.MessageDigest
import java.security.SecureRandom
import java.util.Base64
import java.util.UUID

/**
 * Private Vault storage manager backed by Android app-private internal storage (`filesDir/prism_vault/`).
 *
 * Moving a file into Vault:
 * 1. Copies bytes into sandboxed internal storage (invisible to Gallery, Google Photos & other apps).
 * 2. Writes `.nomedia` guard + records original display name/metadata in `vault_index.json`.
 * 3. Deletes the public file from `Downloads/SoundID` and removes its row from `MediaStore` + triggers
 *    `MediaScannerConnection` so it disappears from Gallery immediately.
 *
 * Note: JunkCleaner only inspects `cacheDir` and `Downloads/SoundID`, so Vault files are never cleaned.
 */
object VaultManager {

    private const val VAULT_DIR_NAME = "prism_vault"
    private const val INDEX_FILE_NAME = "vault_index.json"

    private val _entries = MutableStateFlow<List<VaultEntry>>(emptyList())
    val entries = _entries.asStateFlow()

    private fun vaultDir(context: Context): File {
        return File(context.filesDir, VAULT_DIR_NAME).apply {
            if (!exists()) mkdirs()
            val noMedia = File(this, ".nomedia")
            if (!noMedia.exists()) runCatching { noMedia.createNewFile() }
        }
    }

    private fun indexFile(context: Context): File = File(vaultDir(context), INDEX_FILE_NAME)

    fun hashPin(pin: String): String {
        val salt = ByteArray(16)
        SecureRandom().nextBytes(salt)
        val digest = sha256(salt, pin)
        val b64 = Base64.getEncoder()
        return "${b64.encodeToString(salt)}:${b64.encodeToString(digest)}"
    }

    fun verifyPin(pin: String, storedHash: String): Boolean {
        if (storedHash.isBlank() || !storedHash.contains(':')) return false
        val parts = storedHash.split(':', limit = 2)
        return runCatching {
            val b64 = Base64.getDecoder()
            val salt = b64.decode(parts[0])
            val expected = b64.decode(parts[1])
            val actual = sha256(salt, pin)
            MessageDigest.isEqual(expected, actual)
        }.getOrDefault(false)
    }

    private fun sha256(salt: ByteArray, input: String): ByteArray {
        val md = MessageDigest.getInstance("SHA-256")
        md.update(salt)
        return md.digest(input.toByteArray(Charsets.UTF_8))
    }

    suspend fun refresh(context: Context) = withContext(Dispatchers.IO) {
        val loaded = readIndex(context)
            .filter { File(it.vaultPath).exists() }
            .sortedByDescending { it.movedAtMs }
        _entries.value = loaded
    }

    suspend fun moveToVault(context: Context, sourceFile: File): Result<VaultEntry> = withContext(Dispatchers.IO) {
        runCatching {
            if (!sourceFile.exists() || !sourceFile.isFile) {
                throw IllegalStateException("File not found")
            }
            val dir = vaultDir(context)
            val ext = sourceFile.extension.lowercase().ifBlank { "mp4" }
            val id = UUID.randomUUID().toString().replace("-", "").take(16)
            val dest = File(dir, "v_$id.$ext")

            // Copy & verify size before touching the original file
            val srcLen = sourceFile.length()
            sourceFile.inputStream().use { input ->
                dest.outputStream().use { output ->
                    input.copyTo(output, bufferSize = 64 * 1024)
                }
            }
            if (!dest.exists() || dest.length() != srcLen) {
                dest.delete()
                throw IllegalStateException("Failed to copy file securely into Vault")
            }

            val inspected = MediaValidator.inspectSavedFile(dest)
            val entry = VaultEntry(
                id = id,
                displayName = sourceFile.nameWithoutExtension,
                ext = ext,
                vaultPath = dest.absolutePath,
                originalPath = sourceFile.absolutePath,
                kind = inspected.kind,
                mimeType = inspected.mimeType,
                sizeBytes = dest.length(),
                durationMs = inspected.durationMs,
                width = inspected.width,
                height = inspected.height,
                movedAtMs = System.currentTimeMillis()
            )

            // Persist index first so the file is never orphaned
            val next = listOf(entry) + readIndex(context)
            writeIndex(context, next)

            // Delete public copy and evict from Android Gallery / MediaStore immediately
            val origPath = sourceFile.absolutePath
            sourceFile.delete()
            removeFromGallery(context, origPath)

            _entries.value = next.filter { File(it.vaultPath).exists() }.sortedByDescending { it.movedAtMs }
            entry
        }
    }

    suspend fun restoreFromVault(context: Context, entry: VaultEntry): Result<File> = withContext(Dispatchers.IO) {
        runCatching {
            val src = File(entry.vaultPath)
            if (!src.exists()) throw IllegalStateException("Vault file missing")
            val outDir = JunkCleaner.downloadDir()
            val safeName = entry.displayName.replace(Regex("[\\\\/:*?\"<>|\\p{Cntrl}]"), "_").trim().ifBlank { "restored_${entry.id}" }
            val dest = uniqueFile(outDir, safeName, entry.ext)

            val srcLen = src.length()
            src.inputStream().use { input ->
                dest.outputStream().use { output ->
                    input.copyTo(output, bufferSize = 64 * 1024)
                }
            }
            if (!dest.exists() || dest.length() != srcLen) {
                dest.delete()
                throw IllegalStateException("Could not restore file")
            }

            src.delete()
            val next = readIndex(context).filterNot { it.id == entry.id }
            writeIndex(context, next)
            _entries.value = next.filter { File(it.vaultPath).exists() }.sortedByDescending { it.movedAtMs }

            MediaScannerConnection.scanFile(
                context,
                arrayOf(dest.absolutePath),
                arrayOf(MediaValidator.mimeTypeFor(dest)),
                null
            )
            dest
        }
    }

    suspend fun deleteFromVault(context: Context, entry: VaultEntry): Boolean = withContext(Dispatchers.IO) {
        val ok = runCatching { File(entry.vaultPath).delete() }.getOrDefault(false)
        val next = readIndex(context).filterNot { it.id == entry.id }
        writeIndex(context, next)
        _entries.value = next.filter { File(it.vaultPath).exists() }.sortedByDescending { it.movedAtMs }
        ok
    }

    fun toSavedMediaItem(entry: VaultEntry): SavedMediaItem = SavedMediaItem(
        file = File(entry.vaultPath),
        name = entry.displayName,
        kind = entry.kind,
        sizeBytes = entry.sizeBytes,
        durationMs = entry.durationMs,
        width = entry.width,
        height = entry.height,
        mimeType = entry.mimeType,
        lastModifiedMs = entry.movedAtMs,
        isCorrupt = false
    )

    fun removeFromGallery(context: Context, path: String) {
        runCatching {
            @Suppress("DEPRECATION")
            context.contentResolver.delete(
                MediaStore.Files.getContentUri("external"),
                "${MediaStore.MediaColumns.DATA}=?",
                arrayOf(path)
            )
        }
        runCatching {
            MediaScannerConnection.scanFile(context, arrayOf(path), null, null)
        }
    }

    private fun readIndex(context: Context): List<VaultEntry> {
        val f = indexFile(context)
        if (!f.exists()) return emptyList()
        return runCatching {
            val arr = JSONArray(f.readText())
            buildList {
                for (i in 0 until arr.length()) {
                    val o = arr.optJSONObject(i) ?: continue
                    add(
                        VaultEntry(
                            id = o.optString("id"),
                            displayName = o.optString("displayName"),
                            ext = o.optString("ext", "mp4"),
                            vaultPath = o.optString("vaultPath"),
                            originalPath = o.optString("originalPath"),
                            kind = if (o.optString("kind") == "AUDIO") MediaKind.AUDIO else MediaKind.VIDEO,
                            mimeType = o.optString("mimeType", "video/mp4"),
                            sizeBytes = o.optLong("sizeBytes", 0L),
                            durationMs = o.optLong("durationMs", 0L),
                            width = o.optInt("width", 0),
                            height = o.optInt("height", 0),
                            movedAtMs = o.optLong("movedAtMs", 0L)
                        )
                    )
                }
            }
        }.getOrDefault(emptyList())
    }

    private fun writeIndex(context: Context, entries: List<VaultEntry>) {
        val arr = JSONArray()
        entries.forEach { e ->
            arr.put(
                JSONObject().apply {
                    put("id", e.id)
                    put("displayName", e.displayName)
                    put("ext", e.ext)
                    put("vaultPath", e.vaultPath)
                    put("originalPath", e.originalPath)
                    put("kind", e.kind.name)
                    put("mimeType", e.mimeType)
                    put("sizeBytes", e.sizeBytes)
                    put("durationMs", e.durationMs)
                    put("width", e.width)
                    put("height", e.height)
                    put("movedAtMs", e.movedAtMs)
                }
            )
        }
        runCatching { indexFile(context).writeText(arr.toString()) }
    }

    private fun uniqueFile(dir: File, base: String, ext: String): File {
        val candidate = File(dir, "$base.$ext")
        if (!candidate.exists()) return candidate
        for (i in 2..99) {
            val f = File(dir, "$base ($i).$ext")
            if (!f.exists()) return f
        }
        return File(dir, "${base}_${System.currentTimeMillis()}.$ext")
    }
}
