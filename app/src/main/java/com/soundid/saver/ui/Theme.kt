package com.soundid.saver.ui

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.darkColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.compositionLocalOf
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import com.soundid.saver.data.AppThemeMode

data class AppPalette(
    val mode: AppThemeMode,
    val bg: Color,
    val orb1: Color,
    val orb2: Color,
    val orb3: Color,
    val accent: Color,
    val accentEnd: Color,
    val onAccent: Color,
    val glassTop: Color,
    val glassMid: Color,
    val glassBottom: Color,
    val borderTop: Color,
    val borderBottom: Color,
    val borderHint: Color,
    val sheetTop: Color,
    val sheetBottom: Color,
    val navBg: Color,
    val navActivePill: Color,
    val navActiveBorder: Color,
    val textPrimary: Color,
    val textSecondary: Color,
    val textMuted: Color,
    val dialogBg: Color
)

private val BluePalette = AppPalette(
    mode = AppThemeMode.BLUE,
    bg = Color(0xFF03080F),
    orb1 = Color(0xFF0891B2).copy(alpha = 0.34f),
    orb2 = Color(0xFF0D9488).copy(alpha = 0.28f),
    orb3 = Color(0xFF1D4ED8).copy(alpha = 0.22f),
    accent = Color(0xFF38E8FF),
    accentEnd = Color(0xFF14B8A6),
    onAccent = Color(0xFF03141C),
    glassTop = Color(0x28E0F7FF),
    glassMid = Color(0x100E2E42),
    glassBottom = Color(0x1B0A4C5E),
    borderTop = Color(0x66B8F2FF),
    borderBottom = Color(0x14FFFFFF),
    borderHint = Color(0x3022D3EE),
    sheetTop = Color(0xF50B2130),
    sheetBottom = Color(0xF806121B),
    navBg = Color(0xCC0D1B24),
    navActivePill = Color(0x3C38E8FF),
    navActiveBorder = Color(0x8038E8FF),
    textPrimary = Color(0xFFF3FBFF),
    textSecondary = Color(0xFF9FBCCE),
    textMuted = Color(0xFF6B8A9E),
    dialogBg = Color(0xFF0A1D2B)
)

private val YellowPalette = AppPalette(
    mode = AppThemeMode.YELLOW,
    bg = Color(0xFF0C0A05),
    orb1 = Color(0xFFF59E0B).copy(alpha = 0.28f),
    orb2 = Color(0xFFEAB308).copy(alpha = 0.20f),
    orb3 = Color(0xFF92400E).copy(alpha = 0.24f),
    accent = Color(0xFFFFD12B),
    accentEnd = Color(0xFFF59E0B),
    onAccent = Color(0xFF171200),
    glassTop = Color(0x26FFF5CC),
    glassMid = Color(0x12262010),
    glassBottom = Color(0x1B4A3810),
    borderTop = Color(0x66FFE88A),
    borderBottom = Color(0x14FFFFFF),
    borderHint = Color(0x30FFD12B),
    sheetTop = Color(0xF61B1609),
    sheetBottom = Color(0xF90E0C05),
    navBg = Color(0xCC1E1A11),
    navActivePill = Color(0x3AFFD12B),
    navActiveBorder = Color(0x85FFD12B),
    textPrimary = Color(0xFFFFFBF0),
    textSecondary = Color(0xFFCBBFA0),
    textMuted = Color(0xFF8C8066),
    dialogBg = Color(0xFF1A160B)
)

private val BlackPalette = AppPalette(
    mode = AppThemeMode.BLACK,
    bg = Color(0xFF000000),
    orb1 = Color.Transparent,
    orb2 = Color.Transparent,
    orb3 = Color.Transparent,
    accent = Color(0xFFFFFFFF),
    accentEnd = Color(0xFFD4D4D8),
    onAccent = Color(0xFF000000),
    glassTop = Color(0xFF161618),
    glassMid = Color(0xFF101012),
    glassBottom = Color(0xFF131315),
    borderTop = Color(0x33FFFFFF),
    borderBottom = Color(0x12FFFFFF),
    borderHint = Color(0x22FFFFFF),
    sheetTop = Color(0xFF141416),
    sheetBottom = Color(0xFF09090B),
    navBg = Color(0xDC18181B),
    navActivePill = Color(0x36FFFFFF),
    navActiveBorder = Color(0x66FFFFFF),
    textPrimary = Color(0xFFF5F5F5),
    textSecondary = Color(0xFFA1A1AA),
    textMuted = Color(0xFF63636B),
    dialogBg = Color(0xFF141416)
)

val LocalAppPalette = compositionLocalOf { BluePalette }

object AppColors {
    val Aqua @Composable get() = LocalAppPalette.current.accent
    val AquaDeep = Color(0xFF0EA5E9)
    val Teal @Composable get() = LocalAppPalette.current.accentEnd
    val OnAccent @Composable get() = LocalAppPalette.current.onAccent
    val TextPrimary @Composable get() = LocalAppPalette.current.textPrimary
    val TextSecondary @Composable get() = LocalAppPalette.current.textSecondary
    val TextMuted @Composable get() = LocalAppPalette.current.textMuted
    val DialogBg @Composable get() = LocalAppPalette.current.dialogBg
    val SuccessMint = Color(0xFF2EE6B8)
    val WarnAmber = Color(0xFFFFC857)
    val DangerCoral = Color(0xFFFF6B7A)
    val Divider = Color(0x1EFFFFFF)
    val Yellow @Composable get() = LocalAppPalette.current.accent
}

