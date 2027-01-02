package com.soundid.saver.ui

import android.content.Intent
import android.net.Uri
import android.view.ViewGroup
import android.widget.FrameLayout
import android.widget.Toast
import androidx.annotation.OptIn
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import androidx.core.content.FileProvider
import androidx.media3.common.MediaItem
import androidx.media3.common.PlaybackException
import androidx.media3.common.Player
import androidx.media3.common.util.UnstableApi
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.ui.PlayerView
import com.soundid.saver.data.MediaKind
import com.soundid.saver.data.SavedMediaItem
import com.soundid.saver.data.formatBytes
import com.soundid.saver.data.formatDuration
import java.io.File

/**
 * Full-screen Liquid Glass in-app media player powered by Jetpack Media3 ExoPlayer.
 * Supports both video (MP4/MKV/WebM) and audio (MP3/M4A/Opus) files saved in Downloads/SoundID,
 * with FileProvider Share, Open-with, and Delete controls.
 */
@OptIn(UnstableApi::class)
@Composable
fun MediaPlayerDialog(
    item: SavedMediaItem,
    inVault: Boolean = false,
    onRestore: (() -> Unit)? = null,
    onDelete: (File) -> Unit,
    onDismiss: () -> Unit
) {
    val context = LocalContext.current
    val p = LocalAppPalette.current
    var playbackError by remember(item.file.absolutePath) { mutableStateOf<String?>(null) }

    // Block screenshots & Recents previews while playing private Vault media
    val view = androidx.compose.ui.platform.LocalView.current
    DisposableEffect(inVault, view) {
        val dialogWindow = (view.parent as? androidx.compose.ui.window.DialogWindowProvider)?.window
        if (inVault && dialogWindow != null) {
            dialogWindow.addFlags(android.view.WindowManager.LayoutParams.FLAG_SECURE)
        }
        onDispose {
            if (inVault && dialogWindow != null) {
                dialogWindow.clearFlags(android.view.WindowManager.LayoutParams.FLAG_SECURE)
            }
        }
    }

    val exoPlayer = remember(item.file.absolutePath) {
        ExoPlayer.Builder(context).build().apply {
            setMediaItem(MediaItem.fromUri(Uri.fromFile(item.file)))
            prepare()
            playWhenReady = true
        }
    }

    DisposableEffect(exoPlayer) {
        val listener = object : Player.Listener {
            override fun onPlayerError(error: PlaybackException) {
                playbackError = error.localizedMessage ?: "This file could not be played (it may be corrupt or unsupported)."
            }
        }
        exoPlayer.addListener(listener)
        onDispose {
            exoPlayer.removeListener(listener)
            exoPlayer.release()
        }
    }

    fun buildContentUri(file: File): Uri? = runCatching {
        FileProvider.getUriForFile(context, "${context.packageName}.fileprovider", file)
    }.getOrNull()

    fun shareFile() {
        val uri = buildContentUri(item.file)
        if (uri == null) {
            Toast.makeText(context, "Unable to share file", Toast.LENGTH_SHORT).show()
            return
        }
        val intent = Intent(Intent.ACTION_SEND).apply {
            type = item.mimeType
            putExtra(Intent.EXTRA_STREAM, uri)
            addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
        }
        runCatching { context.startActivity(Intent.createChooser(intent, "Share media")) }
            .onFailure { Toast.makeText(context, "No app available to share", Toast.LENGTH_SHORT).show() }
    }

    fun openExternal() {
        val uri = buildContentUri(item.file)
        if (uri == null) {
            Toast.makeText(context, "Unable to open file", Toast.LENGTH_SHORT).show()
            return
        }
        val intent = Intent(Intent.ACTION_VIEW).apply {
            setDataAndType(uri, item.mimeType)
            addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
        }
        runCatching { context.startActivity(intent) }
            .onFailure { Toast.makeText(context, "No external player found", Toast.LENGTH_SHORT).show() }
    }

    Dialog(
        onDismissRequest = onDismiss,
        properties = DialogProperties(
            usePlatformDefaultWidth = false,
            decorFitsSystemWindows = false
        )
    ) {
        Box(
            modifier = Modifier
                .fillMaxSize()
                .background(Color(0xF6040608))
                .statusBarsPadding()
                .navigationBarsPadding()
        ) {
            Column(modifier = Modifier.fillMaxSize()) {
                // Top Glass Header Bar
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 14.dp, vertical = 10.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    IconButton(
                        onClick = onDismiss,
                        modifier = Modifier
                            .size(40.dp)
                            .clip(CircleShape)
                            .background(Color(0x28FFFFFF))
                    ) {
                        Icon(Icons.Outlined.ArrowBack, contentDescription = "Close", tint = Color.White)
                    }
                    Spacer(Modifier.width(12.dp))
                    Column(modifier = Modifier.weight(1f)) {
                        Text(
                            text = item.name,
                            color = Color.White,
                            fontSize = 15.sp,
                            fontWeight = FontWeight.SemiBold,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis
                        )
                        val metaParts = buildList {
                            add(item.file.extension.uppercase())
                            if (item.width > 0 && item.height > 0) add("${item.width}×${item.height}")
                            if (item.durationMs > 0L) add(formatDuration(item.durationMs / 1000L))
                            else add("0:00")
                            add(formatBytes(item.sizeBytes))
                        }
                        Text(
                            text = metaParts.joinToString(" · "),
                            color = if (item.isCorrupt) AppColors.DangerCoral else Color(0xFFB7C4D0),
                            fontSize = 11.sp,
                            maxLines = 1
                        )
                    }
                }

                // Player Stage
                Box(
                    modifier = Modifier
                        .weight(1f)
                        .fillMaxWidth()
                        .padding(horizontal = 12.dp),
                    contentAlignment = Alignment.Center
                ) {
                    if (playbackError != null || item.isCorrupt) {
                        GlassBentoCard(
                            modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp),
                            contentPadding = PaddingValues(20.dp)
                        ) {
                            Column(
                                modifier = Modifier.fillMaxWidth(),
                                horizontalAlignment = Alignment.CenterHorizontally
                            ) {
                                Icon(
                                    Icons.Outlined.BrokenImage,
                                    contentDescription = null,
                                    tint = AppColors.DangerCoral,
                                    modifier = Modifier.size(42.dp)
                                )
                                Spacer(Modifier.height(10.dp))
                                Text(
                                    "Unplayable file (0:00)",
                                    color = Color.White,
                                    fontSize = 16.sp,
                                    fontWeight = FontWeight.Bold
                                )
                                Spacer(Modifier.height(4.dp))
                                Text(
                                    playbackError ?: "This older file was saved before Prism v3.6.0 validation.",
                                    color = AppColors.TextSecondary,
                                    fontSize = 12.sp
                                )
                                Spacer(Modifier.height(14.dp))
                                Button(
                                    onClick = {
                                        onDelete(item.file)
                                        onDismiss()
                                    },
                                    colors = ButtonDefaults.buttonColors(containerColor = AppColors.DangerCoral, contentColor = Color.White),
                                    shape = CircleShape
                                ) {
                                    Icon(Icons.Outlined.Delete, null, modifier = Modifier.size(16.dp))
                                    Spacer(Modifier.width(6.dp))
                                    Text("Delete corrupt file", fontWeight = FontWeight.SemiBold)
                                }
                            }
                        }
                    } else if (item.kind == MediaKind.AUDIO) {
                        Column(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalAlignment = Alignment.CenterHorizontally,
                            verticalArrangement = Arrangement.spacedBy(24.dp)
                        ) {
                            Box(
                                modifier = Modifier
                                    .size(170.dp)
                                    .clip(RoundedCornerShape(34.dp))
                                    .background(
                                        Brush.linearGradient(
                                            listOf(
                                                p.accent.copy(alpha = 0.30f),
                                                p.accentEnd.copy(alpha = 0.22f)
                                            )
                                        )
                                    )
                                    .border(1.2.dp, p.borderTop, RoundedCornerShape(34.dp)),
                                contentAlignment = Alignment.Center
                            ) {
                                Icon(
                                    Icons.Outlined.MusicNote,
                                    contentDescription = null,
                                    tint = p.accent,
                                    modifier = Modifier.size(72.dp)
                                )
                            }
                            AndroidView(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .height(120.dp)
                                    .clip(RoundedCornerShape(20.dp)),
                                factory = { ctx ->
                                    PlayerView(ctx).apply {
                                        player = exoPlayer
                                        useController = true
                                        controllerShowTimeoutMs = 0
                                        controllerHideOnTouch = false
                                        setShowNextButton(false)
                                        setShowPreviousButton(false)
                                        layoutParams = FrameLayout.LayoutParams(
                                            ViewGroup.LayoutParams.MATCH_PARENT,
                                            ViewGroup.LayoutParams.MATCH_PARENT
                                        )
                                    }
                                }
                            )
                        }
                    } else {
                        AndroidView(
                            modifier = Modifier
                                .fillMaxSize()
                                .clip(RoundedCornerShape(18.dp)),
                            factory = { ctx ->
                                PlayerView(ctx).apply {
                                    player = exoPlayer
                                    useController = true
                                    setShowNextButton(false)
                                    setShowPreviousButton(false)
                                    layoutParams = FrameLayout.LayoutParams(
                                        ViewGroup.LayoutParams.MATCH_PARENT,
                                        ViewGroup.LayoutParams.MATCH_PARENT
                                    )
                                }
                            }
                        )
                    }
                }

                // Bottom Glass Action Bar
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 16.dp, vertical = 14.dp),
                    horizontalArrangement = Arrangement.spacedBy(10.dp)
                ) {
                    if (inVault) {
                        OutlinedButton(
                            onClick = {
                                onRestore?.invoke()
                                onDismiss()
                            },
                            modifier = Modifier.weight(1f).height(46.dp),
                            shape = CircleShape,
                            border = androidx.compose.foundation.BorderStroke(1.dp, Color(0x44FFFFFF)),
                            colors = ButtonDefaults.outlinedButtonColors(contentColor = Color.White)
                        ) {
                            Icon(Icons.Outlined.LockOpen, null, modifier = Modifier.size(17.dp))
                            Spacer(Modifier.width(6.dp))
                            Text("Restore to Downloads", fontSize = 13.sp, fontWeight = FontWeight.SemiBold)
                        }
                    } else {
                        OutlinedButton(
                            onClick = { shareFile() },
                            modifier = Modifier.weight(1f).height(46.dp),
                            shape = CircleShape,
                            border = androidx.compose.foundation.BorderStroke(1.dp, Color(0x44FFFFFF)),
                            colors = ButtonDefaults.outlinedButtonColors(contentColor = Color.White)
                        ) {
                            Icon(Icons.Outlined.Share, null, modifier = Modifier.size(17.dp))
                            Spacer(Modifier.width(6.dp))
                            Text("Share", fontSize = 13.sp, fontWeight = FontWeight.SemiBold)
                        }
                        OutlinedButton(
                            onClick = { openExternal() },
                            modifier = Modifier.weight(1f).height(46.dp),
                            shape = CircleShape,
                            border = androidx.compose.foundation.BorderStroke(1.dp, Color(0x44FFFFFF)),
                            colors = ButtonDefaults.outlinedButtonColors(contentColor = Color.White)
                        ) {
                            Icon(Icons.Outlined.OpenInNew, null, modifier = Modifier.size(17.dp))
                            Spacer(Modifier.width(6.dp))
                            Text("External", fontSize = 13.sp, fontWeight = FontWeight.SemiBold)
                        }
                    }
                    IconButton(
                        onClick = {
                            onDelete(item.file)
                            onDismiss()
                        },
                        modifier = Modifier
                            .size(46.dp)
                            .clip(CircleShape)
                            .background(AppColors.DangerCoral.copy(alpha = 0.22f))
                            .border(1.dp, AppColors.DangerCoral.copy(alpha = 0.55f), CircleShape)
                    ) {
                        Icon(Icons.Outlined.Delete, contentDescription = "Delete", tint = AppColors.DangerCoral, modifier = Modifier.size(19.dp))
                    }
                }
            }
        }
    }
}
