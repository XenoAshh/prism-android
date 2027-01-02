package com.soundid.saver.ui

import android.app.ActivityManager
import android.content.Context
import android.os.Debug
import android.os.Process
import android.os.SystemClock
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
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
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import kotlinx.coroutines.delay
import com.soundid.saver.data.AppThemeMode
import com.soundid.saver.data.UserSettings
import com.soundid.saver.data.formatBytes
import com.soundid.saver.engine.MusicAppLauncher

/**
 * Clean, minimal Settings Screen:
 * - Appearance theme picker: Blue (Aquatic), Yellow (Solar), Black (OLED Bento)
 * - Storage Vault cleaner (moved here from Download home screen)
 * - Preferred music app (Spotify, Echo Music, Spotishit, YT Music, etc.)
 * - Essential everyday toggles only (no nerdy clutter)
 */
@Composable
fun SettingsScreen(
    settings: UserSettings,
    junkBytes: Long,
    largeBytes: Long,
    vaultCount: Int,
    updatingEngine: Boolean,
    onUpdateSettings: ((UserSettings) -> UserSettings) -> Unit,
    onUpdateEngine: () -> Unit,
    onOpenJunkCleaner: () -> Unit,
    onOpenVault: () -> Unit
) {
    val context = LocalContext.current
    val p = LocalAppPalette.current
    var showMusicAppDialog by remember { mutableStateOf(false) }
    var showVaultModeDialog by remember { mutableStateOf(false) }

    LazyColumn(
        modifier = Modifier
            .fillMaxSize()
            .padding(horizontal = 16.dp),
        contentPadding = PaddingValues(top = 14.dp, bottom = 128.dp),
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

        // Appearance Theme Picker: Blue / Yellow / Black
        item {
            GlassBentoCard(modifier = Modifier.fillMaxWidth()) {
                GroupLabel("Appearance")
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(10.dp)
                ) {
                    ThemeSwatchCard(
                        mode = AppThemeMode.BLUE,
                        selected = settings.themeMode == AppThemeMode.BLUE,
                        bg = Color(0xFF061622),
                        glow = Color(0xFF38E8FF),
                        glow2 = Color(0xFF14B8A6),
                        modifier = Modifier.weight(1f)
                    ) {
                        onUpdateSettings { it.copy(themeMode = AppThemeMode.BLUE) }
                    }
                    ThemeSwatchCard(
                        mode = AppThemeMode.YELLOW,
                        selected = settings.themeMode == AppThemeMode.YELLOW,
                        bg = Color(0xFF171206),
                        glow = Color(0xFFFFD12B),
                        glow2 = Color(0xFFF59E0B),
                        modifier = Modifier.weight(1f)
                    ) {
                        onUpdateSettings { it.copy(themeMode = AppThemeMode.YELLOW) }
                    }
                    ThemeSwatchCard(
                        mode = AppThemeMode.BLACK,
                        selected = settings.themeMode == AppThemeMode.BLACK,
                        bg = Color(0xFF000000),
                        glow = Color(0xFF27272A),
                        glow2 = Color(0xFF09090B),
                        modifier = Modifier.weight(1f)
                    ) {
                        onUpdateSettings { it.copy(themeMode = AppThemeMode.BLACK) }
                    }
                }
            }
        }

        // Private Vault (passcode + optional biometric, dual storage mode)
        item {
            GlassBentoCard(
                modifier = Modifier.fillMaxWidth(),
                onClick = onOpenVault
            ) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Box(
                        modifier = Modifier
                            .size(44.dp)
                            .clip(RoundedCornerShape(14.dp))
                            .background(p.accent.copy(alpha = 0.16f)),
                        contentAlignment = Alignment.Center
                    ) {
                        Icon(Icons.Outlined.Lock, null, tint = p.accent, modifier = Modifier.size(22.dp))
                    }
                    Spacer(Modifier.width(14.dp))
                    Column(modifier = Modifier.weight(1f)) {
                        Text("Private Vault", color = AppColors.TextPrimary, fontSize = 15.sp, fontWeight = FontWeight.Bold)
                        Text(
                            when {
                                settings.vaultPinHash.isBlank() -> "Hide videos & MP3s from Gallery"
                                settings.vaultStorageMode == com.soundid.saver.data.VaultStorageMode.HIDE_ON_DEVICE ->
                                    "Mode: Hide on device (returns when removed)"
                                else -> "Mode: Vault only (deletes original)"
                            },
                            color = AppColors.TextSecondary,
                            fontSize = 12.sp
                        )
                    }
                    Row(
                        modifier = Modifier
                            .clip(CircleShape)
                            .background(Color(0x24FFFFFF))
                            .padding(horizontal = 11.dp, vertical = 5.dp),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Text(
                            if (settings.vaultPinHash.isBlank()) "Set up" else "$vaultCount hidden",
                            color = AppColors.TextPrimary,
                            fontSize = 11.sp,
                            fontWeight = FontWeight.SemiBold
                        )
                    }
                }
            }
        }

        // Storage Vault (junk file removal lives here only)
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
                            .background(p.accent.copy(alpha = 0.16f)),
                        contentAlignment = Alignment.Center
                    ) {
                        Icon(Icons.Outlined.CleaningServices, null, tint = p.accent, modifier = Modifier.size(22.dp))
                    }
                    Spacer(Modifier.width(14.dp))
                    Column(modifier = Modifier.weight(1f)) {
                        Text("Storage Vault", color = AppColors.TextPrimary, fontSize = 15.sp, fontWeight = FontWeight.Bold)
                        Text(
                            if (largeBytes > 0) "Includes ${formatBytes(largeBytes)} in large files" else "Clean cache & leftover files",
                            color = AppColors.TextSecondary,
                            fontSize = 12.sp
                        )
                    }
                    Row(
                        modifier = Modifier
                            .clip(CircleShape)
                            .background(p.accent)
                            .padding(horizontal = 11.dp, vertical = 5.dp),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Text(formatBytes(junkBytes), color = p.onAccent, fontSize = 12.sp, fontWeight = FontWeight.Bold)
                    }
                }
            }
        }

        // Everyday options only
        item {
            GlassBentoCard(modifier = Modifier.fillMaxWidth()) {
                GroupLabel("General")
                SettingNavRow(
                    icon = Icons.Outlined.Lock,
                    title = "Vault storage mode",
                    trailingText = if (settings.vaultStorageMode == com.soundid.saver.data.VaultStorageMode.HIDE_ON_DEVICE) "Hide" else "Vault only",
                    onClick = { showVaultModeDialog = true }
                )
                HorizontalDivider(color = AppColors.Divider)
                SettingNavRow(
                    icon = Icons.Outlined.LibraryMusic,
                    title = "Music app",
                    trailingText = settings.preferredMusicAppLabel,
                    onClick = { showMusicAppDialog = true }
                )
                HorizontalDivider(color = AppColors.Divider)
                SettingToggleRow(
                    icon = Icons.Outlined.AcUnit,
                    title = "Cool-down mode",
                    subtitle = "Prevents phone heating",
                    checked = settings.thermalCooldown,
                    onToggle = { onUpdateSettings { s -> s.copy(thermalCooldown = !s.thermalCooldown) } }
                )
                HorizontalDivider(color = AppColors.Divider)
                SettingToggleRow(
                    icon = Icons.Outlined.Album,
                    title = "Embed cover & tags",
                    subtitle = "Save song art & title into MP3",
                    checked = settings.embedMetadata,
                    onToggle = { onUpdateSettings { s -> s.copy(embedMetadata = !s.embedMetadata) } }
                )
                if (settings.hiddenHistoryPaths.isNotEmpty()) {
                    HorizontalDivider(color = AppColors.Divider)
                    SettingNavRow(
                        icon = Icons.Outlined.Visibility,
                        title = "Restore hidden history",
                        trailingText = "${settings.hiddenHistoryPaths.size} hidden",
                        onClick = { onUpdateSettings { it.copy(hiddenHistoryPaths = emptySet()) } }
                    )
                }
                HorizontalDivider(color = AppColors.Divider)
                SettingNavRow(
                    icon = Icons.Outlined.SystemUpdate,
                    title = if (updatingEngine) "Updating…" else "Update downloader",
                    trailingText = if (updatingEngine) "Wait" else "Check",
                    onClick = { if (!updatingEngine) onUpdateEngine() }
                )
            }
        }

        // Live RAM & CPU usage monitor (polls only while Settings is visible)
        item {
            SystemMonitorCard()
        }
    }

    if (showVaultModeDialog) {
        AlertDialog(
            onDismissRequest = { showVaultModeDialog = false },
            containerColor = p.dialogBg,
            title = { Text("Vault storage mode", color = AppColors.TextPrimary, fontWeight = FontWeight.Bold) },
            text = {
                VaultStorageModePicker(
                    selected = settings.vaultStorageMode,
                    onSelect = { mode ->
                        onUpdateSettings { it.copy(vaultStorageMode = mode) }
                        showVaultModeDialog = false
                    }
                )
            },
            confirmButton = {
                TextButton(onClick = { showVaultModeDialog = false }) { Text("Done", color = p.accent) }
            }
        )
    }

    if (showMusicAppDialog) {
        val apps = remember { MusicAppLauncher.discoverMusicApps(context) }
        AlertDialog(
            onDismissRequest = { showMusicAppDialog = false },
            containerColor = p.dialogBg,
            title = { Text("Music app", color = AppColors.TextPrimary, fontWeight = FontWeight.Bold) },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .clip(RoundedCornerShape(12.dp))
                            .background(if (settings.preferredMusicAppPkg.isBlank()) p.navActivePill else Color(0x14FFFFFF))
                            .clickable {
                                onUpdateSettings { it.copy(preferredMusicAppPkg = "", preferredMusicAppLabel = "Ask every time") }
                                showMusicAppDialog = false
                            }
                            .padding(12.dp),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Icon(Icons.Outlined.Tune, null, tint = p.accent, modifier = Modifier.size(18.dp))
                        Spacer(Modifier.width(10.dp))
                        Text("Ask every time", color = AppColors.TextPrimary, fontSize = 14.sp)
                    }
                    apps.forEach { app ->
                        val active = settings.preferredMusicAppPkg == app.packageName
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .clip(RoundedCornerShape(12.dp))
                                .background(if (active) p.navActivePill else Color(0x14FFFFFF))
                                .clickable {
                                    onUpdateSettings { it.copy(preferredMusicAppPkg = app.packageName, preferredMusicAppLabel = app.label) }
                                    showMusicAppDialog = false
                                }
                                .padding(12.dp),
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Icon(Icons.Outlined.LibraryMusic, null, tint = p.accent, modifier = Modifier.size(18.dp))
                            Spacer(Modifier.width(10.dp))
                            Text(app.label, color = AppColors.TextPrimary, fontSize = 14.sp, modifier = Modifier.weight(1f))
                            if (active) Icon(Icons.Outlined.Check, null, tint = p.accent, modifier = Modifier.size(16.dp))
                        }
                    }
                }
            },
            confirmButton = {
                TextButton(onClick = { showMusicAppDialog = false }) { Text("Done", color = p.accent) }
            }
        )
    }
}

