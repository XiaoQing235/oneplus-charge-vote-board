package dev.chargeboard.ui.theme

import android.os.Build
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Typography
import androidx.compose.material3.darkColorScheme
import androidx.compose.material3.dynamicDarkColorScheme
import androidx.compose.material3.dynamicLightColorScheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.Immutable
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.sp

enum class ThemeMode { SYSTEM, LIGHT, DARK }

@Immutable
data class SemanticColors(
    val ok: Color,
    val okContainer: Color,
    val onOkContainer: Color,
    val warn: Color,
    val warnContainer: Color,
    val onWarnContainer: Color,
    val danger: Color,
    val dangerContainer: Color,
    val onDangerContainer: Color,
    val usb: Color,
    val temp: Color,
    val accentViolet: Color,
)

private val LightSemantic = SemanticColors(
    ok = Color(0xFF007A5E),
    okContainer = Color(0xFFD2F5EA),
    onOkContainer = Color(0xFF00382A),
    warn = Color(0xFFC26A00),
    warnContainer = Color(0xFFFFE7C2),
    onWarnContainer = Color(0xFF472500),
    danger = Color(0xFFCB2B3E),
    dangerContainer = Color(0xFFFFDADE),
    onDangerContainer = Color(0xFF4C0011),
    usb = Color(0xFF0B67D0),
    temp = Color(0xFFE05D1B),
    accentViolet = Color(0xFF6747C7),
)

private val DarkSemantic = SemanticColors(
    ok = Color(0xFF56DFB9),
    okContainer = Color(0xFF0A4738),
    onOkContainer = Color(0xFFBDF7E5),
    warn = Color(0xFFFFB95C),
    warnContainer = Color(0xFF543200),
    onWarnContainer = Color(0xFFFFE2BA),
    danger = Color(0xFFFF8692),
    dangerContainer = Color(0xFF661020),
    onDangerContainer = Color(0xFFFFDADE),
    usb = Color(0xFF6BB2FF),
    temp = Color(0xFFFF965E),
    accentViolet = Color(0xFFBAA6FF),
)

val LocalSemanticColors = staticCompositionLocalOf { LightSemantic }

private val CrispLightScheme = lightColorScheme(
    primary = Color(0xFF006B5E),
    onPrimary = Color(0xFFFFFFFF),
    primaryContainer = Color(0xFFB3F1E3),
    onPrimaryContainer = Color(0xFF00201B),
    secondary = Color(0xFF1A6585),
    onSecondary = Color(0xFFFFFFFF),
    secondaryContainer = Color(0xFFC8E7FA),
    onSecondaryContainer = Color(0xFF001E2C),
    tertiary = Color(0xFF5E53A8),
    onTertiary = Color(0xFFFFFFFF),
    tertiaryContainer = Color(0xFFE5DEFF),
    onTertiaryContainer = Color(0xFF1A0E61),
    error = Color(0xFFBA1A2D),
    onError = Color(0xFFFFFFFF),
    errorContainer = Color(0xFFFFDAD9),
    onErrorContainer = Color(0xFF410008),
    background = Color(0xFFF3F8F6),
    onBackground = Color(0xFF121D1B),
    surface = Color(0xFFF3F8F6),
    onSurface = Color(0xFF121D1B),
    surfaceVariant = Color(0xFFDCE7E4),
    onSurfaceVariant = Color(0xFF40504C),
    outline = Color(0xFF70817C),
    outlineVariant = Color(0xFFC3D2CE),
    surfaceContainerLowest = Color(0xFFFFFFFF),
    surfaceContainerLow = Color(0xFFECF4F2),
    surfaceContainer = Color(0xFFE5EFEC),
    surfaceContainerHigh = Color(0xFFDEEAE6),
    surfaceContainerHighest = Color(0xFFD6E4E0),
)

