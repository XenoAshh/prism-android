package com.soundid.saver

import android.Manifest
import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.graphics.Color as AndroidColor
import android.os.Build
import android.os.Bundle
import android.widget.Toast
import androidx.activity.ComponentActivity
import androidx.activity.SystemBarStyle
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.soundid.saver.data.*
import com.soundid.saver.engine.DownloadEngine
import com.soundid.saver.engine.JunkCleaner
import com.soundid.saver.engine.MusicRecognizer
import com.soundid.saver.engine.UrlHelper
import com.soundid.saver.service.DownloadService
import com.soundid.saver.ui.*
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull
import java.io.File

class MainActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge(
            statusBarStyle = SystemBarStyle.dark(AndroidColor.TRANSPARENT),
            navigationBarStyle = SystemBarStyle.dark(AndroidColor.TRANSPARENT)
        )
        val initialMusicUrl = intent?.getStringExtra(EXTRA_MUSIC_URL).orEmpty()
        setContent {
            MainApp(initialMusicUrl = initialMusicUrl)
        }
    }

    companion object {
        const val EXTRA_MUSIC_URL = "extra_music_url"
    }
}

private enum class Tab { DOWNLOAD, MUSIC_ID, SETTINGS }

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun MainApp(initialMusicUrl: String) {
    val context = LocalContext.current
    val app = context.applicationContext as SoundIDApp
    val scope = rememberCoroutineScope()
    val prefs = remember { AppPreferences(context) }
    val settings by prefs.settingsFlow.collectAsState(initial = UserSettings())
    val tasks by DownloadEngine.tasks.collectAsState()
    val engineReady by app.engineReady.collectAsState()

    var tab by remember { mutableStateOf(if (initialMusicUrl.isNotBlank()) Tab.MUSIC_ID else Tab.DOWNLOAD) }
    var showJunkScreen by remember { mutableStateOf(false) }
    var crashLogText by remember { mutableStateOf<String?>(null) }

    // Download state
    var dlUrl by remember { mutableStateOf("") }
    var sheetPreview by remember { mutableStateOf<MediaPreview?>(null) }
    var sheetLoading by remember { mutableStateOf(false) }
    var sheetError by remember { mutableStateOf<String?>(null) }

    // Music ID state (YouTube & Instagram only)
    var musicUrl by remember { mutableStateOf(initialMusicUrl) }
    var musicScanning by remember { mutableStateOf(false) }
    var musicStatus by remember { mutableStateOf("") }
    var musicProgress by remember { mutableStateOf(0f) }
    var musicError by remember { mutableStateOf<String?>(null) }
    var musicTracks by remember { mutableStateOf<List<DetectedTrack>>(emptyList()) }

    // Storage Vault state
    var junkCategories by remember { mutableStateOf<List<JunkCategory>>(emptyList()) }
    var junkScanning by remember { mutableStateOf(false) }
    var updatingEngine by remember { mutableStateOf(false) }

    val notifLauncher = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) {}
    LaunchedEffect(Unit) {
        runCatching {
            val crashFile = File(context.cacheDir, SoundIDApp.CRASH_LOG_FILE)
            if (crashFile.exists()) {
                crashLogText = crashFile.readText()
                crashFile.delete()
            }
        }
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            runCatching { notifLauncher.launch(Manifest.permission.POST_NOTIFICATIONS) }
        }
        junkScanning = true
        junkCategories = runCatching { JunkCleaner.scan(context) }.getOrDefault(emptyList())
        junkScanning = false
    }

    fun pasteUrl(onResult: (String) -> Unit) {
        val cm = context.getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
        val txt = cm.primaryClip?.getItemAt(0)?.coerceToText(context)?.toString()
        val extracted = UrlHelper.extractUrl(txt)
        if (extracted != null) onResult(extracted)
        else Toast.makeText(context, "No video link in clipboard", Toast.LENGTH_SHORT).show()
    }

    fun openDownloadSheet(rawUrl: String) {
        val clean = UrlHelper.extractUrl(rawUrl) ?: rawUrl.trim()
        if (clean.isBlank()) {
            Toast.makeText(context, "Paste a video link first", Toast.LENGTH_SHORT).show()
            return
        }
        sheetError = null
        sheetLoading = true
        sheetPreview = MediaPreview(
            url = clean,
            title = if (engineReady) "Fetching formats…" else "Preparing engine…",
            uploader = UrlHelper.platformLabel(clean),
            durationSec = 0,
            thumbnailUrl = "",
            quickOptions = DownloadEngine.defaultQuickOptions(),
            allOptions = DownloadEngine.allQualityOptions()
        )
        scope.launch {
            withTimeoutOrNull(12_000L) { app.engineReady.first { it } }
            runCatching { DownloadEngine.fetchPreview(clean) }
                .onSuccess { sheetPreview = it }
                .onFailure { sheetError = it.message?.take(120) ?: "Using quick formats" }
            sheetLoading = false
        }
    }

    fun runMusicScan() {
        val clean = UrlHelper.extractUrl(musicUrl) ?: musicUrl.trim()
        if (!UrlHelper.isSupportedForMusicId(clean)) {
            musicError = "Music ID supports YouTube and Instagram links only."
            return
        }
        musicScanning = true
        musicError = null
        musicTracks = emptyList()
        scope.launch {
            musicStatus = if (engineReady) "Starting scan…" else "Preparing engine…"
            withTimeoutOrNull(12_000L) { app.engineReady.first { it } }
            MusicRecognizer.scan(context, clean, settings) { msg, pct ->
                musicStatus = msg
                musicProgress = pct
            }.onSuccess {
                musicTracks = it
            }.onFailure {
                musicError = it.message ?: "Recognition failed"
            }
            musicScanning = false
        }
    }

    val totalJunkBytes = junkCategories.filter { it.id != "large" }.sumOf { it.totalBytes }
    val largeBytes = junkCategories.firstOrNull { it.id == "large" }?.totalBytes ?: 0L

    SoundIDTheme(deepAbyssOled = settings.deepAbyssOled) {
        if (showJunkScreen) {
            JunkCleanerScreen(
                categories = junkCategories,
                scanning = junkScanning,
                deepAbyssOled = settings.deepAbyssOled,
                onToggleExpand = { id ->
                    junkCategories = junkCategories.map { if (it.id == id) it.copy(expanded = !it.expanded) else it }
                },
                onToggleCategory = { id ->
                    junkCategories = junkCategories.map { cat ->
                        if (cat.id != id) cat else {
                            val next = !cat.allSelected
                            cat.copy(items = cat.items.map { it.copy(selected = next) })
                        }
                    }
                },
                onToggleFile = { catId, path ->
                    junkCategories = junkCategories.map { cat ->
                        if (cat.id != catId) cat else cat.copy(
                            items = cat.items.map { if (it.file.absolutePath == path) it.copy(selected = !it.selected) else it }
                        )
                    }
                },
                onCleanSelected = {
                    scope.launch {
                        val freed = JunkCleaner.cleanSelected(junkCategories)
                        Toast.makeText(context, "Cleaned ${formatBytes(freed)}", Toast.LENGTH_SHORT).show()
                        junkScanning = true
                        junkCategories = runCatching { JunkCleaner.scan(context) }.getOrDefault(emptyList())
                        junkScanning = false
                    }
                },
                onBack = { showJunkScreen = false }
            )
            return@SoundIDTheme
        }

        AquaticBackground(deepAbyssOled = settings.deepAbyssOled) {
            Box(
                modifier = Modifier
                    .fillMaxSize()
                    .statusBarsPadding()
            ) {
                when (tab) {
                    Tab.DOWNLOAD -> {
                        LazyColumn(
                            modifier = Modifier
                                .fillMaxSize()
                                .padding(horizontal = 16.dp),
                            contentPadding = PaddingValues(top = 14.dp, bottom = 112.dp),
                            verticalArrangement = Arrangement.spacedBy(12.dp)
                        ) {
                            // Clean Hero Brand Row
                            item {
                                Row(
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .padding(horizontal = 2.dp, vertical = 2.dp),
                                    verticalAlignment = Alignment.CenterVertically,
                                    horizontalArrangement = Arrangement.SpaceBetween
                                ) {
                                    Row(verticalAlignment = Alignment.CenterVertically) {
                                        Image(
                                            painter = painterResource(R.drawable.ic_launcher_fg),
                                            contentDescription = "SoundID",
                                            modifier = Modifier
                                                .size(44.dp)
                                                .clip(RoundedCornerShape(13.dp))
                                                .border(1.dp, Color(0x44B8F2FF), RoundedCornerShape(13.dp))
                                        )
                                        Spacer(Modifier.width(12.dp))
                                        Column {
                                            Text("SoundID", color = AppColors.TextPrimary, fontSize = 22.sp, fontWeight = FontWeight.Bold)
                                            Text("Media Saver · MP3 & MP4 4K", color = AppColors.TextSecondary, fontSize = 12.sp)
                                        }
                                    }
                                    GlassChip(active = engineReady) {
                                        Box(
                                            modifier = Modifier
                                                .size(7.dp)
                                                .clip(CircleShape)
                                                .background(if (engineReady) AppColors.SuccessMint else AppColors.WarnAmber)
                                        )
                                        Spacer(Modifier.width(6.dp))
                                        Text(
                                            if (engineReady) "Ready" else "Loading",
                                            color = AppColors.TextPrimary,
                                            fontSize = 11.sp,
                                            fontWeight = FontWeight.SemiBold
                                        )
                                    }
                                }
                            }

                            // Main Link Bento Card
                            item {
                                GlassBentoCard(modifier = Modifier.fillMaxWidth(), contentPadding = PaddingValues(18.dp)) {
                                    Text(
                                        "Save from any link",
                                        color = AppColors.TextPrimary,
                                        fontSize = 17.sp,
                                        fontWeight = FontWeight.Bold
                                    )
                                    Spacer(Modifier.height(3.dp))
                                    Text(
                                        "YouTube, Instagram, TikTok, X, Reddit & 1000+ sites",
                                        color = AppColors.TextSecondary,
                                        fontSize = 12.sp
                                    )
                                    Spacer(Modifier.height(14.dp))
                                    OutlinedTextField(
                                        value = dlUrl,
                                        onValueChange = { dlUrl = it },
                                        modifier = Modifier.fillMaxWidth(),
                                        placeholder = { Text("Paste video link…", color = AppColors.TextMuted, fontSize = 14.sp) },
                                        singleLine = true,
                                        shape = RoundedCornerShape(16.dp),
                                        trailingIcon = {
                                            IconButton(onClick = { pasteUrl { dlUrl = it } }) {
                                                Icon(Icons.Outlined.ContentPaste, contentDescription = "Paste", tint = AppColors.Aqua)
                                            }
                                        },
                                        colors = OutlinedTextFieldDefaults.colors(
                                            focusedBorderColor = AppColors.Aqua,
                                            unfocusedBorderColor = Color(0x33FFFFFF),
                                            focusedContainerColor = Color(0x3305131E),
                                            unfocusedContainerColor = Color(0x2805131E),
                                            focusedTextColor = AppColors.TextPrimary,
                                            unfocusedTextColor = AppColors.TextPrimary
                                        )
                                    )
                                    Spacer(Modifier.height(12.dp))
                                    AquaPillButton(
                                        onClick = { openDownloadSheet(dlUrl) },
                                        modifier = Modifier.fillMaxWidth()
                                    ) {
                                        Icon(Icons.Outlined.Download, null, tint = Color(0xFF03141C), modifier = Modifier.size(19.dp))
                                        Spacer(Modifier.width(8.dp))
                                        Text("Choose Format & Download", fontSize = 15.sp, fontWeight = FontWeight.Bold, color = Color(0xFF03141C))
                                    }
                                }
                            }

                            // 2-Column Symmetric Bento Utility Tiles (Thermal Shield + Storage Vault)
                            item {
                                Row(
                                    modifier = Modifier.fillMaxWidth(),
                                    horizontalArrangement = Arrangement.spacedBy(12.dp)
                                ) {
                                    GlassBentoCard(
                                        modifier = Modifier.weight(1f),
                                        onClick = {
                                            scope.launch {
                                                prefs.update { it.copy(thermalCooldown = !it.thermalCooldown) }
                                            }
                                        }
                                    ) {
                                        Box(
                                            modifier = Modifier
                                                .size(36.dp)
                                                .clip(RoundedCornerShape(11.dp))
                                                .background(
                                                    if (settings.thermalCooldown) Color(0x262EE6B8) else Color(0x26FFC857)
                                                ),
                                            contentAlignment = Alignment.Center
                                        ) {
                                            Icon(
                                                Icons.Outlined.AcUnit,
                                                null,
                                                tint = if (settings.thermalCooldown) AppColors.SuccessMint else AppColors.WarnAmber,
                                                modifier = Modifier.size(19.dp)
                                            )
                                        }
                                        Spacer(Modifier.height(12.dp))
                                        Text(
                                            if (settings.thermalCooldown) "Cool-Down" else "Turbo",
                                            color = AppColors.TextPrimary,
                                            fontSize = 15.sp,
                                            fontWeight = FontWeight.Bold
                                        )
                                        Text(
                                            if (settings.thermalCooldown) "2T · zero heat" else "4T · max speed",
                                            color = AppColors.TextSecondary,
                                            fontSize = 11.sp
                                        )
                                    }

                                    GlassBentoCard(
                                        modifier = Modifier.weight(1f),
                                        onClick = {
                                            showJunkScreen = true
                                            scope.launch {
                                                junkScanning = true
                                                junkCategories = runCatching { JunkCleaner.scan(context) }.getOrDefault(emptyList())
                                                junkScanning = false
                                            }
                                        }
                                    ) {
                                        Box(
                                            modifier = Modifier
                                                .size(36.dp)
                                                .clip(RoundedCornerShape(11.dp))
                                                .background(Color(0x2638E8FF)),
                                            contentAlignment = Alignment.Center
                                        ) {
                                            Icon(Icons.Outlined.CleaningServices, null, tint = AppColors.Aqua, modifier = Modifier.size(19.dp))
                                        }
                                        Spacer(Modifier.height(12.dp))
                                        Text(
                                            formatBytes(totalJunkBytes),
                                            color = AppColors.TextPrimary,
                                            fontSize = 15.sp,
                                            fontWeight = FontWeight.Bold
                                        )
                                        Text("Storage Vault", color = AppColors.TextSecondary, fontSize = 11.sp)
                                    }
                                }
                            }

                            // Queue / History Header
                            item {
                                Text(
                                    text = "Downloads (${tasks.size})",
                                    color = AppColors.TextSecondary,
                                    fontSize = 13.sp,
                                    fontWeight = FontWeight.SemiBold,
                                    modifier = Modifier.padding(horizontal = 4.dp, vertical = 2.dp)
                                )
                            }

                            if (tasks.isEmpty()) {
                                item {
                                    GlassBentoCard(modifier = Modifier.fillMaxWidth()) {
                                        Row(
                                            verticalAlignment = Alignment.CenterVertically,
                                            horizontalArrangement = Arrangement.spacedBy(12.dp)
                                        ) {
                                            Icon(Icons.Outlined.IosShare, null, tint = AppColors.Aqua, modifier = Modifier.size(22.dp))
                                            Text(
                                                "Tap Share → SoundID inside YouTube, Instagram, or Chrome for the instant popup sheet.",
                                                color = AppColors.TextSecondary,
                                                fontSize = 12.sp,
                                                lineHeight = 17.sp
                                            )
                                        }
                                    }
                                }
                            } else {
                                items(tasks, key = { it.id }) { task ->
                                    DownloadTaskCard(task) { DownloadEngine.cancelTask(task.id) }
                                }
                            }
                        }
                    }

                    Tab.MUSIC_ID -> MusicIdScreen(
                        url = musicUrl,
                        onUrlChange = { musicUrl = it },
                        scanning = musicScanning,
                        statusText = musicStatus,
                        progress = musicProgress,
                        errorText = musicError,
                        tracks = musicTracks,
                        settings = settings,
                        onScan = { runMusicScan() },
                        onPaste = { pasteUrl { musicUrl = it } },
                        onSavePreferredApp = { pkg, label ->
                            scope.launch {
                                prefs.update { it.copy(preferredMusicAppPkg = pkg, preferredMusicAppLabel = label) }
                            }
                        }
                    )

                    Tab.SETTINGS -> SettingsScreen(
                        settings = settings,
                        junkBytes = totalJunkBytes,
                        largeBytes = largeBytes,
                        updatingEngine = updatingEngine,
                        onUpdateSettings = { transform -> scope.launch { prefs.update(transform) } },
                        onUpdateEngine = {
                            updatingEngine = true
                            scope.launch {
                                val res = DownloadEngine.updateEngine(context)
                                Toast.makeText(
                                    context,
                                    res.fold({ "yt-dlp: $it" }, { "Update failed: ${it.message?.take(60)}" }),
                                    Toast.LENGTH_SHORT
                                ).show()
                                updatingEngine = false
                            }
                        },
                        onOpenJunkCleaner = {
                            showJunkScreen = true
                            scope.launch {
                                junkScanning = true
                                junkCategories = runCatching { JunkCleaner.scan(context) }.getOrDefault(emptyList())
                                junkScanning = false
                            }
                        }
                    )
                }

                // Floating Aquatic Glass Pill Bottom Navigation Bar
                FloatingGlassBottomBar(
                    current = tab,
                    onSelect = { next ->
                        tab = next
                        if (next == Tab.SETTINGS || next == Tab.DOWNLOAD) {
                            scope.launch { junkCategories = runCatching { JunkCleaner.scan(context) }.getOrDefault(emptyList()) }
                        }
                    },
                    modifier = Modifier
                        .align(Alignment.BottomCenter)
                        .navigationBarsPadding()
                        .padding(bottom = 14.dp, start = 20.dp, end = 20.dp)
                )
            }
        }

        // Download Bottom Sheet
        sheetPreview?.let { preview ->
            ModalBottomSheet(
                onDismissRequest = { sheetPreview = null },
                containerColor = Color.Transparent,
                dragHandle = null
            ) {
                DownloadSheetContent(
                    preview = preview,
                    loading = sheetLoading,
                    errorText = sheetError,
                    onDownload = { opt ->
                        val task = DownloadTask(
                            url = preview.url,
                            title = preview.title.ifBlank { "Video" },
                            option = opt,
                            thumbnailUrl = preview.thumbnailUrl
                        )
                        DownloadService.start(context, task, settings.incognitoMode)
                        sheetPreview = null
                        dlUrl = ""
                        Toast.makeText(context, "Downloading ${opt.label}…", Toast.LENGTH_SHORT).show()
                    },
                    onFindSongs = {
                        musicUrl = preview.url
                        sheetPreview = null
                        tab = Tab.MUSIC_ID
                        runMusicScan()
                    },
                    onDismiss = { sheetPreview = null }
                )
            }
        }

        crashLogText?.let { trace ->
            AlertDialog(
                onDismissRequest = { crashLogText = null },
                containerColor = Color(0xFF0A1D2B),
                title = { Text("Last crash report", color = AppColors.TextPrimary) },
                text = {
                    Column(modifier = Modifier.heightIn(max = 260.dp).verticalScroll(rememberScrollState())) {
                        Text(trace, color = AppColors.TextSecondary, fontSize = 11.sp, fontFamily = FontFamily.Monospace)
                    }
                },
                confirmButton = {
                    Button(
                        onClick = {
                            val cm = context.getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
                            cm.setPrimaryClip(ClipData.newPlainText("SoundID crash", trace))
                            Toast.makeText(context, "Copied crash report", Toast.LENGTH_SHORT).show()
                            crashLogText = null
                        },
                        colors = ButtonDefaults.buttonColors(containerColor = AppColors.Aqua, contentColor = Color(0xFF03141C))
                    ) { Text("Copy", fontWeight = FontWeight.Bold) }
                },
                dismissButton = {
                    TextButton(onClick = { crashLogText = null }) { Text("Close", color = AppColors.TextSecondary) }
                }
            )
        }
    }
}

