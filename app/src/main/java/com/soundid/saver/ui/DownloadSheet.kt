package com.soundid.saver.ui

import androidx.compose.foundation.BorderStroke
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
 * Aquatic Liquid Glass Download Bottom Sheet.
 * Used both inside the main app AND by ShareActivity over YouTube/Instagram/any browser.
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

    val p = LocalAppPalette.current
    val sheetBrush = Brush.verticalGradient(
        colors = listOf(p.sheetTop, p.sheetBottom)
    )
    val sheetBorder = Brush.linearGradient(
        colors = listOf(p.borderTop, p.borderBottom)
    )

    Column(
        modifier = Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(topStart = 28.dp, topEnd = 28.dp))
            .background(sheetBrush)
            .border(BorderStroke(1.dp, sheetBorder), RoundedCornerShape(topStart = 28.dp, topEnd = 28.dp))
            .padding(horizontal = 20.dp, vertical = 14.dp)
            .navigationBarsPadding()
    ) {
        // Grab handle
        Box(
            modifier = Modifier
                .width(42.dp)
                .height(4.dp)
                .clip(CircleShape)
                .background(p.borderTop)
                .align(Alignment.CenterHorizontally)
        )
        Spacer(Modifier.height(14.dp))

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
                GlassChip(active = true, onClick = { onFindSongs?.invoke() }) {
                    Icon(Icons.Outlined.GraphicEq, null, tint = AppColors.Aqua, modifier = Modifier.size(14.dp))
                    Spacer(Modifier.width(5.dp))
                    Text("Find songs", fontSize = 12.sp, color = AppColors.TextPrimary, fontWeight = FontWeight.SemiBold)
                }
            }
        }

        Spacer(Modifier.height(12.dp))

        // Preview glass strip
        GlassBentoCard(
            cornerRadius = 16.dp,
            contentPadding = PaddingValues(10.dp),
            modifier = Modifier.fillMaxWidth()
        ) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                if (preview.thumbnailUrl.isNotBlank()) {
                    val context = androidx.compose.ui.platform.LocalContext.current
                    val origin = remember(preview.url) {
                        runCatching {
                            val u = android.net.Uri.parse(preview.url)
                            if (!u.scheme.isNullOrBlank() && !u.host.isNullOrBlank()) "${u.scheme}://${u.host}/" else ""
                        }.getOrDefault("")
                    }
                    val imgReq = remember(preview.thumbnailUrl, origin) {
                        val isMirror = preview.thumbnailUrl.contains("eeinstagram", true) || preview.thumbnailUrl.contains("kkinstagram", true)
                        coil.request.ImageRequest.Builder(context)
                            .data(preview.thumbnailUrl)
                            .addHeader("User-Agent", "Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/131.0.0.0 Safari/537.36")
                            .apply { if (origin.isNotBlank() && !isMirror) addHeader("Referer", origin) }
                            .crossfade(true)
                            .build()
                    }
                    AsyncImage(
                        model = imgReq,
                        contentDescription = preview.title,
                        contentScale = ContentScale.Crop,
                        modifier = Modifier
                            .size(width = 78.dp, height = 54.dp)
                            .clip(RoundedCornerShape(10.dp))
                            .background(p.dialogBg)
                    )
                } else {
                    Box(
                        modifier = Modifier
                            .size(width = 78.dp, height = 54.dp)
                            .clip(RoundedCornerShape(10.dp))
                            .background(p.dialogBg),
                        contentAlignment = Alignment.Center
                    ) {
                        if (loading) {
                            CircularProgressIndicator(
                                color = AppColors.Aqua,
                                strokeWidth = 2.dp,
                                modifier = Modifier.size(18.dp)
                            )
                        } else {
                            Icon(Icons.Outlined.PlayArrow, null, tint = AppColors.Aqua)
                        }
                    }
                }
                Spacer(Modifier.width(12.dp))
                Column(modifier = Modifier.weight(1f)) {
                    Text(
                        text = if (loading && preview.title.startsWith("Fetching")) "Getting title & cover…" else preview.title,
                        color = AppColors.TextPrimary,
                        fontSize = 13.sp,
                        fontWeight = FontWeight.SemiBold,
                        maxLines = 2,
                        overflow = TextOverflow.Ellipsis
                    )
                    Spacer(Modifier.height(2.dp))
                    Text(
                        text = listOfNotNull(
                            preview.uploader.takeIf { it.isNotBlank() && !it.equals(UrlHelper.platformLabel(preview.url), true) }
                                ?.let { "@${it.removePrefix("@")}" }
                                ?: UrlHelper.platformLabel(preview.url),
                            if (preview.durationSec > 0) formatDuration(preview.durationSec) else null
                        ).joinToString(" · "),
                        color = AppColors.TextSecondary,
                        fontSize = 11.sp,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                }
            }
        }

        if (loading) {
            LinearProgressIndicator(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(top = 12.dp)
                    .height(3.dp)
                    .clip(CircleShape),
                color = AppColors.Aqua,
                trackColor = AppColors.Divider
            )
        }

        if (errorText != null) {
            Text(
                text = errorText,
                color = AppColors.DangerCoral,
                fontSize = 12.sp,
                modifier = Modifier.padding(top = 8.dp)
            )
        }

        Spacer(Modifier.height(14.dp))

        if (!showAllFormats) {
            val musicOpts = preview.quickOptions.filter { it.kind == MediaKind.AUDIO }
            val videoOpts = preview.quickOptions.filter { it.kind == MediaKind.VIDEO }

            Text("Music", color = AppColors.Aqua, fontSize = 12.sp, fontWeight = FontWeight.SemiBold, modifier = Modifier.padding(bottom = 6.dp))
            musicOpts.forEach { opt ->
                FormatRow(opt, selected = selected?.id == opt.id) { selected = opt }
            }

            Spacer(Modifier.height(10.dp))
            Text("Video", color = AppColors.Aqua, fontSize = 12.sp, fontWeight = FontWeight.SemiBold, modifier = Modifier.padding(bottom = 6.dp))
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

        Row(
            modifier = Modifier
                .fillMaxWidth()
                .clip(RoundedCornerShape(12.dp))
                .clickable { showAllFormats = !showAllFormats }
                .padding(vertical = 10.dp, horizontal = 4.dp),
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
                    text = if (showAllFormats) "Back" else "All MP3 / 4K",
                    color = AppColors.TextSecondary,
                    fontSize = 12.sp
                )
                Icon(Icons.Outlined.ChevronRight, null, tint = AppColors.Aqua, modifier = Modifier.size(18.dp))
            }
        }

        Spacer(Modifier.height(14.dp))

        AquaPillButton(
            enabled = selected != null,
            onClick = { selected?.let(onDownload) ?: onDismiss() },
            modifier = Modifier.fillMaxWidth()
        ) {
            Icon(Icons.Outlined.Download, null, tint = p.onAccent, modifier = Modifier.size(19.dp))
            Spacer(Modifier.width(8.dp))
            Text("Download", fontSize = 16.sp, fontWeight = FontWeight.Bold, color = p.onAccent)
        }
        Spacer(Modifier.height(6.dp))
    }
}

