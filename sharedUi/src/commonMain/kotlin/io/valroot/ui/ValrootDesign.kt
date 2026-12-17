package io.valroot.ui

import androidx.compose.foundation.LocalIndication
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.ColorScheme
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Shapes
import androidx.compose.material3.Typography
import androidx.compose.material3.darkColorScheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.material3.ripple
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.Immutable
import androidx.compose.runtime.ReadOnlyComposable
import androidx.compose.runtime.remember
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import io.valroot.ui.model.FocusRingIndication

/** C01 / Rise identity. The mark itself keeps this green on either appearance; text uses [ColorScheme.primary]. */
internal object ValrootBrand {
    val green = Color(0xFF38DC5B)
    val startupBlack = Color(0xFF080809)
}

internal object ValrootSpacing {
    val small = 8.dp
    val medium = 16.dp
    val large = 24.dp
    val section = 32.dp
    val control = 48.dp
    val row = 56.dp
    val compactGutter = 16.dp
    val wideGutter = 24.dp
    val navigationWidth = 176.dp
    val wideNavigationWidth = 216.dp
}

internal object ValrootShape {
    val tag = RoundedCornerShape(4.dp)
    val selection = RoundedCornerShape(8.dp)
    val control = RoundedCornerShape(10.dp)
    val panel = RoundedCornerShape(14.dp)

    val material =
        Shapes(
            extraSmall = tag,
            small = selection,
            medium = control,
            large = panel,
            extraLarge = RoundedCornerShape(20.dp),
        )
}

/** Layout roles are deliberately separate from number formatting, which remains the caller's responsibility. */
internal object ValrootType {
    val balance = type(48, 54, FontWeight.SemiBold, -1.35).tabular
    val numeric = type(15, 21, FontWeight.Medium).tabular
    val numericSmall = type(12, 18).tabular

    val material =
        Typography(
            displayLarge = balance,
            displayMedium = type(40, 46, FontWeight.SemiBold, -1.0).tabular,
            displaySmall = type(32, 38, FontWeight.SemiBold, -.65).tabular,
            headlineLarge = type(28, 34, FontWeight.SemiBold, -.5),
            headlineMedium = type(24, 30, FontWeight.SemiBold, -.35),
            headlineSmall = type(20, 26, FontWeight.SemiBold, -.15),
            titleLarge = type(21, 27, FontWeight.SemiBold, -.2),
            titleMedium = type(16, 22, FontWeight.SemiBold),
            titleSmall = type(14, 20, FontWeight.Medium),
            bodyLarge = type(16, 24),
            bodyMedium = type(14, 21),
            bodySmall = type(12, 18),
            labelLarge = type(14, 20, FontWeight.Medium),
            labelMedium = type(12, 16, FontWeight.Medium),
            labelSmall = type(11, 16, FontWeight.Medium, .1),
        )

    private fun type(
        size: Int,
        line: Int,
        weight: FontWeight = FontWeight.Normal,
        tracking: Double = 0.0,
    ) = TextStyle(
        fontFamily = FontFamily.SansSerif,
        fontSize = size.sp,
        lineHeight = line.sp,
        fontWeight = weight,
        letterSpacing = tracking.sp,
    )
}

internal val TextStyle.tabular: TextStyle get() = copy(fontFeatureSettings = "tnum")

/** Use finance roles with signed/labelled values; never infer a sign from colour alone. */
@Immutable
internal class ValrootPalette(
    val scheme: ColorScheme,
    val positive: Color,
    val warning: Color,
    val warningSurface: Color,
    val mutedText: Color,
    val strongLine: Color,
) {
    val negative: Color get() = scheme.error
    val information: Color get() = scheme.tertiary
    val selectedSurface: Color get() = scheme.primaryContainer
}

private val darkAccent = ValrootBrand.green
private val lightAccent = Color(0xFF106E36)
private val darkAccentInk = Color(0xFF061209)
private val darkText = Color(0xFFF5F5F5)
private val lightText = Color(0xFF17171A)
private val darkPanel = Color(0xFF101011)
private val darkSelected = Color(0xFF222225)
private val lightSelected = Color(0xFFE8ECEF)
private val darkInfo = Color(0xFF77A9FF)
private val lightInfo = Color(0xFF255BB3)
private val darkInfoSurface = Color(0xFF172339)
private val lightInfoSurface = Color(0xFFE9F1FE)

// Fixed roles deliberately carry the same colours across both appearances. Do not inherit Material's purple defaults.
private val fixedAccent = Color(0xFFC2F6CC)
private val fixedAccentDim = Color(0xFFA9EDB8)
private val fixedNeutralDim = Color(0xFFD8DEE2)
private val fixedInfoDim = Color(0xFFD0E3FF)