private val CrispDarkScheme = darkColorScheme(
    primary = Color(0xFF5CD9C3),
    onPrimary = Color(0xFF003730),
    primaryContainer = Color(0xFF005046),
    onPrimaryContainer = Color(0xFFA9F5E5),
    secondary = Color(0xFF8BCEEE),
    onSecondary = Color(0xFF00344A),
    secondaryContainer = Color(0xFF004C69),
    onSecondaryContainer = Color(0xFFC8E7FA),
    tertiary = Color(0xFFC8BFFF),
    onTertiary = Color(0xFF2F2377),
    tertiaryContainer = Color(0xFF463B8E),
    onTertiaryContainer = Color(0xFFE5DEFF),
    error = Color(0xFFFFB3B4),
    onError = Color(0xFF680012),
    errorContainer = Color(0xFF92001D),
    onErrorContainer = Color(0xFFFFDAD9),
    background = Color(0xFF0C1413),
    onBackground = Color(0xFFDFEBE8),
    surface = Color(0xFF0C1413),
    onSurface = Color(0xFFDFEBE8),
    surfaceVariant = Color(0xFF263330),
    onSurfaceVariant = Color(0xFFB5C7C2),
    outline = Color(0xFF81938E),
    outlineVariant = Color(0xFF33423E),
    surfaceContainerLowest = Color(0xFF080F0E),
    surfaceContainerLow = Color(0xFF131D1B),
    surfaceContainer = Color(0xFF182422),
    surfaceContainerHigh = Color(0xFF202E2B),
    surfaceContainerHighest = Color(0xFF283834),
)

val TabularFeature = "tnum"

private val ChargeTypography = Typography(
    displaySmall = TextStyle(
        fontSize = 34.sp,
        lineHeight = 40.sp,
        fontWeight = FontWeight.Bold,
        letterSpacing = (-0.5).sp,
        fontFeatureSettings = TabularFeature,
    ),
    headlineSmall = TextStyle(
        fontSize = 22.sp,
        lineHeight = 28.sp,
        fontWeight = FontWeight.SemiBold,
        fontFeatureSettings = TabularFeature,
    ),
    titleMedium = TextStyle(
        fontSize = 15.sp,
        lineHeight = 20.sp,
        fontWeight = FontWeight.SemiBold,
        letterSpacing = 0.1.sp,
    ),
    titleSmall = TextStyle(
        fontSize = 13.sp,
        lineHeight = 18.sp,
        fontWeight = FontWeight.SemiBold,
        letterSpacing = 0.1.sp,
    ),
    bodyMedium = TextStyle(
        fontSize = 13.5.sp,
        lineHeight = 19.sp,
        fontWeight = FontWeight.Normal,
        fontFeatureSettings = TabularFeature,
    ),
    bodySmall = TextStyle(
        fontSize = 12.sp,
        lineHeight = 16.sp,
        fontWeight = FontWeight.Normal,
        fontFeatureSettings = TabularFeature,
    ),
    labelLarge = TextStyle(
        fontSize = 13.sp,
        lineHeight = 18.sp,
        fontWeight = FontWeight.Medium,
    ),
    labelMedium = TextStyle(
        fontSize = 11.5.sp,
        lineHeight = 15.sp,
        fontWeight = FontWeight.Medium,
        fontFeatureSettings = TabularFeature,
    ),
    labelSmall = TextStyle(
        fontSize = 10.5.sp,
        lineHeight = 14.sp,
        fontWeight = FontWeight.Medium,
        fontFeatureSettings = TabularFeature,
    ),
)

val MonoStyle = TextStyle(
    fontFamily = FontFamily.Monospace,
    fontSize = 12.sp,
    lineHeight = 17.sp,
    fontFeatureSettings = TabularFeature,
)

@Composable
fun ChargeBoardTheme(
    mode: ThemeMode = ThemeMode.SYSTEM,
    dynamicColor: Boolean = true,
    content: @Composable () -> Unit,
) {
    val darkTheme = when (mode) {
        ThemeMode.SYSTEM -> isSystemInDarkTheme()
        ThemeMode.LIGHT -> false
        ThemeMode.DARK -> true
    }
    val context = LocalContext.current
    val scheme = when {
        dynamicColor && Build.VERSION.SDK_INT >= Build.VERSION_CODES.S ->
            if (darkTheme) dynamicDarkColorScheme(context) else dynamicLightColorScheme(context)
        darkTheme -> CrispDarkScheme
        else -> CrispLightScheme
    }
    val semantic = if (darkTheme) DarkSemantic else LightSemantic

    CompositionLocalProvider(LocalSemanticColors provides semantic) {
        MaterialTheme(
            colorScheme = scheme,
            typography = ChargeTypography,
            content = content,
        )
    }
}