@Composable
private fun FormatRow(option: FormatOption, selected: Boolean, onClick: () -> Unit) {
    val p = LocalAppPalette.current
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(14.dp))
            .background(if (selected) p.navActivePill else Color.Transparent)
            .clickable(onClick = onClick)
            .padding(vertical = 10.dp, horizontal = 8.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        Box(
            modifier = Modifier
                .size(34.dp)
                .clip(RoundedCornerShape(10.dp))
                .background(if (selected) p.accent.copy(alpha = 0.22f) else Color(0x16FFFFFF)),
            contentAlignment = Alignment.Center
        ) {
            Icon(
                imageVector = if (option.kind == MediaKind.AUDIO) Icons.Outlined.MusicNote else Icons.Outlined.SmartDisplay,
                contentDescription = null,
                tint = if (selected) p.accent else AppColors.TextSecondary,
                modifier = Modifier.size(18.dp)
            )
        }
        Spacer(Modifier.width(12.dp))
        Column(modifier = Modifier.weight(1f)) {
            Text(option.label, color = AppColors.TextPrimary, fontSize = 14.sp, fontWeight = FontWeight.SemiBold)
            Text(option.subLabel, color = AppColors.TextMuted, fontSize = 11.sp)
        }
        if (option.estimatedBytes > 0) {
            Text(
                text = "~${formatBytes(option.estimatedBytes)}",
                color = AppColors.TextSecondary,
                fontSize = 12.sp,
                modifier = Modifier.padding(end = 12.dp)
            )
        }
        Box(
            modifier = Modifier
                .size(22.dp)
                .clip(CircleShape)
                .background(if (selected) p.accent else Color.Transparent)
                .border(1.6.dp, if (selected) p.accent else Color(0x55FFFFFF), CircleShape),
            contentAlignment = Alignment.Center
        ) {
            if (selected) {
                Icon(Icons.Outlined.Check, null, tint = p.onAccent, modifier = Modifier.size(14.dp))
            }
        }
    }
}
