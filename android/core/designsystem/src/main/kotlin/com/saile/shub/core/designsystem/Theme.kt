package com.saile.shub.core.designsystem

import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Shapes
import androidx.compose.material3.Typography
import androidx.compose.material3.darkColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp

/** Cores de campo: fundo escuro, contraste alto (legível no sol), acentos com significado fixo. */
object ShubColors {
    val Background = Color(0xFF0E1116)
    val Surface = Color(0xFF171B22)
    val SurfaceHigh = Color(0xFF222832)
    val Outline = Color(0xFF3A4350)
    val OnSurface = Color(0xFFF2F4F7)
    val OnSurfaceMuted = Color(0xFFAAB3C0)
    val Primary = Color(0xFF4C9AFF)
    val OnPrimary = Color(0xFF00172E)
    val Ok = Color(0xFF22C55E)
    val Warn = Color(0xFFF59E0B)
    val Danger = Color(0xFFEF4444)
    val Gis = Color(0xFF34D399)
    val Route = Color(0xFFFBBF24)
    val Camera = Color(0xFFFB7185)
}

private val scheme = darkColorScheme(
    primary = ShubColors.Primary,
    onPrimary = ShubColors.OnPrimary,
    primaryContainer = Color(0xFF12365F),
    onPrimaryContainer = Color(0xFFD6E6FF),
    secondary = ShubColors.Gis,
    tertiary = ShubColors.Route,
    background = ShubColors.Background,
    onBackground = ShubColors.OnSurface,
    surface = ShubColors.Surface,
    onSurface = ShubColors.OnSurface,
    surfaceVariant = ShubColors.SurfaceHigh,
    onSurfaceVariant = ShubColors.OnSurfaceMuted,
    surfaceContainer = ShubColors.Surface,
    surfaceContainerHigh = ShubColors.SurfaceHigh,
    surfaceContainerHighest = Color(0xFF2A313C),
    outline = ShubColors.Outline,
    error = ShubColors.Danger,
)

private val typography = Typography(
    titleLarge = TextStyle(fontSize = 22.sp, fontWeight = FontWeight.Bold, lineHeight = 28.sp),
    titleMedium = TextStyle(fontSize = 18.sp, fontWeight = FontWeight.SemiBold, lineHeight = 24.sp),
    titleSmall = TextStyle(fontSize = 16.sp, fontWeight = FontWeight.SemiBold, lineHeight = 22.sp),
    bodyLarge = TextStyle(fontSize = 17.sp, lineHeight = 24.sp),
    bodyMedium = TextStyle(fontSize = 15.sp, lineHeight = 21.sp),
    bodySmall = TextStyle(fontSize = 13.sp, lineHeight = 18.sp),
    labelLarge = TextStyle(fontSize = 16.sp, fontWeight = FontWeight.SemiBold),
    labelMedium = TextStyle(fontSize = 14.sp, fontWeight = FontWeight.Medium),
    labelSmall = TextStyle(fontSize = 12.sp, fontWeight = FontWeight.Medium),
)

private val shapes = Shapes(
    small = RoundedCornerShape(10.dp),
    medium = RoundedCornerShape(16.dp),
    large = RoundedCornerShape(22.dp),
)

@Composable
fun ShubTheme(content: @Composable () -> Unit) {
    MaterialTheme(colorScheme = scheme, typography = typography, shapes = shapes, content = content)
}

/** Alvo mínimo de toque em campo (luva, mão suada): maior que os 48 dp do Material. */
val MinTouch = 56.dp
