package com.soundid.saver

import android.Manifest
import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.graphics.Bitmap
import android.graphics.Color as AndroidColor
import android.os.Build
import android.os.Bundle
import android.util.LruCache
import android.widget.Toast
import androidx.activity.ComponentActivity
import androidx.activity.SystemBarStyle
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.result.contract.ActivityResultContracts
import androidx.fragment.app.FragmentActivity
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.compose.ui.platform.LocalLifecycleOwner
import androidx.compose.animation.Crossfade
import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.Spring
import androidx.compose.animation.core.animateDpAsState
import androidx.compose.animation.core.spring
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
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
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.soundid.saver.data.*
import com.soundid.saver.engine.DownloadEngine
import com.soundid.saver.engine.JunkCleaner
import com.soundid.saver.engine.MediaValidator
import com.soundid.saver.engine.MusicRecognizer
import com.soundid.saver.engine.UrlHelper
import com.soundid.saver.engine.VaultManager
import com.soundid.saver.service.DownloadService
import com.soundid.saver.ui.*
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import java.io.File

class MainActivity : FragmentActivity() {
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

private enum class Tab(val label: String, val icon: ImageVector) {
    DOWNLOAD("Download", Icons.Outlined.Download),
    MUSIC_ID("Music ID", Icons.Outlined.GraphicEq),
    SETTINGS("Settings", Icons.Outlined.Settings)
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun MainApp(initialMusicUrl: String) {
    val context = LocalContext.current
    val app = context.applicationContext as SoundIDApp
    val scope = rememberCoroutineScope()
    val prefs = remember { AppPreferences(context) }
    val settings by prefs.settingsFlow.collectAsState(initial = UserSettings())
    val tasks by DownloadEngine.tasks.collectAsState()
    val allSavedFiles by DownloadEngine.savedFiles.collectAsState()
    val vaultEntries by VaultManager.entries.collectAsState()
    val savedFiles = remember(allSavedFiles, settings.hiddenHistoryPaths) {
        allSavedFiles.filter { it.file.absolutePath !in settings.hiddenHistoryPaths }
    }
    val engineReady by app.engineReady.collectAsState()

    var tab by remember { mutableStateOf(if (initialMusicUrl.isNotBlank()) Tab.MUSIC_ID else Tab.DOWNLOAD) }
    var showJunkScreen by remember { mutableStateOf(false) }
    var showVaultScreen by remember { mutableStateOf(false) }
    var vaultUnlocked by remember { mutableStateOf(false) }
    var crashLogText by remember { mutableStateOf<String?>(null) }
    var playingItem by remember { mutableStateOf<SavedMediaItem?>(null) }
    var playingVaultEntry by remember { mutableStateOf<VaultEntry?>(null) }
    val thumbCache = remember { LruCache<String, Bitmap>(24) }

    // Auto-lock Private Vault whenever the app moves to the background
    val lifecycleOwner = LocalLifecycleOwner.current
    DisposableEffect(lifecycleOwner) {
        val observer = LifecycleEventObserver { _, event ->
            if (event == Lifecycle.Event.ON_STOP) {
                vaultUnlocked = false
                playingVaultEntry = null
            }
        }
        lifecycleOwner.lifecycle.addObserver(observer)
        onDispose { lifecycleOwner.lifecycle.removeObserver(observer) }
    }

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

    // Storage Vault state (accessible from Settings)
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
        runCatching { DownloadEngine.refreshSavedFiles() }
        runCatching { VaultManager.refresh(context) }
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
            musicError = "Music ID supports YouTube links only."
            return
        }
        musicScanning = true
        musicError = null
        musicTracks = emptyList()
        scope.launch {
            musicStatus = "Starting scan…"
            MusicRecognizer.scan(
                context = context,
                url = clean,
                settings = settings,
                onStatus = { msg, pct ->
                    scope.launch {
                        musicStatus = msg
                        musicProgress = pct
                    }
                },
                onTracksUpdate = { liveTracks ->
                    scope.launch {
                        musicTracks = liveTracks
                    }
                }
            ).onSuccess {
                musicTracks = it
            }.onFailure {
                musicError = it.message ?: "Recognition failed"
            }
            musicScanning = false
        }
    }

