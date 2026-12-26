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

internal enum class ThemePalette(val label: String, val description: String) {
    MIST_BLUE("雾霭蓝", "低饱和钢蓝搭配灰绿，清爽克制"),
    CLASSIC_PURPLE("经典紫", "Material 3 默认紫色系，作为对照"),
    WARM_STONE("暖岩灰", "暖白与石色，柔和、安静、不偏冷")
}

/**
 * SleepMate's visual system: calm, precise and modern, with restrained, low-chroma accents and calm neutral surfaces.
 * It intentionally uses stable Material 3 primitives so older supported Android versions
 * do not need newer platform blur or rendering APIs.
 */
internal object SleepMatePalette {
    // Shared native-view colors used by the system overlay.
    const val OverlayScrim = -1777791208
    const val OverlaySurface = -266722255
    const val OverlayBorder = 0x403E668D
    const val OverlayEyebrow = -7231811
    const val OverlayTitle = -854276
    const val OverlayBody = -4733482
    const val OverlayTrack = 1301391037
    const val OverlayProgress = -10114561
    const val OverlayButton = -10114561
    const val OverlayButtonText = -15720397
}

private val MistBlueDarkColors = darkColorScheme(
    primary = Color(0xFFA8C4E8), onPrimary = Color(0xFF172B43),
    primaryContainer = Color(0xFF304B6A), onPrimaryContainer = Color(0xFFDCE8F7),
    secondary = Color(0xFFB0C9BF), onSecondary = Color(0xFF20352E),
    secondaryContainer = Color(0xFF354D44), onSecondaryContainer = Color(0xFFD0E4DA),
    tertiary = Color(0xFFD0B6A0), onTertiary = Color(0xFF39291D),
    background = Color(0xFF111923), onBackground = Color(0xFFE7ECF2),
    surface = Color(0xFF19232F), onSurface = Color(0xFFE7ECF2),
    surfaceVariant = Color(0xFF263342), onSurfaceVariant = Color(0xFFBAC6D3),
    outline = Color(0xFF8293A5), outlineVariant = Color(0xFF3B4A59),
    error = Color(0xFFFFB4AB)
)
private val MistBlueLightColors = lightColorScheme(
    primary = Color(0xFF456A96), onPrimary = Color(0xFFFFFFFF),
    primaryContainer = Color(0xFFDCE7F4), onPrimaryContainer = Color(0xFF172F4B),
    secondary = Color(0xFF536F65), onSecondary = Color(0xFFFFFFFF),
    secondaryContainer = Color(0xFFDCE9E2), onSecondaryContainer = Color(0xFF1D382F),
    tertiary = Color(0xFF80644D), onTertiary = Color(0xFFFFFFFF),
    background = Color(0xFFF3F5F7), onBackground = Color(0xFF202A35),
    surface = Color(0xFFFBFCFD), onSurface = Color(0xFF202A35),
    surfaceVariant = Color(0xFFE7ECF1), onSurfaceVariant = Color(0xFF4F5D6B),
    outline = Color(0xFF71808E), outlineVariant = Color(0xFFD2DAE2),
    error = Color(0xFFBA1A1A)
)
private val WarmStoneDarkColors = darkColorScheme(
    primary = Color(0xFFD7B99E), onPrimary = Color(0xFF3B2B1F),
    primaryContainer = Color(0xFF594331), onPrimaryContainer = Color(0xFFF2DFCE),
    secondary = Color(0xFFB8C8B8), onSecondary = Color(0xFF27352A),
    secondaryContainer = Color(0xFF3B4B3D), onSecondaryContainer = Color(0xFFD4E3D3),
    tertiary = Color(0xFFC5C2D8), onTertiary = Color(0xFF302E43),
    background = Color(0xFF1B1A18), onBackground = Color(0xFFECE7E0),
    surface = Color(0xFF24221F), onSurface = Color(0xFFECE7E0),
    surfaceVariant = Color(0xFF332F2A), onSurfaceVariant = Color(0xFFC9BFB3),
    outline = Color(0xFF93877A), outlineVariant = Color(0xFF4A443D),
    error = Color(0xFFFFB4AB)
)
private val WarmStoneLightColors = lightColorScheme(
    primary = Color(0xFF765F4D), onPrimary = Color(0xFFFFFFFF),
    primaryContainer = Color(0xFFF0DFCF), onPrimaryContainer = Color(0xFF2C1D12),
    secondary = Color(0xFF536B5A), onSecondary = Color(0xFFFFFFFF),
    secondaryContainer = Color(0xFFDDE9DD), onSecondaryContainer = Color(0xFF1D3827),
    tertiary = Color(0xFF69627E), onTertiary = Color(0xFFFFFFFF),
    background = Color(0xFFF6F3EE), onBackground = Color(0xFF2B2925),
    surface = Color(0xFFFFFDF9), onSurface = Color(0xFF2B2925),
    surfaceVariant = Color(0xFFECE7DF), onSurfaceVariant = Color(0xFF5C574F),
    outline = Color(0xFF81796F), outlineVariant = Color(0xFFDAD3C9),
    error = Color(0xFFBA1A1A)
)
private val ClassicPurpleDarkColors = darkColorScheme()
private val ClassicPurpleLightColors = lightColorScheme()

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


