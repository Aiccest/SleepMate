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
    FOREST_SAGE("松林灰绿", "低饱和自然绿，安静、稳定"),
    MIST_BLUE("雾霭蓝", "灰调钢蓝与冷中性色，清晰克制"),
    DUSK_PLUM("暮色紫", "灰紫与暖灰平衡，柔和但有辨识度"),
    WARM_STONE("暖岩灰", "暖白、石色与苔绿，温和沉静"),
    GRAPHITE("石墨黑", "近中性色方案，强调简洁与低干扰"),
    CLASSIC_PURPLE("经典紫", "Material 3 基准配色，作为比较参照")
}

/**
 * SleepMate's visual system: calm, precise and modern.
 * Static Material 3 role-based schemes keep the appearance predictable
 * and avoid runtime color extraction or newer platform-only rendering APIs.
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

private val ForestSageLightColors = lightColorScheme(
    primary = Color(0xFF426B55), onPrimary = Color(0xFFFFFFFF),
    primaryContainer = Color(0xFFD0E9D7), onPrimaryContainer = Color(0xFF102F1E),
    secondary = Color(0xFF526B5D), onSecondary = Color(0xFFFFFFFF),
    secondaryContainer = Color(0xFFD7E8DC), onSecondaryContainer = Color(0xFF172F22),
    tertiary = Color(0xFF80634B), onTertiary = Color(0xFFFFFFFF),
    tertiaryContainer = Color(0xFFF2DFCC), onTertiaryContainer = Color(0xFF2D1D0F),
    background = Color(0xFFF3F6F2), onBackground = Color(0xFF202A23),
    surface = Color(0xFFFAFCF9), onSurface = Color(0xFF202A23),
    surfaceVariant = Color(0xFFE5ECE5), onSurfaceVariant = Color(0xFF4D5B50),
    outline = Color(0xFF707F73), outlineVariant = Color(0xFFD0DAD1),
    error = Color(0xFFBA1A1A)
)
private val ForestSageDarkColors = darkColorScheme(
    primary = Color(0xFFA5D0B2), onPrimary = Color(0xFF1B3526),
    primaryContainer = Color(0xFF31513D), onPrimaryContainer = Color(0xFFC1E8CC),
    secondary = Color(0xFFB8CDBD), onSecondary = Color(0xFF26372B),
    secondaryContainer = Color(0xFF3B5141), onSecondaryContainer = Color(0xFFD4E7D8),
    tertiary = Color(0xFFD7B99E), onTertiary = Color(0xFF3B2B1F),
    tertiaryContainer = Color(0xFF594331), onTertiaryContainer = Color(0xFFF2DFCE),
    background = Color(0xFF141B16), onBackground = Color(0xFFE5ECE5),
    surface = Color(0xFF1C251F), onSurface = Color(0xFFE5ECE5),
    surfaceVariant = Color(0xFF2A382E), onSurfaceVariant = Color(0xFFC0CEC2),
    outline = Color(0xFF899B8D), outlineVariant = Color(0xFF3F4D42),
    error = Color(0xFFFFB4AB)
)

private val MistBlueLightColors = lightColorScheme(
    primary = Color(0xFF456A96), onPrimary = Color(0xFFFFFFFF),
    primaryContainer = Color(0xFFDCE7F4), onPrimaryContainer = Color(0xFF172F4B),
    secondary = Color(0xFF536F65), onSecondary = Color(0xFFFFFFFF),
    secondaryContainer = Color(0xFFDCE9E2), onSecondaryContainer = Color(0xFF1D382F),
    tertiary = Color(0xFF80644D), onTertiary = Color(0xFFFFFFFF),
    tertiaryContainer = Color(0xFFF0DFCF), onTertiaryContainer = Color(0xFF2C1D12),
    background = Color(0xFFF3F5F7), onBackground = Color(0xFF202A35),
    surface = Color(0xFFFBFCFD), onSurface = Color(0xFF202A35),
    surfaceVariant = Color(0xFFE7ECF1), onSurfaceVariant = Color(0xFF4F5D6B),
    outline = Color(0xFF71808E), outlineVariant = Color(0xFFD2DAE2),
    error = Color(0xFFBA1A1A)
)
private val MistBlueDarkColors = darkColorScheme(
    primary = Color(0xFFA8C4E8), onPrimary = Color(0xFF172B43),
    primaryContainer = Color(0xFF304B6A), onPrimaryContainer = Color(0xFFDCE8F7),
    secondary = Color(0xFFB0C9BF), onSecondary = Color(0xFF20352E),
    secondaryContainer = Color(0xFF354D44), onSecondaryContainer = Color(0xFFD0E4DA),
    tertiary = Color(0xFFD0B6A0), onTertiary = Color(0xFF39291D),
    tertiaryContainer = Color(0xFF594331), onTertiaryContainer = Color(0xFFF2DFCE),
    background = Color(0xFF111923), onBackground = Color(0xFFE7ECF2),
    surface = Color(0xFF19232F), onSurface = Color(0xFFE7ECF2),
    surfaceVariant = Color(0xFF263342), onSurfaceVariant = Color(0xFFBAC6D3),
    outline = Color(0xFF8293A5), outlineVariant = Color(0xFF3B4A59),
    error = Color(0xFFFFB4AB)
)

private val DuskPlumLightColors = lightColorScheme(
    primary = Color(0xFF705C83), onPrimary = Color(0xFFFFFFFF),
    primaryContainer = Color(0xFFEBDDF4), onPrimaryContainer = Color(0xFF291B38),
    secondary = Color(0xFF655F73), onSecondary = Color(0xFFFFFFFF),
    secondaryContainer = Color(0xFFE7E0ED), onSecondaryContainer = Color(0xFF211D2B),
    tertiary = Color(0xFF805F59), onTertiary = Color(0xFFFFFFFF),
    tertiaryContainer = Color(0xFFF4DEDA), onTertiaryContainer = Color(0xFF321A17),
    background = Color(0xFFF6F3F7), onBackground = Color(0xFF29252D),
    surface = Color(0xFFFCFAFD), onSurface = Color(0xFF29252D),
    surfaceVariant = Color(0xFFEBE6EE), onSurfaceVariant = Color(0xFF57515D),
    outline = Color(0xFF817987), outlineVariant = Color(0xFFDAD3DF),
    error = Color(0xFFBA1A1A)
)
private val DuskPlumDarkColors = darkColorScheme(
    primary = Color(0xFFD1B9E6), onPrimary = Color(0xFF352541),
    primaryContainer = Color(0xFF51405F), onPrimaryContainer = Color(0xFFEBDDF4),
    secondary = Color(0xFFC9C1D4), onSecondary = Color(0xFF302B38),
    secondaryContainer = Color(0xFF494451), onSecondaryContainer = Color(0xFFE7E0ED),
    tertiary = Color(0xFFE0BDB7), onTertiary = Color(0xFF442A26),
    tertiaryContainer = Color(0xFF60413C), onTertiaryContainer = Color(0xFFF4DEDA),
    background = Color(0xFF1B1820), onBackground = Color(0xFFEEE8F0),
    surface = Color(0xFF24202A), onSurface = Color(0xFFEEE8F0),
    surfaceVariant = Color(0xFF342F3A), onSurfaceVariant = Color(0xFFCBC3D0),
    outline = Color(0xFF938A9A), outlineVariant = Color(0xFF4A4351),
    error = Color(0xFFFFB4AB)
)

private val WarmStoneLightColors = lightColorScheme(
    primary = Color(0xFF765F4D), onPrimary = Color(0xFFFFFFFF),
    primaryContainer = Color(0xFFF0DFCF), onPrimaryContainer = Color(0xFF2C1D12),
    secondary = Color(0xFF536B5A), onSecondary = Color(0xFFFFFFFF),
    secondaryContainer = Color(0xFFDDE9DD), onSecondaryContainer = Color(0xFF1D3827),
    tertiary = Color(0xFF69627E), onTertiary = Color(0xFFFFFFFF),
    tertiaryContainer = Color(0xFFE7E1F1), onTertiaryContainer = Color(0xFF252039),
    background = Color(0xFFF6F3EE), onBackground = Color(0xFF2B2925),
    surface = Color(0xFFFFFDF9), onSurface = Color(0xFF2B2925),
    surfaceVariant = Color(0xFFECE7DF), onSurfaceVariant = Color(0xFF5C574F),
    outline = Color(0xFF81796F), outlineVariant = Color(0xFFDAD3C9),
    error = Color(0xFFBA1A1A)
)
private val WarmStoneDarkColors = darkColorScheme(
    primary = Color(0xFFD7B99E), onPrimary = Color(0xFF3B2B1F),
    primaryContainer = Color(0xFF594331), onPrimaryContainer = Color(0xFFF2DFCE),
    secondary = Color(0xFFB8C8B8), onSecondary = Color(0xFF27352A),
    secondaryContainer = Color(0xFF3B4B3D), onSecondaryContainer = Color(0xFFD4E3D3),
    tertiary = Color(0xFFC5C2D8), onTertiary = Color(0xFF302E43),
    tertiaryContainer = Color(0xFF48445D), onTertiaryContainer = Color(0xFFE7E1F1),
    background = Color(0xFF1B1A18), onBackground = Color(0xFFECE7E0),
    surface = Color(0xFF24221F), onSurface = Color(0xFFECE7E0),
    surfaceVariant = Color(0xFF332F2A), onSurfaceVariant = Color(0xFFC9BFB3),
    outline = Color(0xFF93877A), outlineVariant = Color(0xFF4A443D),
    error = Color(0xFFFFB4AB)
)

private val GraphiteLightColors = lightColorScheme(
    primary = Color(0xFF49545F), onPrimary = Color(0xFFFFFFFF),
    primaryContainer = Color(0xFFDCE3EA), onPrimaryContainer = Color(0xFF17232D),
    secondary = Color(0xFF58636B), onSecondary = Color(0xFFFFFFFF),
    secondaryContainer = Color(0xFFE0E5E8), onSecondaryContainer = Color(0xFF1B252B),
    tertiary = Color(0xFF6B6257), onTertiary = Color(0xFFFFFFFF),
    tertiaryContainer = Color(0xFFE9E2D9), onTertiaryContainer = Color(0xFF29231C),
    background = Color(0xFFF3F4F5), onBackground = Color(0xFF202428),
    surface = Color(0xFFFCFCFD), onSurface = Color(0xFF202428),
    surfaceVariant = Color(0xFFE7E9EB), onSurfaceVariant = Color(0xFF50575D),
    outline = Color(0xFF747C82), outlineVariant = Color(0xFFD3D7DA),
    error = Color(0xFFBA1A1A)
)
private val GraphiteDarkColors = darkColorScheme(
    primary = Color(0xFFC2CBD4), onPrimary = Color(0xFF26313B),
    primaryContainer = Color(0xFF3E4A55), onPrimaryContainer = Color(0xFFE0E6EC),
    secondary = Color(0xFFC1CBD1), onSecondary = Color(0xFF29343A),
    secondaryContainer = Color(0xFF414D54), onSecondaryContainer = Color(0xFFE0E6EA),
    tertiary = Color(0xFFD0C5B7), onTertiary = Color(0xFF373027),
    tertiaryContainer = Color(0xFF50473B), onTertiaryContainer = Color(0xFFE9E2D9),
    background = Color(0xFF171A1D), onBackground = Color(0xFFE5E8EA),
    surface = Color(0xFF202428), onSurface = Color(0xFFE5E8EA),
    surfaceVariant = Color(0xFF30363B), onSurfaceVariant = Color(0xFFC2C9CE),
    outline = Color(0xFF8A9399), outlineVariant = Color(0xFF454C52),
    error = Color(0xFFFFB4AB)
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

@Composable
internal fun SleepMateTheme(
    darkTheme: Boolean,
    palette: ThemePalette = ThemePalette.FOREST_SAGE,
    content: @Composable () -> Unit
) {
    val colorScheme = when (palette) {
        ThemePalette.FOREST_SAGE -> if (darkTheme) ForestSageDarkColors else ForestSageLightColors
        ThemePalette.MIST_BLUE -> if (darkTheme) MistBlueDarkColors else MistBlueLightColors
        ThemePalette.DUSK_PLUM -> if (darkTheme) DuskPlumDarkColors else DuskPlumLightColors
        ThemePalette.WARM_STONE -> if (darkTheme) WarmStoneDarkColors else WarmStoneLightColors
        ThemePalette.GRAPHITE -> if (darkTheme) GraphiteDarkColors else GraphiteLightColors
        ThemePalette.CLASSIC_PURPLE -> if (darkTheme) ClassicPurpleDarkColors else ClassicPurpleLightColors
    }
    MaterialTheme(
        colorScheme = colorScheme,
        typography = SleepMateTypography,
        shapes = SleepMateShapes,
        content = content
    )
}