    fun moveFileToVault(file: File, displayName: String) {
        if (settings.vaultPinHash.isBlank()) {
            showVaultScreen = true
            Toast.makeText(context, "Set a Vault passcode first, then move files in", Toast.LENGTH_SHORT).show()
            return
        }
        val mode = settings.vaultStorageMode
        scope.launch {
            val res = VaultManager.moveToVault(context, file, mode)
            res.onSuccess {
                DownloadEngine.hideTaskForFile(file.absolutePath)
                DownloadEngine.refreshSavedFiles()
                val msg = if (mode == VaultStorageMode.HIDE_ON_DEVICE) {
                    "Hidden \"$displayName\" on device (comes back when taken out)"
                } else {
                    "Moved \"$displayName\" to Vault only (deleted original)"
                }
                Toast.makeText(context, msg, Toast.LENGTH_SHORT).show()
            }.onFailure { e ->
                Toast.makeText(context, e.message ?: "Could not move to Vault", Toast.LENGTH_SHORT).show()
            }
        }
    }

    fun removeFileFromHistory(path: String) {
        scope.launch {
            prefs.update { it.copy(hiddenHistoryPaths = it.hiddenHistoryPaths + path) }
            DownloadEngine.hideTaskForFile(path)
            Toast.makeText(context, "Removed from history (file kept on device)", Toast.LENGTH_SHORT).show()
        }
    }

    fun deleteFilePermanently(file: File, displayName: String) {
        scope.launch {
            val deleted = DownloadEngine.deleteSavedFile(context, file)
            Toast.makeText(
                context,
                if (deleted) "Deleted $displayName" else "Could not delete file",
                Toast.LENGTH_SHORT
            ).show()
        }
    }

    val totalJunkBytes = junkCategories.filter { it.id != "large" }.sumOf { it.totalBytes }
    val largeBytes = junkCategories.firstOrNull { it.id == "large" }?.totalBytes ?: 0L

