package com.soundid.saver.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.soundid.saver.data.UserSettings
import com.soundid.saver.data.formatBytes

/**
 * Clean dark Settings screen matching attached pic #3:
 * - General (Cool-Down Thermal Mode, Metadata, Subtitles, Playlist, Theme)
 * - Download tools (Incognito, Update yt-dlp, Music ID API keys)
 * - Phone clean (Junk clean with bright yellow pill badge showing real size, Large files, Temp leftovers)
 */
@Composable
fun SettingsScreen(
    settings: UserSettings,
    junkBytes: Long,
    largeBytes: Long,
    tempBytes: Long,
    updatingEngine: Boolean,
    onUpdateSettings: ((UserSettings) -> UserSettings) -> Unit,
    onUpdateEngine: () -> Unit,
    onOpenJunkCleaner: () -> Unit
) {
    var showApiDialog by remember { mutableStateOf(false) }

    LazyColumn(
        modifier = Modifier
            .fillMaxSize()
            .padding(horizontal = 18.dp),
        contentPadding = PaddingValues(top = 14.dp, bottom = 28.dp)
    ) {
        item {
            Text(
                text = "Settings",
                color = AppColors.TextPrimary,
                fontSize = 24.sp,
                fontWeight = FontWeight.Bold,
                modifier = Modifier.padding(bottom = 18.dp)
            )
        }

        // GENERAL
        item { SectionHeader("General") }
        item {
            SettingToggleRow(
                icon = Icons.Outlined.AcUnit,
                title = "Cool-Down thermal mode",
                subtitle = "Caps FFmpeg to 2 threads & stream-copies to prevent heating",
                checked = settings.thermalCooldown,
                onToggle = { onUpdateSettings { s -> s.copy(thermalCooldown = !s.thermalCooldown) } }
            )
        }
        item {
            SettingToggleRow(
                icon = Icons.Outlined.LibraryMusic,
                title = "Embed cover & tags",
                subtitle = "Save title, artist & thumbnail inside MP3/M4A (Seal feature)",
                checked = settings.embedMetadata,
                onToggle = { onUpdateSettings { s -> s.copy(embedMetadata = !s.embedMetadata) } }
            )
        }
        item {
            SettingToggleRow(
                icon = Icons.Outlined.Subtitles,
                title = "Embed subtitles",
                subtitle = "Include English captions inside MP4 videos",
                checked = settings.embedSubtitles,
                onToggle = { onUpdateSettings { s -> s.copy(embedSubtitles = !s.embedSubtitles) } }
            )
        }
        item {
            SettingToggleRow(
                icon = Icons.Outlined.PlaylistPlay,
                title = "Download full playlists",
                subtitle = "Save every item when sharing a playlist URL",
                checked = settings.downloadPlaylist,
                onToggle = { onUpdateSettings { s -> s.copy(downloadPlaylist = !s.downloadPlaylist) } }
            )
        }
        item {
            SettingToggleRow(
                icon = Icons.Outlined.DarkMode,
                title = "AMOLED pure black",
                subtitle = "Saves battery on OLED screens",
                checked = settings.amoledBlack,
                onToggle = { onUpdateSettings { s -> s.copy(amoledBlack = !s.amoledBlack) } }
            )
        }

        // DOWNLOAD TOOLS
        item { SectionHeader("Download tools", topPadding = 22) }
        item {
            SettingToggleRow(
                icon = Icons.Outlined.VisibilityOff,
                title = "Incognito mode",
                subtitle = "Don't save download history (YTDLnis feature)",
                checked = settings.incognitoMode,
                onToggle = { onUpdateSettings { s -> s.copy(incognitoMode = !s.incognitoMode) } }
            )
        }
        item {
            SettingNavRow(
                icon = Icons.Outlined.SystemUpdate,
                title = if (updatingEngine) "Updating yt-dlp…" else "Update yt-dlp engine",
                trailingText = "1000+ sites",
                onClick = { if (!updatingEngine) onUpdateEngine() }
            )
        }
        item {
            val configured = settings.auddApiKey.isNotBlank() ||
                (settings.acrHost.isNotBlank() && settings.acrAccessKey.isNotBlank())
            SettingNavRow(
                icon = Icons.Outlined.Key,
                title = "Music ID API keys",
                trailingText = if (configured) "Active" else "Optional",
                onClick = { showApiDialog = true }
            )
        }

        // PHONE CLEAN (mirrors attached pic #3 exactly)
        item { SectionHeader("Phone clean", topPadding = 22) }
        item {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .clip(RoundedCornerShape(14.dp))
                    .clickable(onClick = onOpenJunkCleaner)
                    .padding(vertical = 15.dp, horizontal = 2.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                Icon(Icons.Outlined.CleaningServices, null, tint = AppColors.TextSecondary, modifier = Modifier.size(22.dp))
                Spacer(Modifier.width(16.dp))
                Text(
                    text = "Junk clean",
                    color = AppColors.TextPrimary,
                    fontSize = 15.sp,
                    fontWeight = FontWeight.Medium,
                    modifier = Modifier.weight(1f)
                )
                // Signature bright yellow pill badge showing real junk MB
                Row(
                    modifier = Modifier
                        .clip(RoundedCornerShape(50))
                        .background(AppColors.Yellow)
                        .padding(horizontal = 12.dp, vertical = 5.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Icon(Icons.Outlined.CleaningServices, null, tint = Color.Black, modifier = Modifier.size(14.dp))
                    Spacer(Modifier.width(5.dp))
                    Text(
                        text = formatBytes(junkBytes),
                        color = Color.Black,
                        fontSize = 12.sp,
                        fontWeight = FontWeight.Bold
                    )
                }
            }
        }
        item {
            SettingNavRow(
                icon = Icons.Outlined.FolderOpen,
                title = "Large files clean",
                trailingText = if (largeBytes > 0) formatBytes(largeBytes) else "Clean",
                onClick = onOpenJunkCleaner
            )
        }
        item {
            SettingNavRow(
                icon = Icons.Outlined.DeleteOutline,
                title = "Temp & leftover clean",
                trailingText = if (tempBytes > 0) formatBytes(tempBytes) else "Clean",
                onClick = onOpenJunkCleaner
            )
        }
    }

    if (showApiDialog) {
        ApiKeysDialog(
            settings = settings,
            onDismiss = { showApiDialog = false },
            onSave = { audd, host, key, secret ->
                onUpdateSettings {
                    it.copy(auddApiKey = audd, acrHost = host, acrAccessKey = key, acrAccessSecret = secret)
                }
                showApiDialog = false
            }
        )
    }
}

@Composable
private fun SectionHeader(title: String, topPadding: Int = 6) {
    Text(
        text = title,
        color = AppColors.TextSecondary,
        fontSize = 13.sp,
        fontWeight = FontWeight.Medium,
        modifier = Modifier.padding(top = topPadding.dp, bottom = 8.dp)
    )
}

@Composable
private fun SettingNavRow(
    icon: ImageVector,
    title: String,
    trailingText: String,
    onClick: () -> Unit
) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(12.dp))
            .clickable(onClick = onClick)
            .padding(vertical = 15.dp, horizontal = 2.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        Icon(icon, null, tint = AppColors.TextSecondary, modifier = Modifier.size(22.dp))
        Spacer(Modifier.width(16.dp))
        Text(title, color = AppColors.TextPrimary, fontSize = 15.sp, modifier = Modifier.weight(1f))
        Text(trailingText, color = AppColors.TextSecondary, fontSize = 13.sp)
        Spacer(Modifier.width(4.dp))
        Icon(Icons.Outlined.ChevronRight, null, tint = AppColors.TextMuted, modifier = Modifier.size(18.dp))
    }
}