@Composable
fun SoundIDTheme(themeMode: AppThemeMode = AppThemeMode.BLUE, content: @Composable () -> Unit) {
    val palette = when (themeMode) {
        AppThemeMode.BLUE -> BluePalette
        AppThemeMode.YELLOW -> YellowPalette
        AppThemeMode.BLACK -> BlackPalette
    }
    CompositionLocalProvider(LocalAppPalette provides palette) {
        MaterialTheme(
            colorScheme = darkColorScheme(
                primary = palette.accent,
                onPrimary = palette.onAccent,
                secondary = palette.accentEnd,
                background = palette.bg,
                onBackground = palette.textPrimary,
                surface = palette.dialogBg,
                onSurface = palette.textPrimary,
                error = AppColors.DangerCoral
            ),
            content = content
        )
    }
}

/** Single-pass GPU-accelerated backdrop (pure OLED black in Black mode, glowing mesh in Blue/Yellow). */
@Composable
fun AquaticBackground(content: @Composable BoxScope.() -> Unit) {
    val p = LocalAppPalette.current
    Box(modifier = Modifier.fillMaxSize()) {
        Canvas(modifier = Modifier.fillMaxSize()) {
            drawRect(color = p.bg)
            if (p.mode != AppThemeMode.BLACK) {
                drawCircle(
                    brush = Brush.radialGradient(
                        colors = listOf(p.orb1, Color.Transparent),
                        center = Offset(size.width * 0.14f, size.height * 0.08f),
                        radius = size.width * 0.95f
                    ),
                    radius = size.width * 0.95f,
                    center = Offset(size.width * 0.14f, size.height * 0.08f)
                )
                drawCircle(
                    brush = Brush.radialGradient(
                        colors = listOf(p.orb2, Color.Transparent),
                        center = Offset(size.width * 0.92f, size.height * 0.38f),
                        radius = size.width * 0.88f
                    ),
                    radius = size.width * 0.88f,
                    center = Offset(size.width * 0.92f, size.height * 0.38f)
                )
                drawCircle(
                    brush = Brush.radialGradient(
                        colors = listOf(p.orb3, Color.Transparent),
                        center = Offset(size.width * 0.18f, size.height * 0.86f),
                        radius = size.width * 0.95f
                    ),
                    radius = size.width * 0.95f,
                    center = Offset(size.width * 0.18f, size.height * 0.86f)
                )
            }
        }
        content()
    }
}

@Composable
fun GlassBentoCard(
    modifier: Modifier = Modifier,
    cornerRadius: Dp = 22.dp,
    onClick: (() -> Unit)? = null,
    contentPadding: PaddingValues = PaddingValues(16.dp),
    content: @Composable ColumnScope.() -> Unit
) {
    val p = LocalAppPalette.current
    val shape: Shape = RoundedCornerShape(cornerRadius)
    val glassFill = Brush.linearGradient(listOf(p.glassTop, p.glassMid, p.glassBottom))
    val borderBrush = Brush.linearGradient(listOf(p.borderTop, p.borderBottom, p.borderHint))

    Column(
        modifier = modifier
            .clip(shape)
            .background(glassFill)
            .border(BorderStroke(1.dp, borderBrush), shape)
            .then(if (onClick != null) Modifier.clickable(onClick = onClick) else Modifier)
            .padding(contentPadding),
        content = content
    )
}

@Composable
fun AquaPillButton(
    modifier: Modifier = Modifier,
    enabled: Boolean = true,
    onClick: () -> Unit,
    content: @Composable RowScope.() -> Unit
) {
    val p = LocalAppPalette.current
    val brush = if (enabled) {
        Brush.horizontalGradient(listOf(p.accent, p.accentEnd))
    } else {
        Brush.horizontalGradient(listOf(Color(0x28FFFFFF), Color(0x18FFFFFF)))
    }
    Row(
        modifier = modifier
            .height(52.dp)
            .clip(CircleShape)
            .background(brush)
            .border(1.dp, if (enabled) Color(0x55FFFFFF) else Color(0x1EFFFFFF), CircleShape)
            .then(if (enabled) Modifier.clickable(onClick = onClick) else Modifier)
            .padding(horizontal = 22.dp),
        horizontalArrangement = Arrangement.Center,
        verticalAlignment = Alignment.CenterVertically,
        content = content
    )
}

@Composable
fun GlassChip(
    modifier: Modifier = Modifier,
    active: Boolean = false,
    onClick: (() -> Unit)? = null,
    content: @Composable RowScope.() -> Unit
) {
    val p = LocalAppPalette.current
    Row(
        modifier = modifier
            .clip(CircleShape)
            .background(if (active) p.navActivePill else Color(0x18FFFFFF))
            .border(1.dp, if (active) p.navActiveBorder else Color(0x26FFFFFF), CircleShape)
            .then(if (onClick != null) Modifier.clickable(onClick = onClick) else Modifier)
            .padding(horizontal = 11.dp, vertical = 6.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.Center,
        content = content
    )
}
