package com.soundid.saver.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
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
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import coil.compose.AsyncImage
import com.soundid.saver.data.DetectedTrack
import com.soundid.saver.data.MusicAppTarget
import com.soundid.saver.data.UserSettings
import com.soundid.saver.data.formatDuration
import com.soundid.saver.engine.MusicAppLauncher
import com.soundid.saver.engine.UrlHelper

/**
 * Aquatic Glass Bento Music ID Tab (YouTube & Instagram ONLY):
 * - 2-column symmetric bento song cards with HD album cover on TOP, song title & artist BELOW.
 * - Clean "Unknown Song / Unknown Artist" fallback (never dumps gameplay chapter titles!).
 * - Timeline pill on the cover -> jumps to the EXACT start time in the source video.
 * - "YT" pill -> searches the ORIGINAL song on YouTube.
 * - "Music" pill -> opens Spotify or installed Spotify alternatives (Echo Music, Spotishit, YT Music, etc.).
 */
@Composable
fun MusicIdScreen(
    url: String,
    onUrlChange: (String) -> Unit,
    scanning: Boolean,
    statusText: String,
    progress: Float,
    errorText: String?,
    tracks: List<DetectedTrack>,
    settings: UserSettings,
    onScan: () -> Unit,
    onPaste: () -> Unit,
    onSavePreferredApp: (String, String) -> Unit
) {
    val context = LocalContext.current
    val validLink = url.isBlank() || UrlHelper.isSupportedForMusicId(url.trim())
    var pickerTrack by remember { mutableStateOf<DetectedTrack?>(null) }

    val pairs = remember(tracks) { tracks.chunked(2) }

    LazyColumn(
        modifier = Modifier
            .fillMaxSize()
            .padding(horizontal = 16.dp),
        contentPadding = PaddingValues(top = 14.dp, bottom = 112.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp)
    ) {
        // Header Bento Card
        item {
            GlassBentoCard(modifier = Modifier.fillMaxWidth()) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Column(modifier = Modifier.weight(1f)) {
                        Text("Music ID", color = AppColors.TextPrimary, fontSize = 23.sp, fontWeight = FontWeight.Bold)
                        Spacer(Modifier.height(2.dp))
                        Text(
                            "Identifies real background songs",
                            color = AppColors.TextSecondary,
                            fontSize = 12.sp
                        )
                    }
                    Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                        GlassChip(active = true) {
                            Text("YT", fontSize = 11.sp, color = AppColors.Aqua, fontWeight = FontWeight.Bold)
                        }
                        GlassChip(active = true) {
                            Text("IG", fontSize = 11.sp, color = AppColors.Aqua, fontWeight = FontWeight.Bold)
                        }
                    }
                }

                Spacer(Modifier.height(14.dp))

                val p = LocalAppPalette.current
                OutlinedTextField(
                    value = url,
                    onValueChange = onUrlChange,
                    modifier = Modifier.fillMaxWidth(),
                    placeholder = { Text("Paste YouTube or Instagram link…", color = AppColors.TextMuted, fontSize = 14.sp) },
                    singleLine = true,
                    shape = RoundedCornerShape(16.dp),
                    isError = !validLink,
                    supportingText = if (!validLink) {
                        { Text("Only YouTube & Instagram links are supported in Music ID.") }
                    } else null,
                    trailingIcon = {
                        IconButton(onClick = onPaste) {
                            Icon(Icons.Outlined.ContentPaste, contentDescription = "Paste", tint = AppColors.Aqua)
                        }
                    },
                    colors = OutlinedTextFieldDefaults.colors(
                        focusedBorderColor = AppColors.Aqua,
                        unfocusedBorderColor = Color(0x33FFFFFF),
                        focusedContainerColor = Color(0x28000000),
                        unfocusedContainerColor = Color(0x20000000),
                        focusedTextColor = AppColors.TextPrimary,
                        unfocusedTextColor = AppColors.TextPrimary
                    )
                )

                Spacer(Modifier.height(12.dp))

                AquaPillButton(
                    enabled = !scanning && url.isNotBlank() && validLink,
                    onClick = onScan,
                    modifier = Modifier.fillMaxWidth()
                ) {
                    Icon(Icons.Outlined.GraphicEq, null, tint = p.onAccent, modifier = Modifier.size(19.dp))
                    Spacer(Modifier.width(8.dp))
                    Text(
                        text = if (scanning) "Listening to audio…" else "Find Songs",
                        fontSize = 15.sp,
                        fontWeight = FontWeight.Bold,
                        color = p.onAccent
                    )
                }
            }
        }

        if (scanning) {
            item {
                GlassBentoCard(modifier = Modifier.fillMaxWidth()) {
                    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
                        Text(statusText, color = AppColors.TextSecondary, fontSize = 12.sp)
                        Text("${(progress * 100).toInt()}%", color = AppColors.Aqua, fontSize = 12.sp, fontWeight = FontWeight.Bold)
                    }
                    Spacer(Modifier.height(8.dp))
                    LinearProgressIndicator(
                        progress = { progress },
                        modifier = Modifier
                            .fillMaxWidth()
                            .height(5.dp)
                            .clip(CircleShape),
                        color = AppColors.Aqua,
                        trackColor = Color(0x26FFFFFF)
                    )
                }
            }
        }

        if (errorText != null) {
            item {
                GlassBentoCard(modifier = Modifier.fillMaxWidth()) {
                    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                        Icon(Icons.Outlined.Info, null, tint = AppColors.WarnAmber, modifier = Modifier.size(20.dp))
                        Text(errorText, color = AppColors.TextPrimary, fontSize = 13.sp, lineHeight = 18.sp)
                    }
                }
            }
        }

        if (tracks.isNotEmpty()) {
            item {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 4.dp, vertical = 2.dp),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Text(
                        text = "Detected songs (${tracks.size})",
                        color = AppColors.TextPrimary,
                        fontSize = 14.sp,
                        fontWeight = FontWeight.SemiBold
                    )
                    Text(
                        text = "Tap time for video",
                        color = AppColors.TextMuted,
                        fontSize = 11.sp
                    )
                }
            }

            // Clean 2-column symmetric bento song grid (Cover on TOP, Title + Artist BELOW!)
            items(pairs) { rowTracks ->
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(12.dp)
                ) {
                    rowTracks.forEach { trk ->
                        SongBentoCard(
                            track = trk,
                            modifier = Modifier.weight(1f),
                            onTimelineClick = {
                                MusicAppLauncher.openUrl(context, trk.videoTimestampUrl)
                            },
                            onMusicAppClick = {
                                val pkg = MusicAppLauncher.autoPickSpotifyApp(context, settings.preferredMusicAppPkg)
                                if (pkg != null) {
                                    MusicAppLauncher.openTrackInApp(context, trk, pkg)
                                } else {
                                    MusicAppLauncher.openUrl(context, trk.spotifyUrl)
                                }
                            },
                            onYoutubeSongClick = {
                                MusicAppLauncher.openUrl(context, trk.youtubeSongUrl)
                            }
                        )
                    }
                    if (rowTracks.size == 1) {
                        Spacer(modifier = Modifier.weight(1f))
                    }
                }
            }
        }
    }

    // Sleek Glassy Music App Picker (auto-discovers Echo Music, Spotishit, Spotify, YT Music, etc.)
    pickerTrack?.let { target ->
        MusicAppPickerDialog(
            track = target,
            onDismiss = { pickerTrack = null },
            onSelect = { app, rememberChoice ->
                if (rememberChoice) {
                    onSavePreferredApp(app.packageName, app.label)
                }
                MusicAppLauncher.openTrackInApp(context, target, app.packageName)
                pickerTrack = null
            },
            onOpenWebSpotify = {
                MusicAppLauncher.openUrl(context, target.spotifyUrl)
                pickerTrack = null
            }
        )
    }
}

