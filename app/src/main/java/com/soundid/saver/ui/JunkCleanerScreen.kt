package com.soundid.saver.ui

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.outlined.ArrowBack
import androidx.compose.material.icons.outlined.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.soundid.saver.data.JunkCategory
import com.soundid.saver.data.formatBytes

/**
 * Original Aquatic Glass Bento "Storage Vault" Cleaner (designed uniquely for SoundID!).
 * Features:
 * - Custom radial aqua storage ring showing cleanable bytes vs. total scanned
 * - 2x2 symmetric frosted bento category cards
 * - Interactive file breakdown inspector below
 * - Floating glowing aqua "Purge Selected" pill button
 */
@Composable
fun JunkCleanerScreen(
    categories: List<JunkCategory>,
    scanning: Boolean,
    deepAbyssOled: Boolean,
    onToggleExpand: (String) -> Unit,
    onToggleCategory: (String) -> Unit,
    onToggleFile: (String, String) -> Unit,
    onCleanSelected: () -> Unit,
    onBack: () -> Unit
) {
    val totalBytes = categories.sumOf { it.totalBytes }
    val selectedBytes = categories.sumOf { it.selectedBytes }
    val ratio = if (totalBytes > 0L) (selectedBytes.toFloat() / totalBytes.toFloat()).coerceIn(0f, 1f) else 0f
    val pairs = remember(categories) { categories.chunked(2) }
    var activeCatId by remember(categories) {
        mutableStateOf(categories.firstOrNull { it.items.isNotEmpty() }?.id ?: categories.firstOrNull()?.id)
    }
    val activeCategory = categories.firstOrNull { it.id == activeCatId }

    AquaticBackground(deepAbyssOled = deepAbyssOled) {
        Column(
            modifier = Modifier
                .fillMaxSize()
                .statusBarsPadding()
                .navigationBarsPadding()
        ) {
            // Minimal glassy top bar
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 12.dp, vertical = 10.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                Box(
                    modifier = Modifier
                        .size(40.dp)
                        .clip(CircleShape)
                        .background(Color(0x1CFFFFFF))
                        .border(1.dp, Color(0x33FFFFFF), CircleShape)
                        .clickable(onClick = onBack),
                    contentAlignment = Alignment.Center
                ) {
                    Icon(Icons.AutoMirrored.Outlined.ArrowBack, contentDescription = "Back", tint = AppColors.TextPrimary, modifier = Modifier.size(20.dp))
                }
                Spacer(Modifier.width(12.dp))
                Column {
                    Text("Storage Vault", color = AppColors.TextPrimary, fontSize = 19.sp, fontWeight = FontWeight.Bold)
                    Text("Safe cache & temp cleanup", color = AppColors.TextSecondary, fontSize = 12.sp)
                }
            }

            LazyColumn(
                modifier = Modifier
                    .weight(1f)
                    .fillMaxWidth()
                    .padding(horizontal = 16.dp),
                contentPadding = PaddingValues(top = 6.dp, bottom = 20.dp),
                verticalArrangement = Arrangement.spacedBy(12.dp)
            ) {
                // Hero Radial Ring Bento Card
                item {
                    GlassBentoCard(modifier = Modifier.fillMaxWidth(), contentPadding = PaddingValues(20.dp)) {
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.SpaceBetween
                        ) {
                            Box(modifier = Modifier.size(126.dp), contentAlignment = Alignment.Center) {
                                Canvas(modifier = Modifier.fillMaxSize()) {
                                    val stroke = 12.dp.toPx()
                                    val pad = stroke / 2f
                                    val arcSize = Size(size.width - stroke, size.height - stroke)
                                    drawArc(
                                        color = Color(0x22FFFFFF),
                                        startAngle = -90f,
                                        sweepAngle = 360f,
                                        useCenter = false,
                                        topLeft = Offset(pad, pad),
                                        size = arcSize,
                                        style = Stroke(stroke, cap = StrokeCap.Round)
                                    )
                                    if (ratio > 0f) {
                                        drawArc(
                                            brush = Brush.sweepGradient(
                                                listOf(AppColors.Aqua, AppColors.Teal, AppColors.AquaDeep, AppColors.Aqua)
                                            ),
                                            startAngle = -90f,
                                            sweepAngle = 360f * ratio,
                                            useCenter = false,
                                            topLeft = Offset(pad, pad),
                                            size = arcSize,
                                            style = Stroke(stroke, cap = StrokeCap.Round)
                                        )
                                    }
                                }
                                Column(horizontalAlignment = Alignment.CenterHorizontally) {
                                    Text(
                                        text = if (scanning) "…" else formatBytes(selectedBytes),
                                        color = AppColors.TextPrimary,
                                        fontSize = 18.sp,
                                        fontWeight = FontWeight.Bold
                                    )
                                    Text("selected", color = AppColors.TextMuted, fontSize = 11.sp)
                                }
                            }

                            Spacer(Modifier.width(18.dp))

                            Column(modifier = Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                                Text(
                                    text = if (scanning) "Scanning…" else if (totalBytes == 0L) "Spotless" else "Reclaimable",
                                    color = AppColors.Aqua,
                                    fontSize = 13.sp,
                                    fontWeight = FontWeight.SemiBold
                                )
                                Text(
                                    text = formatBytes(totalBytes),
                                    color = AppColors.TextPrimary,
                                    fontSize = 28.sp,
                                    fontWeight = FontWeight.Bold
                                )
                                Text(
                                    text = "${categories.sumOf { it.items.size }} item(s) across app cache & SoundID downloads.",
                                    color = AppColors.TextSecondary,
                                    fontSize = 11.sp,
                                    lineHeight = 15.sp
                                )
                            }
                        }
                    }
                }

                // 2x2 Symmetric Bento Category Grid
                items(pairs) { row ->
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(12.dp)
                    ) {
                        row.forEach { cat ->
                            val isActive = cat.id == activeCatId
                            val icon = when (cat.id) {
                                "cache" -> Icons.Outlined.AutoDelete
                                "thumbs" -> Icons.Outlined.Image
                                "temp" -> Icons.Outlined.LayersClear
                                else -> Icons.Outlined.FolderZip
                            }
                            val accent = when (cat.id) {
                                "cache" -> AppColors.Aqua
                                "thumbs" -> AppColors.SuccessMint
                                "temp" -> AppColors.AquaDeep
                                else -> AppColors.WarnAmber
                            }
                            GlassBentoCard(
                                modifier = Modifier
                                    .weight(1f)
                                    .then(
                                        if (isActive) Modifier.border(1.dp, Color(0x8838E8FF), RoundedCornerShape(20.dp))
                                        else Modifier
                                    ),
                                cornerRadius = 20.dp,
                                onClick = {
                                    activeCatId = cat.id
                                    onToggleExpand(cat.id)
                                },
                                contentPadding = PaddingValues(14.dp)
                            ) {
                                Row(
                                    modifier = Modifier.fillMaxWidth(),
                                    horizontalArrangement = Arrangement.SpaceBetween,
                                    verticalAlignment = Alignment.CenterVertically
                                ) {
                                    Box(
                                        modifier = Modifier
                                            .size(34.dp)
                                            .clip(RoundedCornerShape(10.dp))
                                            .background(accent.copy(alpha = 0.20f)),
                                        contentAlignment = Alignment.Center
                                    ) {
                                        Icon(icon, null, tint = accent, modifier = Modifier.size(18.dp))
                                    }
                                    AquaCheckCircle(checked = cat.allSelected) { onToggleCategory(cat.id) }
                                }
                                Spacer(Modifier.height(12.dp))
                                Text(cat.title, color = AppColors.TextPrimary, fontSize = 13.sp, fontWeight = FontWeight.SemiBold, maxLines = 1)
                                Spacer(Modifier.height(2.dp))
                                Row(
                                    modifier = Modifier.fillMaxWidth(),
                                    horizontalArrangement = Arrangement.SpaceBetween,
                                    verticalAlignment = Alignment.CenterVertically
                                ) {
                                    Text(formatBytes(cat.totalBytes), color = AppColors.Aqua, fontSize = 14.sp, fontWeight = FontWeight.Bold)
                                    Text("${cat.items.size}", color = AppColors.TextMuted, fontSize = 11.sp)
                                }
                            }
                        }
                        if (row.size == 1) Spacer(modifier = Modifier.weight(1f))
                    }
                }

                // Selected Category File Inspector
                if (activeCategory != null) {
                    item {
                        Text(
                            text = "${activeCategory.title} details",
                            color = AppColors.TextSecondary,
                            fontSize = 12.sp,
                            fontWeight = FontWeight.SemiBold,
                            modifier = Modifier.padding(start = 4.dp, top = 4.dp)
                        )
                    }
                    if (activeCategory.items.isEmpty()) {
                        item {
                            GlassBentoCard(modifier = Modifier.fillMaxWidth()) {
                                Text("Nothing to clean in ${activeCategory.title.lowercase()}.", color = AppColors.TextMuted, fontSize = 13.sp)
                            }
                        }
                    } else {
                        items(activeCategory.items, key = { it.file.absolutePath }) { entry ->
                            GlassBentoCard(
                                modifier = Modifier.fillMaxWidth(),
                                cornerRadius = 16.dp,
                                onClick = { onToggleFile(activeCategory.id, entry.file.absolutePath) },
                                contentPadding = PaddingValues(horizontal = 14.dp, vertical = 12.dp)
                            ) {
                                Row(verticalAlignment = Alignment.CenterVertically) {
                                    Column(modifier = Modifier.weight(1f)) {
                                        Text(entry.displayName, color = AppColors.TextPrimary, fontSize = 13.sp, maxLines = 1, overflow = TextOverflow.Ellipsis)
                                        Text(entry.subtitle, color = AppColors.TextMuted, fontSize = 11.sp)
                                    }
                                    Text(formatBytes(entry.sizeBytes), color = AppColors.TextSecondary, fontSize = 12.sp, modifier = Modifier.padding(end = 10.dp))
                                    AquaCheckCircle(checked = entry.selected) { onToggleFile(activeCategory.id, entry.file.absolutePath) }
                                }
                            }
                        }
                    }
                }
            }

            // Bottom floating Purge pill
            Box(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 18.dp, vertical = 12.dp)
            ) {
                AquaPillButton(
                    enabled = selectedBytes > 0L,
                    onClick = onCleanSelected,
                    modifier = Modifier.fillMaxWidth()
                ) {
                    Icon(
                        Icons.Outlined.CleaningServices,
                        null,
                        tint = if (selectedBytes > 0L) Color(0xFF03141C) else AppColors.TextMuted,
                        modifier = Modifier.size(18.dp)
                    )
                    Spacer(Modifier.width(8.dp))
                    Text(
                        text = if (selectedBytes > 0L) "Purge Selected · ${formatBytes(selectedBytes)}" else "Storage is Clean",
                        color = if (selectedBytes > 0L) Color(0xFF03141C) else AppColors.TextMuted,
                        fontSize = 15.sp,
                        fontWeight = FontWeight.Bold
                    )
                }
            }
        }
    }
}

@Composable
private fun AquaCheckCircle(checked: Boolean, onClick: () -> Unit) {
    Box(
        modifier = Modifier
            .size(22.dp)
            .clip(CircleShape)
            .background(if (checked) AppColors.Aqua else Color.Transparent)
            .border(1.5.dp, if (checked) AppColors.Aqua else Color(0x55FFFFFF), CircleShape)
            .clickable(onClick = onClick),
        contentAlignment = Alignment.Center
    ) {
        if (checked) {
            Icon(Icons.Outlined.Check, null, tint = Color(0xFF03141C), modifier = Modifier.size(14.dp))
        }
    }
}
