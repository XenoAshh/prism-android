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
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import coil.compose.AsyncImage
import com.soundid.saver.data.FormatOption
import com.soundid.saver.data.MediaKind
import com.soundid.saver.data.MediaPreview
import com.soundid.saver.data.formatBytes
import com.soundid.saver.data.formatDuration
import com.soundid.saver.engine.UrlHelper

/**
 * Clean dark bottom-sheet popup matching the Snaptube download sheet aesthetic:
 * - Music: Fast (M4A) & Classic MP3
 * - Video: Fast (360p) & High quality (720p)
 * - More formats -> All MP3 (128/192/320) & MP4 (144p..4K) qualities
 * - Big yellow Download pill button
 * - Quick "Find Songs" action shown strictly for YouTube & Instagram links
 */
@Composable
fun DownloadSheetContent(
    preview: MediaPreview,
    loading: Boolean,
    errorText: String?,
    onDownload: (FormatOption) -> Unit,
    onFindSongs: (() -> Unit)? = null,
    onDismiss: () -> Unit
) {
    var showAllFormats by remember { mutableStateOf(false) }
    var selected by remember(preview) { mutableStateOf(preview.quickOptions.firstOrNull()) }
    val showMusicIdShortcut = UrlHelper.isSupportedForMusicId(preview.url) && onFindSongs != null

    Column(
        modifier = Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(topStart = 24.dp, topEnd = 24.dp))
            .background(AppColors.SurfaceSheet)
            .padding(horizontal = 20.dp, vertical = 14.dp)
            .navigationBarsPadding()
    ) {
        // Grab handle
        Box(
            modifier = Modifier
                .width(38.dp)
                .height(4.dp)
                .clip(CircleShape)
                .background(Color(0xFF424242))
                .align(Alignment.CenterHorizontally)
        )
        Spacer(Modifier.height(14.dp))

        // Header
        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.SpaceBetween
        ) {
            Text(
                text = if (showAllFormats) "All formats" else "Download video as",
                color = AppColors.TextPrimary,
                fontSize = 18.sp,
                fontWeight = FontWeight.Bold
            )
            if (showMusicIdShortcut) {
                Row(
                    modifier = Modifier
                        .clip(RoundedCornerShape(50))
                        .background(AppColors.SurfaceElevated)
                        .clickable { onFindSongs?.invoke() }
                        .padding(horizontal = 11.dp, vertical = 6.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Icon(Icons.Outlined.GraphicEq, null, tint = AppColors.Yellow, modifier = Modifier.size(15.dp))
                    Spacer(Modifier.width(5.dp))
                    Text("Find songs", fontSize = 12.sp, color = AppColors.TextPrimary, fontWeight = FontWeight.Medium)
                }
            }
        }

        Spacer(Modifier.height(12.dp))

        // Compact video preview strip
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .clip(RoundedCornerShape(14.dp))
                .background(AppColors.SurfaceCard)
                .padding(10.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            if (preview.thumbnailUrl.isNotBlank()) {
                AsyncImage(
                    model = preview.thumbnailUrl,
                    contentDescription = preview.title,
                    contentScale = ContentScale.Crop,
                    modifier = Modifier
                        .size(width = 68.dp, height = 46.dp)
                        .clip(RoundedCornerShape(8.dp))
                        .background(Color(0xFF262626))
                )
            } else {
                Box(
                    modifier = Modifier
                        .size(width = 68.dp, height = 46.dp)
                        .clip(RoundedCornerShape(8.dp))
                        .background(Color(0xFF262626)),
                    contentAlignment = Alignment.Center
                ) {
                    Icon(Icons.Outlined.PlayArrow, null, tint = AppColors.TextSecondary)
                }
            }
            Spacer(Modifier.width(12.dp))
            Column(modifier = Modifier.weight(1f)) {
                Text(
                    text = preview.title,
                    color = AppColors.TextPrimary,
                    fontSize = 13.sp,
                    fontWeight = FontWeight.Medium,
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis
                )
                Spacer(Modifier.height(2.dp))
                Text(
                    text = listOfNotNull(
                        UrlHelper.platformLabel(preview.url),
                        if (preview.durationSec > 0) formatDuration(preview.durationSec) else null
                    ).joinToString(" · "),
                    color = AppColors.TextSecondary,
                    fontSize = 11.sp
                )
            }
        }

        if (loading) {
            LinearProgressIndicator(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(top = 12.dp)
                    .height(3.dp)
                    .clip(CircleShape),
                color = AppColors.Yellow,
                trackColor = AppColors.Divider
            )
        }

        if (errorText != null) {
            Text(
                text = errorText,
                color = AppColors.JunkStrip,
                fontSize = 12.sp,
                modifier = Modifier.padding(top = 8.dp)
            )
        }

        Spacer(Modifier.height(14.dp))

        if (!showAllFormats) {
            val musicOpts = preview.quickOptions.filter { it.kind == MediaKind.AUDIO }
            val videoOpts = preview.quickOptions.filter { it.kind == MediaKind.VIDEO }

            Text("Music", color = AppColors.TextSecondary, fontSize = 13.sp, modifier = Modifier.padding(bottom = 6.dp))
            musicOpts.forEach { opt ->
                FormatRow(opt, selected = selected?.id == opt.id) { selected = opt }
            }

            Spacer(Modifier.height(10.dp))
            Text("Video", color = AppColors.TextSecondary, fontSize = 13.sp, modifier = Modifier.padding(bottom = 6.dp))
            videoOpts.forEach { opt ->
                FormatRow(opt, selected = selected?.id == opt.id) { selected = opt }
            }
        } else {
            LazyColumn(
                modifier = Modifier
                    .fillMaxWidth()
                    .heightIn(max = 280.dp)
            ) {
                items(preview.allOptions, key = { it.id }) { opt ->
                    FormatRow(opt, selected = selected?.id == opt.id) { selected = opt }
                }
            }
        }

        HorizontalDivider(color = AppColors.Divider, modifier = Modifier.padding(vertical = 8.dp))

        // More formats row
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .clip(RoundedCornerShape(10.dp))
                .clickable { showAllFormats = !showAllFormats }
                .padding(vertical = 10.dp, horizontal = 2.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.SpaceBetween
        ) {
            Text(
                text = if (showAllFormats) "Quick options" else "More formats",
                color = AppColors.TextPrimary,
                fontSize = 14.sp,
                fontWeight = FontWeight.Medium
            )
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text(
                    text = if (showAllFormats) "Back" else "All",
                    color = AppColors.TextSecondary,
                    fontSize = 13.sp
                )
                Icon(Icons.Outlined.ChevronRight, null, tint = AppColors.TextSecondary, modifier = Modifier.size(18.dp))
            }
        }

        Spacer(Modifier.height(14.dp))

        // Signature bright yellow pill Download CTA
        Button(
            onClick = {
                selected?.let(onDownload) ?: onDismiss()
            },
            enabled = selected != null,
            modifier = Modifier
                .fillMaxWidth()
                .height(52.dp),
            shape = RoundedCornerShape(50),
            colors = ButtonDefaults.buttonColors(
                containerColor = AppColors.Yellow,
                contentColor = Color.Black
            )
        ) {
            Text("Download", fontSize = 16.sp, fontWeight = FontWeight.Bold)
        }
        Spacer(Modifier.height(6.dp))
    }
}