@Composable
private fun SongBentoCard(
    track: DetectedTrack,
    modifier: Modifier = Modifier,
    onTimelineClick: () -> Unit,
    onMusicAppClick: () -> Unit,
    onYoutubeSongClick: () -> Unit
) {
    val p = LocalAppPalette.current
    GlassBentoCard(
        modifier = modifier,
        cornerRadius = 20.dp,
        contentPadding = PaddingValues(10.dp)
    ) {
        // Cover Art on TOP with clickable Timeline pill & confidence badge
        Box(
            modifier = Modifier
                .fillMaxWidth()
                .aspectRatio(1f)
                .clip(RoundedCornerShape(14.dp))
                .background(
                    Brush.linearGradient(
                        listOf(
                            Color(track.colorHex).copy(alpha = 0.34f),
                            p.dialogBg
                        )
                    )
                )
        ) {
            if (track.coverUrl.isNotBlank()) {
                AsyncImage(
                    model = track.coverUrl,
                    contentDescription = track.title,
                    contentScale = ContentScale.Crop,
                    modifier = Modifier.fillMaxSize()
                )
            } else {
                Column(
                    modifier = Modifier.fillMaxSize(),
                    verticalArrangement = Arrangement.Center,
                    horizontalAlignment = Alignment.CenterHorizontally
                ) {
                    Box(
                        modifier = Modifier
                            .size(56.dp)
                            .clip(CircleShape)
                            .background(Color(0x33FFFFFF))
                            .border(1.dp, Color(0x55FFFFFF), CircleShape),
                        contentAlignment = Alignment.Center
                    ) {
                        Icon(
                            imageVector = Icons.Outlined.MusicNote,
                            contentDescription = null,
                            tint = Color(track.colorHex),
                            modifier = Modifier.size(28.dp)
                        )
                    }
                }
            }

            // Subtle bottom gradient scrim so timeline pill pops crisply
            Box(
                modifier = Modifier
                    .fillMaxWidth()
                    .height(48.dp)
                    .align(Alignment.BottomCenter)
                    .background(Brush.verticalGradient(listOf(Color.Transparent, Color(0xCC000000))))
            )

            // Confidence badge (top-right)
            Box(
                modifier = Modifier
                    .align(Alignment.TopEnd)
                    .padding(7.dp)
                    .clip(CircleShape)
                    .background(Color(0xAA000000))
                    .border(0.8.dp, Color(0x44FFFFFF), CircleShape)
                    .padding(horizontal = 7.dp, vertical = 3.dp)
            ) {
                Text("${track.confidence}%", color = Color.White, fontSize = 10.sp, fontWeight = FontWeight.Bold)
            }

            // Clickable Timeline pill (bottom-left) -> opens video at EXACT timestamp
            Row(
                modifier = Modifier
                    .align(Alignment.BottomStart)
                    .padding(7.dp)
                    .clip(CircleShape)
                    .background(Color(0xCC000000))
                    .border(0.8.dp, p.navActiveBorder, CircleShape)
                    .clickable(onClick = onTimelineClick)
                    .padding(horizontal = 8.dp, vertical = 4.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                Icon(Icons.Outlined.PlayArrow, null, tint = p.accent, modifier = Modifier.size(12.dp))
                Spacer(Modifier.width(2.dp))
                Text(
                    text = formatDuration(track.startSec),
                    color = Color.White,
                    fontSize = 10.sp,
                    fontWeight = FontWeight.Bold
                )
            }
        }

        Spacer(Modifier.height(10.dp))

        // Song Name & Artist Name BELOW
        Text(
            text = track.title,
            color = AppColors.TextPrimary,
            fontSize = 14.sp,
            fontWeight = FontWeight.Bold,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis
        )
        Spacer(Modifier.height(2.dp))
        Text(
            text = track.artist,
            color = AppColors.TextSecondary,
            fontSize = 12.sp,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis
        )

        Spacer(Modifier.height(10.dp))

        // Clean symmetric 2-button action row: Music App (Spotify/alternatives) & YT (Original Song!)
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(7.dp)
        ) {
            Row(
                modifier = Modifier
                    .weight(1f)
                    .clip(RoundedCornerShape(11.dp))
                    .background(p.navActivePill)
                    .border(0.8.dp, p.navActiveBorder, RoundedCornerShape(11.dp))
                    .clickable(onClick = onMusicAppClick)
                    .padding(vertical = 8.dp),
                horizontalArrangement = Arrangement.Center,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Icon(Icons.Outlined.LibraryMusic, null, tint = p.accent, modifier = Modifier.size(13.dp))
                Spacer(Modifier.width(4.dp))
                Text("Spotify", color = AppColors.TextPrimary, fontSize = 11.sp, fontWeight = FontWeight.SemiBold)
            }
            Row(
                modifier = Modifier
                    .weight(1f)
                    .clip(RoundedCornerShape(11.dp))
                    .background(Color(0x1EFFFFFF))
                    .border(0.8.dp, Color(0x33FFFFFF), RoundedCornerShape(11.dp))
                    .clickable(onClick = onYoutubeSongClick)
                    .padding(vertical = 8.dp),
                horizontalArrangement = Arrangement.Center,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Icon(Icons.Outlined.SmartDisplay, null, tint = Color(0xFFFF7A8A), modifier = Modifier.size(13.dp))
                Spacer(Modifier.width(4.dp))
                Text("YT Song", color = AppColors.TextPrimary, fontSize = 11.sp, fontWeight = FontWeight.SemiBold)
            }
        }
    }
}