@Composable
private fun SettingToggleRow(
    icon: ImageVector,
    title: String,
    subtitle: String,
    checked: Boolean,
    onToggle: () -> Unit
) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(12.dp))
            .clickable(onClick = onToggle)
            .padding(vertical = 12.dp, horizontal = 2.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        Icon(icon, null, tint = AppColors.TextSecondary, modifier = Modifier.size(22.dp))
        Spacer(Modifier.width(16.dp))
        Column(modifier = Modifier.weight(1f)) {
            Text(title, color = AppColors.TextPrimary, fontSize = 15.sp)
            Text(subtitle, color = AppColors.TextMuted, fontSize = 11.sp, lineHeight = 14.sp)
        }
        Spacer(Modifier.width(10.dp))
        Switch(
            checked = checked,
            onCheckedChange = { onToggle() },
            colors = SwitchDefaults.colors(
                checkedThumbColor = Color.Black,
                checkedTrackColor = AppColors.Yellow
            )
        )
    }
}

@Composable
private fun ApiKeysDialog(
    settings: UserSettings,
    onDismiss: () -> Unit,
    onSave: (String, String, String, String) -> Unit
) {
    var audd by remember { mutableStateOf(settings.auddApiKey) }
    var host by remember { mutableStateOf(settings.acrHost) }
    var key by remember { mutableStateOf(settings.acrAccessKey) }
    var secret by remember { mutableStateOf(settings.acrAccessSecret) }

    AlertDialog(
        onDismissRequest = onDismiss,
        containerColor = AppColors.SurfaceCard,
        title = { Text("Music ID APIs", color = AppColors.TextPrimary) },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                Text(
                    "YouTube description tracklists work free without keys. Add AudD or ACRCloud to fingerprint quiet background music.",
                    fontSize = 12.sp,
                    color = AppColors.TextSecondary
                )
                OutlinedTextField(value = audd, onValueChange = { audd = it }, label = { Text("AudD API Token") }, singleLine = true)
                OutlinedTextField(value = host, onValueChange = { host = it }, label = { Text("ACRCloud Host") }, singleLine = true)
                OutlinedTextField(value = key, onValueChange = { key = it }, label = { Text("ACRCloud Access Key") }, singleLine = true)
                OutlinedTextField(value = secret, onValueChange = { secret = it }, label = { Text("ACRCloud Secret") }, singleLine = true)
            }
        },
        confirmButton = {
            Button(
                onClick = { onSave(audd, host, key, secret) },
                colors = ButtonDefaults.buttonColors(containerColor = AppColors.Yellow, contentColor = Color.Black)
            ) {
                Text("Save", fontWeight = FontWeight.Bold)
            }
        },
        dismissButton = {
            TextButton(onClick = onDismiss) { Text("Cancel", color = AppColors.TextSecondary) }
        }
    )
}
