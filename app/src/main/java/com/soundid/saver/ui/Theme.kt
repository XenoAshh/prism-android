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
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp

/**
 * Aquatic Liquid Glass Bento Design System — tuned for silky 120fps on Nothing Phone (3a) Lite.
 * Uses hardware-accelerated Canvas radial light fields + layered specular translucent gradients
 * (zero expensive per-item RenderEffect blur passes -> cool thermals & buttery scrolling).
 */
object AppColors {
    val DeepAbyss = Color(0xFF03080F)
    val DeepOled = Color(0xFF000000)

    val Aqua = Color(0xFF38E8FF)
    val AquaDeep = Color(0xFF0EA5E9)
    val Teal = Color(0xFF14B8A6)
    val SeaGlow = Color(0xFF0B4F66)
    val IndigoGlow = Color(0xFF182C54)

    val GlassTop = Color(0x28E0F7FF)
    val GlassMid = Color(0x100E2E42)
    val GlassBottom = Color(0x1B0A4C5E)
    val GlassSheet = Color(0xEB081520)

    val SpecularTop = Color(0x66B8F2FF)
    val SpecularBottom = Color(0x14FFFFFF)

    val TextPrimary = Color(0xFFF3FBFF)
    val TextSecondary = Color(0xFF9FBCCE)
    val TextMuted = Color(0xFF6B8A9E)
    val SuccessMint = Color(0xFF2EE6B8)
    val WarnAmber = Color(0xFFFFC857)
    val DangerCoral = Color(0xFFFF6B7A)
    val Divider = Color(0x1EFFFFFF)

    // Convenient aliases
    val Yellow = Aqua
    val SurfaceCard = Color(0xFF0B1C28)
    val SurfaceSheet = Color(0xFF081520)
    val SurfaceElevated = Color(0xFF102A3A)
}

@Composable
fun SoundIDTheme(deepAbyssOled: Boolean = false, content: @Composable () -> Unit) {
    MaterialTheme(
        colorScheme = darkColorScheme(
            primary = AppColors.Aqua,
            onPrimary = Color(0xFF03141C),
            secondary = AppColors.Teal,
            background = if (deepAbyssOled) AppColors.DeepOled else AppColors.DeepAbyss,
            onBackground = AppColors.TextPrimary,
            surface = AppColors.SurfaceCard,
            onSurface = AppColors.TextPrimary,
            surfaceVariant = AppColors.SurfaceElevated,
            onSurfaceVariant = AppColors.TextSecondary,
            error = AppColors.DangerCoral
        ),
        content = content
    )
}

/** Single-pass GPU-accelerated Aquatic Mesh Backdrop (locked 120fps, zero bitmap decode overhead). */
@Composable
fun AquaticBackground(
    deepAbyssOled: Boolean,
    content: @Composable BoxScope.() -> Unit
) {
    Box(modifier = Modifier.fillMaxSize()) {
        Canvas(modifier = Modifier.fillMaxSize()) {
            drawRect(color = if (deepAbyssOled) AppColors.DeepOled else AppColors.DeepAbyss)

            val glowStrength = if (deepAbyssOled) 0.40f else 0.72f
            // Top-left bioluminescent cyan orb
            drawCircle(
                brush = Brush.radialGradient(
                    colors = listOf(Color(0xFF0891B2).copy(alpha = 0.42f * glowStrength), Color.Transparent),
                    center = Offset(size.width * 0.14f, size.height * 0.08f),
                    radius = size.width * 0.95f
                ),
                radius = size.width * 0.95f,
                center = Offset(size.width * 0.14f, size.height * 0.08f)
            )
            // Mid-right deep sea teal orb
            drawCircle(
                brush = Brush.radialGradient(
                    colors = listOf(Color(0xFF0D9488).copy(alpha = 0.34f * glowStrength), Color.Transparent),
                    center = Offset(size.width * 0.92f, size.height * 0.38f),
                    radius = size.width * 0.88f
                ),
                radius = size.width * 0.88f,
                center = Offset(size.width * 0.92f, size.height * 0.38f)
            )
            // Bottom-left twilight indigo depth orb
            drawCircle(
                brush = Brush.radialGradient(
                    colors = listOf(Color(0xFF1D4ED8).copy(alpha = 0.28f * glowStrength), Color.Transparent),
                    center = Offset(size.width * 0.18f, size.height * 0.86f),
                    radius = size.width * 0.95f
                ),
                radius = size.width * 0.95f,
                center = Offset(size.width * 0.18f, size.height * 0.86f)
            )
        }
        content()
    }
}

/** Crisp frosted bento card with diagonal liquid-glass gradient sheen and specular edge highlight. */
@Composable
fun GlassBentoCard(
    modifier: Modifier = Modifier,
    cornerRadius: Dp = 22.dp,
    onClick: (() -> Unit)? = null,
    contentPadding: PaddingValues = PaddingValues(16.dp),
    content: @Composable ColumnScope.() -> Unit
) {
    val shape: Shape = RoundedCornerShape(cornerRadius)
    val glassFill = Brush.linearGradient(
        colors = listOf(AppColors.GlassTop, AppColors.GlassMid, AppColors.GlassBottom)
    )
    val borderBrush = Brush.linearGradient(
        colors = listOf(AppColors.SpecularTop, AppColors.SpecularBottom, Color(0x3022D3EE))
    )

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

/** Glowing Aqua primary pill CTA button. */
@Composable
fun AquaPillButton(
    modifier: Modifier = Modifier,
    enabled: Boolean = true,
    onClick: () -> Unit,
    content: @Composable RowScope.() -> Unit
) {
    val brush = if (enabled) {
        Brush.horizontalGradient(listOf(Color(0xFF56F0FF), Color(0xFF14B8A6)))
    } else {
        Brush.horizontalGradient(listOf(Color(0xFF1B3440), Color(0xFF162B36)))
    }
    Row(
        modifier = modifier
            .height(52.dp)
            .clip(CircleShape)
            .background(brush)
            .border(1.dp, if (enabled) Color(0x88E0FBFF) else Color(0x22FFFFFF), CircleShape)
            .then(if (enabled) Modifier.clickable(onClick = onClick) else Modifier)
            .padding(horizontal = 22.dp),
        horizontalArrangement = Arrangement.Center,
        verticalAlignment = Alignment.CenterVertically,
        content = content
    )
}

/** Compact frosted pill badge/chip. */
@Composable
fun GlassChip(
    modifier: Modifier = Modifier,
    active: Boolean = false,
    onClick: (() -> Unit)? = null,
    content: @Composable RowScope.() -> Unit
) {
    Row(
        modifier = modifier
            .clip(CircleShape)
            .background(if (active) Color(0x3322D3EE) else Color(0x18FFFFFF))
            .border(
                1.dp,
                if (active) Color(0x8838E8FF) else Color(0x26FFFFFF),
                CircleShape
            )
            .then(if (onClick != null) Modifier.clickable(onClick = onClick) else Modifier)
            .padding(horizontal = 11.dp, vertical = 6.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.Center,
        content = content
    )
}
