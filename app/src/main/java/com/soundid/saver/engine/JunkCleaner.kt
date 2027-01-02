package com.soundid.saver.engine

import android.content.Context
import android.os.Environment
import com.soundid.saver.data.JunkCategory
import com.soundid.saver.data.JunkFileEntry
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.File

/**
 * Safe, honest junk scanner & cleaner.
 * Scans only files the app is actually allowed to access & delete cleanly:
 * - App cache & yt-dlp temp cache
 * - Cached thumbnails
 * - Leftover .part / .ytdl / .tmp files & music-recognition audio chunks
 * - Large completed files (>50 MB) inside Download/SoundID (unchecked by default)
 */
object JunkCleaner {

    fun downloadDir(): File {
        val base = Environment.getExternalStoragePublicDirectory(Environment.DIRECTORY_DOWNLOADS)
        return File(base, "SoundID").apply { runCatching { if (!exists()) mkdirs() } }
    }

    suspend fun scan(context: Context): List<JunkCategory> = withContext(Dispatchers.IO) {
        val cacheItems = mutableListOf<JunkFileEntry>()
        val thumbItems = mutableListOf<JunkFileEntry>()
        val tempItems = mutableListOf<JunkFileEntry>()
        val largeItems = mutableListOf<JunkFileEntry>()

        // 1. Internal & external app cache
        listOfNotNull(context.cacheDir, context.externalCacheDir).forEach { root ->
            runCatching {
                root.listFiles()?.forEach { child ->
                    if (child.name == "last_crash.txt") return@forEach
                    val name = child.name.lowercase()
                    val size = dirSize(child)
                    if (size <= 0L) return@forEach
                    when {
                        name.contains("image_cache") || name.contains("thumb") ->
                            thumbItems.add(JunkFileEntry(child, child.name, "Cached preview images", size, selected = true))
                        name.contains("music_scan") || name.endsWith(".tmp") || name.endsWith(".part") || name.endsWith(".wav") ->
                            tempItems.add(JunkFileEntry(child, child.name, "Temporary audio/scan scratch", size, selected = true))
                        else ->
                            cacheItems.add(JunkFileEntry(child, child.name, "App & yt-dlp cache", size, selected = true))
                    }
                }
            }
        }

        // 2. Leftover .part / .ytdl / .tmp and large completed files inside Download/SoundID
        val dl = downloadDir()
        if (dl.exists()) {
            dl.walkTopDown()
                .onEnter { dir -> !dir.name.equals(".vault", ignoreCase = true) }
                .filter { it.isFile && !it.name.equals(".nomedia", ignoreCase = true) }
                .forEach { f ->
                    val ext = f.extension.lowercase()
                    val size = f.length()
                    if (size <= 0L) return@forEach
                    when {
                        ext in setOf("part", "ytdl", "tmp", "temp", "aria2") ->
                            tempItems.add(JunkFileEntry(f, f.name, "Incomplete download leftover", size, selected = true))
                        size >= 50L * 1024L * 1024L ->
                            largeItems.add(JunkFileEntry(f, f.name, "Downloaded file >50 MB", size, selected = false))
                    }
                }
        }

        buildList {
            add(JunkCategory("cache", "Cache junk", cacheItems, expanded = false))
            add(JunkCategory("thumbs", "Thumbnails", thumbItems, expanded = thumbItems.isNotEmpty()))
            add(JunkCategory("temp", "Temporary files", tempItems, expanded = tempItems.isNotEmpty()))
            if (largeItems.isNotEmpty()) {
                add(JunkCategory("large", "Large downloads (>50 MB)", largeItems, expanded = false))
            }
        }
    }

    suspend fun cleanSelected(categories: List<JunkCategory>): Long = withContext(Dispatchers.IO) {
        var freed = 0L
        categories.forEach { cat ->
            cat.items.filter { it.selected }.forEach { entry ->
                val size = entry.sizeBytes
                val deleted = if (entry.file.isDirectory) entry.file.deleteRecursively() else entry.file.delete()
                if (deleted) freed += size
            }
        }
        freed
    }

    fun dirSize(file: File): Long {
        if (!file.exists()) return 0L
        if (file.isFile) return file.length()
        return file.walkTopDown().filter { it.isFile }.sumOf { it.length() }
    }
}