@Composable
private fun MusicAppPickerDialog(
    track: DetectedTrack,
    onDismiss: () -> Unit,
    onSelect: (MusicAppTarget, Boolean) -> Unit,
    onOpenWebSpotify: () -> Unit
) {
    val context = LocalContext.current
    val p = LocalAppPalette.current
    val apps = remember { MusicAppLauncher.discoverMusicApps(context) }
    var rememberChoice by remember { mutableStateOf(true) }

    AlertDialog(
        onDismissRequest = onDismiss,
        containerColor = p.dialogBg,
        title = {
            Column {
                Text("Open song in…", color = AppColors.TextPrimary, fontWeight = FontWeight.Bold, fontSize = 18.sp)
                Text("${track.title} · ${track.artist}", color = AppColors.TextSecondary, fontSize = 12.sp, maxLines = 1, overflow = TextOverflow.Ellipsis)
            }
        },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                if (apps.isEmpty()) {
                    Text(
                        "No music apps detected yet. Opening Spotify web search works everywhere.",
                        color = AppColors.TextSecondary,
                        fontSize = 13.sp
                    )
                } else {
                    apps.forEach { app ->
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .clip(RoundedCornerShape(12.dp))
                                .background(Color(0x18FFFFFF))
                                .clickable { onSelect(app, rememberChoice) }
                                .padding(horizontal = 14.dp, vertical = 12.dp),
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Icon(Icons.Outlined.LibraryMusic, null, tint = p.accent, modifier = Modifier.size(20.dp))
                            Spacer(Modifier.width(12.dp))
                            Text(app.label, color = AppColors.TextPrimary, fontSize = 14.sp, fontWeight = FontWeight.Medium, modifier = Modifier.weight(1f))
                            Icon(Icons.Outlined.ChevronRight, null, tint = AppColors.TextMuted, modifier = Modifier.size(18.dp))
                        }
                    }
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(top = 4.dp)
                            .clickable { rememberChoice = !rememberChoice },
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Checkbox(
                            checked = rememberChoice,
                            onCheckedChange = { rememberChoice = it },
                            colors = CheckboxDefaults.colors(checkedColor = p.accent, checkmarkColor = p.onAccent)
                        )
                        Text("Always use this app", color = AppColors.TextSecondary, fontSize = 12.sp)
                    }
                }
            }
        },
        confirmButton = {
            TextButton(onClick = onOpenWebSpotify) {
                Text("Browser / Spotify", color = p.accent, fontWeight = FontWeight.SemiBold)
            }
        },
        dismissButton = {
            TextButton(onClick = onDismiss) {
                Text("Cancel", color = AppColors.TextSecondary)
            }
        }
    )
}