    SoundIDTheme(themeMode = settings.themeMode) {
        val p = LocalAppPalette.current

        if (showVaultScreen) {
            VaultScreen(
                entries = vaultEntries,
                settings = settings,
                unlocked = vaultUnlocked,
                thumbCache = thumbCache,
                onUnlocked = { vaultUnlocked = true },
                onSavePin = { hash, bio ->
                    scope.launch { prefs.update { it.copy(vaultPinHash = hash, vaultBiometricEnabled = bio) } }
                },
                onToggleBiometric = { enabled ->
                    scope.launch { prefs.update { it.copy(vaultBiometricEnabled = enabled) } }
                },
                onChangeStorageMode = { mode ->
                    scope.launch { prefs.update { it.copy(vaultStorageMode = mode) } }
                },
                onDisableVault = {
                    scope.launch {
                        val restored = VaultManager.restoreAllAndClear(context)
                        prefs.update { it.copy(vaultPinHash = "", vaultBiometricEnabled = false) }
                        DownloadEngine.refreshSavedFiles()
                        vaultUnlocked = false
                        showVaultScreen = false
                        val msg = if (restored > 0) "Vault disabled · Restored $restored file(s)" else "Vault disabled"
                        Toast.makeText(context, msg, Toast.LENGTH_SHORT).show()
                    }
                },
                onPlayVaultEntry = { entry -> playingVaultEntry = entry },
                onRestoreEntry = { entry ->
                    scope.launch {
                        VaultManager.restoreFromVault(context, entry)
                            .onSuccess {
                                DownloadEngine.refreshSavedFiles()
                                Toast.makeText(context, "Restored to Downloads/SoundID", Toast.LENGTH_SHORT).show()
                            }
                            .onFailure {
                                Toast.makeText(context, it.message ?: "Restore failed", Toast.LENGTH_SHORT).show()
                            }
                    }
                },
                onDeleteEntry = { entry ->
                    scope.launch {
                        val ok = VaultManager.deleteFromVault(context, entry)
                        Toast.makeText(
                            context,
                            if (ok) "Deleted ${entry.displayName}" else "Could not delete",
                            Toast.LENGTH_SHORT
                        ).show()
                    }
                },
                onLockAndBack = {
                    vaultUnlocked = false
                    showVaultScreen = false
                }
            )
            playingVaultEntry?.let { entry ->
                MediaPlayerDialog(
                    item = VaultManager.toSavedMediaItem(entry),
                    inVault = true,
                    onRestore = {
                        scope.launch {
                            VaultManager.restoreFromVault(context, entry)
                                .onSuccess {
                                    DownloadEngine.refreshSavedFiles()
                                    Toast.makeText(context, "Restored to Downloads/SoundID", Toast.LENGTH_SHORT).show()
                                }
                        }
                    },
                    onDelete = {
                        scope.launch {
                            VaultManager.deleteFromVault(context, entry)
                            Toast.makeText(context, "Deleted ${entry.displayName}", Toast.LENGTH_SHORT).show()
                        }
                    },
                    onDismiss = { playingVaultEntry = null }
                )
            }
            return@SoundIDTheme
        }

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
                        junkCategories = runCatching { JunkCleaner.scan(context) }.getOrDefault(emptyList())
                        junkScanning = false
                    }
                },
                onBack = { showJunkScreen = false }
            )
            return@SoundIDTheme
        }

        AquaticBackground {
            Box(
                modifier = Modifier
                    .fillMaxSize()
                    .statusBarsPadding()
            ) {
                // High-FPS smooth tab transition (GPU-accelerated crossfade)
                Crossfade(
                    targetState = tab,
                    animationSpec = tween(durationMillis = 170),
                    label = "tab_crossfade"
                ) { activeTab ->
                    when (activeTab) {
                        Tab.DOWNLOAD -> {
                            LazyColumn(
                                modifier = Modifier
                                    .fillMaxSize()
                                    .padding(horizontal = 16.dp),
                                contentPadding = PaddingValues(top = 14.dp, bottom = 128.dp),
                                verticalArrangement = Arrangement.spacedBy(12.dp)
                            ) {
                                // Clean Minimal Brand Row + 1-tap Private Vault button
                                item {
                                    Row(
                                        modifier = Modifier
                                            .fillMaxWidth()
                                            .padding(horizontal = 2.dp, vertical = 2.dp),
                                        verticalAlignment = Alignment.CenterVertically
                                    ) {
                                        Image(
                                            painter = painterResource(R.drawable.ic_launcher_fg),
                                            contentDescription = "Prism",
                                            modifier = Modifier
                                                .size(44.dp)
                                                .clip(RoundedCornerShape(13.dp))
                                                .border(1.dp, p.borderTop, RoundedCornerShape(13.dp))
                                        )
                                        Spacer(Modifier.width(12.dp))
                                        Column(modifier = Modifier.weight(1f)) {
                                            Text("Prism", color = AppColors.TextPrimary, fontSize = 22.sp, fontWeight = FontWeight.Bold)
                                            Text("Video Saver · Song Finder", color = AppColors.TextSecondary, fontSize = 12.sp)
                                        }
                                        IconButton(
                                            onClick = { showVaultScreen = true },
                                            modifier = Modifier
                                                .size(40.dp)
                                                .clip(CircleShape)
                                                .background(Color(0x1CFFFFFF))
                                                .border(0.8.dp, p.borderTop.copy(alpha = 0.45f), CircleShape)
                                        ) {
                                            Icon(
                                                Icons.Outlined.Lock,
                                                contentDescription = "Private Vault",
                                                tint = p.accent,
                                                modifier = Modifier.size(19.dp)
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
                                            "YouTube, Instagram, TikTok, X, Reddit & more",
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
                                                    Icon(Icons.Outlined.ContentPaste, contentDescription = "Paste", tint = p.accent)
                                                }
                                            },
                                            colors = OutlinedTextFieldDefaults.colors(
                                                focusedBorderColor = p.accent,
                                                unfocusedBorderColor = Color(0x33FFFFFF),
                                                focusedContainerColor = Color(0x28000000),
                                                unfocusedContainerColor = Color(0x20000000),
                                                focusedTextColor = AppColors.TextPrimary,
                                                unfocusedTextColor = AppColors.TextPrimary
                                            )
                                        )
                                        Spacer(Modifier.height(12.dp))
                                        AquaPillButton(
                                            onClick = { openDownloadSheet(dlUrl) },
                                            modifier = Modifier.fillMaxWidth()
                                        ) {
                                            Icon(Icons.Outlined.Download, null, tint = p.onAccent, modifier = Modifier.size(19.dp))
                                            Spacer(Modifier.width(8.dp))
                                            Text("Choose Format & Download", fontSize = 15.sp, fontWeight = FontWeight.Bold, color = p.onAccent)
                                        }
                                    }
                                }

                                // Active & Recent Queue
                                if (tasks.isNotEmpty()) {
                                    item {
                                        Text(
                                            text = "Queue (${tasks.size})",
                                            color = AppColors.TextSecondary,
                                            fontSize = 13.sp,
                                            fontWeight = FontWeight.SemiBold,
                                            modifier = Modifier.padding(horizontal = 4.dp, vertical = 2.dp)
                                        )
                                    }
                                    items(tasks, key = { it.id }) { task ->
                                        DownloadTaskCard(
                                            task = task,
                                            onCancel = { DownloadEngine.cancelTask(task.id) },
                                            onPlay = {
                                                val path = task.outputPath ?: return@DownloadTaskCard
                                                val f = File(path)
                                                if (f.exists()) {
                                                    scope.launch {
                                                        val item = withContext(Dispatchers.IO) { MediaValidator.inspectSavedFile(f) }
                                                        playingItem = item
                                                    }
                                                } else {
                                                    Toast.makeText(context, "File no longer exists", Toast.LENGTH_SHORT).show()
                                                }
                                            },
                                            onMoveToVault = {
                                                val path = task.outputPath ?: return@DownloadTaskCard
                                                moveFileToVault(File(path), task.title)
                                            },
                                            onRemoveFromHistory = {
                                                val path = task.outputPath
                                                if (path != null) removeFileFromHistory(path)
                                                else DownloadEngine.removeTask(task.id)
                                            },
                                            onDelete = {
                                                val path = task.outputPath
                                                if (path != null) deleteFilePermanently(File(path), task.title)
                                                else DownloadEngine.removeTask(task.id)
                                            }
                                        )
                                    }
                                }

                                // Saved Library (persists across restarts; plays directly in Prism)
                                item {
                                    Row(
                                        modifier = Modifier
                                            .fillMaxWidth()
                                            .padding(horizontal = 4.dp, vertical = 2.dp),
                                        verticalAlignment = Alignment.CenterVertically,
                                        horizontalArrangement = Arrangement.SpaceBetween
                                    ) {
                                        Text(
                                            text = "Saved in Downloads (${savedFiles.size})",
                                            color = AppColors.TextSecondary,
                                            fontSize = 13.sp,
                                            fontWeight = FontWeight.SemiBold
                                        )
                                        Text(
                                            text = "Refresh",
                                            color = p.accent,
                                            fontSize = 12.sp,
                                            fontWeight = FontWeight.Medium,
                                            modifier = Modifier
                                                .clip(CircleShape)
                                                .clickable { scope.launch { DownloadEngine.refreshSavedFiles() } }
                                                .padding(horizontal = 8.dp, vertical = 2.dp)
                                        )
                                    }
                                }

                                if (savedFiles.isEmpty() && tasks.isEmpty()) {
                                    item {
                                        GlassBentoCard(modifier = Modifier.fillMaxWidth()) {
                                            Row(
                                                verticalAlignment = Alignment.CenterVertically,
                                                horizontalArrangement = Arrangement.spacedBy(12.dp)
                                            ) {
                                                Icon(Icons.Outlined.IosShare, null, tint = p.accent, modifier = Modifier.size(22.dp))
                                                Text(
                                                    "Tap Share → Prism inside YouTube, Instagram, or Chrome for the instant popup sheet. Saved videos play right here.",
                                                    color = AppColors.TextSecondary,
                                                    fontSize = 12.sp,
                                                    lineHeight = 17.sp
                                                )
                                            }
                                        }
                                    }
                                } else {
                                    items(savedFiles, key = { it.file.absolutePath }) { item ->
                                        SavedMediaCard(
                                            item = item,
                                            thumbCache = thumbCache,
                                            onPlay = { playingItem = item },
                                            onMoveToVault = { moveFileToVault(item.file, item.name) },
                                            onRemoveFromHistory = { removeFileFromHistory(item.file.absolutePath) },
                                            onDelete = { deleteFilePermanently(item.file, item.name) }
                                        )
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
                            vaultCount = vaultEntries.size,
                            updatingEngine = updatingEngine,
                            onUpdateSettings = { transform -> scope.launch { prefs.update(transform) } },
                            onUpdateEngine = {
                                updatingEngine = true
                                scope.launch {
                                    val res = DownloadEngine.updateEngine(context)
                                    Toast.makeText(
                                        context,
                                        res.fold({ "Updated: $it" }, { "Update failed: ${it.message?.take(60)}" }),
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
                            },
                            onOpenVault = {
                                showVaultScreen = true
                                scope.launch { VaultManager.refresh(context) }
                            }
                        )
                    }
                }

                // 120fps Sliding Frosted Liquid-Glass Pill Bottom Navigation Bar
                FloatingGlassBottomBar(
                    current = tab,
                    onSelect = { next ->
                        tab = next
                        if (next == Tab.DOWNLOAD) {
                            scope.launch { DownloadEngine.refreshSavedFiles() }
                        } else if (next == Tab.SETTINGS) {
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

        playingItem?.let { item ->
            MediaPlayerDialog(
                item = item,
                onDelete = { f ->
                    scope.launch {
                        val deleted = DownloadEngine.deleteSavedFile(context, f)
                        Toast.makeText(
                            context,
                            if (deleted) "Deleted ${item.name}" else "Could not delete file",
                            Toast.LENGTH_SHORT
                        ).show()
                    }
                },
                onDismiss = { playingItem = null }
            )
        }

        crashLogText?.let { trace ->
            AlertDialog(
                onDismissRequest = { crashLogText = null },
                containerColor = p.dialogBg,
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
                            cm.setPrimaryClip(ClipData.newPlainText("Prism crash", trace))
                            Toast.makeText(context, "Copied crash report", Toast.LENGTH_SHORT).show()
                            crashLogText = null
                        },
                        colors = ButtonDefaults.buttonColors(containerColor = p.accent, contentColor = p.onAccent)
                    ) { Text("Copy", fontWeight = FontWeight.Bold) }
                },
                dismissButton = {
                    TextButton(onClick = { crashLogText = null }) { Text("Close", color = AppColors.TextSecondary) }
                }
            )
        }
    }
}

/**
 * Smoked translucent liquid-glass pill nav bar with a GPU-accelerated 120fps sliding active capsule.
 * Inspired by liquid-glass floating tab bars (frosted outer border, luminous sliding pill).
 */
@Composable
private fun FloatingGlassBottomBar(
    current: Tab,
    onSelect: (Tab) -> Unit,
    modifier: Modifier = Modifier
) {
    val p = LocalAppPalette.current
    val tabs = Tab.entries
    val activeIdx = tabs.indexOf(current).coerceAtLeast(0)
    val outerBg = Brush.verticalGradient(
        listOf(
            p.navBg.copy(alpha = 0.88f),
            Color(0xE00A0C0E).copy(alpha = 0.86f)
        )
    )
    val outerBorder = Brush.verticalGradient(
        listOf(
            Color(0x70FFFFFF),
            Color(0x20FFFFFF),
            Color(0x45FFFFFF)
        )
    )
    val pillBg = Brush.verticalGradient(
        listOf(
            if (p.mode == AppThemeMode.BLACK) Color(0x4AFFFFFF) else p.accent.copy(alpha = 0.30f),
            if (p.mode == AppThemeMode.BLACK) Color(0x26FFFFFF) else p.accentEnd.copy(alpha = 0.22f)
        )
    )
    val pillBorder = Brush.verticalGradient(
        listOf(
            Color(0x88FFFFFF),
            if (p.mode == AppThemeMode.BLACK) Color(0x30FFFFFF) else p.navActiveBorder
        )
    )

    BoxWithConstraints(
        modifier = modifier
            .fillMaxWidth()
            .height(60.dp)
            .clip(CircleShape)
            .background(outerBg)
            .border(1.dp, outerBorder, CircleShape)
            .padding(5.dp)
    ) {
        val slotWidth = maxWidth / tabs.size
        val density = LocalDensity.current
        val indicatorOffset by animateDpAsState(
            targetValue = slotWidth * activeIdx,
            animationSpec = spring(
                dampingRatio = 0.80f,
                stiffness = Spring.StiffnessMediumLow
            ),
            label = "nav_pill_offset"
        )
        val indicatorOffsetPx = with(density) { indicatorOffset.toPx() }

        // Sliding frosted pill rendered purely via graphicsLayer translationX for 120Hz fluidity
        Box(
            modifier = Modifier
                .width(slotWidth)
                .fillMaxHeight()
                .graphicsLayer { translationX = indicatorOffsetPx }
                .clip(CircleShape)
                .background(pillBg)
                .border(0.9.dp, pillBorder, CircleShape)
        )

        Row(
            modifier = Modifier.fillMaxSize(),
            verticalAlignment = Alignment.CenterVertically
        ) {
            tabs.forEach { item ->
                val isSelected = item == current
                val tint by animateColorAsState(
                    targetValue = if (isSelected) Color.White else Color(0xFFB5BDC6),
                    animationSpec = tween(150),
                    label = "nav_icon_tint"
                )
                Row(
                    modifier = Modifier
                        .weight(1f)
                        .fillMaxHeight()
                        .clip(CircleShape)
                        .clickable(
                            interactionSource = remember { MutableInteractionSource() },
                            indication = null
                        ) { onSelect(item) },
                    horizontalArrangement = Arrangement.Center,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Icon(
                        imageVector = item.icon,
                        contentDescription = item.label,
                        tint = if (isSelected && p.mode != AppThemeMode.BLACK) p.accent else tint,
                        modifier = Modifier.size(20.dp)
                    )
                    if (isSelected) {
                        Spacer(Modifier.width(6.dp))
                        Text(
                            text = item.label,
                            color = Color.White,
                            fontSize = 13.sp,
                            fontWeight = FontWeight.SemiBold,
                            maxLines = 1
                        )
                    }
                }
            }
        }
    }
}

@Composable
private fun FileOptionsMenuButton(
    isCorrupt: Boolean = false,
    showMoveToVault: Boolean = true,
    onMoveToVault: () -> Unit,
    onRemoveFromHistory: () -> Unit,
    onDelete: () -> Unit
) {
    val p = LocalAppPalette.current
    var expanded by remember { mutableStateOf(false) }

    Box {
        IconButton(onClick = { expanded = true }, modifier = Modifier.size(34.dp)) {
            Icon(
                Icons.Outlined.MoreVert,
                contentDescription = "Options",
                tint = if (isCorrupt) AppColors.DangerCoral else AppColors.TextSecondary,
                modifier = Modifier.size(19.dp)
            )
        }
        DropdownMenu(
            expanded = expanded,
            onDismissRequest = { expanded = false },
            modifier = Modifier.background(p.dialogBg)
        ) {
            if (showMoveToVault && !isCorrupt) {
                DropdownMenuItem(
                    leadingIcon = {
                        Icon(Icons.Outlined.Lock, null, tint = p.accent, modifier = Modifier.size(18.dp))
                    },
                    text = {
                        Text("Move to Vault", color = AppColors.TextPrimary, fontSize = 13.sp)
                    },
                    onClick = {
                        expanded = false
                        onMoveToVault()
                    }
                )
            }
            DropdownMenuItem(
                leadingIcon = {
                    Icon(Icons.Outlined.VisibilityOff, null, tint = AppColors.TextSecondary, modifier = Modifier.size(18.dp))
                },
                text = {
                    Text("Remove from history", color = AppColors.TextPrimary, fontSize = 13.sp)
                },
                onClick = {
                    expanded = false
                    onRemoveFromHistory()
                }
            )
            HorizontalDivider(color = AppColors.Divider)
            DropdownMenuItem(
                leadingIcon = {
                    Icon(Icons.Outlined.Delete, null, tint = AppColors.DangerCoral, modifier = Modifier.size(18.dp))
                },
                text = {
                    Text("Delete", color = AppColors.DangerCoral, fontSize = 13.sp, fontWeight = FontWeight.SemiBold)
                },
                onClick = {
                    expanded = false
                    onDelete()
                }
            )
        }
    }
}

@Composable
private fun DownloadTaskCard(
    task: DownloadTask,
    onCancel: () -> Unit,
    onPlay: () -> Unit,
    onMoveToVault: () -> Unit,
    onRemoveFromHistory: () -> Unit,
    onDelete: () -> Unit
) {
    val p = LocalAppPalette.current
    val isPlayable = task.status == DownloadStatus.COMPLETED && !task.outputPath.isNullOrBlank()
    val statusColor = when (task.status) {
        DownloadStatus.FAILED -> AppColors.DangerCoral
        DownloadStatus.COMPLETED -> AppColors.SuccessMint
        else -> AppColors.TextSecondary
    }
    GlassBentoCard(
        modifier = Modifier
            .fillMaxWidth()
            .then(if (isPlayable) Modifier.clickable { onPlay() } else Modifier),
        cornerRadius = 18.dp,
        contentPadding = PaddingValues(14.dp)
    ) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Box(
                modifier = Modifier
                    .size(40.dp)
                    .clip(RoundedCornerShape(11.dp))
                    .background(
                        if (task.status == DownloadStatus.FAILED) AppColors.DangerCoral.copy(alpha = 0.16f)
                        else p.accent.copy(alpha = 0.16f)
                    ),
                contentAlignment = Alignment.Center
            ) {
                Icon(
                    imageVector = when {
                        task.status == DownloadStatus.FAILED -> Icons.Outlined.ErrorOutline
                        isPlayable -> Icons.Outlined.PlayArrow
                        task.option.kind == MediaKind.AUDIO -> Icons.Outlined.MusicNote
                        else -> Icons.Outlined.SmartDisplay
                    },
                    contentDescription = null,
                    tint = if (task.status == DownloadStatus.FAILED) AppColors.DangerCoral else p.accent,
                    modifier = Modifier.size(21.dp)
                )
            }
            Spacer(Modifier.width(12.dp))
            Column(modifier = Modifier.weight(1f)) {
                Text(task.title, color = AppColors.TextPrimary, fontSize = 14.sp, fontWeight = FontWeight.SemiBold, maxLines = 1, overflow = TextOverflow.Ellipsis)
                Text(
                    "${task.option.label} · ${task.statusLine}",
                    color = statusColor,
                    fontSize = 11.sp,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
            }
            if (task.status == DownloadStatus.RUNNING || task.status == DownloadStatus.QUEUED) {
                IconButton(onClick = onCancel, modifier = Modifier.size(30.dp)) {
                    Icon(Icons.Outlined.Close, contentDescription = "Cancel", tint = AppColors.TextSecondary, modifier = Modifier.size(18.dp))
                }
            } else {
                FileOptionsMenuButton(
                    isCorrupt = false,
                    showMoveToVault = isPlayable,
                    onMoveToVault = onMoveToVault,
                    onRemoveFromHistory = onRemoveFromHistory,
                    onDelete = onDelete
                )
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
                color = p.accent,
                trackColor = Color(0x22FFFFFF)
            )
        }
    }
}

@Composable
private fun SavedMediaCard(
    item: SavedMediaItem,
    thumbCache: LruCache<String, Bitmap>,
    onPlay: () -> Unit,
    onMoveToVault: () -> Unit,
    onRemoveFromHistory: () -> Unit,
    onDelete: () -> Unit
) {
    val p = LocalAppPalette.current
    val cacheKey = "${item.file.absolutePath}:${item.lastModifiedMs}"
    var thumb by remember(cacheKey) { mutableStateOf(thumbCache.get(cacheKey)) }

    LaunchedEffect(cacheKey) {
        if (thumb == null && item.kind == MediaKind.VIDEO && !item.isCorrupt) {
            val loaded = withContext(Dispatchers.IO) { MediaValidator.extractThumbnail(item.file) }
            if (loaded != null) {
                thumbCache.put(cacheKey, loaded)
                thumb = loaded
            }
        }
    }

    GlassBentoCard(
        modifier = Modifier
            .fillMaxWidth()
            .clickable { onPlay() },
        cornerRadius = 18.dp,
        contentPadding = PaddingValues(12.dp)
    ) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Box(
                modifier = Modifier
                    .size(width = 72.dp, height = 50.dp)
                    .clip(RoundedCornerShape(11.dp))
                    .background(
                        if (item.isCorrupt) AppColors.DangerCoral.copy(alpha = 0.16f)
                        else p.accent.copy(alpha = 0.14f)
                    ),
                contentAlignment = Alignment.Center
            ) {
                val bmp = thumb
                if (bmp != null) {
                    Image(
                        bitmap = bmp.asImageBitmap(),
                        contentDescription = item.name,
                        contentScale = ContentScale.Crop,
                        modifier = Modifier.fillMaxSize()
                    )
                    Box(
                        modifier = Modifier
                            .size(24.dp)
                            .clip(CircleShape)
                            .background(Color(0x99000000)),
                        contentAlignment = Alignment.Center
                    ) {
                        Icon(Icons.Outlined.PlayArrow, null, tint = Color.White, modifier = Modifier.size(15.dp))
                    }
                } else {
                    Icon(
                        imageVector = when {
                            item.isCorrupt -> Icons.Outlined.BrokenImage
                            item.kind == MediaKind.AUDIO -> Icons.Outlined.MusicNote
                            else -> Icons.Outlined.PlayArrow
                        },
                        contentDescription = null,
                        tint = if (item.isCorrupt) AppColors.DangerCoral else p.accent,
                        modifier = Modifier.size(22.dp)
                    )
                }

                // Duration or CORRUPT badge pill
                Box(
                    modifier = Modifier
                        .align(Alignment.BottomEnd)
                        .padding(3.dp)
                        .clip(RoundedCornerShape(5.dp))
                        .background(if (item.isCorrupt) Color(0xCCDC2626) else Color(0xBB000000))
                        .padding(horizontal = 4.dp, vertical = 1.dp)
                ) {
                    Text(
                        text = if (item.isCorrupt) "0:00" else formatDuration(item.durationMs / 1000L),
                        color = Color.White,
                        fontSize = 9.sp,
                        fontWeight = FontWeight.Bold
                    )
                }
            }

            Spacer(Modifier.width(12.dp))
            Column(modifier = Modifier.weight(1f)) {
                Text(
                    text = item.name,
                    color = AppColors.TextPrimary,
                    fontSize = 13.sp,
                    fontWeight = FontWeight.SemiBold,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
                Spacer(Modifier.height(2.dp))
                val meta = if (item.isCorrupt) {
                    "Corrupt 0:00 file · ${formatBytes(item.sizeBytes)}"
                } else {
                    buildList {
                        add(item.file.extension.uppercase())
                        if (item.width > 0 && item.height > 0) add("${item.width}×${item.height}")
                        add(formatBytes(item.sizeBytes))
                    }.joinToString(" · ")
                }
                Text(
                    text = meta,
                    color = if (item.isCorrupt) AppColors.DangerCoral else AppColors.TextSecondary,
                    fontSize = 11.sp,
                    maxLines = 1
                )
            }

            FileOptionsMenuButton(
                isCorrupt = item.isCorrupt,
                showMoveToVault = !item.isCorrupt,
                onMoveToVault = onMoveToVault,
                onRemoveFromHistory = onRemoveFromHistory,
                onDelete = onDelete
            )
        }
    }
}


