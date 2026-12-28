package com.soundid.saver.ui

import android.content.Intent
import android.net.Uri
import androidx.compose.foundation.background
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
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.soundid.saver.data.DetectedTrack
import com.soundid.saver.data.formatDuration
import com.soundid.saver.engine.UrlHelper

/**
 * Second tab: Music Recognition strictly for YouTube & Instagram links only.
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
    onScan: () -> Unit,
    onPaste: () -> Unit
) {
    val context = LocalContext.current
    val validLink = url.isBlank() || UrlHelper.isSupportedForMusicId(url.trim())

    LazyColumn(
        modifier = Modifier
            .fillMaxSize()
            .padding(horizontal = 18.dp),
        contentPadding = PaddingValues(top = 14.dp, bottom = 28.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp)
    ) {
        item {
            Text(
                text = "Music ID",
                color = AppColors.TextPrimary,
                fontSize = 24.sp,
                fontWeight = FontWeight.Bold
            )
            Spacer(Modifier.height(4.dp))
            Text(
                text = "Find every background song in a YouTube video or Instagram Reel.",
                color = AppColors.TextSecondary,
                fontSize = 13.sp
            )
            Spacer(Modifier.height(10.dp))
            // Platform restriction badges (YouTube & Instagram only)
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                BadgeChip("YouTube only")
                BadgeChip("Instagram only")
            }
        }

        item {
            OutlinedTextField(
                value = url,
                onValueChange = onUrlChange,
                modifier = Modifier.fillMaxWidth(),
                placeholder = { Text("Paste YouTube or Instagram link…", color = AppColors.TextMuted) },
                singleLine = true,
                shape = RoundedCornerShape(14.dp),
                isError = !validLink,
                supportingText = if (!validLink) {
                    { Text("Only YouTube & Instagram links are supported here. Use Download tab for other sites.") }
                } else null,
                trailingIcon = {
                    IconButton(onClick = onPaste) {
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
                onClick = onScan,
                enabled = !scanning && url.isNotBlank() && validLink,
                modifier = Modifier
                    .fillMaxWidth()
                    .height(50.dp),
                shape = RoundedCornerShape(50),
                colors = ButtonDefaults.buttonColors(
                    containerColor = AppColors.Yellow,
                    contentColor = Color.Black
                )
            ) {
                Icon(Icons.Outlined.GraphicEq, null, modifier = Modifier.size(18.dp))
                Spacer(Modifier.width(8.dp))
                Text(if (scanning) "Scanning audio…" else "Find Songs", fontSize = 15.sp, fontWeight = FontWeight.Bold)
            }
        }

        if (scanning) {
            item {
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .clip(RoundedCornerShape(14.dp))
                        .background(AppColors.SurfaceCard)
                        .padding(14.dp),
                    verticalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
                        Text(statusText, color = AppColors.TextSecondary, fontSize = 12.sp)
                        Text("${(progress * 100).toInt()}%", color = AppColors.Yellow, fontSize = 12.sp, fontWeight = FontWeight.Bold)
                    }
                    LinearProgressIndicator(
                        progress = { progress },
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

        if (errorText != null) {
            item {
                Box(
                    modifier = Modifier
                        .fillMaxWidth()
                        .clip(RoundedCornerShape(14.dp))
                        .background(Color(0xFF2D1917))
                        .padding(14.dp)
                ) {
                    Text(errorText, color = AppColors.JunkStrip, fontSize = 13.sp)
                }
            }
        }

        if (tracks.isNotEmpty()) {
            item {
                Text(
                    text = "Detected songs (${tracks.size})",
                    color = AppColors.TextSecondary,
                    fontSize = 13.sp,
                    fontWeight = FontWeight.Medium,
                    modifier = Modifier.padding(top = 6.dp)
                )
            }
            items(tracks) { trk ->
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .clip(RoundedCornerShape(16.dp))
                        .background(AppColors.SurfaceCard)
                        .padding(14.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Box(
                        modifier = Modifier
                            .size(44.dp)
                            .clip(RoundedCornerShape(12.dp))
                            .background(Color(trk.colorHex).copy(alpha = 0.22f)),
                        contentAlignment = Alignment.Center
                    ) {
                        Icon(Icons.Outlined.MusicNote, null, tint = Color(trk.colorHex))
                    }
                    Spacer(Modifier.width(12.dp))
                    Column(modifier = Modifier.weight(1f)) {
                        Text(trk.title, color = AppColors.TextPrimary, fontSize = 15.sp, fontWeight = FontWeight.SemiBold, maxLines = 1, overflow = TextOverflow.Ellipsis)
                        Text(trk.artist, color = AppColors.TextSecondary, fontSize = 12.sp, maxLines = 1, overflow = TextOverflow.Ellipsis)
                        Spacer(Modifier.height(4.dp))
                        Row(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
                            Text(
                                "${formatDuration(trk.startSec)} – ${formatDuration(trk.endSec)}",
                                color = AppColors.Yellow,
                                fontSize = 11.sp,
                                fontWeight = FontWeight.Medium
                            )
                            Text("${trk.confidence}% · ${trk.source}", color = AppColors.TextMuted, fontSize = 11.sp)
                        }
                    }
                    Row(horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                        SmallLinkBtn("Spotify") {
                            context.startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(trk.spotifyUrl)))
                        }
                        SmallLinkBtn("YT") {
                            context.startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(trk.youtubeUrl)))
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun BadgeChip(label: String) {
    Text(
        text = label,
        color = AppColors.Yellow,
        fontSize = 11.sp,
        fontWeight = FontWeight.SemiBold,
        modifier = Modifier
            .clip(RoundedCornerShape(50))
            .background(AppColors.Yellow.copy(alpha = 0.14f))
            .padding(horizontal = 10.dp, vertical = 4.dp)
    )
}

@Composable
private fun SmallLinkBtn(label: String, onClick: () -> Unit) {
    Box(
        modifier = Modifier
            .clip(RoundedCornerShape(8.dp))
            .background(AppColors.SurfaceElevated)
            .clickable(onClick = onClick)
            .padding(horizontal = 8.dp, vertical = 6.dp)
    ) {
        Text(label, color = AppColors.TextPrimary, fontSize = 11.sp, fontWeight = FontWeight.Medium)
    }
}
