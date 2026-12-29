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
 * Discovers installed music apps:
 * - Settings picker shows Echo Music, YouTube Morphe, Spotishit, SpotiDuck, and other Spotify alternatives.
 * - Tapping Spotify on a found song automatically launches the user's preferred app from Settings,
 *   or auto-routes straight to Spotishit / SpotiDuck / Echo Music / Spotify / YouTube Morphe.
 */
object MusicAppLauncher {

    private fun isAltOrMusicTarget(label: String, pkg: String): Boolean {
        val l = label.lowercase()
        val p = pkg.lowercase()
        return "echo" in l || "echo" in p ||
            "morphe" in l || "morphe" in p ||
            "spotishit" in l || "spotishit" in p ||
            "spotiduck" in l || "spotiduck" in p ||
            "spoti" in l || "spoti" in p ||
            "quackify" in l || "quackify" in p
    }

    private fun scanAllInstalledMusicApps(context: Context): List<MusicAppTarget> {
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
                if (pkg !in found) {
                    found[pkg] = MusicAppTarget(pkg, label)
                }
            }
        }

        // Also scan all installed launcher apps so Spotishit / SpotiDuck / web-wrappers are ALWAYS found
        // even if they don't declare MEDIA_PLAY_FROM_SEARCH or spotify:// intent filters.
        val launcherInfos = runCatching {
            pm.queryIntentActivities(
                Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_LAUNCHER),
                0
            )
        }.getOrDefault(emptyList())
        launcherInfos.forEach { ri ->
            val pkg = ri.activityInfo?.packageName ?: return@forEach
            if (pkg == context.packageName || pkg in found) return@forEach
            val label = runCatching { ri.loadLabel(pm).toString() }.getOrDefault(pkg)
            if (isAltOrMusicTarget(label, pkg) || pkg == "com.spotify.music" || pkg == "com.google.android.apps.youtube.music") {
                found[pkg] = MusicAppTarget(pkg, label)
            }
        }

        // Explicit fallback check for known packages
        listOf(
            "com.spotify.music",
            "echo.music.iad1tya",
            "iad1tya.echo.music",
            "com.google.android.apps.youtube.music"
        ).forEach { pkg ->
            if (pkg !in found) {
                runCatching {
                    val ai = pm.getApplicationInfo(pkg, 0)
                    val label = pm.getApplicationLabel(ai).toString()
                    found[pkg] = MusicAppTarget(pkg, label)
                }
            }
        }

        return found.values.toList()
    }

    /**
     * Settings -> Music app picker: Echo Music, YouTube Morphe, Spotishit, SpotiDuck & Spotify alts.
     */
    fun discoverMusicApps(context: Context): List<MusicAppTarget> {
        return scanAllInstalledMusicApps(context)
            .filter { isAltOrMusicTarget(it.label, it.packageName) }
            .distinctBy { it.packageName }
            .sortedBy { it.label.lowercase() }
    }

    /**
     * Finds the best installed Spotify-alternative / music app automatically when the user
     * taps Spotify on a detected song card.
     * Priority: Settings pick -> Spotishit -> SpotiDuck -> Echo Music -> any other Spoti/Quackify alt -> Spotify -> YouTube Morphe.
     */
    fun autoPickSpotifyApp(context: Context, preferredPkg: String): String? {
        if (preferredPkg.isNotBlank()) return preferredPkg
        val all = scanAllInstalledMusicApps(context)
        val priority = listOf(
            { t: MusicAppTarget -> "spotishit" in t.label.lowercase() || "spotishit" in t.packageName.lowercase() },
            { t: MusicAppTarget -> "spotiduck" in t.label.lowercase() || "spotiduck" in t.packageName.lowercase() },
            { t: MusicAppTarget -> "echo" in t.label.lowercase() || "echo" in t.packageName.lowercase() },
            { t: MusicAppTarget ->
                ("spoti" in t.label.lowercase() || "spoti" in t.packageName.lowercase() || "quackify" in t.label.lowercase()) &&
                    t.packageName != "com.spotify.music"
            },
            { t: MusicAppTarget -> t.packageName == "com.spotify.music" || "spotify" in t.label.lowercase() },
            { t: MusicAppTarget -> "morphe" in t.label.lowercase() || "morphe" in t.packageName.lowercase() }
        )
        for (rule in priority) {
            val match = all.firstOrNull(rule)
            if (match != null) return match.packageName
        }
        return null
    }

    fun openTrackInApp(context: Context, track: DetectedTrack, packageName: String) {
        val query = if (track.artist.startsWith("Unknown", true)) track.title else "${track.title} ${track.artist}"
        val encoded = URLEncoder.encode(query, "UTF-8")

        // Strategy 1: open.spotify.com HTTPS search targeted directly at chosen Spotify alt (works great for Spotishit/SpotiDuck!)
        val spotifyWeb = Intent(Intent.ACTION_VIEW, Uri.parse(track.spotifyUrl)).apply {
            `package` = packageName
            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        }
        if (tryStart(context, spotifyWeb)) return

        // Strategy 2: spotify:search: URI targeted at package
        val spotifyScheme = Intent(Intent.ACTION_VIEW, Uri.parse("spotify:search:$encoded")).apply {
            `package` = packageName
            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        }
        if (tryStart(context, spotifyScheme)) return

        // Strategy 3: MEDIA_PLAY_FROM_SEARCH targeted at chosen music app (Echo Music / YouTube Morphe / Spotify)
        val mediaSearch = Intent(MediaStore.INTENT_ACTION_MEDIA_PLAY_FROM_SEARCH).apply {
            `package` = packageName
            putExtra(MediaStore.EXTRA_MEDIA_FOCUS, "vnd.android.cursor.item/*")
            putExtra(SearchManager.QUERY, query)
            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        }
        if (tryStart(context, mediaSearch)) return

        // Strategy 4: ACTION_SEARCH targeted at package
        val actionSearch = Intent(Intent.ACTION_SEARCH).apply {
            `package` = packageName
            putExtra(SearchManager.QUERY, query)
            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        }
        if (tryStart(context, actionSearch)) return

        // Strategy 5: Direct launch fallback for wrappers that don't advertise search intents — copies song name!
        val launchIntent = runCatching { context.packageManager.getLaunchIntentForPackage(packageName) }.getOrNull()
        if (launchIntent != null) {
            runCatching {
                val cm = context.getSystemService(Context.CLIPBOARD_SERVICE) as android.content.ClipboardManager
                cm.setPrimaryClip(android.content.ClipData.newPlainText("Prism song", query))
                launchIntent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                context.startActivity(launchIntent)
                Toast.makeText(context, "Copied \"$query\" — paste to search", Toast.LENGTH_SHORT).show()
                return
            }
        }

        // Strategy 6: Open Spotify web URL as final fallback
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