private val darkPalette =
    ValrootPalette(
        scheme =
            darkColorScheme(
                primary = darkAccent,
                onPrimary = darkAccentInk,
                primaryContainer = darkSelected,
                onPrimaryContainer = darkAccent,
                inversePrimary = lightAccent,
                secondary = Color(0xFFA4A4A9),
                onSecondary = darkPanel,
                secondaryContainer = darkSelected,
                onSecondaryContainer = darkText,
                tertiary = darkInfo,
                onTertiary = Color(0xFF0B1424),
                tertiaryContainer = darkInfoSurface,
                onTertiaryContainer = darkInfo,
                background = Color.Black,
                onBackground = darkText,
                surface = darkPanel,
                onSurface = darkText,
                surfaceVariant = Color(0xFF151516),
                onSurfaceVariant = Color(0xFFA4A4A9),
                surfaceTint = darkPanel,
                inverseSurface = darkText,
                inverseOnSurface = lightText,
                error = Color(0xFFFF5268),
                onError = Color(0xFF19090E),
                errorContainer = Color(0xFF34181C),
                onErrorContainer = Color(0xFFFFDDE2),
                outline = Color(0xFF6C6C75),
                outlineVariant = Color(0xFF252528),
                scrim = Color.Black,
                surfaceBright = darkSelected,
                surfaceDim = Color.Black,
                surfaceContainerLowest = Color.Black,
                surfaceContainerLow = Color(0xFF0B0B0C),
                surfaceContainer = darkPanel,
                surfaceContainerHigh = Color(0xFF1B1B1D),
                surfaceContainerHighest = darkSelected,
                primaryFixed = fixedAccent,
                primaryFixedDim = fixedAccentDim,
                onPrimaryFixed = darkAccentInk,
                onPrimaryFixedVariant = lightAccent,
                secondaryFixed = lightSelected,
                secondaryFixedDim = fixedNeutralDim,
                onSecondaryFixed = lightText,
                onSecondaryFixedVariant = Color(0xFF47474F),
                tertiaryFixed = lightInfoSurface,
                tertiaryFixedDim = fixedInfoDim,
                onTertiaryFixed = darkInfoSurface,
                onTertiaryFixedVariant = lightInfo,
            ),
        positive = Color(0xFF68D590),
        warning = Color(0xFFF5B84B),
        warningSurface = Color(0xFF302515),
        mutedText = Color(0xFF8D8D95),
        strongLine = Color(0xFF343438),
    )

private val lightPalette =
    ValrootPalette(
        scheme =
            lightColorScheme(
                primary = lightAccent,
                onPrimary = Color.White,
                primaryContainer = lightSelected,
                onPrimaryContainer = lightAccent,
                inversePrimary = darkAccent,
                secondary = Color(0xFF47474F),
                onSecondary = Color.White,
                secondaryContainer = lightSelected,
                onSecondaryContainer = lightText,
                tertiary = lightInfo,
                onTertiary = Color.White,
                tertiaryContainer = lightInfoSurface,
                onTertiaryContainer = lightInfo,
                background = Color(0xFFF6F7F8),
                onBackground = lightText,
                surface = Color.White,
                onSurface = lightText,
                surfaceVariant = Color(0xFFF0F1F3),
                onSurfaceVariant = Color(0xFF52525C),
                surfaceTint = Color.White,
                inverseSurface = Color(0xFF1B1B1D),
                inverseOnSurface = darkText,
                error = Color(0xFFB71D39),
                onError = Color.White,
                errorContainer = Color(0xFFFBE6EA),
                onErrorContainer = Color(0xFF84162F),
                outline = Color(0xFF767680),
                outlineVariant = Color(0xFFDDE1E5),
                scrim = Color.Black,
                surfaceBright = Color.White,
                surfaceDim = lightSelected,
                surfaceContainerLowest = Color.White,
                surfaceContainerLow = Color(0xFFFAFBFC),
                surfaceContainer = Color(0xFFF0F1F3),
                surfaceContainerHigh = Color(0xFFECEEF0),
                surfaceContainerHighest = lightSelected,
                primaryFixed = fixedAccent,
                primaryFixedDim = fixedAccentDim,
                onPrimaryFixed = darkAccentInk,
                onPrimaryFixedVariant = lightAccent,
                secondaryFixed = lightSelected,
                secondaryFixedDim = fixedNeutralDim,
                onSecondaryFixed = lightText,
                onSecondaryFixedVariant = Color(0xFF47474F),
                tertiaryFixed = lightInfoSurface,
                tertiaryFixedDim = fixedInfoDim,
                onTertiaryFixed = darkInfoSurface,
                onTertiaryFixedVariant = lightInfo,
            ),
        positive = Color(0xFF13633C),
        warning = Color(0xFF78520B),
        warningSurface = Color(0xFFFFF1D8),
        mutedText = Color(0xFF656570),
        strongLine = Color(0xFFC4C8CE),
    )

private val LocalValrootPalette = staticCompositionLocalOf<ValrootPalette?> { null }

internal object ValrootColors {
    val current: ValrootPalette
        @Composable @ReadOnlyComposable
        get() = LocalValrootPalette.current ?: lightPalette
}

internal fun valrootPalette(dark: Boolean): ValrootPalette = if (dark) darkPalette else lightPalette

@Composable
internal fun ValrootDesignTheme(
    dark: Boolean,
    content: @Composable () -> Unit,
) {
    val palette = valrootPalette(dark)
    if (LocalValrootPalette.current === palette) {
        content()
        return
    }
    CompositionLocalProvider(LocalValrootPalette provides palette) {
        MaterialTheme(colorScheme = palette.scheme, typography = ValrootType.material, shapes = ValrootShape.material) {
            val press = ripple()
            val indication = remember(press, palette) { FocusRingIndication(press, palette.scheme.primary) }
            CompositionLocalProvider(LocalIndication provides indication, content = content)
        }
    }
}
