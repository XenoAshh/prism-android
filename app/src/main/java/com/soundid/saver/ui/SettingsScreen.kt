package com.soundid.saver.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.shape.CircleShape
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
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.soundid.saver.data.UserSettings
import com.soundid.saver.data.formatBytes
import com.soundid.saver.engine.MusicAppLauncher

/**
 * Clean Aquatic Glass Bento Settings Screen:
 * - Download & Thermal Shield
 * - Music Apps (auto-discovers Spotify, Echo Music, Spotishit, YT Music, etc.) & API keys
 * - Storage Vault quick bento card
 */
@Composable
fun SettingsScreen(
    settings: UserSettings,
    junkBytes: Long,
    largeBytes: Long,
    updatingEngine: Boolean,
    onUpdateSettings: ((UserSettings) -> UserSettings) -> Unit,
    onUpdateEngine: () -> Unit,
    onOpenJunkCleaner: () -> Unit
) {
    val context = LocalContext.current
    var showApiDialog by remember { mutableStateOf(false) }
    var showMusicAppDialog by remember { mutableStateOf(false) }

    LazyColumn(
        modifier = Modifier
            .fillMaxSize()
            .padding(horizontal = 16.dp),
        contentPadding = PaddingValues(top = 14.dp, bottom = 112.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp)
    ) {
        item {
            Text(
                text = "Settings",
                color = AppColors.TextPrimary,
                fontSize = 24.sp,
                fontWeight = FontWeight.Bold,
                modifier = Modifier.padding(horizontal = 4.dp, vertical = 2.dp)
            )
        }

        // Storage Vault Bento Highlight Card
        item {
            GlassBentoCard(
                modifier = Modifier.fillMaxWidth(),
                onClick = onOpenJunkCleaner
            ) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Box(
                        modifier = Modifier
                            .size(44.dp)
                            .clip(RoundedCornerShape(14.dp))
                            .background(Color(0x2638E8FF)),
                        contentAlignment = Alignment.Center
                    ) {
                        Icon(Icons.Outlined.CleaningServices, null, tint = AppColors.Aqua, modifier = Modifier.size(22.dp))
                    }
                    Spacer(Modifier.width(14.dp))
                    Column(modifier = Modifier.weight(1f)) {
                        Text("Storage Vault", color = AppColors.TextPrimary, fontSize = 15.sp, fontWeight = FontWeight.Bold)
                        Text(
                            if (largeBytes > 0) "Includes ${formatBytes(largeBytes)} in large clips" else "Clean cache, thumbnails & temp audio",
                            color = AppColors.TextSecondary,
                            fontSize = 12.sp
                        )
                    }
                    Row(
                        modifier = Modifier
                            .clip(CircleShape)
                            .background(AppColors.Aqua)
                            .padding(horizontal = 11.dp, vertical = 5.dp),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Text(formatBytes(junkBytes), color = Color(0xFF03141C), fontSize = 12.sp, fontWeight = FontWeight.Bold)
                    }
                }
            }
        }

        // Music & Streaming Apps Bento Group
        item {
            GlassBentoCard(modifier = Modifier.fillMaxWidth()) {
                GroupLabel("Music apps & recognition")
                SettingNavRow(
                    icon = Icons.Outlined.LibraryMusic,
                    title = "Preferred music app",
                    trailingText = settings.preferredMusicAppLabel,
                    onClick = { showMusicAppDialog = true }
                )
                HorizontalDivider(color = AppColors.Divider)
                val configured = settings.auddApiKey.isNotBlank() ||
                    (settings.acrHost.isNotBlank() && settings.acrAccessKey.isNotBlank())
                SettingNavRow(
                    icon = Icons.Outlined.Key,
                    title = "Music ID API keys",
                    trailingText = if (configured) "Active" else "Free mode",
                    onClick = { showApiDialog = true }
                )
                HorizontalDivider(color = AppColors.Divider)
                SettingNavRow(
                    icon = Icons.Outlined.SystemUpdate,
                    title = if (updatingEngine) "Updating yt-dlp…" else "Update yt-dlp engine",
                    trailingText = "1000+ sites",
                    onClick = { if (!updatingEngine) onUpdateEngine() }
                )
            }
        }

        // Performance & Downloads Bento Group
        item {
            GlassBentoCard(modifier = Modifier.fillMaxWidth()) {
                GroupLabel("Download & thermal")
                SettingToggleRow(
                    icon = Icons.Outlined.AcUnit,
                    title = "Cool-Down thermal mode",
                    subtitle = "Caps FFmpeg to 2 threads & stream-copies MP4/M4A",
                    checked = settings.thermalCooldown,
                    onToggle = { onUpdateSettings { s -> s.copy(thermalCooldown = !s.thermalCooldown) } }
                )
                HorizontalDivider(color = AppColors.Divider)
                SettingToggleRow(
                    icon = Icons.Outlined.Album,
                    title = "Embed cover & tags",
                    subtitle = "Write title, artist & thumbnail into MP3/M4A",
                    checked = settings.embedMetadata,
                    onToggle = { onUpdateSettings { s -> s.copy(embedMetadata = !s.embedMetadata) } }
                )
                HorizontalDivider(color = AppColors.Divider)
                SettingToggleRow(
                    icon = Icons.Outlined.Subtitles,
                    title = "Embed subtitles",
                    subtitle = "Include English captions inside MP4",
                    checked = settings.embedSubtitles,
                    onToggle = { onUpdateSettings { s -> s.copy(embedSubtitles = !s.embedSubtitles) } }
                )
                HorizontalDivider(color = AppColors.Divider)
                SettingToggleRow(
                    icon = Icons.Outlined.PlaylistPlay,
                    title = "Download playlists",
                    subtitle = "Save full playlists automatically",
                    checked = settings.downloadPlaylist,
                    onToggle = { onUpdateSettings { s -> s.copy(downloadPlaylist = !s.downloadPlaylist) } }
                )
                HorizontalDivider(color = AppColors.Divider)
                SettingToggleRow(
                    icon = Icons.Outlined.VisibilityOff,
                    title = "Incognito mode",
                    subtitle = "Don't save download history",
                    checked = settings.incognitoMode,
                    onToggle = { onUpdateSettings { s -> s.copy(incognitoMode = !s.incognitoMode) } }
                )
            }
        }

        // Display Bento Group
        item {
            GlassBentoCard(modifier = Modifier.fillMaxWidth()) {
                GroupLabel("Display")
                SettingToggleRow(
                    icon = Icons.Outlined.Contrast,
                    title = "Deep Abyss OLED",
                    subtitle = "Darker black backing for Nothing 3a Lite AMOLED",
                    checked = settings.deepAbyssOled,
                    onToggle = { onUpdateSettings { s -> s.copy(deepAbyssOled = !s.deepAbyssOled) } }
                )
            }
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

    if (showMusicAppDialog) {
        val apps = remember { MusicAppLauncher.discoverMusicApps(context) }
        AlertDialog(
            onDismissRequest = { showMusicAppDialog = false },
            containerColor = Color(0xFF0A1D2B),
            title = { Text("Preferred music app", color = AppColors.TextPrimary, fontWeight = FontWeight.Bold) },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .clip(RoundedCornerShape(12.dp))
                            .background(if (settings.preferredMusicAppPkg.isBlank()) Color(0x2838E8FF) else Color(0x14FFFFFF))
                            .clickable {
                                onUpdateSettings { it.copy(preferredMusicAppPkg = "", preferredMusicAppLabel = "Ask every time") }
                                showMusicAppDialog = false
                            }
                            .padding(12.dp),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Icon(Icons.Outlined.Tune, null, tint = AppColors.Aqua, modifier = Modifier.size(18.dp))
                        Spacer(Modifier.width(10.dp))
                        Text("Ask every time", color = AppColors.TextPrimary, fontSize = 14.sp)
                    }
                    apps.forEach { app ->
                        val active = settings.preferredMusicAppPkg == app.packageName
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .clip(RoundedCornerShape(12.dp))
                                .background(if (active) Color(0x2838E8FF) else Color(0x14FFFFFF))
                                .clickable {
                                    onUpdateSettings { it.copy(preferredMusicAppPkg = app.packageName, preferredMusicAppLabel = app.label) }
                                    showMusicAppDialog = false
                                }
                                .padding(12.dp),
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Icon(Icons.Outlined.LibraryMusic, null, tint = AppColors.Aqua, modifier = Modifier.size(18.dp))
                            Spacer(Modifier.width(10.dp))
                            Text(app.label, color = AppColors.TextPrimary, fontSize = 14.sp, modifier = Modifier.weight(1f))
                            if (active) Icon(Icons.Outlined.Check, null, tint = AppColors.Aqua, modifier = Modifier.size(16.dp))
                        }
                    }
                }
            },
            confirmButton = {
                TextButton(onClick = { showMusicAppDialog = false }) { Text("Done", color = AppColors.Aqua) }
            }
        )
    }
}