private val SoftBlueDarkColors = darkColorScheme(
    primary = Color(0xFF9ABCF2),
    onPrimary = Color(0xFF102746),
    primaryContainer = Color(0xFF29466F),
    onPrimaryContainer = Color(0xFFDCE8FF),
    secondary = Color(0xFF79C6C1),
    onSecondary = Color(0xFF073735),
    secondaryContainer = Color(0xFF174E4C),
    onSecondaryContainer = Color(0xFFC1F0EC),
    background = Color(0xFF111827),
    onBackground = Color(0xFFE9EEF7),
    surface = Color(0xFF182233),
    onSurface = Color(0xFFE9EEF7),
    surfaceVariant = Color(0xFF243247),
    onSurfaceVariant = Color(0xFFB4C0D2),
    outline = Color(0xFF64758C),
    outlineVariant = Color(0xFF394A61)
)

private val SoftBlueLightColors = lightColorScheme(
    primary = Color(0xFF315FAD),
    onPrimary = Color(0xFFFFFFFF),
    primaryContainer = Color(0xFFDCE7FA),
    onPrimaryContainer = Color(0xFF142E55),
    secondary = Color(0xFF167F91),
    onSecondary = Color(0xFFFFFFFF),
    secondaryContainer = Color(0xFFD6EEF1),
    onSecondaryContainer = Color(0xFF103C44),
    tertiary = Color(0xFF596D9C),
    onTertiary = Color(0xFFFFFFFF),
    background = Color(0xFFF4F6FC),
    onBackground = Color(0xFF202A3A),
    surface = Color(0xFFFFFFFF),
    onSurface = Color(0xFF202A3A),
    surfaceVariant = Color(0xFFE9EEF6),
    onSurfaceVariant = Color(0xFF566477),
    outline = Color(0xFF7C8BA0),
    outlineVariant = Color(0xFFD6DEEA),
    error = Color(0xFFB32632)
)

@Composable
internal fun SleepMateTheme(
    darkTheme: Boolean,
    palette: ThemePalette = ThemePalette.MIST_BLUE,
    content: @Composable () -> Unit
) {
    val colorScheme = when (palette) {
        ThemePalette.MIST_BLUE -> if (darkTheme) MistBlueDarkColors else MistBlueLightColors
        ThemePalette.CLASSIC_PURPLE -> if (darkTheme) ClassicPurpleDarkColors else ClassicPurpleLightColors
        ThemePalette.WARM_STONE -> if (darkTheme) WarmStoneDarkColors else WarmStoneLightColors
    }
    MaterialTheme(
        colorScheme = colorScheme,
        typography = SleepMateTypography,
        shapes = SleepMateShapes,
        content = content
    )
}
