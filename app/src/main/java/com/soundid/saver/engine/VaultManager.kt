package com.soundid.saver.engine

import android.content.Context
import android.media.MediaScannerConnection
import android.provider.MediaStore
import com.soundid.saver.data.MediaKind
import com.soundid.saver.data.SavedMediaItem
import com.soundid.saver.data.VaultEntry
import com.soundid.saver.data.VaultStorageMode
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
 * Private Vault storage manager supporting two user-selectable modes:
 *
 * 1. `VAULT_ONLY` — Moves the file into Android's sandboxed app-private storage (`filesDir/prism_vault/`
 *    + `.nomedia`) and deletes the public copy from `Downloads/SoundID` & `MediaStore`. Only exists
 *    inside Prism's Vault (until you restore it back out to Downloads).
 * 2. `HIDE_ON_DEVICE` — Keeps the file on device storage inside a hidden dot-folder
 *    (`Downloads/SoundID/.vault/` + `.nomedia` + obfuscated filename) and evicts its `MediaStore` row
 *    so it disappears from Gallery & Photos. Taking it out of Vault instantly restores its original
 *    name back in `Downloads/SoundID/` and rescans it into Gallery.
 *
 * JunkCleaner explicitly skips `.vault/`, so hidden Vault files are never cleaned.
 */
object VaultManager {

    private const val VAULT_DIR_NAME = "prism_vault"
    private const val HIDDEN_DIR_NAME = ".vault"
    private const val INDEX_FILE_NAME = "vault_index.json"

    private val _entries = MutableStateFlow<List<VaultEntry>>(emptyList())
    val entries = _entries.asStateFlow()

    private fun internalVaultDir(context: Context): File {
        return File(context.filesDir, VAULT_DIR_NAME).apply {
            if (!exists()) mkdirs()
            val noMedia = File(this, ".nomedia")
            if (!noMedia.exists()) runCatching { noMedia.createNewFile() }
        }
    }

    private fun hiddenDeviceDir(): File {
        return File(JunkCleaner.downloadDir(), HIDDEN_DIR_NAME).apply {
            if (!exists()) mkdirs()
            val noMedia = File(this, ".nomedia")
            if (!noMedia.exists()) runCatching { noMedia.createNewFile() }
        }
    }

    private fun indexFile(context: Context): File = File(internalVaultDir(context), INDEX_FILE_NAME)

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

    suspend fun moveToVault(
        context: Context,
        sourceFile: File,
        mode: VaultStorageMode
    ): Result<VaultEntry> = withContext(Dispatchers.IO) {
        runCatching {
            if (!sourceFile.exists() || !sourceFile.isFile) {
                throw IllegalStateException("File not found")
            }
            val ext = sourceFile.extension.lowercase().ifBlank { "mp4" }
            val id = UUID.randomUUID().toString().replace("-", "").take(16)
            val srcLen = sourceFile.length()
            val origPath = sourceFile.absolutePath

            val (dest, actualMode) = if (mode == VaultStorageMode.HIDE_ON_DEVICE) {
                val hiddenDir = hiddenDeviceDir()
                val target = File(hiddenDir, ".pv_$id.$ext")
                // Try instant atomic rename on the same Downloads filesystem first; fallback to verified copy
                val moved = runCatching { sourceFile.renameTo(target) }.getOrDefault(false)
                if (!moved) {
                    copyVerified(sourceFile, target, srcLen)
                }
                target to VaultStorageMode.HIDE_ON_DEVICE
            } else {
                val dir = internalVaultDir(context)
                val target = File(dir, "v_$id.$ext")
                copyVerified(sourceFile, target, srcLen)
                target to VaultStorageMode.VAULT_ONLY
            }

            val inspected = MediaValidator.inspectSavedFile(dest)
            val entry = VaultEntry(
                id = id,
                displayName = sourceFile.nameWithoutExtension,
                ext = ext,
                vaultPath = dest.absolutePath,
                originalPath = origPath,
                kind = inspected.kind,
                mimeType = inspected.mimeType,
                sizeBytes = dest.length(),
                durationMs = inspected.durationMs,
                width = inspected.width,
                height = inspected.height,
                movedAtMs = System.currentTimeMillis(),
                storageMode = actualMode
            )

            // Persist index before removing original so no file is ever orphaned
            val next = listOf(entry) + readIndex(context)
            writeIndex(context, next)

            // Delete public copy (if still present after copy fallback) and remove from Gallery / MediaStore
            if (sourceFile.exists()) sourceFile.delete()
            removeFromGallery(context, origPath)
            if (actualMode == VaultStorageMode.HIDE_ON_DEVICE) {
                // Also ensure hidden target itself has no MediaStore entry
                removeFromGallery(context, dest.absolutePath)
            }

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

            val moved = if (entry.storageMode == VaultStorageMode.HIDE_ON_DEVICE) {
                runCatching { src.renameTo(dest) }.getOrDefault(false)
            } else false
            if (!moved) {
                copyVerified(src, dest, srcLen)
                src.delete()
            }

            val next = readIndex(context).filterNot { it.id == entry.id }
            writeIndex(context, next)
            _entries.value = next.filter { File(it.vaultPath).exists() }.sortedByDescending { it.movedAtMs }

            // Immediately rescan into Android Gallery so the restored file reappears right away
            MediaScannerConnection.scanFile(
                context,
                arrayOf(dest.absolutePath),
                arrayOf(MediaValidator.mimeTypeFor(dest)),
                null
            )
            dest
        }
    }

    suspend fun restoreAllAndClear(context: Context): Int = withContext(Dispatchers.IO) {
        val current = readIndex(context)
        var restored = 0
        for (entry in current) {
            if (File(entry.vaultPath).exists()) {
                if (restoreFromVault(context, entry).isSuccess) restored++
            }
        }
        writeIndex(context, emptyList())
        _entries.value = emptyList()
        restored
    }

    suspend fun deleteFromVault(context: Context, entry: VaultEntry): Boolean = withContext(Dispatchers.IO) {
        val ok = runCatching { File(entry.vaultPath).delete() }.getOrDefault(false)
        removeFromGallery(context, entry.vaultPath)
        val next = readIndex(context).filterNot { it.id == entry.id }
        writeIndex(context, next)
        _entries.value = next.filter { File(it.vaultPath).exists() }.sortedByDescending { it.movedAtMs }
        ok
    }

    private fun copyVerified(src: File, dest: File, expectedLen: Long) {
        src.inputStream().use { input ->
            dest.outputStream().use { output ->
                input.copyTo(output, bufferSize = 64 * 1024)
            }
        }
        if (!dest.exists() || dest.length() != expectedLen) {
            dest.delete()
            throw IllegalStateException("File copy verification failed")
        }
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
                            movedAtMs = o.optLong("movedAtMs", 0L),
                            storageMode = VaultStorageMode.fromKey(o.optString("storageMode"))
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
                    put("storageMode", e.storageMode.key)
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
