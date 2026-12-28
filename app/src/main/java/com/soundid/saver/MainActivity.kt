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
import androidx.compose.ui.graphics.Color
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

    // Junk Cleaner state (real scanned sizes!)
    var junkCategories by remember { mutableStateOf<List<JunkCategory>>(emptyList()) }
    var junkScanning by remember { mutableStateOf(false) }
    var updatingEngine by remember { mutableStateOf(false) }

    // Notification permission on Android 13+ & optional crash log recovery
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
            withTimeoutOrNull(12_000L) {
                app.engineReady.first { it }
            }
            runCatching { DownloadEngine.fetchPreview(clean) }
                .onSuccess { sheetPreview = it }
                .onFailure { sheetError = it.message?.take(120) ?: "Could not fetch video info — you can still try downloading." }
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
            musicStatus = if (engineReady) "Fetching audio…" else "Initializing engine…"
            withTimeoutOrNull(12_000L) {
                app.engineReady.first { it }
            }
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
    val tempBytes = junkCategories.firstOrNull { it.id == "temp" }?.totalBytes ?: 0L

    SoundIDTheme(amoledBlack = settings.amoledBlack) {
        if (showJunkScreen) {
            JunkCleanerScreen(
                categories = junkCategories,
                scanning = junkScanning,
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
                        junkCategories = JunkCleaner.scan(context)
                        junkScanning = false
                    }
                },
                onBack = { showJunkScreen = false }
            )
            return@SoundIDTheme
        }

        Scaffold(
            containerColor = MaterialTheme.colorScheme.background,
            bottomBar = {
                NavigationBar(
                    containerColor = if (settings.amoledBlack) Color.Black else Color(0xFF141414),
                    tonalElevation = 0.dp
                ) {
                    NavigationBarItem(
                        selected = tab == Tab.DOWNLOAD,
                        onClick = { tab = Tab.DOWNLOAD },
                        icon = { Icon(Icons.Outlined.Download, null) },
                        label = { Text("Download") },
                        colors = navItemColors()
                    )
                    NavigationBarItem(
                        selected = tab == Tab.MUSIC_ID,
                        onClick = { tab = Tab.MUSIC_ID },
                        icon = { Icon(Icons.Outlined.GraphicEq, null) },
                        label = { Text("Music ID") },
                        colors = navItemColors()
                    )
                    NavigationBarItem(
                        selected = tab == Tab.SETTINGS,
                        onClick = {
                            tab = Tab.SETTINGS
                            scope.launch { junkCategories = JunkCleaner.scan(context) }
                        },
                        icon = { Icon(Icons.Outlined.Settings, null) },
                        label = { Text("Settings") },
                        colors = navItemColors()
                    )
                }
            }
        ) { innerPadding ->
            Box(
                modifier = Modifier
                    .fillMaxSize()
                    .padding(innerPadding)
            ) {
                when (tab) {
                    Tab.DOWNLOAD -> {
                        LazyColumn(
                            modifier = Modifier
                                .fillMaxSize()
                                .padding(horizontal = 18.dp),
                            contentPadding = PaddingValues(top = 14.dp, bottom = 28.dp),
                            verticalArrangement = Arrangement.spacedBy(12.dp)
                        ) {
                            item {
                                Row(verticalAlignment = Alignment.CenterVertically) {
                                    Image(
                                        painter = painterResource(R.drawable.ic_launcher_fg),
                                        contentDescription = "SoundID",
                                        modifier = Modifier
                                            .size(38.dp)
                                            .clip(RoundedCornerShape(10.dp))
                                    )
                                    Spacer(Modifier.width(12.dp))
                                    Column {
                                        Text("SoundID", color = AppColors.TextPrimary, fontSize = 21.sp, fontWeight = FontWeight.Bold)
                                        Text("Any website · MP3 & MP4 all qualities", color = AppColors.TextSecondary, fontSize = 12.sp)
                                    }
                                }
                            }

                            item {
                                OutlinedTextField(
                                    value = dlUrl,
                                    onValueChange = { dlUrl = it },
                                    modifier = Modifier.fillMaxWidth(),
                                    placeholder = { Text("Paste YouTube, Instagram, TikTok, any link…", color = AppColors.TextMuted) },
                                    singleLine = true,
                                    shape = RoundedCornerShape(14.dp),
                                    trailingIcon = {
                                        IconButton(onClick = { pasteUrl { dlUrl = it } }) {
                                            Icon(Icons.Outlined.ContentPaste, contentDescription = "Paste", tint = AppColors.Yellow)
                                        }
                                    },
                                    colors = OutlinedTextFieldDefaults.colors(
                                        focusedBorderColor = AppColors.Yellow,
                                        unfocusedBorderColor = AppColors.Divider,
                                        focusedContainerColor = AppColors.SurfaceCard,
                                        unfocusedContainerColor = AppColors.SurfaceCard
                                    )
                                )
                            }

                            item {
                                Button(
                                    onClick = { openDownloadSheet(dlUrl) },
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .height(50.dp),
                                    shape = RoundedCornerShape(50),
                                    colors = ButtonDefaults.buttonColors(containerColor = AppColors.Yellow, contentColor = Color.Black)
                                ) {
                                    Icon(Icons.Outlined.Download, null, modifier = Modifier.size(18.dp))
                                    Spacer(Modifier.width(8.dp))
                                    Text("Choose Format & Download", fontSize = 15.sp, fontWeight = FontWeight.Bold)
                                }
                            }

                            item {
                                Row(
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .clip(RoundedCornerShape(12.dp))
                                        .background(AppColors.SurfaceCard)
                                        .padding(horizontal = 14.dp, vertical = 10.dp),
                                    verticalAlignment = Alignment.CenterVertically
                                ) {
                                    Icon(Icons.Outlined.AcUnit, null, tint = AppColors.SuccessGreen, modifier = Modifier.size(18.dp))
                                    Spacer(Modifier.width(10.dp))
                                    Text(
                                        text = if (settings.thermalCooldown) "Cool-Down active · stream copy & low CPU heat" else "High-speed mode",
                                        color = AppColors.TextSecondary,
                                        fontSize = 12.sp
                                    )
                                }
                            }

                            item {
                                Text(
                                    text = "Downloads (${tasks.size})",
                                    color = AppColors.TextSecondary,
                                    fontSize = 13.sp,
                                    fontWeight = FontWeight.Medium,
                                    modifier = Modifier.padding(top = 8.dp)
                                )
                            }

                            if (tasks.isEmpty()) {
                                item {
                                    Box(
                                        modifier = Modifier
                                            .fillMaxWidth()
                                            .clip(RoundedCornerShape(16.dp))
                                            .background(AppColors.SurfaceCard)
                                            .padding(24.dp),
                                        contentAlignment = Alignment.Center
                                    ) {
                                        Text(
                                            "Tip: Tap Share → SoundID in YouTube, Instagram, or any browser for the instant bottom popup.",
                                            color = AppColors.TextMuted,
                                            fontSize = 13.sp
                                        )
                                    }
                                }
                            } else {
                                items(tasks, key = { it.id }) { task ->
                                    DownloadTaskRow(task) { DownloadEngine.cancelTask(task.id) }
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
                        onScan = { runMusicScan() },
                        onPaste = { pasteUrl { musicUrl = it } }
                    )

                    Tab.SETTINGS -> SettingsScreen(
                        settings = settings,
                        junkBytes = totalJunkBytes,
                        largeBytes = largeBytes,
                        tempBytes = tempBytes,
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
                                junkCategories = JunkCleaner.scan(context)
                                junkScanning = false
                            }
                        }
                    )
                }
            }
        }

        // Bottom Sheet popup inside main app (exact same sheet used by ShareActivity)
        sheetPreview?.let { preview ->
            ModalBottomSheet(
                onDismissRequest = { sheetPreview = null },
                containerColor = AppColors.SurfaceSheet,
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
        // Copyable crash report dialog (only shown if a previous run crashed)
        crashLogText?.let { trace ->
            AlertDialog(
                onDismissRequest = { crashLogText = null },
                containerColor = AppColors.SurfaceCard,
                title = { Text("Last crash report", color = AppColors.TextPrimary) },
                text = {
                    Column(
                        modifier = Modifier
                            .heightIn(max = 280.dp)
                            .verticalScroll(rememberScrollState())
                    ) {
                        Text(
                            text = trace,
                            color = AppColors.TextSecondary,
                            fontSize = 11.sp,
                            fontFamily = FontFamily.Monospace
                        )
                    }
                },
                confirmButton = {
                    Button(
                        onClick = {
                            val cm = context.getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
                            cm.setPrimaryClip(ClipData.newPlainText("SoundID crash", trace))
                            Toast.makeText(context, "Crash report copied", Toast.LENGTH_SHORT).show()
                            crashLogText = null
                        },
                        colors = ButtonDefaults.buttonColors(containerColor = AppColors.Yellow, contentColor = Color.Black)
                    ) {
                        Text("Copy", fontWeight = FontWeight.Bold)
                    }
                },
                dismissButton = {
                    TextButton(onClick = { crashLogText = null }) { Text("Close", color = AppColors.TextSecondary) }
                }
            )
        }
    }
}

@Composable
private fun navItemColors() = NavigationBarItemDefaults.colors(
    selectedIconColor = AppColors.Yellow,
    selectedTextColor = AppColors.Yellow,
    unselectedIconColor = AppColors.TextSecondary,
    unselectedTextColor = AppColors.TextSecondary,
    indicatorColor = Color.Transparent
)

@Composable
private fun DownloadTaskRow(task: DownloadTask, onCancel: () -> Unit) {
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(16.dp))
            .background(AppColors.SurfaceCard)
            .padding(14.dp),
        verticalArrangement = Arrangement.spacedBy(8.dp)
    ) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Icon(
                imageVector = if (task.option.kind == MediaKind.AUDIO) Icons.Outlined.MusicNote else Icons.Outlined.SmartDisplay,
                contentDescription = null,
                tint = AppColors.Yellow,
                modifier = Modifier.size(20.dp)
            )
            Spacer(Modifier.width(10.dp))
            Column(modifier = Modifier.weight(1f)) {
                Text(task.title, color = AppColors.TextPrimary, fontSize = 14.sp, fontWeight = FontWeight.Medium, maxLines = 1, overflow = TextOverflow.Ellipsis)
                Text("${task.option.label} · ${task.statusLine}", color = AppColors.TextSecondary, fontSize = 11.sp, maxLines = 1)
            }
            if (task.status == DownloadStatus.RUNNING || task.status == DownloadStatus.QUEUED) {
                IconButton(onClick = onCancel, modifier = Modifier.size(30.dp)) {
                    Icon(Icons.Outlined.Close, contentDescription = "Cancel", tint = AppColors.TextSecondary, modifier = Modifier.size(18.dp))
                }
            }
        }
        if (task.status == DownloadStatus.RUNNING) {
            LinearProgressIndicator(
                progress = { task.progress },
                modifier = Modifier
                    .fillMaxWidth()
                    .height(4.dp)
                    .clip(CircleShape),
                color = AppColors.Yellow,
                trackColor = AppColors.Divider
            )
        }
    }
}
