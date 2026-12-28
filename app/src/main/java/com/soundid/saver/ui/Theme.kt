package com.soundid.saver.ui

import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.darkColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.ui.graphics.Color

object AppColors {
    val BgDark = Color(0xFF0F0F0F)
    val BgAmoled = Color(0xFF000000)
    val SurfaceCard = Color(0xFF1A1A1A)
    val SurfaceSheet = Color(0xFF171717)
    val SurfaceElevated = Color(0xFF232323)
    val Divider = Color(0xFF2A2A2A)
    val Yellow = Color(0xFFFFD12B)
    val JunkRed = Color(0xFFDC4437)
    val JunkStrip = Color(0xFFE38B82)
    val TextPrimary = Color(0xFFF5F5F5)
    val TextSecondary = Color(0xFFA0A0A0)
    val TextMuted = Color(0xFF757575)
    val SuccessGreen = Color(0xFF34C759)
}

@Composable
fun SoundIDTheme(amoledBlack: Boolean = false, content: @Composable () -> Unit) {
    val bg = if (amoledBlack) AppColors.BgAmoled else AppColors.BgDark
    MaterialTheme(
        colorScheme = darkColorScheme(
            primary = AppColors.Yellow,
            onPrimary = Color.Black,
            background = bg,
            onBackground = AppColors.TextPrimary,
            surface = AppColors.SurfaceCard,
            onSurface = AppColors.TextPrimary,
            surfaceVariant = AppColors.SurfaceElevated,
            onSurfaceVariant = AppColors.TextSecondary,
            error = AppColors.JunkRed
        ),
        content = content
    )
}
