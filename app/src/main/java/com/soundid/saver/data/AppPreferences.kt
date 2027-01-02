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

enum class AppThemeMode(val key: String, val label: String) {
    BLUE("blue", "Blue"),
    YELLOW("yellow", "Yellow"),
    BLACK("black", "Black");

    companion object {
        fun fromKey(raw: String?): AppThemeMode = entries.firstOrNull { it.key == raw } ?: BLUE
    }
}

data class UserSettings(
    val themeMode: AppThemeMode = AppThemeMode.BLUE,
    val thermalCooldown: Boolean = true,
    val embedMetadata: Boolean = true,
    val embedSubtitles: Boolean = false,
    val downloadPlaylist: Boolean = false,
    val incognitoMode: Boolean = false,
    val autoDeleteTemp: Boolean = true,
    val defaultAudioQuality: String = "fast",
    val defaultVideoHeight: Int = 720,
    val maxConcurrent: Int = 1,
    val preferredMusicAppPkg: String = "",
    val preferredMusicAppLabel: String = "Ask every time",
    val auddApiKey: String = "",
    val acrHost: String = "",
    val acrAccessKey: String = "",
    val acrAccessSecret: String = "",
    val vaultPinHash: String = "",
    val vaultBiometricEnabled: Boolean = false,
    val vaultStorageMode: VaultStorageMode = VaultStorageMode.VAULT_ONLY,
    val hiddenHistoryPaths: Set<String> = emptySet()
)

class AppPreferences(private val context: Context) {
    private object Keys {
        val THEME_MODE = stringPreferencesKey("theme_mode")
        val THERMAL_COOLDOWN = booleanPreferencesKey("thermal_cooldown")
        val EMBED_METADATA = booleanPreferencesKey("embed_metadata")
        val EMBED_SUBTITLES = booleanPreferencesKey("embed_subtitles")
        val DOWNLOAD_PLAYLIST = booleanPreferencesKey("download_playlist")
        val INCOGNITO_MODE = booleanPreferencesKey("incognito_mode")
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
        val VAULT_PIN_HASH = stringPreferencesKey("vault_pin_hash")
        val VAULT_BIOMETRIC = booleanPreferencesKey("vault_biometric")
        val VAULT_STORAGE_MODE = stringPreferencesKey("vault_storage_mode")
        val HIDDEN_HISTORY = androidx.datastore.preferences.core.stringSetPreferencesKey("hidden_history")
    }

    private fun read(p: androidx.datastore.preferences.core.Preferences) = UserSettings(
        themeMode = AppThemeMode.fromKey(p[Keys.THEME_MODE]),
        thermalCooldown = p[Keys.THERMAL_COOLDOWN] ?: true,
        embedMetadata = p[Keys.EMBED_METADATA] ?: true,
        embedSubtitles = p[Keys.EMBED_SUBTITLES] ?: false,
        downloadPlaylist = p[Keys.DOWNLOAD_PLAYLIST] ?: false,
        incognitoMode = p[Keys.INCOGNITO_MODE] ?: false,
        autoDeleteTemp = p[Keys.AUTO_DELETE_TEMP] ?: true,
        defaultAudioQuality = p[Keys.DEFAULT_AUDIO] ?: "fast",
        defaultVideoHeight = p[Keys.DEFAULT_VIDEO_H] ?: 720,
        maxConcurrent = (p[Keys.MAX_CONCURRENT] ?: 1).coerceIn(1, 2),
        preferredMusicAppPkg = p[Keys.PREFERRED_MUSIC_PKG] ?: "",
        preferredMusicAppLabel = p[Keys.PREFERRED_MUSIC_LABEL] ?: "Ask every time",
        auddApiKey = p[Keys.AUDD_KEY] ?: "",
        acrHost = p[Keys.ACR_HOST] ?: "",
        acrAccessKey = p[Keys.ACR_KEY] ?: "",
        acrAccessSecret = p[Keys.ACR_SECRET] ?: "",
        vaultPinHash = p[Keys.VAULT_PIN_HASH] ?: "",
        vaultBiometricEnabled = p[Keys.VAULT_BIOMETRIC] ?: false,
        vaultStorageMode = VaultStorageMode.fromKey(p[Keys.VAULT_STORAGE_MODE]),
        hiddenHistoryPaths = p[Keys.HIDDEN_HISTORY] ?: emptySet()
    )

    val settingsFlow: Flow<UserSettings> = context.dataStore.data.map { read(it) }

    suspend fun update(transform: (UserSettings) -> UserSettings) {
        context.dataStore.edit { p ->
            val next = transform(read(p))
            p[Keys.THEME_MODE] = next.themeMode.key
            p[Keys.THERMAL_COOLDOWN] = next.thermalCooldown
            p[Keys.EMBED_METADATA] = next.embedMetadata
            p[Keys.EMBED_SUBTITLES] = next.embedSubtitles
            p[Keys.DOWNLOAD_PLAYLIST] = next.downloadPlaylist
            p[Keys.INCOGNITO_MODE] = next.incognitoMode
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
            p[Keys.VAULT_PIN_HASH] = next.vaultPinHash
            p[Keys.VAULT_BIOMETRIC] = next.vaultBiometricEnabled
            p[Keys.VAULT_STORAGE_MODE] = next.vaultStorageMode.key
            p[Keys.HIDDEN_HISTORY] = next.hiddenHistoryPaths
        }
    }
}