@Composable
private fun ThemeSwatchCard(
    mode: AppThemeMode,
    selected: Boolean,
    bg: Color,
    glow: Color,
    glow2: Color,
    modifier: Modifier = Modifier,
    onClick: () -> Unit
) {
    val p = LocalAppPalette.current
    val shape = RoundedCornerShape(16.dp)
    Column(
        modifier = modifier
            .clip(shape)
            .background(if (selected) p.navActivePill else Color(0x12FFFFFF))
            .border(
                width = if (selected) 1.5.dp else 1.dp,
                color = if (selected) p.accent else Color(0x26FFFFFF),
                shape = shape
            )
            .clickable(onClick = onClick)
            .padding(8.dp),
        horizontalAlignment = Alignment.CenterHorizontally
    ) {
        Box(
            modifier = Modifier
                .fillMaxWidth()
                .height(48.dp)
                .clip(RoundedCornerShape(11.dp))
                .border(0.8.dp, Color(0x33FFFFFF), RoundedCornerShape(11.dp))
        ) {
            Canvas(modifier = Modifier.fillMaxSize()) {
                drawRect(color = bg)
                if (mode != AppThemeMode.BLACK) {
                    drawCircle(
                        brush = Brush.radialGradient(
                            colors = listOf(glow.copy(alpha = 0.72f), Color.Transparent),
                            center = Offset(size.width * 0.25f, size.height * 0.3f),
                            radius = size.width * 0.75f
                        ),
                        radius = size.width * 0.75f,
                        center = Offset(size.width * 0.25f, size.height * 0.3f)
                    )
                    drawCircle(
                        brush = Brush.radialGradient(
                            colors = listOf(glow2.copy(alpha = 0.55f), Color.Transparent),
                            center = Offset(size.width * 0.85f, size.height * 0.85f),
                            radius = size.width * 0.65f
                        ),
                        radius = size.width * 0.65f,
                        center = Offset(size.width * 0.85f, size.height * 0.85f)
                    )
                } else {
                    drawRoundRect(
                        color = Color(0xFF1A1A1E),
                        topLeft = Offset(size.width * 0.14f, size.height * 0.22f),
                        size = androidx.compose.ui.geometry.Size(size.width * 0.72f, size.height * 0.56f),
                        cornerRadius = androidx.compose.ui.geometry.CornerRadius(10f, 10f)
                    )
                }
            }
            if (selected) {
                Box(
                    modifier = Modifier
                        .align(Alignment.TopEnd)
                        .padding(5.dp)
                        .size(16.dp)
                        .clip(CircleShape)
                        .background(p.accent),
                    contentAlignment = Alignment.Center
                ) {
                    Icon(Icons.Outlined.Check, null, tint = p.onAccent, modifier = Modifier.size(11.dp))
                }
            }
        }
        Spacer(Modifier.height(6.dp))
        Text(
            text = mode.label,
            color = if (selected) AppColors.TextPrimary else AppColors.TextSecondary,
            fontSize = 12.sp,
            fontWeight = if (selected) FontWeight.Bold else FontWeight.Medium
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
    val p = LocalAppPalette.current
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
                checkedThumbColor = p.onAccent,
                checkedTrackColor = p.accent,
                uncheckedTrackColor = Color(0x22FFFFFF)
            )
        )
    }
}