@Composable
private fun GroupLabel(text: String) {
    Text(
        text = text.uppercase(),
        color = AppColors.Aqua,
        fontSize = 11.sp,
        fontWeight = FontWeight.Bold,
        letterSpacing = 0.8.sp,
        modifier = Modifier.padding(bottom = 8.dp)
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
            .clickable(onClick = onClick)
            .padding(vertical = 13.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        Icon(icon, null, tint = AppColors.TextSecondary, modifier = Modifier.size(20.dp))
        Spacer(Modifier.width(13.dp))
        Text(title, color = AppColors.TextPrimary, fontSize = 14.sp, fontWeight = FontWeight.Medium, modifier = Modifier.weight(1f))
        Text(trailingText, color = AppColors.TextSecondary, fontSize = 12.sp)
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
            .clickable(onClick = onToggle)
            .padding(vertical = 10.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        Icon(icon, null, tint = AppColors.TextSecondary, modifier = Modifier.size(20.dp))
        Spacer(Modifier.width(13.dp))
        Column(modifier = Modifier.weight(1f)) {
            Text(title, color = AppColors.TextPrimary, fontSize = 14.sp, fontWeight = FontWeight.Medium)
            Text(subtitle, color = AppColors.TextMuted, fontSize = 11.sp, lineHeight = 14.sp)
        }
        Spacer(Modifier.width(10.dp))
        Switch(
            checked = checked,
            onCheckedChange = { onToggle() },
            colors = SwitchDefaults.colors(
                checkedThumbColor = Color(0xFF03141C),
                checkedTrackColor = AppColors.Aqua,
                uncheckedTrackColor = Color(0x22FFFFFF)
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
        containerColor = Color(0xFF0A1D2B),
        title = { Text("Music ID APIs", color = AppColors.TextPrimary, fontWeight = FontWeight.Bold) },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                Text(
                    "Free AudD demo sampling runs automatically with no key. Add your own ACRCloud or AudD key for full-video background song accuracy.",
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
                colors = ButtonDefaults.buttonColors(containerColor = AppColors.Aqua, contentColor = Color(0xFF03141C))
            ) {
                Text("Save", fontWeight = FontWeight.Bold)
            }
        },
        dismissButton = {
            TextButton(onClick = onDismiss) { Text("Cancel", color = AppColors.TextSecondary) }
        }
    )
}
