package com.sleepmate.app

import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.darkColorScheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.material3.Typography
import androidx.compose.runtime.Composable
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.sp
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Shapes
import androidx.compose.ui.unit.dp

/**
 * SleepMate's visual system: calm, precise and modern, with restrained blue/teal accents.
 * It intentionally uses stable Material 3 primitives so older supported Android versions
 * do not need newer platform blur or rendering APIs.
 */
internal object SleepMatePalette {
    // Shared native-view colors used by the system overlay.
    const val OverlayScrim = 0x96090F18.toInt()
    const val OverlaySurface = 0xF01A2431.toInt()
    const val OverlayBorder = 0x403E668D
    const val OverlayEyebrow = 0xFF91A6BD.toInt()
    const val OverlayTitle = 0xFFF2F6FC.toInt()
    const val OverlayBody = 0xFFB7C5D6.toInt()
    const val OverlayTrack = 0x4D91A6BD
    const val OverlayProgress = 0xFF65A9FF.toInt()
    const val OverlayButton = 0xFF65A9FF.toInt()
    const val OverlayButtonText = 0xFF102033.toInt()
}

private val SleepMateDarkColors = darkColorScheme(
    primary = Color(0xFF78B6FF),
    onPrimary = Color(0xFF10243A),
    primaryContainer = Color(0xFF203D5B),
    onPrimaryContainer = Color(0xFFD8E9FF),
    secondary = Color(0xFF65D6C1),
    onSecondary = Color(0xFF092C27),
    secondaryContainer = Color(0xFF17463F),
    onSecondaryContainer = Color(0xFFB9F2E6),
    tertiary = Color(0xFFB4BFFF),
    onTertiary = Color(0xFF202B58),
    background = Color(0xFF10151D),
    onBackground = Color(0xFFEAF0F8),
    surface = Color(0xFF171F2A),
    onSurface = Color(0xFFEAF0F8),
    surfaceVariant = Color(0xFF202B38),
    onSurfaceVariant = Color(0xFFADBACB),
    outline = Color(0xFF526477),
    outlineVariant = Color(0xFF344354),
    error = Color(0xFFFF8F91),
    onError = Color(0xFF3B090D)
)

private val SleepMateLightColors = lightColorScheme(
    primary = Color(0xFF286FB8),
    onPrimary = Color(0xFFFFFFFF),
    primaryContainer = Color(0xFFD7E9FF),
    onPrimaryContainer = Color(0xFF102F50),
    secondary = Color(0xFF087D70),
    onSecondary = Color(0xFFFFFFFF),
    secondaryContainer = Color(0xFFD0F2EA),
    onSecondaryContainer = Color(0xFF073B34),
    tertiary = Color(0xFF5967A8),
    onTertiary = Color(0xFFFFFFFF),
    background = Color(0xFFF2F5F9),
    onBackground = Color(0xFF182330),
    surface = Color(0xFFFFFFFF),
    onSurface = Color(0xFF182330),
    surfaceVariant = Color(0xFFE7EDF4),
    onSurfaceVariant = Color(0xFF526274),
    outline = Color(0xFF74869A),
    outlineVariant = Color(0xFFD2DCE7),
    error = Color(0xFFB32632),
    onError = Color(0xFFFFFFFF)
)

private val SleepMateShapes = Shapes(
    extraSmall = RoundedCornerShape(8.dp),
    small = RoundedCornerShape(12.dp),
    medium = RoundedCornerShape(16.dp),
    large = RoundedCornerShape(22.dp),
    extraLarge = RoundedCornerShape(28.dp)
)

private val SleepMateTypography = Typography().let { base ->
    base.copy(
        headlineLarge = base.headlineLarge.copy(
            fontFamily = FontFamily.SansSerif,
            fontWeight = FontWeight.Bold,
            letterSpacing = (-0.5).sp
        ),
        headlineMedium = base.headlineMedium.copy(
            fontFamily = FontFamily.SansSerif,
            fontWeight = FontWeight.Bold,
            letterSpacing = (-0.35).sp
        ),
        headlineSmall = base.headlineSmall.copy(
            fontFamily = FontFamily.SansSerif,
            fontWeight = FontWeight.SemiBold
        ),
        titleLarge = base.titleLarge.copy(fontFamily = FontFamily.SansSerif, fontWeight = FontWeight.SemiBold),
        titleMedium = base.titleMedium.copy(fontFamily = FontFamily.SansSerif, fontWeight = FontWeight.SemiBold),
        bodyLarge = base.bodyLarge.copy(fontFamily = FontFamily.SansSerif, lineHeight = 24.sp),
        bodyMedium = base.bodyMedium.copy(fontFamily = FontFamily.SansSerif, lineHeight = 22.sp),
        bodySmall = base.bodySmall.copy(fontFamily = FontFamily.SansSerif, lineHeight = 19.sp),
        labelLarge = base.labelLarge.copy(fontFamily = FontFamily.SansSerif, fontWeight = FontWeight.SemiBold)
    )
}

@Composable
internal fun SleepMateTheme(
    darkTheme: Boolean,
    content: @Composable () -> Unit
) {
    MaterialTheme(
        colorScheme = if (darkTheme) SleepMateDarkColors else SleepMateLightColors,
        typography = SleepMateTypography,
        shapes = SleepMateShapes,
        content = content
    )
}