@Composable
private fun SystemMonitorCard() {
    val context = LocalContext.current
    val p = LocalAppPalette.current
    val cores = remember { Runtime.getRuntime().availableProcessors().coerceAtLeast(1) }

    var appRamMb by remember { mutableFloatStateOf(0f) }
    var deviceUsedGb by remember { mutableFloatStateOf(0f) }
    var deviceTotalGb by remember { mutableFloatStateOf(1f) }
    var cpuPercent by remember { mutableFloatStateOf(0f) }

    LaunchedEffect(Unit) {
        val am = context.getSystemService(Context.ACTIVITY_SERVICE) as ActivityManager
        val memInfo = ActivityManager.MemoryInfo()
        var lastCpuMs = Process.getElapsedCpuTime()
        var lastWallMs = SystemClock.elapsedRealtime()

        while (true) {
            val rt = Runtime.getRuntime()
            val javaBytes = rt.totalMemory() - rt.freeMemory()
            val nativeBytes = Debug.getNativeHeapAllocatedSize()
            appRamMb = (javaBytes + nativeBytes) / (1024f * 1024f)

            am.getMemoryInfo(memInfo)
            val totalB = memInfo.totalMem.coerceAtLeast(1L)
            val usedB = (totalB - memInfo.availMem).coerceAtLeast(0L)
            deviceTotalGb = totalB / (1024f * 1024f * 1024f)
            deviceUsedGb = usedB / (1024f * 1024f * 1024f)

            val nowCpuMs = Process.getElapsedCpuTime()
            val nowWallMs = SystemClock.elapsedRealtime()
            val wallDelta = (nowWallMs - lastWallMs).coerceAtLeast(1L)
            val cpuDelta = (nowCpuMs - lastCpuMs).coerceAtLeast(0L)
            cpuPercent = ((cpuDelta.toFloat() / (wallDelta * cores)) * 100f).coerceIn(0f, 100f)
            lastCpuMs = nowCpuMs
            lastWallMs = nowWallMs

            delay(1500L)
        }
    }

    val ramFraction = (deviceUsedGb / deviceTotalGb.coerceAtLeast(0.1f)).coerceIn(0f, 1f)
    val cpuFraction = (cpuPercent / 100f).coerceIn(0f, 1f)

    GlassBentoCard(modifier = Modifier.fillMaxWidth()) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically
        ) {
            GroupLabel("System")
            Spacer(Modifier.weight(1f))
            Row(
                modifier = Modifier
                    .padding(bottom = 8.dp)
                    .clip(CircleShape)
                    .background(p.accent.copy(alpha = 0.14f))
                    .padding(horizontal = 8.dp, vertical = 2.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                Box(
                    modifier = Modifier
                        .size(6.dp)
                        .clip(CircleShape)
                        .background(p.accent)
                )
                Spacer(Modifier.width(5.dp))
                Text("LIVE", color = p.accent, fontSize = 9.sp, fontWeight = FontWeight.Bold, letterSpacing = 0.6.sp)
            }
        }

        MetricBarRow(
            icon = Icons.Outlined.Memory,
            label = "RAM",
            value = "Prism %.0f MB · %.1f / %.1f GB".format(appRamMb, deviceUsedGb, deviceTotalGb),
            progress = ramFraction
        )
        Spacer(Modifier.height(10.dp))
        MetricBarRow(
            icon = Icons.Outlined.Speed,
            label = "CPU",
            value = "%.1f%% · %d cores".format(cpuPercent, cores),
            progress = cpuFraction
        )
    }
}

@Composable
private fun MetricBarRow(
    icon: ImageVector,
    label: String,
    value: String,
    progress: Float
) {
    val p = LocalAppPalette.current
    Column(verticalArrangement = Arrangement.spacedBy(5.dp)) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Icon(icon, null, tint = AppColors.TextSecondary, modifier = Modifier.size(16.dp))
            Spacer(Modifier.width(8.dp))
            Text(label, color = AppColors.TextPrimary, fontSize = 13.sp, fontWeight = FontWeight.SemiBold)
            Spacer(Modifier.weight(1f))
            Text(value, color = AppColors.TextSecondary, fontSize = 11.5.sp)
        }
        Box(
            modifier = Modifier
                .fillMaxWidth()
                .height(6.dp)
                .clip(CircleShape)
                .background(Color(0x1EFFFFFF))
        ) {
            Box(
                modifier = Modifier
                    .fillMaxWidth(progress.coerceIn(0.02f, 1f))
                    .fillMaxHeight()
                    .clip(CircleShape)
                    .background(p.accent)
            )
        }
    }
}
