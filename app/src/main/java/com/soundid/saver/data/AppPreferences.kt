package com.soundid.saver.data

import android.content.Context
import androidx.datastore.preferences.core.booleanPreferencesKey
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.intPreferencesKey
import androidx.datastore.preferences.core.stringPreferencesKey
import androidx.datastore.preferences.preferencesDataStore
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.map

private val Context.dataStore by preferencesDataStore(name = "soundid_prefs")

data class UserSettings(
    val thermalCooldown: Boolean = true,      // Caps FFmpeg threads & prefers stream copy to avoid heating
    val embedMetadata: Boolean = true,        // Embed title/artist/cover
    val embedSubtitles: Boolean = false,
    val downloadPlaylist: Boolean = false,
    val incognitoMode: Boolean = false,       // Skip saving history
    val deepAbyssOled: Boolean = false,       // Deeper OLED contrast toggle
    val autoDeleteTemp: Boolean = true,
    val defaultAudioQuality: String = "fast", // fast | 128 | 192 | 320
    val defaultVideoHeight: Int = 720,
    val maxConcurrent: Int = 1,
    val preferredMusicAppPkg: String = "",    // Empty = ask / show picker (Echo Music, Spotishit, Spotify, etc.)
    val preferredMusicAppLabel: String = "Ask every time",
    val auddApiKey: String = "",
    val acrHost: String = "",
    val acrAccessKey: String = "",
    val acrAccessSecret: String = ""
)

class AppPreferences(private val context: Context) {
    private object Keys {
        val THERMAL_COOLDOWN = booleanPreferencesKey("thermal_cooldown")
        val EMBED_METADATA = booleanPreferencesKey("embed_metadata")
        val EMBED_SUBTITLES = booleanPreferencesKey("embed_subtitles")
        val DOWNLOAD_PLAYLIST = booleanPreferencesKey("download_playlist")
        val INCOGNITO_MODE = booleanPreferencesKey("incognito_mode")
        val DEEP_ABYSS_OLED = booleanPreferencesKey("deep_abyss_oled")
        val AUTO_DELETE_TEMP = booleanPreferencesKey("auto_delete_temp")
        val DEFAULT_AUDIO = stringPreferencesKey("default_audio")
        val DEFAULT_VIDEO_H = intPreferencesKey("default_video_h")
        val MAX_CONCURRENT = intPreferencesKey("max_concurrent")
        val PREFERRED_MUSIC_PKG = stringPreferencesKey("preferred_music_pkg")
        val PREFERRED_MUSIC_LABEL = stringPreferencesKey("preferred_music_label")
        val AUDD_KEY = stringPreferencesKey("audd_key")
        val ACR_HOST = stringPreferencesKey("acr_host")
        val ACR_KEY = stringPreferencesKey("acr_key")
        val ACR_SECRET = stringPreferencesKey("acr_secret")
    }

    private fun read(p: androidx.datastore.preferences.core.Preferences) = UserSettings(
        thermalCooldown = p[Keys.THERMAL_COOLDOWN] ?: true,
        embedMetadata = p[Keys.EMBED_METADATA] ?: true,
        embedSubtitles = p[Keys.EMBED_SUBTITLES] ?: false,
        downloadPlaylist = p[Keys.DOWNLOAD_PLAYLIST] ?: false,
        incognitoMode = p[Keys.INCOGNITO_MODE] ?: false,
        deepAbyssOled = p[Keys.DEEP_ABYSS_OLED] ?: false,
        autoDeleteTemp = p[Keys.AUTO_DELETE_TEMP] ?: true,
        defaultAudioQuality = p[Keys.DEFAULT_AUDIO] ?: "fast",
        defaultVideoHeight = p[Keys.DEFAULT_VIDEO_H] ?: 720,
        maxConcurrent = (p[Keys.MAX_CONCURRENT] ?: 1).coerceIn(1, 2),
        preferredMusicAppPkg = p[Keys.PREFERRED_MUSIC_PKG] ?: "",
        preferredMusicAppLabel = p[Keys.PREFERRED_MUSIC_LABEL] ?: "Ask every time",
        auddApiKey = p[Keys.AUDD_KEY] ?: "",
        acrHost = p[Keys.ACR_HOST] ?: "",
        acrAccessKey = p[Keys.ACR_KEY] ?: "",
        acrAccessSecret = p[Keys.ACR_SECRET] ?: ""
    )

    val settingsFlow: Flow<UserSettings> = context.dataStore.data.map { read(it) }

    suspend fun update(transform: (UserSettings) -> UserSettings) {
        context.dataStore.edit { p ->
            val next = transform(read(p))
            p[Keys.THERMAL_COOLDOWN] = next.thermalCooldown
            p[Keys.EMBED_METADATA] = next.embedMetadata
            p[Keys.EMBED_SUBTITLES] = next.embedSubtitles
            p[Keys.DOWNLOAD_PLAYLIST] = next.downloadPlaylist
            p[Keys.INCOGNITO_MODE] = next.incognitoMode
            p[Keys.DEEP_ABYSS_OLED] = next.deepAbyssOled
            p[Keys.AUTO_DELETE_TEMP] = next.autoDeleteTemp
            p[Keys.DEFAULT_AUDIO] = next.defaultAudioQuality
            p[Keys.DEFAULT_VIDEO_H] = next.defaultVideoHeight
            p[Keys.MAX_CONCURRENT] = next.maxConcurrent.coerceIn(1, 2)
            p[Keys.PREFERRED_MUSIC_PKG] = next.preferredMusicAppPkg
            p[Keys.PREFERRED_MUSIC_LABEL] = next.preferredMusicAppLabel
            p[Keys.AUDD_KEY] = next.auddApiKey.trim()
            p[Keys.ACR_HOST] = next.acrHost.trim()
            p[Keys.ACR_KEY] = next.acrAccessKey.trim()
            p[Keys.ACR_SECRET] = next.acrAccessSecret.trim()
        }
    }
}
