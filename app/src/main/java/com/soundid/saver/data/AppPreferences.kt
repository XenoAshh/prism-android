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
    val embedMetadata: Boolean = true,        // Seal/YTDLnis classic: embed title/artist/cover
    val embedSubtitles: Boolean = false,
    val downloadPlaylist: Boolean = false,
    val incognitoMode: Boolean = false,       // Skip saving history
    val amoledBlack: Boolean = true,          // Pure OLED black for Nothing Phone (3a) Lite battery & contrast
    val autoDeleteTemp: Boolean = true,
    val defaultAudioQuality: String = "fast", // fast | 128 | 192 | 320
    val defaultVideoHeight: Int = 720,
    val maxConcurrent: Int = 1,               // 1 keeps phone cool; 2 for faster parallel queues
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
        val AMOLED_BLACK = booleanPreferencesKey("amoled_black")
        val AUTO_DELETE_TEMP = booleanPreferencesKey("auto_delete_temp")
        val DEFAULT_AUDIO = stringPreferencesKey("default_audio")
        val DEFAULT_VIDEO_H = intPreferencesKey("default_video_h")
        val MAX_CONCURRENT = intPreferencesKey("max_concurrent")
        val AUDD_KEY = stringPreferencesKey("audd_key")
        val ACR_HOST = stringPreferencesKey("acr_host")
        val ACR_KEY = stringPreferencesKey("acr_key")
        val ACR_SECRET = stringPreferencesKey("acr_secret")
    }

    val settingsFlow: Flow<UserSettings> = context.dataStore.data.map { p ->
        UserSettings(
            thermalCooldown = p[Keys.THERMAL_COOLDOWN] ?: true,
            embedMetadata = p[Keys.EMBED_METADATA] ?: true,
            embedSubtitles = p[Keys.EMBED_SUBTITLES] ?: false,
            downloadPlaylist = p[Keys.DOWNLOAD_PLAYLIST] ?: false,
            incognitoMode = p[Keys.INCOGNITO_MODE] ?: false,
            amoledBlack = p[Keys.AMOLED_BLACK] ?: true,
            autoDeleteTemp = p[Keys.AUTO_DELETE_TEMP] ?: true,
            defaultAudioQuality = p[Keys.DEFAULT_AUDIO] ?: "fast",
            defaultVideoHeight = p[Keys.DEFAULT_VIDEO_H] ?: 720,
            maxConcurrent = (p[Keys.MAX_CONCURRENT] ?: 1).coerceIn(1, 2),
            auddApiKey = p[Keys.AUDD_KEY] ?: "",
            acrHost = p[Keys.ACR_HOST] ?: "",
            acrAccessKey = p[Keys.ACR_KEY] ?: "",
            acrAccessSecret = p[Keys.ACR_SECRET] ?: ""
        )
    }

    suspend fun update(transform: (UserSettings) -> UserSettings) {
        context.dataStore.edit { p ->
            val current = UserSettings(
                thermalCooldown = p[Keys.THERMAL_COOLDOWN] ?: true,
                embedMetadata = p[Keys.EMBED_METADATA] ?: true,
                embedSubtitles = p[Keys.EMBED_SUBTITLES] ?: false,
                downloadPlaylist = p[Keys.DOWNLOAD_PLAYLIST] ?: false,
                incognitoMode = p[Keys.INCOGNITO_MODE] ?: false,
                amoledBlack = p[Keys.AMOLED_BLACK] ?: true,
                autoDeleteTemp = p[Keys.AUTO_DELETE_TEMP] ?: true,
                defaultAudioQuality = p[Keys.DEFAULT_AUDIO] ?: "fast",
                defaultVideoHeight = p[Keys.DEFAULT_VIDEO_H] ?: 720,
                maxConcurrent = p[Keys.MAX_CONCURRENT] ?: 1,
                auddApiKey = p[Keys.AUDD_KEY] ?: "",
                acrHost = p[Keys.ACR_HOST] ?: "",
                acrAccessKey = p[Keys.ACR_KEY] ?: "",
                acrAccessSecret = p[Keys.ACR_SECRET] ?: ""
            )
            val next = transform(current)
            p[Keys.THERMAL_COOLDOWN] = next.thermalCooldown
            p[Keys.EMBED_METADATA] = next.embedMetadata
            p[Keys.EMBED_SUBTITLES] = next.embedSubtitles
            p[Keys.DOWNLOAD_PLAYLIST] = next.downloadPlaylist
            p[Keys.INCOGNITO_MODE] = next.incognitoMode
            p[Keys.AMOLED_BLACK] = next.amoledBlack
            p[Keys.AUTO_DELETE_TEMP] = next.autoDeleteTemp
            p[Keys.DEFAULT_AUDIO] = next.defaultAudioQuality
            p[Keys.DEFAULT_VIDEO_H] = next.defaultVideoHeight
            p[Keys.MAX_CONCURRENT] = next.maxConcurrent.coerceIn(1, 2)
            p[Keys.AUDD_KEY] = next.auddApiKey.trim()
            p[Keys.ACR_HOST] = next.acrHost.trim()
            p[Keys.ACR_KEY] = next.acrAccessKey.trim()
            p[Keys.ACR_SECRET] = next.acrAccessSecret.trim()
        }
    }
}
