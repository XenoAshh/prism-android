package com.soundid.saver.engine

import android.app.SearchManager
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.provider.MediaStore
import android.widget.Toast
import com.soundid.saver.data.DetectedTrack
import com.soundid.saver.data.MusicAppTarget
import java.net.URLEncoder

/**
 * Discovers Spotify & Spotify-alternative music apps installed on the device
 * (Echo Music, Spotishit, Spotify, YT Music, InnerTune, SimpMusic, Apple Music, etc.)
 * and launches a track search straight inside the user's chosen app.
 */
object MusicAppLauncher {

    fun discoverMusicApps(context: Context): List<MusicAppTarget> {
        val pm = context.packageManager
        val found = linkedMapOf<String, MusicAppTarget>()

        val probeIntents = listOf(
            Intent(MediaStore.INTENT_ACTION_MEDIA_PLAY_FROM_SEARCH),
            Intent(Intent.ACTION_VIEW, Uri.parse("https://open.spotify.com/search/test")),
            Intent(Intent.ACTION_VIEW, Uri.parse("spotify:search:test")),
            Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_APP_MUSIC)
        )

        probeIntents.forEach { intent ->
            val infos = runCatching {
                pm.queryIntentActivities(intent, PackageManager.MATCH_DEFAULT_ONLY)
            }.getOrDefault(emptyList())
            infos.forEach { ri ->
                val pkg = ri.activityInfo?.packageName ?: return@forEach
                if (pkg == context.packageName) return@forEach
                val label = runCatching { ri.loadLabel(pm).toString() }.getOrDefault(pkg)
                // Skip generic browsers unless they are actually music apps
                val low = label.lowercase()
                val pkgLow = pkg.lowercase()
                val isMusicLike =
                    intent.action == MediaStore.INTENT_ACTION_MEDIA_PLAY_FROM_SEARCH ||
                    intent.categories?.contains(Intent.CATEGORY_APP_MUSIC) == true ||
                    listOf("spotify", "spotishit", "echo", "music", "tune", "symphon", "rimusic", "metrolist", "kreate", "simp", "soundcloud", "deezer", "tidal", "jiosaavn", "wynk", "gaana")
                        .any { it in low || it in pkgLow }
                if (isMusicLike && pkg !in found) {
                    found[pkg] = MusicAppTarget(pkg, label)
                }
            }
        }

        // Also explicitly check known packages via getApplicationInfo
        listOf(
            "com.spotify.music",
            "echo.music.iad1tya",
            "iad1tya.echo.music",
            "com.google.android.apps.youtube.music",
            "com.apple.android.music"
        ).forEach { pkg ->
            if (pkg !in found) {
                runCatching {
                    val ai = pm.getApplicationInfo(pkg, 0)
                    val label = pm.getApplicationLabel(ai).toString()
                    found[pkg] = MusicAppTarget(pkg, label)
                }
            }
        }

        return found.values.sortedWith(
            compareByDescending<MusicAppTarget> {
                val l = it.label.lowercase()
                "echo" in l || "spotishit" in l || "spotify" in l
            }.thenBy { it.label.lowercase() }
        )
    }

    fun openTrackInApp(context: Context, track: DetectedTrack, packageName: String) {
        val query = if (track.artist.startsWith("Unknown", true)) track.title else "${track.title} ${track.artist}"
        val encoded = URLEncoder.encode(query, "UTF-8")

        // Strategy 1: MEDIA_PLAY_FROM_SEARCH targeted at chosen music app (works on Echo Music, Spotishit, Spotify, YT Music!)
        val mediaSearch = Intent(MediaStore.INTENT_ACTION_MEDIA_PLAY_FROM_SEARCH).apply {
            `package` = packageName
            putExtra(MediaStore.EXTRA_MEDIA_FOCUS, "vnd.android.cursor.item/*")
            putExtra(SearchManager.QUERY, query)
            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        }
        if (tryStart(context, mediaSearch)) return

        // Strategy 2: spotify:search: URI targeted at package
        val spotifyScheme = Intent(Intent.ACTION_VIEW, Uri.parse("spotify:search:$encoded")).apply {
            `package` = packageName
            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        }
        if (tryStart(context, spotifyScheme)) return

        // Strategy 3: open.spotify.com HTTPS search targeted at package
        val spotifyWeb = Intent(Intent.ACTION_VIEW, Uri.parse(track.spotifyUrl)).apply {
            `package` = packageName
            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        }
        if (tryStart(context, spotifyWeb)) return

        // Strategy 4: ACTION_SEARCH targeted at package
        val actionSearch = Intent(Intent.ACTION_SEARCH).apply {
            `package` = packageName
            putExtra(SearchManager.QUERY, query)
            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        }
        if (tryStart(context, actionSearch)) return

        // Final fallback: open general Spotify web URL
        openUrl(context, track.spotifyUrl)
    }

    fun openUrl(context: Context, url: String) {
        runCatching {
            val intent = Intent(Intent.ACTION_VIEW, Uri.parse(url)).apply {
                addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            }
            context.startActivity(intent)
        }.onFailure {
            Toast.makeText(context, "No app available to open this link", Toast.LENGTH_SHORT).show()
        }
    }

    private fun tryStart(context: Context, intent: Intent): Boolean {
        return runCatching {
            if (intent.resolveActivity(context.packageManager) != null) {
                context.startActivity(intent)
                true
            } else false
        }.getOrDefault(false)
    }
}