@Composable
private fun FormatRow(option: FormatOption, selected: Boolean, onClick: () -> Unit) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(12.dp))
            .clickable(onClick = onClick)
            .padding(vertical = 11.dp, horizontal = 4.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        Icon(
            imageVector = if (option.kind == MediaKind.AUDIO) Icons.Outlined.MusicNote else Icons.Outlined.SmartDisplay,
            contentDescription = null,
            tint = AppColors.TextSecondary,
            modifier = Modifier.size(21.dp)
        )
        Spacer(Modifier.width(14.dp))
        Column(modifier = Modifier.weight(1f)) {
            Text(
                text = option.label,
                color = AppColors.TextPrimary,
                fontSize = 15.sp,
                fontWeight = FontWeight.Medium
            )
            Text(
                text = option.subLabel,
                color = AppColors.TextMuted,
                fontSize = 11.sp
            )
        }
        if (option.estimatedBytes > 0) {
            Text(
                text = "~${formatBytes(option.estimatedBytes)}",
                color = AppColors.TextSecondary,
                fontSize = 13.sp,
                modifier = Modifier.padding(end = 14.dp)
            )
        }
        Box(
            modifier = Modifier
                .size(22.dp)
                .clip(CircleShape)
                .background(if (selected) AppColors.Yellow else Color.Transparent)
                .border(
                    width = 1.6.dp,
                    color = if (selected) AppColors.Yellow else Color(0xFF666666),
                    shape = CircleShape
                ),
            contentAlignment = Alignment.Center
        ) {
            if (selected) {
                Icon(Icons.Outlined.Check, null, tint = Color.Black, modifier = Modifier.size(14.dp))
            }
        }
    }
}
