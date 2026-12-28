package com.soundid.saver.ui

import androidx.compose.animation.AnimatedVisibility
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
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.soundid.saver.data.JunkCategory
import com.soundid.saver.data.formatBytes

/**
 * Clean real Junk Cleaner screen matching the attached red-header reference UI:
 * - Bold coral-red header showing real scannable cache/temp/thumbnail bytes
 * - Translucent strip showing selected total
 * - Expandable categories with yellow circular checkmarks
 * - Bottom pinned yellow "Clean junk X MB" pill button
 */
@Composable
fun JunkCleanerScreen(
    categories: List<JunkCategory>,
    scanning: Boolean,
    onToggleExpand: (String) -> Unit,
    onToggleCategory: (String) -> Unit,
    onToggleFile: (String, String) -> Unit,
    onCleanSelected: () -> Unit,
    onBack: () -> Unit
) {
    val totalBytes = categories.sumOf { it.totalBytes }
    val selectedBytes = categories.sumOf { it.selectedBytes }
    val formattedTotal = formatBytes(totalBytes).split(" ")

    Column(
        modifier = Modifier
            .fillMaxSize()
            .background(MaterialTheme.colorScheme.background)
    ) {
        // Bold coral-red header
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .background(AppColors.JunkRed)
                .statusBarsPadding()
                .padding(bottom = 26.dp)
        ) {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 8.dp, vertical = 10.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                IconButton(onClick = onBack) {
                    Icon(Icons.AutoMirrored.Outlined.ArrowBack, contentDescription = "Back", tint = Color.White)
                }
                Text(
                    text = "Junk files",
                    color = Color.White,
                    fontSize = 19.sp,
                    fontWeight = FontWeight.SemiBold
                )
            }

            Column(
                modifier = Modifier.fillMaxWidth(),
                horizontalAlignment = Alignment.CenterHorizontally
            ) {
                Row(verticalAlignment = Alignment.Top) {
                    Text(
                        text = if (scanning) "…" else formattedTotal.getOrElse(0) { "0" },
                        color = Color.White,
                        fontSize = 48.sp,
                        fontWeight = FontWeight.Bold
                    )
                    Spacer(Modifier.width(6.dp))
                    Text(
                        text = if (scanning) "" else formattedTotal.getOrElse(1) { "B" },
                        color = Color.White.copy(alpha = 0.9f),
                        fontSize = 18.sp,
                        fontWeight = FontWeight.Medium,
                        modifier = Modifier.padding(top = 10.dp)
                    )
                }
                Text(
                    text = if (scanning) "Scanning safe app cache & leftovers…" else "junk files",
                    color = Color.White.copy(alpha = 0.92f),
                    fontSize = 15.sp
                )
            }
        }

        // Translucent selection summary strip
        Box(
            modifier = Modifier
                .fillMaxWidth()
                .background(AppColors.JunkStrip.copy(alpha = 0.35f))
                .padding(horizontal = 16.dp, vertical = 10.dp)
        ) {
            Text(
                text = "Junk files selected: ${formatBytes(selectedBytes)}",
                color = Color.White,
                fontSize = 13.sp,
                fontWeight = FontWeight.Medium
            )
        }

        // Expandable category list
        LazyColumn(
            modifier = Modifier
                .weight(1f)
                .fillMaxWidth(),
            contentPadding = PaddingValues(vertical = 8.dp)
        ) {
            items(categories, key = { it.id }) { cat ->
                val catIcon = when (cat.id) {
                    "cache" -> Icons.Outlined.DeleteOutline
                    "thumbs" -> Icons.Outlined.BrokenImage
                    "temp" -> Icons.Outlined.Schedule
                    else -> Icons.Outlined.FolderOpen
                }
                val iconTint = when (cat.id) {
                    "cache" -> Color(0xFFE55353)
                    "thumbs" -> Color(0xFF3CB371)
                    "temp" -> Color(0xFF4A90E2)
                    else -> Color(0xFFF5A623)
                }

                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .clickable { onToggleExpand(cat.id) }
                        .padding(horizontal = 18.dp, vertical = 16.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Icon(catIcon, null, tint = iconTint, modifier = Modifier.size(22.dp))
                    Spacer(Modifier.width(14.dp))
                    Text(cat.title, color = AppColors.TextPrimary, fontSize = 15.sp, fontWeight = FontWeight.Medium)
                    Spacer(Modifier.width(6.dp))
                    Icon(
                        if (cat.expanded) Icons.Outlined.KeyboardArrowUp else Icons.Outlined.KeyboardArrowDown,
                        null,
                        tint = AppColors.TextSecondary,
                        modifier = Modifier.size(18.dp)
                    )
                    Spacer(Modifier.weight(1f))
                    Text(
                        formatBytes(cat.totalBytes),
                        color = AppColors.TextSecondary,
                        fontSize = 13.sp,
                        modifier = Modifier.padding(end = 12.dp)
                    )
                    YellowCheckCircle(checked = cat.allSelected, onClick = { onToggleCategory(cat.id) })
                }

                AnimatedVisibility(visible = cat.expanded) {
                    Column(modifier = Modifier.fillMaxWidth()) {
                        if (cat.items.isEmpty()) {
                            Text(
                                text = "Clean — nothing found here",
                                color = AppColors.TextMuted,
                                fontSize = 12.sp,
                                modifier = Modifier.padding(start = 54.dp, bottom = 12.dp)
                            )
                        } else {
                            cat.items.forEach { item ->
                                Row(
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .clickable { onToggleFile(cat.id, item.file.absolutePath) }
                                        .padding(start = 26.dp, end = 18.dp, top = 8.dp, bottom = 10.dp),
                                    verticalAlignment = Alignment.CenterVertically
                                ) {
                                    Box(
                                        modifier = Modifier
                                            .size(32.dp)
                                            .clip(RoundedCornerShape(8.dp))
                                            .background(Color(0xFF282218)),
                                        contentAlignment = Alignment.Center
                                    ) {
                                        Icon(Icons.Outlined.Folder, null, tint = Color(0xFFF5B727), modifier = Modifier.size(18.dp))
                                    }
                                    Spacer(Modifier.width(12.dp))
                                    Column(modifier = Modifier.weight(1f)) {
                                        Text(
                                            text = item.displayName,
                                            color = AppColors.TextPrimary,
                                            fontSize = 13.sp,
                                            maxLines = 1,
                                            overflow = TextOverflow.Ellipsis
                                        )
                                        Text(
                                            text = item.subtitle,
                                            color = AppColors.TextMuted,
                                            fontSize = 11.sp
                                        )
                                    }
                                    Text(
                                        formatBytes(item.sizeBytes),
                                        color = AppColors.TextSecondary,
                                        fontSize = 12.sp,
                                        modifier = Modifier.padding(end = 12.dp)
                                    )
                                    YellowCheckCircle(
                                        checked = item.selected,
                                        onClick = { onToggleFile(cat.id, item.file.absolutePath) }
                                    )
                                }
                            }
                        }
                    }
                }
                HorizontalDivider(color = AppColors.Divider)
            }
        }

        // Bottom yellow Clean Junk CTA pill
        Box(
            modifier = Modifier
                .fillMaxWidth()
                .background(MaterialTheme.colorScheme.background)
                .navigationBarsPadding()
                .padding(horizontal = 20.dp, vertical = 14.dp)
        ) {
            Button(
                onClick = onCleanSelected,
                enabled = selectedBytes > 0L,
                modifier = Modifier
                    .fillMaxWidth()
                    .height(52.dp),
                shape = RoundedCornerShape(50),
                colors = ButtonDefaults.buttonColors(
                    containerColor = AppColors.Yellow,
                    contentColor = Color.Black,
                    disabledContainerColor = Color(0xFF3A3520),
                    disabledContentColor = Color(0xFF9E9E9E)
                )
            ) {
                Text(
                    text = if (selectedBytes > 0L) "Clean junk ${formatBytes(selectedBytes)}" else "All clean",
                    fontSize = 16.sp,
                    fontWeight = FontWeight.Bold
                )
            }
        }
    }
}

@Composable
private fun YellowCheckCircle(checked: Boolean, onClick: () -> Unit) {
    Box(
        modifier = Modifier
            .size(22.dp)
            .clip(CircleShape)
            .background(if (checked) AppColors.Yellow else Color.Transparent)
            .border(1.5.dp, if (checked) AppColors.Yellow else Color(0xFF666666), CircleShape)
            .clickable(onClick = onClick),
        contentAlignment = Alignment.Center
    ) {
        if (checked) {
            Icon(Icons.Outlined.Check, null, tint = Color.Black, modifier = Modifier.size(14.dp))
        }
    }
}
