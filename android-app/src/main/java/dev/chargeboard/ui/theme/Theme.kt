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
import androidx.compose.runtime.remember
import androidx.compose.runtime.SideEffect
import androidx.compose.ui.platform.LocalView
import androidx.core.view.WindowCompat
import io.github.suqi8.coui.kmp.theme.COUITheme
import io.github.suqi8.coui.kmp.theme.COUIThemeColors
import io.github.suqi8.coui.kmp.theme.ColorSchemeMode
import io.github.suqi8.coui.kmp.theme.ThemeController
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

const val TabularFeature = "tnum"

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
        fontSize = 14.sp,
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
        fontSize = 12.sp,
        lineHeight = 15.sp,
        fontWeight = FontWeight.Medium,
        fontFeatureSettings = TabularFeature,
    ),
    labelSmall = TextStyle(
        fontSize = 11.sp,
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
    val monet = dynamicColor && Build.VERSION.SDK_INT >= Build.VERSION_CODES.S
    val controller = remember(monet, darkTheme) {
        val colorMode = when {
            monet && darkTheme -> ColorSchemeMode.MonetDark
            monet -> ColorSchemeMode.MonetLight
            darkTheme -> ColorSchemeMode.Dark
            else -> ColorSchemeMode.Light
        }
        ThemeController(colorMode, themeColor = COUIThemeColors.GreenDefault)
    }
    val view = LocalView.current
    SideEffect {
        (context as? android.app.Activity)?.window?.let { window ->
            WindowCompat.getInsetsController(window, view).apply {
                isAppearanceLightStatusBars = !darkTheme
                isAppearanceLightNavigationBars = !darkTheme
            }
        }
    }
    val semantic = if (darkTheme) DarkSemantic else LightSemantic
    COUITheme(controller) {
        // Share COUI surfaces and text contrast with the chart and telemetry renderers.
        val colors = COUITheme.colorScheme
        val palette = when {
            monet && darkTheme -> dynamicDarkColorScheme(context)
            monet -> dynamicLightColorScheme(context)
            darkTheme -> darkColorScheme()
            else -> lightColorScheme()
        }
        val scheme = palette.copy(
            primary = colors.primary, onPrimary = colors.onPrimary,
            primaryContainer = colors.containerThemeHalftone, onPrimaryContainer = colors.labelPrimary,
            secondary = semantic.usb, secondaryContainer = semantic.usb.copy(alpha = .12f),
            onSecondaryContainer = colors.labelPrimary, tertiary = semantic.accentViolet,
            tertiaryContainer = semantic.accentViolet.copy(alpha = .12f), onTertiaryContainer = colors.labelPrimary,
            error = semantic.danger, errorContainer = semantic.dangerContainer, onErrorContainer = semantic.onDangerContainer,
            background = colors.backgroundWithCard, surface = colors.card,
            surfaceContainerLowest = colors.card, surfaceContainerLow = colors.backgroundWithCard,
            surfaceContainer = colors.fillSolid, surfaceContainerHigh = colors.container8,
            surfaceContainerHighest = colors.container12, surfaceVariant = colors.fillThin,
            onBackground = colors.labelPrimary, onSurface = colors.labelPrimary,
            onSurfaceVariant = colors.labelPrimaryVariant, outlineVariant = colors.divider,
        )
        CompositionLocalProvider(
            LocalSemanticColors provides semantic,
            androidx.compose.material3.LocalContentColor provides colors.labelPrimary,
        ) {
            MaterialTheme(colorScheme = scheme, typography = ChargeTypography, content = content)
        }
    }
}