@Composable
private fun FloatingGlassBottomBar(
    current: Tab,
    onSelect: (Tab) -> Unit,
    modifier: Modifier = Modifier
) {
    val barBg = Brush.horizontalGradient(
        listOf(Color(0xD80A1F2D), Color(0xE00C2B3A), Color(0xD80A1F2D))
    )
    Row(
        modifier = modifier
            .clip(CircleShape)
            .background(barBg)
            .border(1.dp, Color(0x55B8F2FF), CircleShape)
            .padding(horizontal = 6.dp, vertical = 6.dp),
        horizontalArrangement = Arrangement.spacedBy(4.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        GlassNavItem(Icons.Outlined.Download, "Download", current == Tab.DOWNLOAD) { onSelect(Tab.DOWNLOAD) }
        GlassNavItem(Icons.Outlined.GraphicEq, "Music ID", current == Tab.MUSIC_ID) { onSelect(Tab.MUSIC_ID) }
        GlassNavItem(Icons.Outlined.Settings, "Settings", current == Tab.SETTINGS) { onSelect(Tab.SETTINGS) }
    }
}

@Composable
private fun GlassNavItem(
    icon: ImageVector,
    label: String,
    active: Boolean,
    onClick: () -> Unit
) {
    Row(
        modifier = Modifier
            .clip(CircleShape)
            .background(if (active) Color(0x3638E8FF) else Color.Transparent)
            .then(if (active) Modifier.border(0.8.dp, Color(0x7038E8FF), CircleShape) else Modifier)
            .clickable(onClick = onClick)
            .padding(horizontal = if (active) 18.dp else 14.dp, vertical = 10.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        Icon(icon, contentDescription = label, tint = if (active) AppColors.Aqua else AppColors.TextSecondary, modifier = Modifier.size(19.dp))
        if (active) {
            Spacer(Modifier.width(6.dp))
            Text(label, color = AppColors.TextPrimary, fontSize = 13.sp, fontWeight = FontWeight.SemiBold)
        }
    }
}

@Composable
private fun DownloadTaskCard(task: DownloadTask, onCancel: () -> Unit) {
    GlassBentoCard(modifier = Modifier.fillMaxWidth(), cornerRadius = 18.dp, contentPadding = PaddingValues(14.dp)) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Box(
                modifier = Modifier
                    .size(38.dp)
                    .clip(RoundedCornerShape(11.dp))
                    .background(Color(0x2638E8FF)),
                contentAlignment = Alignment.Center
            ) {
                Icon(
                    imageVector = if (task.option.kind == MediaKind.AUDIO) Icons.Outlined.MusicNote else Icons.Outlined.SmartDisplay,
                    contentDescription = null,
                    tint = AppColors.Aqua,
                    modifier = Modifier.size(20.dp)
                )
            }
            Spacer(Modifier.width(12.dp))
            Column(modifier = Modifier.weight(1f)) {
                Text(task.title, color = AppColors.TextPrimary, fontSize = 14.sp, fontWeight = FontWeight.SemiBold, maxLines = 1, overflow = TextOverflow.Ellipsis)
                Text("${task.option.label} · ${task.statusLine}", color = AppColors.TextSecondary, fontSize = 11.sp, maxLines = 1)
            }
            if (task.status == DownloadStatus.RUNNING || task.status == DownloadStatus.QUEUED) {
                IconButton(onClick = onCancel, modifier = Modifier.size(30.dp)) {
                    Icon(Icons.Outlined.Close, contentDescription = "Cancel", tint = AppColors.TextSecondary, modifier = Modifier.size(18.dp))
                }
            }
        }
        if (task.status == DownloadStatus.RUNNING) {
            Spacer(Modifier.height(8.dp))
            LinearProgressIndicator(
                progress = { task.progress },
                modifier = Modifier
                    .fillMaxWidth()
                    .height(4.dp)
                    .clip(CircleShape),
                color = AppColors.Aqua,
                trackColor = Color(0x22FFFFFF)
            )
        }
    }
}
